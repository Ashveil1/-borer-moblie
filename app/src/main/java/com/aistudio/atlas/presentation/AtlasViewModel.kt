package com.aistudio.atlas.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import android.speech.SpeechRecognizer
import com.aistudio.atlas.data.provider.ProviderFactory
import com.aistudio.atlas.data.voice.AndroidSpeechController
import com.aistudio.atlas.data.voice.AndroidTtsController
import com.aistudio.atlas.data.voice.stripMarkdownForSpeech
import java.util.Locale
import com.aistudio.atlas.di.AppContainer
import com.aistudio.atlas.domain.agent.EngineEvents
import com.aistudio.atlas.domain.agent.friendlyErrorMessage
import com.aistudio.atlas.runtime.AgentForegroundService
import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.model.MessageRecord
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatUiState(
    val currentSession: Session? = null,
    val messages: List<MessageRecord> = emptyList(),
    val sessions: List<Session> = emptyList(),
    val busy: Boolean = false,
    val streamingText: String = "",
    val reasoningText: String = "",
    val error: String? = null
)

class AtlasViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private val _settings = MutableStateFlow(container.settingsRepository.load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private var runJob: Job? = null

    private val _voiceState = MutableStateFlow(VoiceUiState())
    val voiceState: StateFlow<VoiceUiState> = _voiceState.asStateFlow()

    private var speechController: AndroidSpeechController? = null
    private var ttsController: AndroidTtsController? = null
    private var expectingTtsDone = false
    private var listeningRetryJob: Job? = null
    private val maxSpokenChars = 1800

    init {
        viewModelScope.launch {
            reloadSessions()
            val latest = _state.value.sessions.firstOrNull()
            if (latest != null) {
                _state.update { it.copy(currentSession = latest) }
                reloadMessages(latest.id)
            }
        }
    }

    fun newChat() {
        runJob?.cancel()
        if (_voiceState.value.inCall) endVoiceCall()
        _state.update {
            it.copy(currentSession = null, messages = emptyList(), busy = false, streamingText = "", reasoningText = "", error = null)
        }
    }

    fun openSession(id: Long) {
        if (_state.value.busy) return
        viewModelScope.launch {
            val session = container.sessions.allSessions().firstOrNull { it.id == id } ?: return@launch
            _state.update { it.copy(currentSession = session, error = null) }
            reloadMessages(id)
        }
    }

    private var lastDeleted: Pair<Session, List<MessageRecord>>? = null

    fun deleteSession(id: Long) {
        viewModelScope.launch {
            val session = container.sessions.allSessions().firstOrNull { it.id == id }
            val messages = if (session != null) container.sessions.sessionMessages(id) else emptyList()
            container.sessions.deleteSession(id)
            if (session != null) lastDeleted = session to messages
            val wasCurrent = _state.value.currentSession?.id == id
            reloadSessions()
            if (wasCurrent) {
                _state.update { it.copy(currentSession = null, messages = emptyList()) }
            }
        }
    }

    fun undoDelete() {
        val snapshot = lastDeleted ?: return
        viewModelScope.launch {
            runCatching { container.sessions.restoreSession(snapshot.first, snapshot.second) }
            lastDeleted = null
            reloadSessions()
            if (_state.value.currentSession == null) {
                _state.update { it.copy(currentSession = snapshot.first) }
                reloadMessages(snapshot.first.id)
            }
        }
    }

    fun send(text: String, onFinished: ((String?) -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty() || _state.value.busy) return
        val beforeMaxId = _state.value.messages.maxOfOrNull { it.id } ?: 0L
        var lastAssistantText: String? = null
        var failureText: String? = null
        runJob = viewModelScope.launch {
            val sessionId = ensureSession(clean)
            AgentForegroundService.start(container.appContext)
            _state.update { it.copy(busy = true, streamingText = "", reasoningText = "", error = null) }
            try {
                container.engine.run(
                    sessionId = sessionId,
                    userText = clean,
                    events = EngineEvents(
                        onToolStart = { _, _ ->
                            _state.update { it.copy(streamingText = "", reasoningText = "") }
                        },
                        onToolEnd = { _, _, _ ->
                            viewModelScope.launch { reloadMessages(sessionId) }
                        },
                        onAssistant = { finishedText ->
                            lastAssistantText = finishedText
                            _state.update { it.copy(streamingText = "", reasoningText = "") }
                            if (_voiceState.value.inCall) {
                                _voiceState.update { it.copy(assistantText = finishedText) }
                            }
                            viewModelScope.launch { reloadMessages(sessionId) }
                        },
                        onAssistantDelta = { fullText ->
                            lastAssistantText = fullText
                            _state.update { it.copy(streamingText = fullText) }
                            if (_voiceState.value.inCall) {
                                _voiceState.update { it.copy(assistantText = fullText) }
                            }
                        },
                        onReasoningDelta = { fullReasoning ->
                            _state.update { it.copy(reasoningText = fullReasoning) }
                        },
                        onUserMessage = {
                            viewModelScope.launch { reloadMessages(sessionId) }
                        }
                    )
                )
            } catch (e: CancellationException) {
                // User pressed Stop; busy and streaming state are cleared in finally.
            } catch (e: Exception) {
                val friendly = friendlyErrorMessage(
                    e.message ?: e::class.simpleName ?: "unknown error",
                    thai = clean.any { it.code in 0x0E01..0x0E5B }
                ).lineSequence().firstOrNull().orEmpty()
                failureText = friendly
                _state.update { it.copy(error = friendly) }
            } finally {
                _state.update { it.copy(busy = false, streamingText = "", reasoningText = "") }
                AgentForegroundService.stop(container.appContext)
                reloadSessions()
                reloadMessages(sessionId)
                val stored = _state.value.messages
                    .filter { it.role == "assistant" && it.id > beforeMaxId }
                    .lastOrNull()?.content
                val resultText = stored ?: lastAssistantText ?: failureText
                runCatching { onFinished?.invoke(resultText) }
            }
        }
    }

    fun stop() {
        runJob?.cancel()
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun startVoiceCall() {
        if (_voiceState.value.inCall || _state.value.busy) return
        val context = container.appContext
        if (!AndroidSpeechController.isAvailable(context)) {
            _voiceState.update {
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
        ensureVoiceControllers()
        _voiceState.update {
            VoiceUiState(
                inCall = true,
                state = VoiceCallState.Listening,
                assistantText = _state.value.messages.lastOrNull { it.role == "assistant" }?.content.orEmpty()
            )
        }
        startListening()
    }

    fun endVoiceCall() {
        listeningRetryJob?.cancel()
        expectingTtsDone = false
        speechController?.cancel()
        ttsController?.stop()
        _voiceState.value = VoiceUiState()
        if (_state.value.busy) stop()
    }

    fun interruptVoice() {
        if (!_voiceState.value.inCall) return
        if (_voiceState.value.state == VoiceCallState.Speaking) {
            expectingTtsDone = false
            ttsController?.stop()
            startListening()
        } else if (_voiceState.value.state == VoiceCallState.Error) {
            _voiceState.update { it.copy(errorMessage = "") }
            startListening()
        }
    }

    fun voicePermissionDenied() {
        _voiceState.update {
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

    private fun ensureVoiceControllers() {
        if (speechController == null) {
            speechController = AndroidSpeechController(
                container.appContext,
                onPartial = { partial ->
                    if (_voiceState.value.inCall) {
                        _voiceState.update { it.copy(userPartial = partial) }
                    }
                },
                onFinal = { text -> handleVoiceFinal(text) },
                onError = { code -> handleVoiceError(code) }
            )
        }
        if (ttsController == null) {
            ttsController = AndroidTtsController(
                container.appContext,
                onDone = { handleTtsDone() },
                onError = { handleTtsError() }
            )
        }
    }

    private fun startListening() {
        if (!_voiceState.value.inCall) return
        _voiceState.update { it.copy(state = VoiceCallState.Listening, userPartial = "", errorMessage = "") }
        viewModelScope.launch(Dispatchers.Main) {
            if (!_voiceState.value.inCall) return@launch
            try {
                speechController?.start(Locale.getDefault())
            } catch (_: Exception) {
                handleVoiceError(SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    private fun handleVoiceFinal(text: String) {
        if (!_voiceState.value.inCall) return
        val clean = text.trim()
        if (clean.isEmpty()) {
            handleVoiceError(SpeechRecognizer.ERROR_NO_MATCH)
            return
        }
        _voiceState.update { it.copy(state = VoiceCallState.Thinking, userPartial = clean, errorMessage = "") }
        send(clean) { result ->
            if (!_voiceState.value.inCall) return@send
            val full = result.orEmpty()
            _voiceState.update { it.copy(assistantText = full) }
            val spoken = stripMarkdownForSpeech(full)
            val toSpeak = if (spoken.length > maxSpokenChars) spoken.take(maxSpokenChars).trim() + "..." else spoken
            if (toSpeak.isBlank()) {
                startListening()
            } else {
                _voiceState.update { it.copy(state = VoiceCallState.Speaking) }
                expectingTtsDone = true
                val tts = ttsController
                if (tts == null) {
                    expectingTtsDone = false
                    startListening()
                } else {
                    tts.speak(toSpeak)
                }
            }
        }
    }

    private fun handleVoiceError(code: Int) {
        if (!_voiceState.value.inCall) return
        if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            _voiceState.update { it.copy(state = VoiceCallState.Listening, userPartial = "") }
            listeningRetryJob?.cancel()
            listeningRetryJob = viewModelScope.launch {
                delay(400)
                if (_voiceState.value.inCall && _voiceState.value.state == VoiceCallState.Listening && !_state.value.busy) {
                    startListening()
                }
            }
        } else {
            _voiceState.update {
                it.copy(state = VoiceCallState.Error, errorMessage = voiceErrorText(code))
            }
        }
    }

    private fun handleTtsDone() {
        if (!expectingTtsDone) return
        expectingTtsDone = false
        if (!_voiceState.value.inCall) return
        startListening()
    }

    private fun handleTtsError() {
        if (!expectingTtsDone) return
        expectingTtsDone = false
        if (!_voiceState.value.inCall) return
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

    override fun onCleared() {
        listeningRetryJob?.cancel()
        speechController?.destroy()
        speechController = null
        ttsController?.shutdown()
        ttsController = null
        super.onCleared()
    }

    private suspend fun ensureSession(firstUserText: String): Long {
        val current = _state.value.currentSession
        if (current == null) {
            val created = container.sessions.newSession(firstUserText.take(48).ifBlank { "New chat" })
            _state.update { it.copy(currentSession = created) }
            reloadSessions()
            return created.id
        }
        if (current.title == "New chat" && _state.value.messages.isEmpty()) {
            container.sessions.setTitle(current.id, firstUserText.take(48))
            _state.update { it.copy(currentSession = current.copy(title = firstUserText.take(48))) }
            reloadSessions()
        }
        return current.id
    }

    private suspend fun reloadSessions() {
        val sessions = container.sessions.allSessions()
        _state.update { it.copy(sessions = sessions) }
    }

    private suspend fun reloadMessages(sessionId: Long) {
        val messages = container.sessions.sessionMessages(sessionId)
        if (_state.value.currentSession?.id == sessionId) {
            _state.update { it.copy(messages = messages) }
        }
    }

    fun saveSettings(settings: AppSettings) {
        container.settingsRepository.save(settings)
        _settings.value = container.settingsRepository.load()
    }

    fun checkShell(onResult: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val text = try {
                container.shell.status()
            } catch (e: Exception) {
                "error: shell check failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}"
            }
            withContext(Dispatchers.Main) { onResult(text) }
        }
    }

    fun fetchModels(provider: ProviderConfig, onResult: (List<String>) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val models = ProviderFactory.fetchModels(provider)
                withContext(Dispatchers.Main) { onResult(models) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onError(e.message ?: e::class.simpleName ?: "unknown error") }
            }
        }
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(AtlasViewModel::class.java)) { "Unknown ViewModel: ${modelClass.name}" }
            return AtlasViewModel(container) as T
        }
    }
}