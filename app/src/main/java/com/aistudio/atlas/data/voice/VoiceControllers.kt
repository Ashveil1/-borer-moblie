package com.aistudio.atlas.data.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class AndroidSpeechController(
    context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onError: (Int) -> Unit
) {
    private val recognizer = SpeechRecognizer.createSpeechRecognizer(context.applicationContext)

    init {
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                onError(error)
            }

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isBlank()) onError(SpeechRecognizer.ERROR_NO_MATCH) else onFinal(text)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotBlank()) onPartial(text)
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    fun start(locale: Locale) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        try {
            recognizer.startListening(intent)
        } catch (_: Exception) {
            onError(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    fun cancel() {
        try {
            recognizer.cancel()
        } catch (_: Exception) {
        }
    }

    fun destroy() {
        try {
            recognizer.cancel()
            recognizer.destroy()
        } catch (_: Exception) {
        }
    }

    companion object {
        fun isAvailable(context: Context): Boolean {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            return context.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
        }
    }
}

class AndroidTtsController(
    context: Context,
    private val onDone: () -> Unit,
    private val onError: () -> Unit
) {
    private var ready = false
    private var pendingText: String? = null
    private var utteranceCounter = 0
    private var pendingFinalId: String? = null

    private val tts: TextToSpeech

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = try {
                    tts.setLanguage(Locale.getDefault())
                } catch (_: Exception) {
                    TextToSpeech.LANG_NOT_SUPPORTED
                }
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    try {
                        tts.setLanguage(Locale.ENGLISH)
                    } catch (_: Exception) {
                    }
                }
                ready = true
                pendingText?.let { text ->
                    pendingText = null
                    speakNow(text)
                }
            }
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null && utteranceId == pendingFinalId) {
                    pendingFinalId = null
                    onDone()
                }
            }

            @Deprecated("deprecated in API level 21")
            override fun onError(utteranceId: String?) {
                handleUtteranceError(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                handleUtteranceError(utteranceId)
            }
        })
    }

    private fun handleUtteranceError(utteranceId: String?) {
        if (utteranceId != null && utteranceId == pendingFinalId) {
            pendingFinalId = null
            onError()
        }
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onDone()
            return
        }
        if (!ready) {
            pendingText = clean
            return
        }
        speakNow(clean)
    }

    private fun speakNow(text: String) {
        val chunks = chunkForSpeech(text, MAX_CHUNK_CHARS)
        if (chunks.isEmpty()) {
            onDone()
            return
        }
        utteranceCounter++
        chunks.forEachIndexed { index, chunk ->
            val id = "atlas-voice-" + utteranceCounter + "-" + index
            if (index == chunks.lastIndex) pendingFinalId = id
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id)
            }
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts.speak(chunk, mode, params, id)
        }
    }

    fun stop() {
        pendingText = null
        pendingFinalId = null
        try {
            tts.stop()
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        pendingText = null
        pendingFinalId = null
        try {
            tts.stop()
            tts.shutdown()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val MAX_CHUNK_CHARS = 600
    }
}

fun chunkForSpeech(text: String, maxChars: Int = 600): List<String> {
    val limit = maxChars.coerceAtLeast(100)
    val out = mutableListOf<String>()
    var rest = text.trim()
    while (rest.isNotEmpty()) {
        if (rest.length <= limit) {
            out += rest
            break
        }
        val window = rest.substring(0, limit)
        var cut = maxOf(
            window.lastIndexOf('\n'),
            window.lastIndexOf('.'),
            window.lastIndexOf('!'),
            window.lastIndexOf('?'),
            window.lastIndexOf(' ')
        )
        if (cut < limit / 3) cut = limit - 1
        val piece = rest.substring(0, cut + 1).trim()
        if (piece.isNotEmpty()) out += piece
        rest = rest.substring(cut + 1).trim()
    }
    return out
}

fun stripMarkdownForSpeech(text: String): String {
    var out = text
    out = out.replace(Regex("```[\\s\\S]*?(```|$)"), " (code omitted) ")
    out = out.replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
    out = out.replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
    out = out.replace(Regex("https?://\\S+"), "link")
    out = out.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
    out = out.replace(Regex("(?m)^\\s*>\\s?"), "")
    out = out.replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
    out = out.replace(Regex("(?m)^\\s*\\d+[.)]\\s+"), "")
    out = out.replace(Regex("^\\s*[-*_]{3,}\\s*$", RegexOption.MULTILINE), " ")
    out = Regex("[*_`~|]").replace(out, "")
    out = out.replace("|", " ")
    out = out.replace(Regex("[ \\t]+"), " ")
    out = out.replace(Regex("\\n{3,}"), "\\n\\n")
    return out.trim()
}