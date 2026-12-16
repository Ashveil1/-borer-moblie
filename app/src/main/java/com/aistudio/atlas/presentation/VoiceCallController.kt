package com.aistudio.atlas.presentation

import android.content.Context
import android.content.Intent
import com.aistudio.atlas.data.voice.AndroidTtsSpeaker
import com.aistudio.atlas.data.voice.OfflineTtsSpeaker
import com.aistudio.atlas.data.voice.VadRecorder
import com.aistudio.atlas.data.voice.VoiceSpeaker
import com.aistudio.atlas.data.voice.hasSystemTtsEngine
import com.aistudio.atlas.data.voice.isBlankAudioHallucination
import com.aistudio.atlas.data.voice.isLikelyEcho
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
    private val sendTurn: (String, Boolean, ((String?) -> Unit)?) -> Unit,
    private val isBusy: () -> Boolean,
    private val stopRun: () -> Unit,
    private val lastAssistantText: () -> String
) {
    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private var speaker: VoiceSpeaker? = null
    private val turnSpeaker = VoiceTurnSpeaker(
        speakerProvider = { speaker },
        onSpeaking = {
            if (_state.value.inCall) _state.update { it.copy(state = VoiceCallState.Speaking) }
        },
        onPieceQueued = {
            if (_state.value.inCall) _state.update { it.copy(state = VoiceCallState.Speaking) }
        },
        onSpeechDrained = {
            if (_state.value.inCall) startListening()
        }
    )
    private var listeningRetryJob: Job? = null
    private var recorderActive = false
    private var vadRecorder: VadRecorder? = null
    private var turnGeneration = 0L
    private var awaitingVoiceTurn = false

    fun onToolStart(preamble: String = "") {
        if (!_state.value.inCall || !awaitingVoiceTurn) return
        if (preamble.isNotBlank()) turnSpeaker.onAssistantTurnEnded(preamble)
        turnSpeaker.onToolStart()
        _state.update { it.copy(state = VoiceCallState.Thinking) }
    }

    fun onStreamDelta(fullText: String) {
        if (!_state.value.inCall || !awaitingVoiceTurn) return
        _state.update { it.copy(assistantText = fullText) }
        turnSpeaker.onStreamDelta(fullText)
    }

    fun startVoiceCall(speechContext: Context = container.appContext) {
        if (_state.value.inCall || isBusy()) return
        ensureSpeaker(speechContext)
        container.debugLog("voice call start mode=recorder-whisper")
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
        turnGeneration++
        awaitingVoiceTurn = false
        listeningRetryJob?.cancel()
        recorderActive = false
        turnSpeaker.stop()
        vadRecorder?.cancel()
        vadRecorder = null
        speaker?.stop()
        _state.value = VoiceUiState()
        if (isBusy()) stopRun()
    }

    fun interruptVoice() {
        if (!_state.value.inCall) return
        if (_state.value.state == VoiceCallState.Speaking) {
            turnGeneration++
            awaitingVoiceTurn = false
            turnSpeaker.stop()
            if (isBusy()) stopRun()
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

    private fun ensureSpeaker(speechContext: Context) {
        if (speaker != null) return
        val context = speechContext.applicationContext
        speaker = if (hasSystemTtsEngine(context)) {
            AndroidTtsSpeaker(
                context = context,
                debugLog = { message -> container.debugLog(message) },
                doneCallback = { turnSpeaker.onTtsDone() },
                errorCallback = { turnSpeaker.onTtsError() },
                fallbackFactory = { createOfflineSpeaker(context) }
            )
        } else {
            createOfflineSpeaker(context)
        }
    }

    private fun createOfflineSpeaker(context: Context): VoiceSpeaker = OfflineTtsSpeaker(
        context = context,
        modelStore = container.ttsModelStore,
        debugLog = { message -> container.debugLog(message) },
        doneCallback = { turnSpeaker.onTtsDone() },
        errorCallback = { turnSpeaker.onTtsError() },
        statusCallback = { notice ->
            if (_state.value.inCall) _state.update { it.copy(ttsNotice = notice) }
        }
    )

    private fun startListening() {
        if (!_state.value.inCall) return
        if (recorderActive) {
            _state.update { it.copy(state = VoiceCallState.Listening, userPartial = "", errorMessage = "") }
            return
        }
        startRecorderListening()
    }

    private fun startRecorderListening() {
        if (!_state.value.inCall || recorderActive) return
        _state.update { it.copy(state = VoiceCallState.Listening, userPartial = "", errorMessage = "") }
        recorderActive = true
        val recorder = VadRecorder(
            context = container.appContext,
            onLevel = { level ->
                if (_state.value.inCall && kotlin.math.abs(level - _state.value.audioLevel) > 0.04f) {
                    _state.update { it.copy(audioLevel = level) }
                }
            },
            onSpeechEnd = { file, pcm ->
                recorderActive = false
                transcribeAndBegin(file, pcm)
            },
            onError = { message ->
                recorderActive = false
                container.debugLog("voice recorder failed: " + message)
                if (_state.value.inCall) {
                    if (message == "no speech detected") {
                        scheduleListeningRetry(200)
                    } else {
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
            }
        )
        vadRecorder = recorder
        val file = File(container.workspace, ".atlas-voice/turn-" + System.currentTimeMillis() + ".wav")
        container.debugLog("voice recorder started file=" + file.name)
        recorder.start(file)
    }

    private fun scheduleListeningRetry(waitMs: Long) {
        listeningRetryJob?.cancel()
        listeningRetryJob = scope.launch {
            delay(waitMs)
            if (_state.value.inCall && _state.value.state == VoiceCallState.Listening && !isBusy()) {
                startListening()
            }
        }
    }

    private fun transcribeAndBegin(wavFile: File, pcm: ShortArray) {
        scope.launch(Dispatchers.IO) {
            _state.update { it.copy(state = VoiceCallState.Thinking, errorMessage = "") }
            // Auto-detect per utterance so Thai and English speech work in the same call.
            val language = "auto"
            val text = container.voiceTranscriber.transcribe(wavFile, pcm, language)
            withContext(Dispatchers.Main) {
                if (!_state.value.inCall) return@withContext
                if (text.isBlank() || isBlankAudioHallucination(text)) {
                    container.debugLog("voice transcribe blank/hallucination, listening again")
                    startListening()
                } else if (isLikelyEcho(text, _state.value.assistantText)) {
                    container.debugLog("voice echo ignored out=" + text.take(80))
                    startListening()
                } else {
                    beginVoiceTurn(text)
                }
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

    private fun finishVoiceTurn(result: String?, turnStartMs: Long) {
        if (!_state.value.inCall) return
        awaitingVoiceTurn = false
        val full = result?.takeIf { it.isNotBlank() } ?: _state.value.assistantText
        _state.update { it.copy(assistantText = full) }
        updateScreenshotPreview(turnStartMs)
        turnSpeaker.finishTurn(full)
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

    private fun beginVoiceTurn(clean: String) {
        if (!_state.value.inCall) return
        turnSpeaker.beginTurn()
        val generation = ++turnGeneration
        awaitingVoiceTurn = true
        val turnStartMs = System.currentTimeMillis()
        _state.update { it.copy(state = VoiceCallState.Thinking, userPartial = clean, errorMessage = "") }
        val prompt = if (_state.value.screenMode) screenGuidancePrompt(clean) else clean
        sendTurn(prompt, true) { result ->
            if (_state.value.inCall && awaitingVoiceTurn && generation == turnGeneration) {
                finishVoiceTurn(result, turnStartMs)
            }
        }
    }

    private fun voiceText(english: String, thai: String): String =
        if (Locale.getDefault().language == "th") thai else english

    fun destroy() {
        listeningRetryJob?.cancel()
        recorderActive = false
        vadRecorder?.cancel()
        vadRecorder = null
        speaker?.shutdown()
        speaker = null
        turnSpeaker.stop()
    }
}
