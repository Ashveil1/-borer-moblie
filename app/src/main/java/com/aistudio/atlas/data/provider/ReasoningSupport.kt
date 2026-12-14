package com.aistudio.atlas.data.provider

import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.ProviderKind
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object ReasoningSupport {

    val efforts = listOf("auto", "off", "low", "medium", "high")

    private val activeEfforts = setOf("low", "medium", "high")

    fun supports(config: ProviderConfig): Boolean {
        val effort = config.reasoningEffort.trim().lowercase()
        if (effort !in activeEfforts) return false
        val model = config.model.trim().lowercase()
        if (model.isEmpty()) return false
        return when (config.kind) {
            ProviderKind.OPENAI_COMPAT -> openAiSupports(config.baseUrl, model)
            ProviderKind.ANTHROPIC -> model.startsWith("claude-") && !model.contains("claude-3-") && !model.contains("haiku-3")
            ProviderKind.GEMINI -> model.contains("gemini-2.5") || model.contains("gemini-3")
        }
    }

    private fun openAiSupports(baseUrl: String, model: String): Boolean {
        val host = baseUrl.trim().lowercase().substringAfter("://").substringBefore("/")
        if (host.contains("openrouter.ai")) return true
        if (!host.contains("api.openai.com")) return false
        return Regex("^(o1|o3|o4|gpt-5)").containsMatchIn(model)
    }

    fun anthropicBudget(config: ProviderConfig): Int? {
        if (!supports(config)) return null
        return when (config.reasoningEffort.trim().lowercase()) {
            "low" -> 1024
            "medium" -> 2048
            "high" -> 4096
            else -> null
        }
    }

    fun geminiThinking(config: ProviderConfig): JsonObject? {
        if (!supports(config)) return null
        val effort = config.reasoningEffort.trim().lowercase()
        val model = config.model.trim().lowercase()
        return buildJsonObject {
            if (model.contains("gemini-3")) {
                put("thinkingLevel", JsonPrimitive(if (effort == "low") "LOW" else "HIGH"))
            } else {
                val budget = when (effort) {
                    "low" -> 1024
                    "medium" -> 4096
                    else -> 16384
                }
                put("thinkingBudget", JsonPrimitive(budget))
            }
        }
    }
}