package com.aistudio.atlas.data.provider

import com.aistudio.atlas.domain.agent.LlmClient
import com.aistudio.atlas.domain.agent.ProviderException
import com.aistudio.atlas.domain.agent.StreamDelta
import com.aistudio.atlas.domain.agent.ToolCallDelta
import com.aistudio.atlas.domain.model.ChatMessage
import com.aistudio.atlas.domain.model.ChatRole
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.ToolDef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

class GeminiClient(private val config: ProviderConfig) : LlmClient {

    private fun base(): String = ProviderHttp.baseUrl(config.baseUrl)

    override fun stream(messages: List<ChatMessage>, tools: List<ToolDef>): Flow<StreamDelta> = flow {
        if (base().isEmpty()) throw ProviderException("Gemini base URL is empty")
        if (config.model.isBlank()) throw ProviderException("Model is empty for Gemini provider '${config.name}'")
        val body = buildBody(messages, tools)
        val modelPath = URLEncoder.encode(config.model.trim(), "UTF-8").replace("+", "%20")
        val builder = Request.Builder()
            .url(base() + "/models/" + modelPath + ":streamGenerateContent?alt=sse")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .post(body.toRequestBody("application/json".toMediaType()))
        applyHeaders(builder)
        val response = ProviderHttp.openStream("Gemini (${config.name})", { builder.build() })
        response.use { resp ->
            var nextToolIndex = 0
            for (data in ProviderHttp.sseDataLines(resp)) {
                val (delta, updatedIndex) = parseStreamData(data, nextToolIndex)
                nextToolIndex = updatedIndex
                delta?.let { emit(it) }
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun listModels(): List<String> = withContext(Dispatchers.IO) {
        if (base().isEmpty()) throw ProviderException("Gemini base URL is empty")
        val builder = Request.Builder().url(base() + "/models").header("Accept", "application/json")
        applyHeaders(builder)
        val text = ProviderHttp.executeText("Gemini models (${config.name})", { builder.build() })
        parseModelList(text)
    }

    private fun buildBody(messages: List<ChatMessage>, tools: List<ToolDef>): String {
        val system = messages.filter { it.role == ChatRole.SYSTEM }.joinToString("\n\n") { it.content }.trim()
        val thinking = ReasoningSupport.geminiThinking(config)
        return buildJsonObject {
            if (system.isNotEmpty()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", JsonArray(listOf(buildJsonObject { put("text", JsonPrimitive(system)) })))
                })
            }
            put("contents", JsonArray(toWireContents(messages.filter { it.role != ChatRole.SYSTEM })))
            if (thinking != null) {
                put("generationConfig", buildJsonObject { put("thinkingConfig", thinking) })
            }
            if (tools.isNotEmpty()) {
                put("tools", JsonArray(listOf(buildJsonObject {
                    put("functionDeclarations", JsonArray(tools.map { def ->
                        buildJsonObject {
                            put("name", JsonPrimitive(def.name))
                            put("description", JsonPrimitive(def.description))
                            put("parameters", def.parameters)
                        }
                    }))
                })))
                put("toolConfig", buildJsonObject {
                    put("functionCallingConfig", buildJsonObject { put("mode", JsonPrimitive("AUTO")) })
                })
            }
        }.toString()
    }

    private fun applyHeaders(builder: Request.Builder) {
        if (config.apiKey.isNotBlank()) builder.header("x-goog-api-key", config.apiKey.trim())
        config.headers.forEach { (k, v) -> if (k.isNotBlank()) builder.header(k.trim(), v) }
    }

    private fun toWireContents(messages: List<ChatMessage>): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        val pendingResponses = mutableListOf<JsonObject>()

        fun flushResponses() {
            if (pendingResponses.isEmpty()) return
            out += buildJsonObject {
                put("role", JsonPrimitive("user"))
                put("parts", JsonArray(pendingResponses.toList()))
            }
            pendingResponses.clear()
        }

        for (message in messages) {
            when (message.role) {
                ChatRole.TOOL -> {
                    pendingResponses += buildJsonObject {
                        put("functionResponse", buildJsonObject {
                            put("name", JsonPrimitive(message.toolName.orEmpty()))
                            put("response", buildJsonObject { put("result", JsonPrimitive(message.content)) })
                        })
                    }
                }
                ChatRole.ASSISTANT -> {
                    flushResponses()
                    val parts = mutableListOf<JsonObject>()
                    if (message.content.isNotBlank()) {
                        parts += buildJsonObject { put("text", JsonPrimitive(message.content)) }
                    }
                    message.toolCalls.forEach { call ->
                        parts += buildJsonObject {
                            put("functionCall", buildJsonObject {
                                put("name", JsonPrimitive(call.name))
                                put("args", ProviderHttp.parseArgsObject(call.arguments))
                            })
                        }
                    }
                    if (parts.isEmpty()) {
                        parts += buildJsonObject { put("text", JsonPrimitive("")) }
                    }
                    out += buildJsonObject {
                        put("role", JsonPrimitive("model"))
                        put("parts", JsonArray(parts))
                    }
                }
                else -> {
                    flushResponses()
                    out += buildJsonObject {
                        put("role", JsonPrimitive("user"))
                        put("parts", JsonArray(buildList {
                            if (message.content.isNotBlank()) {
                                add(buildJsonObject { put("text", JsonPrimitive(message.content)) })
                            }
                            message.images.forEach { image ->
                                add(buildJsonObject {
                                    put("inlineData", buildJsonObject {
                                        put("mimeType", JsonPrimitive(image.mimeType))
                                        put("data", JsonPrimitive(image.dataBase64))
                                    })
                                })
                            }
                        }))
                    }
                }
            }
        }
        flushResponses()
        return out
    }

