package com.aistudio.atlas.data.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

fun hasSystemTtsEngine(context: Context): Boolean {
    return try {
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        context.packageManager.queryIntentServices(intent, 0).isNotEmpty()
    } catch (_: Throwable) {
        false
    }
}

class AndroidTtsEngine(
    context: Context,
    private val debugLog: (String) -> Unit = {},
    private val onReady: (Boolean) -> Unit,
    private val onStart: (String) -> Unit,
    private val onDone: (String) -> Unit,
    private val onFailed: (String, String) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var tts: TextToSpeech? = null
    private var currentLanguage = ""

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            if (utteranceId != null) onStart(utteranceId)
        }

        override fun onDone(utteranceId: String?) {
            if (utteranceId != null) onDone(utteranceId)
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onError(utteranceId: String?) {
            if (utteranceId != null) onFailed(utteranceId, "error")
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            if (utteranceId != null) onFailed(utteranceId, "error=" + errorCode)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            if (utteranceId != null) onFailed(utteranceId, "stopped interrupted=" + interrupted)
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

    fun speak(text: String, language: String, utteranceId: String, flush: Boolean): Boolean {
        val engine = tts ?: return false
        if (language != currentLanguage) {
            val locale = if (language == "th") THAI_LOCALE else Locale.US
            val languageResult = engine.setLanguage(locale)
            if (languageResult < TextToSpeech.LANG_AVAILABLE) {
                debugLog("system tts setLanguage failed lang=" + language + " result=" + languageResult)
                return false
            }
            currentLanguage = language
        }
        val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val result = try {
            engine.speak(text, queueMode, Bundle(), utteranceId)
        } catch (t: Throwable) {
            debugLog("system tts speak threw: " + t.javaClass.simpleName + ": " + t.message)
            TextToSpeech.ERROR
        }
        if (result != TextToSpeech.SUCCESS) {
            debugLog("system tts speak rejected code=" + result)
            return false
        }
        return true
    }

    fun stop() {
        val engine = tts ?: return
        runCatching { engine.stop() }.onFailure { t ->
            debugLog("system tts stop failed: " + t.javaClass.simpleName + ": " + t.message)
        }
    }

    fun shutdown() {
        val engine = tts
        tts = null
        currentLanguage = ""
        if (engine != null) runCatching { engine.shutdown() }
    }

    companion object {
        private val THAI_LOCALE = Locale.forLanguageTag("th-TH")
    }
}
