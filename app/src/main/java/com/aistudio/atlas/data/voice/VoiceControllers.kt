package com.aistudio.atlas.data.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class AndroidSpeechController(
    context: Context,
    private val partialCallback: (String) -> Unit,
    private val finalCallback: (String) -> Unit,
    private val errorCallback: (Int) -> Unit,
    private val rmsCallback: (Float) -> Unit = {},
    private val debugCallback: (String) -> Unit = {}
) {
    private val recognizer = SpeechRecognizer.createSpeechRecognizer(context)

    init {
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                debugCallback("voice recognizer ready")
            }
            override fun onBeginningOfSpeech() {
                debugCallback("voice recognizer beginning")
            }
            override fun onRmsChanged(rmsdB: Float) {
                rmsCallback(rmsdB)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                Log.e("AtlasVoice", "recognizer error code=" + error)
                errorCallback(error)
            }

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isBlank()) errorCallback(SpeechRecognizer.ERROR_NO_MATCH) else finalCallback(text)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotBlank()) partialCallback(text)
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    fun start(locale: Locale) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.e("AtlasVoice", "startListening threw", e)
            errorCallback(SpeechRecognizer.ERROR_CLIENT)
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
            val pm = context.packageManager
            val serviceIntent = Intent("android.speech.RecognitionService")
            if (pm.queryIntentServices(serviceIntent, 0).isNotEmpty()) return true
            val activityIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            return pm.queryIntentActivities(activityIntent, 0).isNotEmpty()
        }
    }
}

class AndroidTtsController(
    context: Context,
    private val doneCallback: () -> Unit,
    private val errorCallback: () -> Unit
) {
    private var ready = false
    private var pendingText: String? = null
    private var pendingFlush = false
    private var utteranceCounter = 0
    private val pendingIds = mutableSetOf<String>()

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
                    speakNow(text, pendingFlush)
                }
            }
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null && pendingIds.remove(utteranceId) && pendingIds.isEmpty()) {
                    doneCallback()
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
        if (utteranceId != null && pendingIds.remove(utteranceId) && pendingIds.isEmpty()) {
            errorCallback()
        }
    }

    fun speak(text: String, flush: Boolean = false) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            return
        }
        if (!ready) {
            pendingText = clean
            pendingFlush = flush
            return
        }
        speakNow(clean, flush)
    }

    fun hasPending(): Boolean = pendingIds.isNotEmpty()

    fun isReady(): Boolean = ready

    private fun speakNow(text: String, flush: Boolean) {
        val chunks = chunkForSpeech(text, MAX_CHUNK_CHARS)
        if (chunks.isEmpty()) {
            return
        }
        if (flush) pendingIds.clear()
        utteranceCounter++
        chunks.forEachIndexed { index, chunk ->
            val id = "atlas-voice-" + utteranceCounter + "-" + index
            pendingIds += id
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id)
            }
            val mode = if (index == 0 && flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts.speak(chunk, mode, params, id)
        }
    }

    fun stop() {
        pendingText = null
        pendingIds.clear()
        try {
            tts.stop()
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        pendingText = null
        pendingIds.clear()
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

fun lastSentenceEnd(text: String): Int {
    var result = -1
    text.forEachIndexed { index, ch ->
        if (ch == '.' || ch == '!' || ch == '?' || ch == '\n' || ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F') result = index
    }
    return result
}

fun isLikelyEcho(heard: String, spoken: String): Boolean {
    val h = normalizeForEcho(heard)
    val s = normalizeForEcho(spoken)
    if (h.length < 4 || s.isEmpty()) return false
    if (s.contains(h)) return true
    val words = heard.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
    if (words.size < 3) return false
    val spokenWords = spoken.lowercase()
    var hits = 0
    for (word in words) {
        if (spokenWords.contains(word)) hits++
    }
    return hits * 10 >= words.size * 7
}

private fun normalizeForEcho(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }

fun isBlankAudioHallucination(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return true
    val inner = trimmed.trim('[', ']', '(', ')', ' ').uppercase()
    return inner in setOf("BLANK_AUDIO", "INAUDIBLE", "SILENCE", "NO SPEECH", "EMPTY_AUDIO", "AUDIO")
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