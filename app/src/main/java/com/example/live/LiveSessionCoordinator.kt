package com.example.live

import android.content.Context
import android.content.Intent
import com.example.data.ApiKind
import com.example.data.BorerSettings
import com.example.data.EventLog
import com.example.data.ProviderProfile
import com.example.provider.ChatMessage
import com.example.provider.GeminiLiveEvent
import com.example.provider.GeminiLiveWebSocketSession
import com.example.provider.LiveFunctionResponse
import com.example.provider.ToolCallRequest
import com.example.provider.Usage
import com.example.runtime.LiveScreenShareBridge
import com.example.tools.ToolContext
import com.example.tools.ToolExecutionResult
import com.example.tools.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class LiveConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class LiveUiState(
    val liveProviderAvailable: Boolean = false,
    val primaryIsLive: Boolean = false,
    val activeLiveModel: String = "",
    val activeVoiceName: String = "",
    val connectionStatus: LiveConnectionStatus = LiveConnectionStatus.DISCONNECTED,
    val callPanelOpen: Boolean = false,
    val callMinimized: Boolean = false,
    val voiceModeActive: Boolean = false,
    val micMuted: Boolean = false,
    val speakerEnabled: Boolean = true,
    val cameraEnabled: Boolean = false,
    val useFrontCamera: Boolean = false,
    val screenShareEnabled: Boolean = false,
    val userCaption: String = "",
    val modelCaption: String = "",
    val isModelSpeaking: Boolean = false,
    val inputLevel: Float = 0f,
    val outputLevel: Float = 0f,
    val statusNote: String? = null
)

class LiveSessionCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settingsProvider: () -> BorerSettings,
    private val systemPromptProvider: () -> String,
    private val toolsProvider: () -> ToolRegistry,
    private val toolContextProvider: () -> ToolContext,
    private val historyProvider: () -> List<ChatMessage>,
    private val eventLogProvider: () -> EventLog?,
    private val onUpsertUserTranscript: (entryId: String?, text: String) -> String,
    private val onUpsertAssistantTranscript: (entryId: String?, text: String) -> String,
    private val onAppendReasoningTranscript: (delta: String) -> Unit,
    private val onToolStart: (ToolCallRequest) -> Unit,
    private val onToolEnd: (ToolCallRequest, ok: Boolean, ms: Long, preview: String) -> Unit,
    private val onUsage: (Usage) -> Unit,
    private val onInfo: (String, isWarn: Boolean) -> Unit,
    private val onRecordTurnHistory: (
        userText: String?,
        assistantText: String?,
        reasoningText: String?,
        toolCalls: List<ToolCallRequest>,
        toolResults: List<Pair<ToolCallRequest, ToolExecutionResult>>
    ) -> Unit,
    private val onTurnFinished: (succeeded: Boolean) -> Unit,
    private val onKeepAliveSync: () -> Unit
) {
    private val _state = MutableStateFlow(LiveUiState())
    val state: StateFlow<LiveUiState> = _state.asStateFlow()

    private val audioEngine = LiveAudioEngine(context)
    private val connectMutex = Mutex()

    private var activeSession: GeminiLiveWebSocketSession? = null
    private var activeProfile: ProviderProfile? = null
    private var readerJob: Job? = null
    private var levelCollectorJob: Job? = null

    private var pendingTextTurn: CompletableDeferred<Boolean>? = null
    private var pendingUserTextForHistory: String? = null
    private val cancelledToolIds = ConcurrentHashMap.newKeySet<String>()

    // Turn transcript accumulators
    private var activeUserEntryId: String? = null
    private val userTranscriptBuf = StringBuilder()
    private var activeAssistantEntryId: String? = null
    private val assistantTranscriptBuf = StringBuilder()
    private val reasoningBuf = StringBuilder()
    private var sawOutputTranscriptThisTurn = false
    private val turnToolCalls = mutableListOf<ToolCallRequest>()
    private val turnToolResults = mutableListOf<Pair<ToolCallRequest, ToolExecutionResult>>()
    private val turnStateLock = Any()

    init {
        LiveScreenShareBridge.onJpegFrame = { bytes ->
            val ws = activeSession
            if (ws != null && ws.isConnected && _state.value.screenShareEnabled) {
                ws.sendVideoJpeg(bytes)
            }
        }
        LiveScreenShareBridge.onProjectionStopped = {
            _state.update { it.copy(screenShareEnabled = false, statusNote = "Screen sharing stopped") }
            onKeepAliveSync()
        }
        levelCollectorJob = scope.launch {
            launch {
                audioEngine.inputLevel.collect { lvl ->
                    if (_state.value.voiceModeActive) {
                        _state.update { it.copy(inputLevel = lvl) }
                    }
                }
            }
            launch {
                audioEngine.outputLevel.collect { lvl ->
                    if (_state.value.voiceModeActive) {
                        _state.update { it.copy(outputLevel = lvl) }
                    }
                }
            }
        }
    }

    fun refreshProviderAvailability(providers: List<ProviderProfile>) {
        val first = providers.firstOrNull()
        val liveProfile = providers.firstOrNull { it.api == ApiKind.GEMINI_LIVE }
        val currentConnected = activeSession?.isConnected == true
        val modelToShow = activeProfile?.model ?: liveProfile?.model.orEmpty()
        _state.update {
            it.copy(
                liveProviderAvailable = liveProfile != null,
                primaryIsLive = first?.api == ApiKind.GEMINI_LIVE,
                activeLiveModel = modelToShow,
                activeVoiceName = activeProfile?.voiceName ?: liveProfile?.voiceName.orEmpty(),
                connectionStatus = if (currentConnected) it.connectionStatus else LiveConnectionStatus.DISCONNECTED
            )
        }
        // If connected profile changed or was removed, close cleanly when idle
        if (currentConnected && liveProfile == null) {
            disconnect(reason = "Live provider removed")
        } else if (currentConnected && activeProfile != null && liveProfile != null &&
            (activeProfile?.model != liveProfile.model ||
                activeProfile?.baseUrl != liveProfile.baseUrl ||
                activeProfile?.apiKey != liveProfile.apiKey ||
                activeProfile?.voiceName != liveProfile.voiceName ||
                activeProfile?.reasoningEffort != liveProfile.reasoningEffort)
        ) {
            if (!_state.value.voiceModeActive && pendingTextTurn == null) {
                disconnect(reason = "Provider updated")
            }
        }
    }

    fun isConnected(): Boolean = activeSession?.isConnected == true

    suspend fun ensureConnected(profile: ProviderProfile): GeminiLiveWebSocketSession {
        connectMutex.withLock {
            val existing = activeSession
            if (existing != null && existing.isConnected && activeProfile == profile) {
                return existing
            }
            disconnectInternal("Reconnecting")

            _state.update {
                it.copy(
                    connectionStatus = LiveConnectionStatus.CONNECTING,
                    activeLiveModel = profile.model,
                    activeVoiceName = profile.voiceName.orEmpty(),
                    statusNote = "Connecting to ${profile.model}..."
                )
            }

            val ws = GeminiLiveWebSocketSession(profile)
            try {
                val sysPrompt = withContext(Dispatchers.IO) { systemPromptProvider() }
                val tools = withContext(Dispatchers.IO) { toolsProvider().defs() }
                val history = historyProvider()
                ws.connect(
                    systemInstruction = sysPrompt,
                    tools = tools,
                    initialHistory = history,
                    enableInputTranscription = true
                )
            } catch (t: Throwable) {
                ws.close("Connect failed")
                _state.update {
                    it.copy(
                        connectionStatus = LiveConnectionStatus.ERROR,
                        statusNote = t.message ?: "Live connection failed"
                    )
                }
                throw t
            }

            activeSession = ws
            activeProfile = profile
            eventLogProvider()?.append(
                "live.connected",
                mapOf("model" to profile.model, "baseUrl" to profile.baseUrl)
            )
            _state.update {
                it.copy(
                    connectionStatus = LiveConnectionStatus.CONNECTED,
                    activeLiveModel = profile.model,
                    activeVoiceName = profile.voiceName.orEmpty(),
                    statusNote = "Live session connected"
                )
            }

            readerJob = scope.launch(Dispatchers.IO) {
                try {
                    ws.events.collect { event ->
                        handleServerEvent(ws, event)
                    }
                    // Channel closed normally or remotely
                    if (activeSession === ws) {
                        handleUnexpectedOrRemoteClose()
                    }
                } catch (_: CancellationException) {
                } catch (t: Throwable) {
                    if (activeSession === ws) {
                        _state.update {
                            it.copy(
                                connectionStatus = LiveConnectionStatus.ERROR,
                                statusNote = t.message ?: "Live stream error"
                            )
                        }
                        pendingTextTurn?.completeExceptionally(t)
                        pendingTextTurn = null
                    }
                }
            }
            return ws
        }
    }

    suspend fun sendTextTurn(profile: ProviderProfile, text: String) {
        val ws = ensureConnected(profile)
        val completion = CompletableDeferred<Boolean>()
        pendingTextTurn?.cancel()
        pendingTextTurn = completion
        synchronized(turnStateLock) {
            pendingUserTextForHistory = text
            activeUserEntryId = null
            userTranscriptBuf.setLength(0)
            activeAssistantEntryId = null
            assistantTranscriptBuf.setLength(0)
            reasoningBuf.setLength(0)
            sawOutputTranscriptThisTurn = false
            turnToolCalls.clear()
            turnToolResults.clear()
        }

        val sent = ws.sendClientText(text, turnComplete = true)
        if (!sent) {
            pendingTextTurn = null
            throw IllegalStateException("Failed to send message over Live WebSocket")
        }

        val ok = completion.await()
        if (!ok) {
            val err = _state.value.statusNote ?: "Live turn failed"
            throw IllegalStateException(err)
        }
    }

    fun startVoiceCall(profile: ProviderProfile) {
        if (_state.value.voiceModeActive && _state.value.callPanelOpen) {
            _state.update { it.copy(callMinimized = false) }
            return
        }
        scope.launch {
            _state.update {
                it.copy(
                    callPanelOpen = true,
                    callMinimized = false,
                    voiceModeActive = true,
                    micMuted = false,
                    speakerEnabled = true,
                    userCaption = "",
                    modelCaption = "",
                    statusNote = "Connecting Live voice..."
                )
            }
            onKeepAliveSync()
            try {
                val ws = ensureConnected(profile)
                audioEngine.setSpeakerOutputEnabled(true)
                audioEngine.setMuted(false)
                audioEngine.start(
                    onMicPcmChunk = { bytes, len ->
                        if (ws.isConnected && _state.value.voiceModeActive && !_state.value.micMuted) {
                            ws.sendAudioPcm(bytes, len)
                        }
                    },
                    onMicError = { msg ->
                        _state.update { it.copy(statusNote = msg) }
                        onInfo(msg, true)
                    }
                )
                _state.update { it.copy(statusNote = "Listening · ${profile.model}") }
                onKeepAliveSync()
            } catch (t: Throwable) {
                audioEngine.stop()
                _state.update {
                    it.copy(
                        voiceModeActive = false,
                        connectionStatus = LiveConnectionStatus.ERROR,
                        statusNote = t.message ?: "Unable to connect Live call"
                    )
                }
                onKeepAliveSync()
                onInfo("Live call error: ${t.message ?: t::class.simpleName}", true)
            }
        }
    }

    fun stopVoiceCall(keepWebSocketOpen: Boolean) {
        audioEngine.stop()
        LiveScreenShareBridge.stop(context)
        if (keepWebSocketOpen) {
            activeSession?.sendAudioStreamEnd()
        }
        _state.update {
            it.copy(
                callPanelOpen = false,
                callMinimized = false,
                voiceModeActive = false,
                micMuted = false,
                cameraEnabled = false,
                screenShareEnabled = false,
                isModelSpeaking = false,
                inputLevel = 0f,
                outputLevel = 0f,
                statusNote = if (keepWebSocketOpen && activeSession?.isConnected == true) {
                    "Live WebSocket kept open for text"
                } else null
            )
        }
        if (!keepWebSocketOpen) {
            disconnect("Call ended")
        } else {
            onKeepAliveSync()
        }
    }

    fun setCallMinimized(minimized: Boolean) {
        _state.update { it.copy(callMinimized = minimized) }
    }

    fun toggleMicMute() {
        val nextMuted = !_state.value.micMuted
        audioEngine.setMuted(nextMuted)
        if (nextMuted) {
            activeSession?.sendAudioStreamEnd()
        }
        _state.update {
            it.copy(
                micMuted = nextMuted,
                statusNote = if (nextMuted) "Microphone muted" else "Listening"
            )
        }
        onKeepAliveSync()
    }

    fun toggleSpeaker() {
        val next = !_state.value.speakerEnabled
        audioEngine.setSpeakerOutputEnabled(next)
        _state.update { it.copy(speakerEnabled = next) }
    }

    fun toggleCamera(enable: Boolean? = null) {
        val next = enable ?: !_state.value.cameraEnabled
        if (next && _state.value.screenShareEnabled) {
            LiveScreenShareBridge.stop(context)
        }
        _state.update {
            it.copy(
                cameraEnabled = next,
                screenShareEnabled = if (next) false else it.screenShareEnabled,
                statusNote = if (next) "Camera vision active" else "Camera off"
            )
        }
    }

    fun switchCameraLens() {
        _state.update { it.copy(useFrontCamera = !it.useFrontCamera) }
    }

    fun sendCameraFrame(jpegBytes: ByteArray) {
        val ws = activeSession ?: return
        if (ws.isConnected && _state.value.cameraEnabled) {
            ws.sendVideoJpeg(jpegBytes)
        }
    }

    fun startScreenShare(resultCode: Int, data: Intent) {
        if (_state.value.cameraEnabled) {
            _state.update { it.copy(cameraEnabled = false) }
        }
        _state.update { it.copy(screenShareEnabled = true, statusNote = "Sharing screen with Live") }
        LiveScreenShareBridge.start(context, resultCode, data)
        onKeepAliveSync()
    }

    fun stopScreenShare() {
        LiveScreenShareBridge.stop(context)
        _state.update { it.copy(screenShareEnabled = false, statusNote = "Screen share stopped") }
        onKeepAliveSync()
    }

    fun cancelActiveTurn() {
        pendingTextTurn?.cancel()
        pendingTextTurn = null
        audioEngine.interruptPlayback()
        _state.update { it.copy(isModelSpeaking = false) }
    }

    fun disconnect(reason: String = "Session ended") {
        scope.launch {
            connectMutex.withLock {
                disconnectInternal(reason)
            }
        }
    }

    fun shutdown() {
        levelCollectorJob?.cancel()
        audioEngine.stop()
        LiveScreenShareBridge.stop(context)
        disconnectInternal("Shutdown")
    }

    private fun disconnectInternal(reason: String) {
        pendingTextTurn?.cancel()
        pendingTextTurn = null
        readerJob?.cancel()
        readerJob = null
        audioEngine.stop()
        LiveScreenShareBridge.stop(context)
        activeSession?.close(reason)
        activeSession = null
        activeProfile = null
        cancelledToolIds.clear()
        _state.update {
            it.copy(
                connectionStatus = LiveConnectionStatus.DISCONNECTED,
                callPanelOpen = false,
                callMinimized = false,
                voiceModeActive = false,
                micMuted = false,
                cameraEnabled = false,
                screenShareEnabled = false,
                isModelSpeaking = false,
                inputLevel = 0f,
                outputLevel = 0f,
                statusNote = null
            )
        }
        onKeepAliveSync()
    }

    private fun handleUnexpectedOrRemoteClose() {
        activeSession = null
        activeProfile = null
        audioEngine.stop()
        LiveScreenShareBridge.stop(context)
        val wasWaiting = pendingTextTurn != null
        val errMsg = _state.value.statusNote ?: "Live WebSocket closed"
        pendingTextTurn?.complete(false)
        pendingTextTurn = null
        _state.update {
            it.copy(
                connectionStatus = LiveConnectionStatus.DISCONNECTED,
                voiceModeActive = false,
                cameraEnabled = false,
                screenShareEnabled = false,
                isModelSpeaking = false,
                inputLevel = 0f,
                outputLevel = 0f
            )
        }
        onKeepAliveSync()
        if (!wasWaiting && _state.value.callPanelOpen) {
            onInfo("Live call disconnected: $errMsg", true)
        }
    }

    private fun handleServerEvent(ws: GeminiLiveWebSocketSession, event: GeminiLiveEvent) {
        when (event) {
            is GeminiLiveEvent.SetupComplete -> Unit

            is GeminiLiveEvent.InputTranscript -> {
                if (!_state.value.voiceModeActive) return
                var entryId: String?
                var fullText: String
                synchronized(turnStateLock) {
                    if (event.text.isNotEmpty()) {
                        userTranscriptBuf.append(event.text)
                    }
                    fullText = userTranscriptBuf.toString()
                    entryId = activeUserEntryId
                }
                if (fullText.isNotBlank()) {
                    val assignedId = onUpsertUserTranscript(entryId, fullText)
                    synchronized(turnStateLock) {
                        activeUserEntryId = assignedId
                    }
                    _state.update { it.copy(userCaption = fullText) }
                }
                if (event.finished) {
                    finalizePendingUserVoiceMessage()
                }
            }

            is GeminiLiveEvent.OutputTranscript -> {
                finalizePendingUserVoiceMessage()
                val fullText: String
                val entryId: String?
                synchronized(turnStateLock) {
                    sawOutputTranscriptThisTurn = true
                    assistantTranscriptBuf.append(event.text)
                    fullText = assistantTranscriptBuf.toString()
                    entryId = activeAssistantEntryId
                }
                if (fullText.isNotEmpty()) {
                    val assignedId = onUpsertAssistantTranscript(entryId, fullText)
                    synchronized(turnStateLock) {
                        activeAssistantEntryId = assignedId
                    }
                    _state.update { it.copy(modelCaption = fullText) }
                }
            }

            is GeminiLiveEvent.ModelText -> {
                finalizePendingUserVoiceMessage()
                if (event.isThought) {
                    synchronized(turnStateLock) { reasoningBuf.append(event.text) }
                    if (settingsProvider().showReasoning) {
                        onAppendReasoningTranscript(event.text)
                    }
                } else {
                    var shouldEmit = false
                    var entryId: String? = null
                    var fullText = ""
                    synchronized(turnStateLock) {
                        if (!sawOutputTranscriptThisTurn) {
                            assistantTranscriptBuf.append(event.text)
                            fullText = assistantTranscriptBuf.toString()
                            entryId = activeAssistantEntryId
                            shouldEmit = true
                        }
                    }
                    if (shouldEmit && fullText.isNotEmpty()) {
                        val assignedId = onUpsertAssistantTranscript(entryId, fullText)
                        synchronized(turnStateLock) {
                            activeAssistantEntryId = assignedId
                        }
                        _state.update { it.copy(modelCaption = fullText) }
                    }
                }
            }

            is GeminiLiveEvent.AudioOutput -> {
                if (_state.value.voiceModeActive && _state.value.speakerEnabled) {
                    _state.update { it.copy(isModelSpeaking = true) }
                    audioEngine.enqueueAudioOutput(event.pcmBytes)
                }
            }

            is GeminiLiveEvent.Interrupted -> {
                audioEngine.interruptPlayback()
                _state.update { it.copy(isModelSpeaking = false, statusNote = "Interrupted") }
                flushTurnHistoryAndReset()
            }

            is GeminiLiveEvent.ToolCalls -> {
                finalizePendingUserVoiceMessage()
                executeLiveToolCalls(ws, event.calls)
            }

            is GeminiLiveEvent.ToolCallsCancelled -> {
                cancelledToolIds.addAll(event.ids)
            }

            is GeminiLiveEvent.UsageUpdate -> {
                onUsage(event.usage)
            }

            is GeminiLiveEvent.GenerationComplete -> {
                _state.update { it.copy(isModelSpeaking = false) }
            }

            is GeminiLiveEvent.TurnComplete -> {
                _state.update {
                    it.copy(
                        isModelSpeaking = false,
                        statusNote = if (it.voiceModeActive) {
                            if (it.micMuted) "Microphone muted" else "Listening"
                        } else {
                            "Live connected"
                        }
                    )
                }
                flushTurnHistoryAndReset()
                pendingTextTurn?.complete(true)
                pendingTextTurn = null
                onTurnFinished(true)
            }

            is GeminiLiveEvent.GoAway -> {
                val hint = event.timeLeft?.let { " ($it)" }.orEmpty()
                onInfo("Live session nearing server limit$hint — reconnect will trigger automatically on next turn.", false)
            }

            is GeminiLiveEvent.ServerError -> {
                audioEngine.interruptPlayback()
                _state.update {
                    it.copy(
                        isModelSpeaking = false,
                        connectionStatus = LiveConnectionStatus.ERROR,
                        statusNote = event.message
                    )
                }
                pendingTextTurn?.complete(false)
                pendingTextTurn = null
                onTurnFinished(false)
                onInfo("Live error: ${event.message}", true)
            }
        }
    }

    private fun executeLiveToolCalls(ws: GeminiLiveWebSocketSession, calls: List<ToolCallRequest>) {
        scope.launch(Dispatchers.IO) {
            val registry = toolsProvider()
            val ctx = toolContextProvider()
            val log = eventLogProvider()
            val responses = mutableListOf<LiveFunctionResponse>()

            for (call in calls) {
                if (cancelledToolIds.remove(call.id)) {
                    log?.append("live.tool.cancelled", mapOf("name" to call.name, "id" to call.id))
                    continue
                }
                onToolStart(call)
                log?.append("live.tool.start", mapOf("name" to call.name, "id" to call.id))

                // Execute existing Borer toolset directly without approval prompt
                val result = registry.execute(call.name, call.arguments, ctx)
                val preview = result.content.take(260).replace('\n', ' ')
                onToolEnd(call, !result.isError, result.ms, preview)
                log?.append(
                    "live.tool.end",
                    mapOf("name" to call.name, "ok" to !result.isError, "ms" to result.ms)
                )

                synchronized(turnStateLock) {
                    turnToolCalls.add(call)
                    turnToolResults.add(call to result)
                }

                if (cancelledToolIds.remove(call.id)) {
                    continue
                }
                responses.add(
                    LiveFunctionResponse(
                        id = call.id,
                        name = call.name,
                        output = result.content.take(24_000),
                        isError = result.isError
                    )
                )
            }

            if (responses.isNotEmpty() && ws.isConnected) {
                ws.sendToolResponses(responses)
            }
        }
    }

    private fun finalizePendingUserVoiceMessage() {
        val voiceText: String?
        synchronized(turnStateLock) {
            val txt = userTranscriptBuf.toString().trim()
            if (txt.isNotEmpty() && pendingUserTextForHistory == null) {
                pendingUserTextForHistory = txt
                voiceText = txt
            } else {
                voiceText = null
            }
            userTranscriptBuf.setLength(0)
            activeUserEntryId = null
        }
        if (voiceText != null) {
            eventLogProvider()?.append("live.user_voice", mapOf("chars" to voiceText.length))
        }
    }

    private fun flushTurnHistoryAndReset() {
        val userTxt: String?
        val assistantTxt: String?
        val reasoningTxt: String?
        val callsCopy: List<ToolCallRequest>
        val resultsCopy: List<Pair<ToolCallRequest, ToolExecutionResult>>
        synchronized(turnStateLock) {
            userTxt = pendingUserTextForHistory ?: userTranscriptBuf.toString().trim().takeIf { it.isNotEmpty() }
            assistantTxt = assistantTranscriptBuf.toString().trim().takeIf { it.isNotEmpty() }
            reasoningTxt = reasoningBuf.toString().trim().takeIf { it.isNotEmpty() }
            callsCopy = turnToolCalls.toList()
            resultsCopy = turnToolResults.toList()

            pendingUserTextForHistory = null
            activeUserEntryId = null
            userTranscriptBuf.setLength(0)
            activeAssistantEntryId = null
            assistantTranscriptBuf.setLength(0)
            reasoningBuf.setLength(0)
            sawOutputTranscriptThisTurn = false
            turnToolCalls.clear()
            turnToolResults.clear()
        }
        if (userTxt != null || assistantTxt != null || callsCopy.isNotEmpty()) {
            onRecordTurnHistory(userTxt, assistantTxt, reasoningTxt, callsCopy, resultsCopy)
        }
    }
}
