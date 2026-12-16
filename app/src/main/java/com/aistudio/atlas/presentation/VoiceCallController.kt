package com.aistudio.atlas.presentation

import android.content.Context
import android.content.Intent
import android.speech.SpeechRecognizer
import com.aistudio.atlas.data.voice.AndroidSpeechController
import com.aistudio.atlas.data.voice.AndroidTtsController
import com.aistudio.atlas.data.voice.VadRecorder
import com.aistudio.atlas.data.voice.isBlankAudioHallucination
import com.aistudio.atlas.data.shell.RootShell
import com.aistudio.atlas.data.voice.isLikelyEcho
import com.aistudio.atlas.data.voice.lastSentenceEnd
import com.aistudio.atlas.data.voice.stripMarkdownForSpeech
import com.aistudio.atlas.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class VoiceCallController(
    private val container: AppContainer,
    private val scope: CoroutineScope,
    private val sendTurn: (String, ((String?) -> Unit)?) -> Unit,
    private val isBusy: () -> Boolean,
    private val stopRun: () -> Unit,
    private val lastAssistantText: () -> String
) {
    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private var speechController: AndroidSpeechController? = null
    private var ttsController: AndroidTtsController? = null
    private var expectingTtsDone = false
    private var listeningRetryJob: Job? = null
    private val maxSpokenChars = 1800
    private var voiceTurnFinished = false
    private var voiceTtsStarted = false
    private var voiceTtsIdle = true
    private var spokenUpTo = 0
    private var spokenCharsTotal = 0
    private var recognizerActive = false
    private var useRecorder = false
    private var vadRecorder: VadRecorder? = null

    fun onToolStart() {
        if (!_state.value.inCall) return
        spokenUpTo = 0
        _state.update { it.copy(state = VoiceCallState.Thinking) }
    }

    fun onStreamDelta(fullText: String) {
        if (!_state.value.inCall) return
        _state.update { it.copy(assistantText = fullText) }
        handleVoiceStreamDelta(fullText)
    }

    fun startVoiceCall(speechContext: Context = container.appContext) {
        if (_state.value.inCall || isBusy()) return
        try {
            ensureVoiceControllers(speechContext)
        } catch (_: Exception) {
            _state.update {
                it.copy(
                    inCall = true,
                    state = VoiceCallState.Error,
                    errorMessage = voiceText(
                        "Speech recognition is not available on this device.",
                        "เครื่องนี้ไม่มีระบบรู้จำเสียงพูด"
                    )
                )
            }
            return
        }
        _state.update {
            VoiceUiState(
                inCall = true,
                state = VoiceCallState.Listening,
                assistantText = lastAssistantText()
            )
        }
        startListening()
    }

    fun endVoiceCall() {
        listeningRetryJob?.cancel()
        recognizerActive = false
        stopSpeakingInternal()
        vadRecorder?.cancel()
        vadRecorder = null
        speechController?.cancel()
        speechController?.destroy()
        speechController = null
        ttsController?.stop()
        _state.value = VoiceUiState()
        if (isBusy()) stopRun()
    }

    fun interruptVoice() {
        if (!_state.value.inCall) return
        if (_state.value.state == VoiceCallState.Speaking) {
            stopSpeakingInternal()
            startListening()
        } else if (_state.value.state == VoiceCallState.Error) {
            _state.update { it.copy(errorMessage = "") }
            startListening()
        }
    }

    fun voicePermissionDenied() {
        _state.update {
            it.copy(
                inCall = true,
                state = VoiceCallState.Error,
                errorMessage = voiceText(
                    "Microphone permission is needed for voice calls. Grant it, then tap Try again.",
                    "ต้องอนุญาตไมโครโฟนเพื่อคุยด้วยเสียง กดอนุญาตแล้วลองอีกครั้ง"
                )
            )
        }
    }

    private fun ensureVoiceControllers(speechContext: Context) {
        if (speechController == null) {
            speechController = AndroidSpeechController(
                speechContext,
                partialCallback = { partial -> handleVoicePartial(partial) },
                finalCallback = { text -> handleVoiceFinal(text) },
                errorCallback = { code -> handleVoiceError(code) },
                debugCallback = { message -> container.debugLog(message) },
                rmsCallback = { db ->
                    if (_state.value.inCall) {
                        val level = ((db + 2f) / 12f).coerceIn(0f, 1f)
                        if (kotlin.math.abs(level - _state.value.audioLevel) > 0.04f) {
                            _state.update { it.copy(audioLevel = level) }
                        }
                    }
                }
            )
        }
        if (ttsController == null) {
            ttsController = AndroidTtsController(
                container.appContext,
                doneCallback = { handleTtsDone() },
                errorCallback = { handleTtsError() }
            )
        }
    }

    private fun startListening(clearPartial: Boolean = true) {
        if (!_state.value.inCall) return
        if (useRecorder) {
            startRecorderListening()
            return
        }
        if (recognizerActive) {
            _state.update {
                it.copy(state = VoiceCallState.Listening, errorMessage = if (clearPartial) "" else it.errorMessage)
            }
            return
        }
        _state.update {
            it.copy(state = VoiceCallState.Listening, userPartial = if (clearPartial) "" else it.userPartial, errorMessage = "")
        }
        recognizerActive = true
        scope.launch(Dispatchers.Main) {
            if (!_state.value.inCall) {
                recognizerActive = false
                return@launch
            }
            try {
                speechController?.start(Locale.getDefault())
            } catch (e: Exception) {
                container.debugLog("voice start threw: " + e.stackTraceToString().take(1500))
                recognizerActive = false
                handleVoiceError(SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    private fun startBargeListening() {
        if (useRecorder) return
        if (!_state.value.inCall) return
        if (_state.value.state != VoiceCallState.Speaking) return
        if (recognizerActive) return
        recognizerActive = true
        scope.launch(Dispatchers.Main) {
            if (!_state.value.inCall || _state.value.state != VoiceCallState.Speaking) {
                recognizerActive = false
                return@launch
            }
            try {
                speechController?.start(Locale.getDefault())
            } catch (e: Exception) {
                container.debugLog("voice start threw: " + e.stackTraceToString().take(1500))
                recognizerActive = false
                handleVoiceError(SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    fun toggleScreenMode() {
        _state.update { it.copy(screenMode = !it.screenMode) }
    }

    fun openOtherApp() {
        if (!_state.value.inCall) return
        try {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            container.appContext.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun handleVoicePartial(partial: String) {
        if (!_state.value.inCall) return
        val current = _state.value.state
        if (current == VoiceCallState.Speaking) {
            val clean = partial.trim()
            if (clean.length < 4) return
            if (isLikelyEcho(clean, _state.value.assistantText)) return
            stopSpeakingInternal()
            _state.update { it.copy(state = VoiceCallState.Listening, userPartial = clean, errorMessage = "") }
        } else if (current == VoiceCallState.Listening) {
            _state.update { it.copy(userPartial = partial) }
        }
    }

    private fun stopSpeakingInternal() {
        expectingTtsDone = false
        voiceTurnFinished = false
        voiceTtsStarted = false
        voiceTtsIdle = true
        spokenUpTo = 0
        spokenCharsTotal = 0
        ttsController?.stop()
    }

    private fun handleVoiceStreamDelta(fullText: String) {
        if (!_state.value.inCall) return
        if (fullText.length < spokenUpTo) spokenUpTo = 0
        val window = fullText.substring(spokenUpTo)
        var cut = lastSentenceEnd(window)
        if (cut < 0) {
            if (window.length < 120) return
            val space = window.lastIndexOf(' ', 119)
            if (space <= 60) return
            cut = space
        }
        val rawPiece = window.substring(0, cut + 1)
        spokenUpTo += rawPiece.length
        val piece = stripMarkdownForSpeech(rawPiece)
        if (piece.isBlank()) return
        speakStreamingPiece(piece)
    }

    private fun speakStreamingPiece(piece: String) {
        if (spokenCharsTotal >= maxSpokenChars) return
        val capped = piece.take(maxSpokenChars - spokenCharsTotal)
        if (capped.isBlank()) return
        spokenCharsTotal += capped.length
        val flush = !voiceTtsStarted
        voiceTtsStarted = true
        voiceTtsIdle = false
        expectingTtsDone = true
        _state.update { it.copy(state = VoiceCallState.Speaking) }
        val tts = ttsController
        if (tts == null) {
            voiceTtsIdle = true
            return
        }
        tts.speak(capped.trim(), flush = flush)
        startBargeListening()
    }

    private fun finishVoiceTurn(result: String?, turnStartMs: Long) {
        if (!_state.value.inCall) return
        val full = result?.takeIf { it.isNotBlank() } ?: _state.value.assistantText
        _state.update { it.copy(assistantText = full) }
        if (spokenCharsTotal == 0) {
            spokenUpTo = 0
            val piece = stripMarkdownForSpeech(full)
            if (piece.isNotBlank()) speakStreamingPiece(piece)
        } else if (full.length > spokenUpTo) {
            val piece = stripMarkdownForSpeech(full.substring(spokenUpTo))
            if (piece.isNotBlank()) speakStreamingPiece(piece)
        }
        voiceTurnFinished = true
        updateScreenshotPreview(turnStartMs)
        val tts = ttsController
        if (tts == null || (!tts.hasPending() && tts.isReady())) {
            expectingTtsDone = false
            startListening()
        }
    }

    private fun updateScreenshotPreview(turnStartMs: Long) {
        try {
            val dir = File(container.workspace, ".atlas-screen")
            val newest = dir.listFiles()
                ?.filter { it.isFile && it.lastModified() >= turnStartMs }
                ?.maxByOrNull { it.lastModified() }
                ?: return
            _state.update {
                it.copy(screenshotPath = newest.absolutePath, screenshotTick = it.screenshotTick + 1)
            }
        } catch (_: Exception) {
        }
    }

    private fun screenGuidancePrompt(clean: String): String =
        "โหมดโทรคุยสั่งหน้าจอ: ผู้ใช้พูดคำสั่งนี้มา ให้ทำตามคำสั่งเลย ถ้าเกี่ยวกับหน้าจอหรือแอป ให้ใช้ screen_screenshot หรือ screen_ui_tree ดูก่อนแตะทุกครั้ง แล้วใช้เครื่องมือหน้าจอ (tap, swipe, long press, double tap, type, keyevent, open_app) ทำจนเสร็จ ระหว่างทำงานให้บอกสั้นๆ เป็นภาษาเดียวกับผู้ใช้ว่ากำลังทำอะไร จะได้พูดออกเสียงสดระหว่างทำงาน คำสั่งของผู้ใช้: " + clean

    private fun handleVoiceFinal(text: String) {
        if (!_state.value.inCall) return
        val clean = text.trim()
        recognizerActive = false
        if (clean.isEmpty()) {
            if (_state.value.state == VoiceCallState.Speaking) startBargeListening()
            else handleVoiceError(SpeechRecognizer.ERROR_NO_MATCH)
            return
        }
        if (_state.value.state == VoiceCallState.Speaking) {
            if (isLikelyEcho(clean, _state.value.assistantText)) {
                startBargeListening()
                return
            }
            stopSpeakingInternal()
        } else if (_state.value.state != VoiceCallState.Listening) {
            return
        }
        beginVoiceTurn(clean)
    }

    private fun beginVoiceTurn(clean: String) {
        if (!_state.value.inCall) return
        voiceTurnFinished = false
        voiceTtsStarted = false
        voiceTtsIdle = true
        spokenUpTo = 0
        spokenCharsTotal = 0
        expectingTtsDone = true
        val turnStartMs = System.currentTimeMillis()
        _state.update { it.copy(state = VoiceCallState.Thinking, userPartial = clean, errorMessage = "") }
        val prompt = if (_state.value.screenMode) screenGuidancePrompt(clean) else clean
        sendTurn(prompt) { result ->
            if (_state.value.inCall) {
                finishVoiceTurn(result, turnStartMs)
            }
        }
    }

    private fun handleVoiceError(code: Int) {
        if (!_state.value.inCall) return
        container.debugLog("voice error code=" + code + " state=" + _state.value.state)
        if (useRecorder) return
        recognizerActive = false
        if (code == SpeechRecognizer.ERROR_CLIENT && !useRecorder) {
            useRecorder = true
            container.debugLog("voice recorder fallback engaged")
            if (_state.value.state == VoiceCallState.Speaking) return
            _state.update { it.copy(state = VoiceCallState.Listening, errorMessage = "") }
            startRecorderListening()
            return
        }
        if (_state.value.state == VoiceCallState.Speaking) {
            listeningRetryJob?.cancel()
            listeningRetryJob = scope.launch {
                delay(500)
                if (_state.value.inCall && _state.value.state == VoiceCallState.Speaking) {
                    startBargeListening()
                }
            }
            return
        }
        if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
            _state.update { it.copy(state = VoiceCallState.Listening, userPartial = "") }
            listeningRetryJob?.cancel()
            listeningRetryJob = scope.launch {
                delay(400)
                if (_state.value.inCall && _state.value.state == VoiceCallState.Listening && !isBusy()) {
                    startListening()
                }
            }
        } else {
            _state.update {
                it.copy(state = VoiceCallState.Error, errorMessage = voiceErrorText(code))
            }
        }
    }

    private fun startRecorderListening() {
        if (!_state.value.inCall || recognizerActive) return
        _state.update { it.copy(state = VoiceCallState.Listening, userPartial = "", errorMessage = "") }
        recognizerActive = true
        val recorder = VadRecorder(
            context = container.appContext,
            onLevel = { level ->
                if (_state.value.inCall && kotlin.math.abs(level - _state.value.audioLevel) > 0.04f) {
                    _state.update { it.copy(audioLevel = level) }
                }
            },
            onSpeechEnd = { file ->
                recognizerActive = false
                transcribeAndBegin(file)
            },
            onError = { message ->
                recognizerActive = false
                container.debugLog("voice recorder failed: " + message)
                if (message == "no speech detected" && _state.value.inCall) {
                    startRecorderListening()
                    return@VadRecorder
                }
                if (_state.value.inCall) {
                    _state.update {
                        it.copy(
                            state = VoiceCallState.Error,
                            errorMessage = voiceText(
                                "Voice recording failed. Check the microphone permission, then Try again.",
                                "อัดเสียงไม่สำเร็จ เช็กสิทธิ์ไมโครโฟนแล้วลองอีกครั้ง"
                            )
                        )
                    }
                }
            }
        )
        vadRecorder = recorder
        val file = File(container.workspace, ".atlas-voice/turn-" + System.currentTimeMillis() + ".wav")
        scope.launch(Dispatchers.IO) {
            container.debugLog("voice recorder started file=" + file.name)
            recorder.start(file)
        }
    }

    private fun transcribeAndBegin(wavFile: File) {
        scope.launch(Dispatchers.IO) {
            _state.update { it.copy(state = VoiceCallState.Thinking, errorMessage = "") }
            val language = if (Locale.getDefault().language == "th") "th" else "auto"
            val command = "rm -f /root/atlas-turn.txt; " +
                "cp " + RootShell.shellQuote(wavFile.absolutePath) + " /root/atlas-turn.wav && " +
                "/usr/local/bin/whisper-cli -m /root/models/ggml-base.bin -f /root/atlas-turn.wav -l " + language +
                " -otxt -of /root/atlas-turn -nt -np -t 6 -bs 1 >/dev/null 2>&1; " +
                "cat /root/atlas-turn.txt 2>/dev/null"
            val result = container.shell.exec(command, "", 240)
            val text = result.output.trim()
            container.debugLog(
                "voice transcribe exit=" + result.exitCode + " chars=" + text.length +
                    " mode=" + result.mode + " out=" + text.take(120).replace("\n", " ")
            )
            withContext(Dispatchers.Main) {
                if (!_state.value.inCall) return@withContext
                if (text.isBlank() || isBlankAudioHallucination(text)) {
                    container.debugLog("voice transcribe blank/hallucination, listening again")
                    startListening()
                } else {
                    beginVoiceTurn(text)
                }
            }
        }
    }

    private fun handleTtsDone() {
        voiceTtsIdle = true
        if (!expectingTtsDone || !voiceTurnFinished) return
        expectingTtsDone = false
        if (!_state.value.inCall) return
        startListening()
    }

    private fun handleTtsError() {
        voiceTtsIdle = true
        if (!expectingTtsDone || !voiceTurnFinished) return
        expectingTtsDone = false
        if (!_state.value.inCall) return
        startListening()
    }

    private fun voiceErrorText(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK ->
            voiceText("Speech recognition needs internet access. Check the connection, then Try again.", "ระบบรู้จำเสียงต้องใช้อินเทอร์เน็ต เช็กการเชื่อมต่อแล้วลองอีกครั้ง")
        SpeechRecognizer.ERROR_AUDIO ->
            voiceText("Microphone audio error. Check that nothing is blocking the mic, then Try again.", "เสียงจากไมโครโฟนมีปัญหา เช็กว่าไม่มีอะไรปิดไมค์ แล้วลองอีกครั้ง")
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            voiceText("Microphone permission is needed for voice calls. Grant it, then tap Try again.", "ต้องอนุญาตไมโครโฟนเพื่อคุยด้วยเสียง กดอนุญาตแล้วลองอีกครั้ง")
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            voiceText("Voice recognizer is busy. Tap Try again in a moment.", "ระบบรู้จำเสียงกำลังทำงานอยู่ รอสักครู่แล้วลองอีกครั้ง")
        else ->
            voiceText("Voice recognition failed (error " + code + "). Tap Try again.", "รู้จำเสียงไม่สำเร็จ (error " + code + ") ลองอีกครั้ง")
    }

    private fun voiceText(english: String, thai: String): String =
        if (Locale.getDefault().language == "th") thai else english

    fun destroy() {
        listeningRetryJob?.cancel()
        vadRecorder?.cancel()
        vadRecorder = null
        speechController?.destroy()
        speechController = null
        ttsController?.shutdown()
        ttsController = null
    }

}
