package com.aistudio.atlas.data.provider

import com.aistudio.atlas.domain.agent.LlmClient
import com.aistudio.atlas.domain.agent.ProviderException
import com.aistudio.atlas.domain.agent.StreamDelta
import com.aistudio.atlas.domain.agent.ToolCallDelta
import com.aistudio.atlas.domain.model.AssistantTurn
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class OpenAiCompatClient(private val config: ProviderConfig) : LlmClient {

    private fun base(): String = ProviderHttp.baseUrl(config.baseUrl)

    override fun stream(messages: List<ChatMessage>, tools: List<ToolDef>): Flow<StreamDelta> = flow {
        if (base().isEmpty()) throw ProviderException("OpenAI-compatible base URL is empty for provider '${config.name}'")
        if (config.model.isBlank()) throw ProviderException("Model is empty for provider '${config.name}' - fetch models or type one in Settings")
        val body = buildBody(messages, tools)
        val builder = Request.Builder()
            .url(base() + "/chat/completions")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .post(body.toRequestBody("application/json".toMediaType()))
        applyHeaders(builder)
        val response = ProviderHttp.openStream("OpenAI-compatible (${config.name})", { builder.build() })
        response.use { resp ->
            for (data in ProviderHttp.sseDataLines(resp)) {
                parseStreamData(data)?.let { emit(it) }
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun listModels(): List<String> = withContext(Dispatchers.IO) {
        if (base().isEmpty()) throw ProviderException("Base URL is empty for provider '${config.name}'")
        val builder = Request.Builder().url(base() + "/models").header("Accept", "application/json")
        applyHeaders(builder)
        val text = ProviderHttp.executeText("OpenAI-compatible models (${config.name})", { builder.build() })
        parseModelList(text)
    }

    private fun buildBody(messages: List<ChatMessage>, tools: List<ToolDef>): String = buildJsonObject {
        put("model", JsonPrimitive(config.model))
        put("stream", JsonPrimitive(true))
        put("messages", JsonArray(messages.map { toWire(it) }))
        if (tools.isNotEmpty()) {
            put("tools", JsonArray(tools.map { def ->
                buildJsonObject {
                    put("type", JsonPrimitive("function"))
                    put("function", buildJsonObject {
                        put("name", JsonPrimitive(def.name))
                        put("description", JsonPrimitive(def.description))
                        put("parameters", def.parameters)
                    })
                }
            }))
            put("tool_choice", JsonPrimitive("auto"))
        }
        if (ReasoningSupport.supports(config)) {
            val effort = config.reasoningEffort.trim().lowercase()
            if (base().contains("openrouter.ai")) {
                put("reasoning", buildJsonObject { put("effort", JsonPrimitive(effort)) })
            } else {
                put("reasoning_effort", JsonPrimitive(effort))
            }
        }
    }.toString()

    private fun applyHeaders(builder: Request.Builder) {
        if (config.apiKey.isNotBlank()) builder.header("Authorization", "Bearer " + config.apiKey.trim())
        config.headers.forEach { (k, v) -> if (k.isNotBlank()) builder.header(k.trim(), v) }
    }

    private fun toWire(message: ChatMessage): JsonObject = buildJsonObject {
        put("role", JsonPrimitive(message.role.wire))
        when (message.role) {
            ChatRole.TOOL -> {
                put("tool_call_id", JsonPrimitive(message.toolCallId.orEmpty()))
                put("content", JsonPrimitive(message.content))
                if (!message.toolName.isNullOrBlank()) put("name", JsonPrimitive(message.toolName))
            }
            ChatRole.ASSISTANT -> {
                if (message.toolCalls.isNotEmpty()) {
                    put("content", JsonPrimitive(message.content.ifEmpty { null }))
                    put("tool_calls", JsonArray(message.toolCalls.map { call ->
                        buildJsonObject {
                            put("id", JsonPrimitive(call.id))
                            put("type", JsonPrimitive("function"))
                            put("function", buildJsonObject {
                                put("name", JsonPrimitive(call.name))
                                put("arguments", JsonPrimitive(call.arguments))
                            })
                        }
                    }))
                } else {
                    put("content", JsonPrimitive(message.content))
                }
            }
            else -> {
                if (message.images.isEmpty()) {
                    put("content", JsonPrimitive(message.content))
                } else {
                    put("content", JsonArray(buildList {
                        if (message.content.isNotBlank()) {
                            add(buildJsonObject {
                                put("type", JsonPrimitive("text"))
                                put("text", JsonPrimitive(message.content))
                            })
                        }
                        message.images.forEach { image ->
                            add(buildJsonObject {
                                put("type", JsonPrimitive("image_url"))
                                put("image_url", buildJsonObject {
                                    put("url", JsonPrimitive("data:" + image.mimeType + ";base64," + image.dataBase64))
                                })
                            })
                        }
                    }))
                }
            }
        }
    }

    companion object {
        fun parseStreamData(data: String): StreamDelta? {
            val clean = data.trim()
            if (clean.isEmpty() || clean == "[DONE]") return null
            val root = try {
                ProviderHttp.json.parseToJsonElement(clean).jsonObject
            } catch (e: Exception) {
                throw ProviderException("OpenAI-compatible stream chunk was not valid JSON: ${e.message ?: e::class.simpleName}: ${ProviderHttp.excerpt(clean)}")
            }
            val error = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
            if (!error.isNullOrBlank()) throw ProviderException("OpenAI-compatible error: $error")
            val delta = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject ?: return null
            val text = when (val content = delta["content"]) {
                is JsonPrimitive -> content.content.takeIf { it != "null" }.orEmpty()
                is JsonArray -> content.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }.joinToString("")
                else -> ""
            }
            val calls = mutableListOf<ToolCallDelta>()
            val callsArray = delta["tool_calls"] as? JsonArray
            callsArray?.forEachIndexed { position, element ->
                val call = element.jsonObject
                val function = call["function"]?.jsonObject
                val index = call["index"]?.jsonPrimitive?.content?.toIntOrNull() ?: position
                val argsElement = function?.get("arguments")
                val argumentsDelta = when (argsElement) {
                    is JsonPrimitive -> argsElement.content
                    null, is JsonNull -> ""
                    else -> argsElement.toString()
                }
                calls += ToolCallDelta(
                    index = index,
                    id = call["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    name = function?.get("name")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                    argumentsDelta = argumentsDelta
                )
            }
            val reasoning = delta["reasoning"]?.jsonPrimitive?.content?.takeIf { it != "null" }.orEmpty()
                .ifEmpty { delta["reasoning_content"]?.jsonPrimitive?.content?.takeIf { it != "null" }.orEmpty() }
            if (text.isEmpty() && calls.isEmpty() && reasoning.isEmpty()) return null
            return StreamDelta(text, calls, reasoning)
        }

        fun parseModelList(body: String): List<String> {
            val root = ProviderHttp.json.parseToJsonElement(body).jsonObject
            val data = root["data"] as? JsonArray ?: return emptyList()
            return data.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.content }
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        }
    }
}