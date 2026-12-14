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

    override suspend fun complete(messages: List<ChatMessage>, tools: List<ToolDef>): AssistantTurn =
        withContext(Dispatchers.IO) {
            if (base().isEmpty()) throw ProviderException("OpenAI-compatible base URL is empty for provider '${config.name}'")
            if (config.model.isBlank()) throw ProviderException("Model is empty for provider '${config.name}' - fetch models or type one in Settings")
            val body = buildJsonObject {
                put("model", JsonPrimitive(config.model))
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
            }.toString()
            val requestBuilder = Request.Builder()
                .url(base() + "/chat/completions")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .post(body.toRequestBody("application/json".toMediaType()))
            applyHeaders(requestBuilder)
            val text = ProviderHttp.executeText("OpenAI-compatible (${config.name})", requestBuilder.build())
            parseResponse(text)
        }

    override suspend fun listModels(): List<String> = withContext(Dispatchers.IO) {
        if (base().isEmpty()) throw ProviderException("Base URL is empty for provider '${config.name}'")
        val builder = Request.Builder().url(base() + "/models").header("Accept", "application/json")
        applyHeaders(builder)
        val text = ProviderHttp.executeText("OpenAI-compatible models (${config.name})", builder.build())
        parseModelList(text)
    }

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
            else -> put("content", JsonPrimitive(message.content))
        }
    }

    companion object {
        fun parseResponse(body: String): AssistantTurn {
            val root = try {
                ProviderHttp.json.parseToJsonElement(body).jsonObject
            } catch (e: Exception) {
                throw ProviderException("OpenAI-compatible response was not valid JSON: ${e.message ?: e::class.simpleName}: ${ProviderHttp.excerpt(body)}")
            }
            val error = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
            if (!error.isNullOrBlank()) throw ProviderException("OpenAI-compatible error: $error")
            val choices = root["choices"]?.jsonArray ?: throw ProviderException("OpenAI-compatible response has no choices: ${ProviderHttp.excerpt(body)}")
            val message = choices.firstOrNull()?.jsonObject?.get("message")?.jsonObject
                ?: throw ProviderException("OpenAI-compatible response has no message: ${ProviderHttp.excerpt(body)}")
            val text = when (val content = message["content"]) {
                is JsonPrimitive -> content.content.takeIf { it != "null" }.orEmpty()
                is JsonArray -> content.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }.joinToString("")
                else -> ""
            }
            val toolCalls = mutableListOf<ToolCall>()
            val callsArray = message["tool_calls"] as? JsonArray
            callsArray?.forEachIndexed { index, element ->
                val call = element.jsonObject
                val function = call["function"]?.jsonObject
                val name = function?.get("name")?.jsonPrimitive?.content.orEmpty()
                if (name.isEmpty()) return@forEachIndexed
                val argsElement = function?.get("arguments")
                val arguments = when (argsElement) {
                    is JsonPrimitive -> argsElement.content
                    null, is JsonNull -> "{}"
                    else -> argsElement.toString()
                }
                val id = call["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: "call_$index"
                toolCalls += ToolCall(id, name, arguments)
            }
            return AssistantTurn(text.trim(), toolCalls)
        }

        fun parseModelList(body: String): List<String> {
            val root = ProviderHttp.json.parseToJsonElement(body).jsonObject
            val data = root["data"] as? JsonArray ?: return emptyList()
            return data.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.content }
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        }
    }
}