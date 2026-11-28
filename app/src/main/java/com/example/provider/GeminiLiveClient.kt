package com.example.provider

import com.example.data.ProviderProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

object GeminiLiveCatalogClient {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun catalog(profile: ProviderProfile): List<ModelCatalogEntry> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(GeminiLiveProtocol.buildModelsHttpUrl(profile))
            .apply { profile.extraHeaders.forEach { (k, v) -> header(k, v) } }
            .get()
            .build()

        val call = OpenAICompatClient.sharedHttpClient.newCall(req)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { res ->
                if (!res.isSuccessful) {
                    val err = runCatching { res.body?.string().orEmpty() }.getOrDefault("").take(300)
                    throw ProviderException("Gemini /models failed (${res.code}) $err", res.code, false)
                }
                val text = res.body?.string().orEmpty()
                val root = json.parseToJsonElement(text) as? JsonObject ?: return@use emptyList()
                val models = root["models"] as? JsonArray ?: return@use emptyList()
                models.mapNotNull { el ->
                    val item = el as? JsonObject ?: return@mapNotNull null
                    val rawName = (item["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                    val id = rawName.removePrefix("models/")
                    val ctx = (item["inputTokenLimit"] as? JsonPrimitive)?.intOrNull
                    ModelCatalogEntry(id = id, context = ctx)
                }
            }
        } finally {
            cancelHandle?.dispose()
        }
    }
}

class GeminiLiveWebSocketSession(
    val profile: ProviderProfile
) {
    private val wsClient: OkHttpClient by lazy {
        OpenAICompatClient.sharedHttpClient.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }

    private val eventsChannel = Channel<GeminiLiveEvent>(Channel.UNLIMITED)
    val events: Flow<GeminiLiveEvent> = eventsChannel.receiveAsFlow()

    private val connectedFlag = AtomicBoolean(false)
    val isConnected: Boolean get() = connectedFlag.get()

    @Volatile
    private var webSocket: WebSocket? = null

    suspend fun connect(
        systemInstruction: String,
        tools: List<ToolDef>,
        initialHistory: List<ChatMessage> = emptyList(),
        enableInputTranscription: Boolean = true,
        timeoutMs: Long = 20_000L
    ) = withContext(Dispatchers.IO) {
        if (connectedFlag.get() && webSocket != null) return@withContext

        val setupReady = CompletableDeferred<Unit>()
        val url = GeminiLiveProtocol.buildWebSocketUrl(profile)
        val req = Request.Builder()
            .url(url)
            .apply { profile.extraHeaders.forEach { (k, v) -> header(k, v) } }
            .build()

        val setupPayload = GeminiLiveProtocol.buildSetupMessage(
            profile = profile,
            systemInstruction = systemInstruction,
            tools = tools,
            enableInputTranscription = enableInputTranscription
        ).toString()

        val ws = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val sent = webSocket.send(setupPayload)
                if (!sent && !setupReady.isCompleted) {
                    setupReady.completeExceptionally(ProviderException("Failed to send Live setup frame", retryable = true))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                dispatchServerPayload(text, setupReady)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                dispatchServerPayload(bytes.utf8(), setupReady)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                connectedFlag.set(false)
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connectedFlag.set(false)
                if (!setupReady.isCompleted) {
                    setupReady.completeExceptionally(
                        ProviderException("Live WebSocket closed ($code): ${reason.ifBlank { "closed before setupComplete" }}")
                    )
                } else if (code != 1000 && code != 1001) {
                    eventsChannel.trySend(
                        GeminiLiveEvent.ServerError("Live WebSocket closed ($code): ${reason.ifBlank { "disconnected" }}")
                    )
                }
                eventsChannel.close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connectedFlag.set(false)
                val httpDetail = response?.let { res ->
                    val body = runCatching { res.body?.string().orEmpty() }.getOrDefault("").take(300)
                    " (HTTP ${res.code}${if (body.isNotBlank()) ": $body" else ""})"
                }.orEmpty()
                val msg = "${t.message ?: t::class.simpleName}$httpDetail"
                val err = ProviderException("Live connection failed: $msg", status = response?.code, retryable = true)
                if (!setupReady.isCompleted) {
                    setupReady.completeExceptionally(err)
                } else {
                    eventsChannel.trySend(GeminiLiveEvent.ServerError(msg))
                }
                eventsChannel.close()
            }
        })
        webSocket = ws

        try {
            withTimeout(timeoutMs) {
                setupReady.await()
            }
            if (initialHistory.isNotEmpty()) {
                GeminiLiveProtocol.buildHistorySeedMessage(initialHistory)?.let { seed ->
                    ws.send(seed.toString())
                }
            }
        } catch (t: Throwable) {
            close("Setup failed")
            throw t
        }
    }

    private fun dispatchServerPayload(payload: String, setupReady: CompletableDeferred<Unit>) {
        val parsed = GeminiLiveProtocol.parseServerEvents(payload)
        for (ev in parsed) {
            when (ev) {
                is GeminiLiveEvent.SetupComplete -> {
                    connectedFlag.set(true)
                    if (!setupReady.isCompleted) setupReady.complete(Unit)
                }
                is GeminiLiveEvent.ServerError -> {
                    if (!setupReady.isCompleted) {
                        setupReady.completeExceptionally(ProviderException(ev.message, retryable = false))
                    } else {
                        eventsChannel.trySend(ev)
                    }
                }
                else -> eventsChannel.trySend(ev)
            }
        }
    }

    fun sendClientText(text: String, turnComplete: Boolean = true): Boolean {
        val ws = webSocket ?: return false
        if (!connectedFlag.get()) return false
        return ws.send(GeminiLiveProtocol.buildClientTextMessage(text, turnComplete).toString())
    }

    fun sendAudioPcm(pcmBytes: ByteArray, length: Int = pcmBytes.size): Boolean {
        val ws = webSocket ?: return false
        if (!connectedFlag.get() || length <= 0) return false
        return ws.send(GeminiLiveProtocol.buildRealtimeAudioMessage(pcmBytes, length).toString())
    }

    fun sendAudioStreamEnd(): Boolean {
        val ws = webSocket ?: return false
        if (!connectedFlag.get()) return false
        return ws.send(GeminiLiveProtocol.buildRealtimeAudioStreamEndMessage().toString())
    }

    fun sendVideoJpeg(jpegBytes: ByteArray): Boolean {
        val ws = webSocket ?: return false
        if (!connectedFlag.get() || jpegBytes.isEmpty()) return false
        return ws.send(GeminiLiveProtocol.buildRealtimeVideoFrameMessage(jpegBytes).toString())
    }

    fun sendToolResponses(responses: List<LiveFunctionResponse>): Boolean {
        if (responses.isEmpty()) return true
        val ws = webSocket ?: return false
        if (!connectedFlag.get()) return false
        return ws.send(GeminiLiveProtocol.buildToolResponseMessage(responses).toString())
    }

    fun close(reason: String = "Session ended") {
        connectedFlag.set(false)
        runCatching { webSocket?.close(1000, reason.take(64)) }
        webSocket = null
        eventsChannel.close()
    }
}
