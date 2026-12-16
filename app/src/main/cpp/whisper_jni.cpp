#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <string>
#include <vector>

#include "whisper.h"

namespace {

void atlas_whisper_log(ggml_log_level level, const char * text, void * /* user_data */) {
    if (level >= GGML_LOG_LEVEL_ERROR) {
        __android_log_print(ANDROID_LOG_ERROR, "AtlasWhisper", "%s", text);
    }
}

std::string jstring_to_string(JNIEnv * env, jstring value) {
    if (value == nullptr) return {};
    const char * chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * /* vm */, void * /* reserved */) {
    whisper_log_set(atlas_whisper_log, nullptr);
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_aistudio_atlas_data_voice_WhisperBridge_nativeLoad(
        JNIEnv * env,
        jobject /* thiz */,
        jstring path) {
    if (path == nullptr) return 0;
    const std::string model_path = jstring_to_string(env, path);
    if (model_path.empty()) return 0;
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    whisper_context * ctx = whisper_init_from_file_with_params(model_path.c_str(), params);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_aistudio_atlas_data_voice_WhisperBridge_nativeDecode(
        JNIEnv * env,
        jobject /* thiz */,
        jlong handle,
        jshortArray pcm,
        jint count,
        jint threads,
        jstring language,
        jboolean translate,
        jstring prompt) {
    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr || pcm == nullptr || count <= 0) return nullptr;
    const jsize available = env->GetArrayLength(pcm);
    if (count > available) count = static_cast<jint>(available);
    if (count <= 0) return nullptr;

    jshort * shorts = env->GetShortArrayElements(pcm, nullptr);
    if (shorts == nullptr) return nullptr;
    std::vector<float> samples(static_cast<size_t>(count));
    for (int i = 0; i < count; ++i) {
        samples[static_cast<size_t>(i)] = static_cast<float>(shorts[i]) / 32768.0f;
    }
    env->ReleaseShortArrayElements(pcm, shorts, JNI_ABORT);

    const std::string language_str = jstring_to_string(env, language);
    const std::string prompt_str = jstring_to_string(env, prompt);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = translate == JNI_TRUE;
    params.n_threads = std::max(1, std::min(8, static_cast<int>(threads)));
    params.no_context = true;
    params.no_timestamps = count <= 30 * WHISPER_SAMPLE_RATE;
    params.suppress_blank = true;
    params.suppress_nst = true;
    params.greedy.best_of = 1;
    params.temperature = 0.0f;
    params.temperature_inc = 0.0f;
    params.language = language_str.empty() ? "auto" : language_str.c_str();
    params.initial_prompt = prompt_str.empty() ? nullptr : prompt_str.c_str();
    // Short voice turns do not need the full 30s encoder window. One audio_ctx
    // position is about 20ms of audio; keep a 2s margin so speech is never cut.
    const int max_audio_ctx = whisper_n_audio_ctx(ctx);
    if (max_audio_ctx > 0) {
        const int audio_seconds = (count + WHISPER_SAMPLE_RATE - 1) / WHISPER_SAMPLE_RATE;
        const int needed_ctx = audio_seconds * 50 + 100;
        params.audio_ctx = std::min(max_audio_ctx, std::max(256, needed_ctx));
    } else {
        params.audio_ctx = 0;
    }

    const int rc = whisper_full(ctx, params, samples.data(), count);
    if (rc != 0) return nullptr;

    std::string text;
    const int n = whisper_full_n_segments(ctx);
    for (int i = 0; i < n; ++i) {
        const char * segment = whisper_full_get_segment_text(ctx, i);
        if (segment != nullptr) text += segment;
    }
    const size_t first = text.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) {
        text.clear();
    } else {
        const size_t last = text.find_last_not_of(" \t\r\n");
        text = text.substr(first, last - first + 1);
    }
    return env->NewStringUTF(text.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_aistudio_atlas_data_voice_WhisperBridge_nativeFree(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong handle) {
    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx != nullptr) {
        whisper_free(ctx);
    }
}
