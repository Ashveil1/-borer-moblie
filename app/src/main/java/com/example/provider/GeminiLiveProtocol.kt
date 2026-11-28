package com.example.provider

import com.example.data.ProviderProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.util.Base64

data class LiveFunctionResponse(
    val id: String,
    val name: String,
    val output: String,
    val isError: Boolean = false
)

sealed interface GeminiLiveEvent {
    data object SetupComplete : GeminiLiveEvent
    data class InputTranscript(val text: String, val finished: Boolean = false) : GeminiLiveEvent
    data class OutputTranscript(val text: String, val finished: Boolean = false) : GeminiLiveEvent
    data class ModelText(val text: String, val isThought: Boolean = false) : GeminiLiveEvent
    data class AudioOutput(val pcmBytes: ByteArray, val mimeType: String) : GeminiLiveEvent
    data class ToolCalls(val calls: List<ToolCallRequest>) : GeminiLiveEvent
    data class ToolCallsCancelled(val ids: List<String>) : GeminiLiveEvent
    data object Interrupted : GeminiLiveEvent
    data object GenerationComplete : GeminiLiveEvent
    data object TurnComplete : GeminiLiveEvent
    data class UsageUpdate(val usage: Usage) : GeminiLiveEvent
    data class GoAway(val timeLeft: String?) : GeminiLiveEvent
    data class ServerError(val message: String) : GeminiLiveEvent
}

object GeminiLiveProtocol {
    const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
    const val BIDI_PATH_V1BETA = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    private val json = Json { ignoreUnknownKeys = true }

    fun normalizeModelName(rawModel: String): String {
        val trimmed = rawModel.trim()
        return when {
            trimmed.isBlank() -> "models/gemini-3.8-live"
            trimmed.startsWith("models/") || trimmed.startsWith("tunedModels/") -> trimmed
            else -> "models/$trimmed"
        }
    }

    fun buildModelsHttpUrl(profile: ProviderProfile): String {
        val raw = profile.baseUrl.trim().ifBlank { DEFAULT_BASE_URL }.trimEnd('/')
        val httpBase = when {
            raw.startsWith("wss://", ignoreCase = true) -> "https://" + raw.removePrefix("wss://")
            raw.startsWith("ws://", ignoreCase = true) -> "http://" + raw.removePrefix("ws://")
            else -> raw
        }.substringBefore("/ws/")
            .removeSuffix("/v1beta")
            .removeSuffix("/v1alpha")
            .trimEnd('/')
        val encodedKey = URLEncoder.encode(profile.apiKey.trim(), Charsets.UTF_8.name())
        return "$httpBase/v1beta/models?key=$encodedKey"
    }

    fun buildWebSocketUrl(profile: ProviderProfile): String {
        val raw = profile.baseUrl.trim().ifBlank { DEFAULT_BASE_URL }.trimEnd('/')
        val wsBase = when {
            raw.startsWith("https://", ignoreCase = true) -> "wss://" + raw.substring(8)
            raw.startsWith("http://", ignoreCase = true) -> "ws://" + raw.substring(7)
            raw.startsWith("wss://", ignoreCase = true) || raw.startsWith("ws://", ignoreCase = true) -> raw
            else -> "wss://$raw"
        }

        val withPath = when {
            wsBase.contains("BidiGenerateContent") -> wsBase
            else -> {
                val cleanHost = wsBase
                    .removeSuffix("/v1beta")
                    .removeSuffix("/v1alpha")
                    .trimEnd('/')
                "$cleanHost$BIDI_PATH_V1BETA"
            }
        }

        val key = profile.apiKey.trim()
        if (key.isBlank() || withPath.contains("key=")) return withPath
        val sep = if ('?' in withPath) '&' else '?'
        return "$withPath${sep}key=${URLEncoder.encode(key, Charsets.UTF_8.name())}"
    }

