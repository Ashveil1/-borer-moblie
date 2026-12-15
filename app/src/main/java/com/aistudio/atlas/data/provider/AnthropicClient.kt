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

class AnthropicClient(private val config: ProviderConfig) : LlmClient {

    private fun base(): String = ProviderHttp.baseUrl(config.baseUrl)

    override fun stream(messages: List<ChatMessage>, tools: List<ToolDef>): Flow<StreamDelta> = flow {
        if (base().isEmpty()) throw ProviderException("Anthropic base URL is empty")
        if (config.model.isBlank()) throw ProviderException("Model is empty for Anthropic provider '${config.name}'")
        val body = buildBody(messages, tools)
        val builder = Request.Builder()
            .url(base() + "/messages")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .header("anthropic-version", "2023-06-01")
            .post(body.toRequestBody("application/json".toMediaType()))
        applyHeaders(builder)
        val response = ProviderHttp.openStream("Anthropic (${config.name})", { builder.build() })
        response.use { resp ->
            for (data in ProviderHttp.sseDataLines(resp)) {
                parseStreamEvent(data)?.let { emit(it) }
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun listModels(): List<String> = withContext(Dispatchers.IO) {
        if (base().isEmpty()) throw ProviderException("Anthropic base URL is empty")
        val builder = Request.Builder()
            .url(base() + "/models")
            .header("Accept", "application/json")
            .header("anthropic-version", "2023-06-01")
        applyHeaders(builder)
        val text = ProviderHttp.executeText("Anthropic models (${config.name})", { builder.build() })
        parseModelList(text)
    }

    private fun buildBody(messages: List<ChatMessage>, tools: List<ToolDef>): String {
        val budget = ReasoningSupport.anthropicBudget(config)
        val maxTokens = if (budget != null) maxOf(8192, budget + 1024) else 8192
        val system = messages.filter { it.role == ChatRole.SYSTEM }.joinToString("\n\n") { it.content }.trim()
        val wireMessages = toWireMessages(messages.filter { it.role != ChatRole.SYSTEM })
        return buildJsonObject {
            put("model", JsonPrimitive(config.model))
            put("max_tokens", JsonPrimitive(maxTokens))
            put("stream", JsonPrimitive(true))
            if (system.isNotEmpty()) put("system", JsonPrimitive(system))
            if (budget != null) {
                put("thinking", buildJsonObject {
                    put("type", JsonPrimitive("enabled"))
                    put("budget_tokens", JsonPrimitive(budget))
                })
            }
            put("messages", JsonArray(wireMessages))
            if (tools.isNotEmpty()) {
                put("tools", JsonArray(tools.map { def ->
                    buildJsonObject {
                        put("name", JsonPrimitive(def.name))
                        put("description", JsonPrimitive(def.description))
                        put("input_schema", def.parameters)
                    }
                }))
            }
        }.toString()
    }

    private fun applyHeaders(builder: Request.Builder) {
        if (config.apiKey.isNotBlank()) builder.header("x-api-key", config.apiKey.trim())
        config.headers.forEach { (k, v) -> if (k.isNotBlank()) builder.header(k.trim(), v) }
    }

    private fun toWireMessages(messages: List<ChatMessage>): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        val pendingToolResults = mutableListOf<JsonObject>()

        fun flushToolResults() {
            if (pendingToolResults.isEmpty()) return
            out += buildJsonObject {
                put("role", JsonPrimitive("user"))
                put("content", JsonArray(pendingToolResults.toList()))
            }
            pendingToolResults.clear()
        }

        for (message in messages) {
            when (message.role) {
                ChatRole.TOOL -> {
                    pendingToolResults += buildJsonObject {
                        put("type", JsonPrimitive("tool_result"))
                        put("tool_use_id", JsonPrimitive(message.toolCallId.orEmpty()))
                        put("content", JsonPrimitive(message.content))
                    }
                }
                ChatRole.ASSISTANT -> {
                    flushToolResults()
                    val blocks = mutableListOf<JsonObject>()
                    if (message.content.isNotBlank()) {
                        blocks += buildJsonObject {
                            put("type", JsonPrimitive("text"))
                            put("text", JsonPrimitive(message.content))
                        }
                    }
                    message.toolCalls.forEach { call ->
                        blocks += buildJsonObject {
                            put("type", JsonPrimitive("tool_use"))
                            put("id", JsonPrimitive(call.id))
                            put("name", JsonPrimitive(call.name))
                            put("input", ProviderHttp.parseArgsObject(call.arguments))
                        }
                    }
                    if (blocks.isEmpty()) {
                        blocks += buildJsonObject {
                            put("type", JsonPrimitive("text"))
                            put("text", JsonPrimitive(""))
                        }
                    }
                    out += buildJsonObject {
                        put("role", JsonPrimitive("assistant"))
                        put("content", JsonArray(blocks))
                    }
                }
                else -> {
                    flushToolResults()
                    out += buildJsonObject {
                        put("role", JsonPrimitive("user"))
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
                                        put("type", JsonPrimitive("image"))
                                        put("source", buildJsonObject {
                                            put("type", JsonPrimitive("base64"))
                                            put("media_type", JsonPrimitive(image.mimeType))
                                            put("data", JsonPrimitive(image.dataBase64))
                                        })
                                    })
                                }
                            }))
                        }
                    }
                }
            }
        }
        flushToolResults()
        return out
    }

    companion object {
        fun parseStreamEvent(data: String): StreamDelta? {
            val clean = data.trim()
            if (clean.isEmpty()) return null
            val root = try {
                ProviderHttp.json.parseToJsonElement(clean).jsonObject
            } catch (e: Exception) {
                throw ProviderException("Anthropic stream event was not valid JSON: ${e.message ?: e::class.simpleName}: ${ProviderHttp.excerpt(clean)}")
            }
            val type = root["type"]?.jsonPrimitive?.content.orEmpty()
            if (type == "error") {
                val message = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
                throw ProviderException("Anthropic stream error: ${message ?: ProviderHttp.excerpt(clean)}")
            }
            val index = root["index"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
            return when (type) {
                "content_block_start" -> {
                    val block = root["content_block"]?.jsonObject
                    if (block?.get("type")?.jsonPrimitive?.content == "tool_use") {
                        StreamDelta(
                            toolCalls = listOf(
                                ToolCallDelta(
                                    index = index,
                                    id = block["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                                    name = block["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                                    argumentsDelta = ""
                                )
                            )
                        )
                    } else {
                        null
                    }
                }
                "content_block_delta" -> {
                    val delta = root["delta"]?.jsonObject
                    when (delta?.get("type")?.jsonPrimitive?.content) {
                        "text_delta" -> StreamDelta(textDelta = delta["text"]?.jsonPrimitive?.content.orEmpty())
                        "input_json_delta" -> StreamDelta(
                            toolCalls = listOf(
                                ToolCallDelta(
                                    index = index,
                                    argumentsDelta = delta["partial_json"]?.jsonPrimitive?.content.orEmpty()
                                )
                            )
                        )
                        "thinking_delta" -> StreamDelta(reasoningDelta = delta["thinking"]?.jsonPrimitive?.content.orEmpty())
                        else -> null
                    }
                }
                else -> null
            }
        }

        fun parseModelList(body: String): List<String> {
            val root = ProviderHttp.json.parseToJsonElement(body).jsonObject
            val data = root["data"] as? JsonArray ?: return emptyList()
            return data.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.content }
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        }
    }
}