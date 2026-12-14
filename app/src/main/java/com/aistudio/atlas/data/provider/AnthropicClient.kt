package com.aistudio.atlas.data.provider

import com.aistudio.atlas.domain.agent.LlmClient
import com.aistudio.atlas.domain.agent.ProviderException
import com.aistudio.atlas.domain.model.AssistantTurn
import com.aistudio.atlas.domain.model.ChatMessage
import com.aistudio.atlas.domain.model.ChatRole
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.ToolCall
import com.aistudio.atlas.domain.model.ToolDef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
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

class AnthropicClient(private val config: ProviderConfig) : LlmClient {

    private fun base(): String = ProviderHttp.baseUrl(config.baseUrl)

    override suspend fun complete(messages: List<ChatMessage>, tools: List<ToolDef>): AssistantTurn =
        withContext(Dispatchers.IO) {
            if (base().isEmpty()) throw ProviderException("Anthropic base URL is empty")
            if (config.model.isBlank()) throw ProviderException("Model is empty for Anthropic provider '${config.name}'")
            val system = messages.filter { it.role == ChatRole.SYSTEM }.joinToString("\n\n") { it.content }.trim()
            val wireMessages = toWireMessages(messages.filter { it.role != ChatRole.SYSTEM })
            val body = buildJsonObject {
                put("model", JsonPrimitive(config.model))
                put("max_tokens", JsonPrimitive(8192))
                if (system.isNotEmpty()) put("system", JsonPrimitive(system))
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
            val builder = Request.Builder()
                .url(base() + "/messages")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("anthropic-version", "2023-06-01")
                .post(body.toRequestBody("application/json".toMediaType()))
            applyHeaders(builder)
            val text = ProviderHttp.executeText("Anthropic (${config.name})", builder.build())
            parseResponse(text)
        }

    override suspend fun listModels(): List<String> = withContext(Dispatchers.IO) {
        if (base().isEmpty()) throw ProviderException("Anthropic base URL is empty")
        val builder = Request.Builder()
            .url(base() + "/models")
            .header("Accept", "application/json")
            .header("anthropic-version", "2023-06-01")
        applyHeaders(builder)
        val text = ProviderHttp.executeText("Anthropic models (${config.name})", builder.build())
        parseModelList(text)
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
                        put("content", JsonPrimitive(message.content))
                    }
                }
            }
        }
        flushToolResults()
        return out
    }

    companion object {
        fun parseResponse(body: String): AssistantTurn {
            val root = try {
                ProviderHttp.json.parseToJsonElement(body).jsonObject
            } catch (e: Exception) {
                throw ProviderException("Anthropic response was not valid JSON: ${e.message ?: e::class.simpleName}: ${ProviderHttp.excerpt(body)}")
            }
            val errorMessage = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
            if (!errorMessage.isNullOrBlank()) throw ProviderException("Anthropic error: $errorMessage")
            val content = root["content"] as? JsonArray
                ?: throw ProviderException("Anthropic response has no content blocks: ${ProviderHttp.excerpt(body)}")
            val texts = mutableListOf<String>()
            val calls = mutableListOf<ToolCall>()
            content.forEach { element ->
                val block = element.jsonObject
                when (block["type"]?.jsonPrimitive?.content) {
                    "text" -> block["text"]?.jsonPrimitive?.content?.let { if (it.isNotBlank()) texts += it }
                    "tool_use" -> {
                        val name = block["name"]?.jsonPrimitive?.content.orEmpty()
                        val id = block["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: "call_${calls.size}"
                        val input = block["input"]?.toString() ?: "{}"
                        if (name.isNotEmpty()) calls += ToolCall(id, name, input)
                    }
                }
            }
            return AssistantTurn(texts.joinToString("").trim(), calls)
        }

        fun parseModelList(body: String): List<String> {
            val root = ProviderHttp.json.parseToJsonElement(body).jsonObject
            val data = root["data"] as? JsonArray ?: return emptyList()
            return data.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.content }
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        }
    }
}