    fun sanitizeSchema(schema: JsonObject): JsonObject? {
        val rawType = (schema["type"] as? JsonPrimitive)?.contentOrNull?.uppercase()
        val props = (schema["properties"] as? JsonObject)?.entries
            ?.mapNotNull { (k, v) ->
                val obj = v as? JsonObject ?: return@mapNotNull null
                val clean = sanitizeSchema(obj) ?: return@mapNotNull null
                k to clean
            }?.toMap().orEmpty()

        if ((rawType == "OBJECT" || rawType == null) && props.isEmpty()) {
            return null
        }

        return buildJsonObject {
            if (!rawType.isNullOrBlank()) {
                put("type", rawType)
            }
            (schema["description"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                put("description", it)
            }
            (schema["enum"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { enumArr ->
                put("enum", JsonArray(enumArr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::JsonPrimitive) }))
            }
            if (props.isNotEmpty()) {
                put("properties", JsonObject(props))
            }
            val itemsObj = schema["items"] as? JsonObject
            if (itemsObj != null) {
                sanitizeSchema(itemsObj)?.let { put("items", it) }
            }
            val requiredArr = (schema["required"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.filter { props.isEmpty() || it in props }
                .orEmpty()
            if (requiredArr.isNotEmpty()) {
                put("required", JsonArray(requiredArr.map(::JsonPrimitive)))
            }
        }
    }

    fun buildSetupMessage(
        profile: ProviderProfile,
        systemInstruction: String,
        tools: List<ToolDef>,
        enableInputTranscription: Boolean = true
    ): JsonObject = buildJsonObject {
        put("setup", buildJsonObject {
            put("model", normalizeModelName(profile.model))
            put("generationConfig", buildJsonObject {
                put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                profile.voiceName?.trim()?.takeIf { it.isNotBlank() }?.let { voice ->
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject {
                            put("prebuiltVoiceConfig", buildJsonObject {
                                put("voiceName", voice)
                            })
                        })
                    })
                }
                profile.temperature?.let { put("temperature", it) }
                profile.topP?.let { put("topP", it) }
                val level = profile.reasoningEffort?.trim()?.lowercase()?.takeIf {
                    it in setOf("low", "medium", "high")
                }
                if (level != null && ProviderProfile.supportsLiveThinking(profile.model)) {
                    put("thinkingConfig", buildJsonObject {
                        put("thinkingLevel", level)
                        put("includeThoughts", true)
                    })
                }
            })

            if (systemInstruction.isNotBlank()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", systemInstruction) })
                    })
                })
            }

            put("outputAudioTranscription", JsonObject(emptyMap()))
            if (enableInputTranscription) {
                put("inputAudioTranscription", JsonObject(emptyMap()))
            }

            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            for (tool in tools) {
                                add(buildJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description.take(1024))
                                    sanitizeSchema(tool.parameters)?.let { cleanSchema ->
                                        put("parameters", cleanSchema)
                                    }
                                })
                            }
                        })
                    })
                })
            }
        })
    }

    fun buildClientTextMessage(text: String, turnComplete: Boolean = true): JsonObject = buildJsonObject {
        put("clientContent", buildJsonObject {
            put("turns", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", text) })
                    })
                })
            })
            put("turnComplete", turnComplete)
        })
    }

    fun buildHistorySeedMessage(messages: List<ChatMessage>): JsonObject? {
        val turns = messages.mapNotNull { m ->
            val role = when (m.role) {
                "user" -> "user"
                "assistant" -> "model"
                else -> null
            } ?: return@mapNotNull null
            val content = m.content?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            buildJsonObject {
                put("role", role)
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", content.take(6000)) })
                })
            }
        }.takeLast(24)

        if (turns.isEmpty()) return null
        return buildJsonObject {
            put("clientContent", buildJsonObject {
                put("turns", JsonArray(turns))
                put("turnComplete", false)
            })
        }
    }

    fun buildRealtimeAudioMessage(pcmBytes: ByteArray, length: Int = pcmBytes.size): JsonObject {
        val slice = if (length == pcmBytes.size) pcmBytes else pcmBytes.copyOf(length)
        val b64 = Base64.getEncoder().encodeToString(slice)
        return buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audio", buildJsonObject {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", b64)
                })
            })
        }
    }

    fun buildRealtimeAudioStreamEndMessage(): JsonObject = buildJsonObject {
        put("realtimeInput", buildJsonObject {
            put("audioStreamEnd", true)
        })
    }

    fun buildRealtimeVideoFrameMessage(jpegBytes: ByteArray): JsonObject {
        val b64 = Base64.getEncoder().encodeToString(jpegBytes)
        return buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("video", buildJsonObject {
                    put("mimeType", "image/jpeg")
                    put("data", b64)
                })
            })
        }
    }

    fun buildToolResponseMessage(responses: List<LiveFunctionResponse>): JsonObject = buildJsonObject {
        put("toolResponse", buildJsonObject {
            put("functionResponses", buildJsonArray {
                for (r in responses) {
                    add(buildJsonObject {
                        if (r.id.isNotBlank()) put("id", r.id)
                        put("name", r.name)
                        put("response", buildJsonObject {
                            if (r.isError) {
                                put("error", r.output)
                            } else {
                                put("output", r.output)
                            }
                        })
                    })
                }
            })
        })
    }

    fun parseServerEvents(rawJson: String): List<GeminiLiveEvent> {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return emptyList()
        val events = mutableListOf<GeminiLiveEvent>()

        root["error"]?.takeIf { it !is JsonNull }?.let { errEl ->
            val msg = (errEl as? JsonObject)?.get("message").asStr() ?: errEl.toString()
            events.add(GeminiLiveEvent.ServerError(msg))
            return events
        }

        if (root.containsKey("setupComplete")) {
            events.add(GeminiLiveEvent.SetupComplete)
        }

        (root["serverContent"] as? JsonObject)?.let { sc ->
            if ((sc["interrupted"] as? JsonPrimitive)?.booleanOrNull == true) {
                events.add(GeminiLiveEvent.Interrupted)
            }

            (sc["inputTranscription"] as? JsonObject)?.let { tr ->
                val txt = tr["text"].asStr().orEmpty()
                val finished = (tr["finished"] as? JsonPrimitive)?.booleanOrNull == true
                if (txt.isNotEmpty() || finished) {
                    events.add(GeminiLiveEvent.InputTranscript(txt, finished))
                }
            }

            (sc["outputTranscription"] as? JsonObject)?.let { tr ->
                val txt = tr["text"].asStr().orEmpty()
                val finished = (tr["finished"] as? JsonPrimitive)?.booleanOrNull == true
                if (txt.isNotEmpty() || finished) {
                    events.add(GeminiLiveEvent.OutputTranscript(txt, finished))
                }
            }

            (sc["modelTurn"] as? JsonObject)?.let { mt ->
                val parts = mt["parts"] as? JsonArray
                parts?.forEach { partEl ->
                    val part = partEl as? JsonObject ?: return@forEach
                    val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
                    part["text"].asStr()?.takeIf { it.isNotEmpty() }?.let { txt ->
                        events.add(GeminiLiveEvent.ModelText(txt, isThought = isThought))
                    }
                    (part["inlineData"] as? JsonObject)?.let { inline ->
                        val mime = inline["mimeType"].asStr().orEmpty()
                        val b64 = inline["data"].asStr().orEmpty()
                        if (b64.isNotEmpty() && mime.startsWith("audio/", ignoreCase = true)) {
                            runCatching { Base64.getDecoder().decode(b64) }.getOrNull()?.let { bytes ->
                                if (bytes.isNotEmpty()) {
                                    events.add(GeminiLiveEvent.AudioOutput(bytes, mime))
                                }
                            }
                        }
                    }
                }
            }

            if ((sc["generationComplete"] as? JsonPrimitive)?.booleanOrNull == true) {
                events.add(GeminiLiveEvent.GenerationComplete)
            }
            if ((sc["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) {
                events.add(GeminiLiveEvent.TurnComplete)
            }
        }

        (root["toolCall"] as? JsonObject)?.let { tc ->
            val fcArray = tc["functionCalls"] as? JsonArray
            val parsedCalls = fcArray?.mapIndexedNotNull { index, el ->
                val obj = el as? JsonObject ?: return@mapIndexedNotNull null
                val name = obj["name"].asStr()?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
                val id = obj["id"].asStr().orEmpty().ifBlank { "live_call_${index}_${System.currentTimeMillis()}" }
                val argsObj = obj["args"] as? JsonObject ?: JsonObject(emptyMap())
                ToolCallRequest(
                    id = id,
                    name = name,
                    arguments = argsObj.toString()
                )
            }.orEmpty()
            if (parsedCalls.isNotEmpty()) {
                events.add(GeminiLiveEvent.ToolCalls(parsedCalls))
            }
        }

        (root["toolCallCancellation"] as? JsonObject)?.let { cancel ->
            val ids = (cancel["ids"] as? JsonArray)
                ?.mapNotNull { it.asStr() }
                .orEmpty()
            if (ids.isNotEmpty()) {
                events.add(GeminiLiveEvent.ToolCallsCancelled(ids))
            }
        }

        (root["usageMetadata"] as? JsonObject)?.let { usage ->
            val prompt = usage["promptTokenCount"].asInt() ?: 0
            val completion = usage["responseTokenCount"].asInt() ?: 0
            val cached = usage["cachedContentTokenCount"].asInt() ?: 0
            val total = usage["totalTokenCount"].asInt() ?: (prompt + completion)
            if (total > 0 || prompt > 0 || completion > 0) {
                events.add(
                    GeminiLiveEvent.UsageUpdate(
                        Usage(
                            promptTokens = prompt,
                            completionTokens = completion,
                            cachedTokens = cached,
                            totalTokens = total
                        )
                    )
                )
            }
        }

        (root["goAway"] as? JsonObject)?.let { goAway ->
            events.add(GeminiLiveEvent.GoAway(goAway["timeLeft"].asStr()))
        }

        return events
    }

    private fun JsonElement?.asStr(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.asInt(): Int? = (this as? JsonPrimitive)?.intOrNull
}
