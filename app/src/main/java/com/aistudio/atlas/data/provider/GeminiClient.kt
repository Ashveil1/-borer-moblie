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
import java.net.URLEncoder

class GeminiClient(private val config: ProviderConfig) : LlmClient {

    private fun base(): String = ProviderHttp.baseUrl(config.baseUrl)

    override suspend fun complete(messages: List<ChatMessage>, tools: List<ToolDef>): AssistantTurn =
        withContext(Dispatchers.IO) {
            if (base().isEmpty()) throw ProviderException("Gemini base URL is empty")
            if (config.model.isBlank()) throw ProviderException("Model is empty for Gemini provider '${config.name}'")
            val system = messages.filter { it.role == ChatRole.SYSTEM }.joinToString("\n\n") { it.content }.trim()
            val body = buildJsonObject {
                if (system.isNotEmpty()) {
                    put("systemInstruction", buildJsonObject {
                        put("parts", JsonArray(listOf(buildJsonObject { put("text", JsonPrimitive(system)) })))
                    })
                }
                put("contents", JsonArray(toWireContents(messages.filter { it.role != ChatRole.SYSTEM })))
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
            val modelPath = URLEncoder.encode(config.model.trim(), "UTF-8").replace("+", "%20")
            val builder = Request.Builder()
                .url(base() + "/models/" + modelPath + ":generateContent")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .post(body.toRequestBody("application/json".toMediaType()))
            applyHeaders(builder)
            val text = ProviderHttp.executeText("Gemini (${config.name})", builder.build())
            parseResponse(text)
        }

    override suspend fun listModels(): List<String> = withContext(Dispatchers.IO) {
        if (base().isEmpty()) throw ProviderException("Gemini base URL is empty")
        val builder = Request.Builder().url(base() + "/models").header("Accept", "application/json")
        applyHeaders(builder)
        val text = ProviderHttp.executeText("Gemini models (${config.name})", builder.build())
        parseModelList(text)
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
                        put("parts", JsonArray(listOf(buildJsonObject { put("text", JsonPrimitive(message.content)) })))
                    }
                }
            }
        }
        flushResponses()
        return out
    }

    companion object {
        fun parseResponse(body: String): AssistantTurn {
            val root = try {
                ProviderHttp.json.parseToJsonElement(body).jsonObject
            } catch (e: Exception) {
                throw ProviderException("Gemini response was not valid JSON: ${e.message ?: e::class.simpleName}: ${ProviderHttp.excerpt(body)}")
            }
            val errorMessage = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
            if (!errorMessage.isNullOrBlank()) throw ProviderException("Gemini error: $errorMessage")
            val candidates = root["candidates"] as? JsonArray
                ?: throw ProviderException("Gemini response has no candidates: ${ProviderHttp.excerpt(body)}")
            val parts = candidates.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts") as? JsonArray
                ?: return AssistantTurn("")
            val texts = mutableListOf<String>()
            val calls = mutableListOf<ToolCall>()
            parts.forEachIndexed { index, element ->
                val part = element.jsonObject
                part["text"]?.jsonPrimitive?.content?.let { if (it.isNotBlank()) texts += it }
                val functionCall = part["functionCall"]?.jsonObject
                if (functionCall != null) {
                    val name = functionCall["name"]?.jsonPrimitive?.content.orEmpty()
                    val args = functionCall["args"]?.toString() ?: "{}"
                    val id = functionCall["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: "gemini_" + index
                    if (name.isNotEmpty()) calls += ToolCall(id, name, args)
                }
            }
            return AssistantTurn(texts.joinToString("").trim(), calls)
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