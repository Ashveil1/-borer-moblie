package com.aistudio.atlas.data.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun hasSystemTtsEngine(context: Context): Boolean {
    return try {
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        context.packageManager.queryIntentServices(intent, 0).isNotEmpty()
    } catch (_: Throwable) {
        false
    }
}

class AndroidTtsSynthesizer(
    context: Context,
    private val debugLog: (String) -> Unit = {},
    private val onReady: (Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val synthLock = Any()
    @Volatile private var tts: TextToSpeech? = null
    private var synthSeq = 0L
    private var waitUtteranceId: String? = null
    private var waitLatch: CountDownLatch? = null
    private var waitSuccess = false
    private var waitCancelled = false

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            completeSynth(utteranceId, true)
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            completeSynth(utteranceId, false)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            completeSynth(utteranceId, false)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            completeSynth(utteranceId, false)
        }
    }

    init {
        try {
            tts = TextToSpeech(appContext) { status -> onInit(status) }
        } catch (t: Throwable) {
            debugLog("system tts create failed: " + t.javaClass.simpleName + ": " + t.message)
            mainHandler.post { onReady(false) }
        }
    }

    private fun onInit(status: Int) {
        val engine = tts
        var ok = status == TextToSpeech.SUCCESS && engine != null
        if (ok && engine != null) {
            val thai = engine.isLanguageAvailable(THAI_LOCALE)
            val english = engine.isLanguageAvailable(Locale.US)
            if (thai < TextToSpeech.LANG_AVAILABLE || english < TextToSpeech.LANG_AVAILABLE) {
                debugLog("system tts language unsupported th=" + thai + " en=" + english)
                ok = false
            }
        }
        if (ok && engine != null) {
            try {
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                engine.setOnUtteranceProgressListener(listener)
            } catch (t: Throwable) {
                debugLog("system tts setup failed: " + t.javaClass.simpleName + ": " + t.message)
                ok = false
            }
        }
        if (!ok) {
            if (status != TextToSpeech.SUCCESS || engine == null) {
                debugLog("system tts init failed status=" + status + " enginePresent=" + (engine != null))
            }
            runCatching { engine?.shutdown() }
            if (tts === engine) tts = null
        } else if (engine != null) {
            val name = try { engine.defaultEngine ?: "system" } catch (_: Throwable) { "system" }
            debugLog("system tts ready engine=" + name)
        }
        mainHandler.post { onReady(ok) }
    }

    fun synthesize(text: String, language: String): PcmAudio? {
        val engine = tts ?: return null
        val locale = if (language == "th") THAI_LOCALE else Locale.US
        val languageResult = engine.setLanguage(locale)
        if (languageResult < TextToSpeech.LANG_AVAILABLE) {
            debugLog("system tts setLanguage failed lang=" + language + " result=" + languageResult)
            return null
        }
        synthSeq++
        val utteranceId = "atlas-" + synthSeq
        val file = File(appContext.cacheDir, "atlas-system-tts-" + synthSeq + ".wav")
        runCatching { file.delete() }
        val latch = CountDownLatch(1)
        synchronized(synthLock) {
            waitUtteranceId = utteranceId
            waitLatch = latch
            waitSuccess = false
            waitCancelled = false
        }
        val queued = try {
            engine.synthesizeToFile(text, Bundle(), file, utteranceId)
        } catch (t: Throwable) {
            debugLog("system tts request threw: " + t.javaClass.simpleName + ": " + t.message)
            TextToSpeech.ERROR
        }
        if (queued != TextToSpeech.SUCCESS) {
            debugLog("system tts request rejected code=" + queued)
            clearWait(utteranceId)
            runCatching { file.delete() }
            return null
        }
        val completed = try {
            latch.await(SYNTH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        val success: Boolean
        val cancelled: Boolean
        synchronized(synthLock) {
            success = waitSuccess && waitUtteranceId == utteranceId
            cancelled = waitCancelled && waitUtteranceId == utteranceId
            if (waitUtteranceId == utteranceId) {
                waitUtteranceId = null
                waitLatch = null
            }
        }
        if (!completed || !success || cancelled) {
            runCatching { file.delete() }
            return null
        }
        val bytes = try {
            file.readBytes()
        } catch (t: Throwable) {
            debugLog("system tts read failed: " + t.javaClass.simpleName + ": " + t.message)
            null
        } finally {
            runCatching { file.delete() }
        }
        val parsed = bytes?.let { parseWavPcm(it) }
        if (parsed == null) debugLog("system tts wav parse failed chars=" + text.length)
        return parsed
    }

    fun cancel() {
        synchronized(synthLock) {
            waitCancelled = true
            waitSuccess = false
            waitLatch?.countDown()
        }
        val engine = tts
        if (engine != null) runCatching { engine.stop() }
    }

    fun shutdown() {
        val engine = tts
        tts = null
        cancel()
        if (engine != null) runCatching { engine.shutdown() }
    }

    private fun completeSynth(utteranceId: String?, success: Boolean) {
        synchronized(synthLock) {
            if (utteranceId != null && utteranceId == waitUtteranceId) {
                waitSuccess = success
                waitLatch?.countDown()
            }
        }
    }

    private fun clearWait(utteranceId: String) {
        synchronized(synthLock) {
            if (waitUtteranceId == utteranceId) {
                waitUtteranceId = null
                waitLatch = null
            }
        }
    }

    companion object {
        private val THAI_LOCALE = Locale("th", "TH")
        private const val SYNTH_TIMEOUT_MS = 15_000L
    }
}
