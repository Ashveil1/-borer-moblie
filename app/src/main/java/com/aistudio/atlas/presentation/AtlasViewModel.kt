package com.aistudio.atlas.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.aistudio.atlas.data.provider.ProviderFactory
import com.aistudio.atlas.di.AppContainer
import com.aistudio.atlas.domain.agent.EngineEvents
import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.model.MessageRecord
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    val status: String = "",
    val error: String? = null
)

class AtlasViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private val _settings = MutableStateFlow(container.settingsRepository.load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private var runJob: Job? = null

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
        _state.update {
            it.copy(currentSession = null, messages = emptyList(), busy = false, status = "", error = null)
        }
    }

    fun openSession(id: Long) {
        if (_state.value.busy) return
        viewModelScope.launch {
            val session = container.sessions.allSessions().firstOrNull { it.id == id } ?: return@launch
            _state.update { it.copy(currentSession = session, error = null, status = "") }
            reloadMessages(id)
        }
    }

    fun deleteSession(id: Long) {
        viewModelScope.launch {
            container.sessions.deleteSession(id)
            val wasCurrent = _state.value.currentSession?.id == id
            reloadSessions()
            if (wasCurrent) {
                _state.update { it.copy(currentSession = null, messages = emptyList()) }
            }
        }
    }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || _state.value.busy) return
        runJob = viewModelScope.launch {
            val sessionId = ensureSession(clean)
            _state.update { it.copy(busy = true, streamingText = "", reasoningText = "", status = "working", error = null) }
            try {
                container.engine.run(
                    sessionId = sessionId,
                    userText = clean,
                    events = EngineEvents(
                        onToolStart = { name, _ ->
                            _state.update { it.copy(status = name, streamingText = "", reasoningText = "") }
                        },
                        onToolEnd = { name, _, isError ->
                            _state.update { it.copy(status = if (isError) "$name (error)" else name) }
                            viewModelScope.launch { reloadMessages(sessionId) }
                        },
                        onAssistant = {
                            _state.update { it.copy(streamingText = "", reasoningText = "") }
                            viewModelScope.launch { reloadMessages(sessionId) }
                        },
                        onAssistantDelta = { fullText ->
                            _state.update { it.copy(streamingText = fullText) }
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
                _state.update { it.copy(status = "stopped") }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e::class.simpleName, status = "") }
            } finally {
                _state.update { it.copy(busy = false, streamingText = "", reasoningText = "", status = "") }
                reloadSessions()
                reloadMessages(sessionId)
            }
        }
    }

    fun stop() {
        runJob?.cancel()
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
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