    companion object {
        fun parseStreamData(data: String, nextToolIndex: Int = 0): Pair<StreamDelta?, Int> {
            val clean = data.trim()
            if (clean.isEmpty()) return null to nextToolIndex
            val root = try {
                ProviderHttp.json.parseToJsonElement(clean).jsonObject
            } catch (e: Exception) {
                throw ProviderException("Gemini stream chunk was not valid JSON: ${e.message ?: e::class.simpleName}: ${ProviderHttp.excerpt(clean)}")
            }
            val errorMessage = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
            if (!errorMessage.isNullOrBlank()) throw ProviderException("Gemini error: $errorMessage")
            val candidates = root["candidates"] as? JsonArray ?: return null to nextToolIndex
            val parts = candidates.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts") as? JsonArray ?: return null to nextToolIndex
            val texts = mutableListOf<String>()
            val reasonings = mutableListOf<String>()
            val calls = mutableListOf<ToolCallDelta>()
            var toolIndex = nextToolIndex
            parts.forEach { element ->
                val part = element.jsonObject
                val isThought = part["thought"]?.jsonPrimitive?.content == "true"
                if (isThought) {
                    part["text"]?.jsonPrimitive?.content?.let { if (it.isNotEmpty()) reasonings += it }
                } else {
                    part["text"]?.jsonPrimitive?.content?.let { if (it.isNotEmpty()) texts += it }
                }
                val functionCall = part["functionCall"]?.jsonObject
                if (functionCall != null) {
                    val name = functionCall["name"]?.jsonPrimitive?.content.orEmpty()
                    if (name.isNotEmpty()) {
                        val args = functionCall["args"]?.toString() ?: "{}"
                        val id = functionCall["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: ("gemini_" + toolIndex)
                        calls += ToolCallDelta(index = toolIndex, id = id, name = name, argumentsDelta = args)
                        toolIndex++
                    }
                }
            }
            val delta = if (texts.isEmpty() && calls.isEmpty() && reasonings.isEmpty()) null else StreamDelta(texts.joinToString(""), calls, reasonings.joinToString(""))
            return delta to toolIndex
        }

        fun parseModelList(body: String): List<String> {
            val root = ProviderHttp.json.parseToJsonElement(body).jsonObject
            val models = root["models"] as? JsonArray ?: return emptyList()
            return models.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.content }
                .map { it.removePrefix("models/").trim() }
                .filter { it.isNotEmpty() }.distinct().sorted()
        }
    }
}