package com.aistudio.atlas.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

enum class ProviderKind(val label: String) {
    OPENAI_COMPAT("OpenAI-compatible"),
    ANTHROPIC("Anthropic"),
    GEMINI("Google Gemini")
}

@Serializable
data class ProviderConfig(
    val id: String,
    val name: String,
    val kind: ProviderKind,
    val baseUrl: String,
    val apiKey: String = "",
    val model: String = "",
    val reasoningEffort: String = "auto",
    val contextWindowTokens: Int = 0,
    val headers: Map<String, String> = emptyMap()
)

object ProviderPresets {
    fun defaults(): List<ProviderConfig> = listOf(
        ProviderConfig("preset-openai", "OpenAI", ProviderKind.OPENAI_COMPAT, "https://api.openai.com/v1", model = "gpt-4o-mini"),
        ProviderConfig("preset-anthropic", "Anthropic", ProviderKind.ANTHROPIC, "https://api.anthropic.com/v1", model = "claude-sonnet-4-5"),
        ProviderConfig("preset-gemini", "Google Gemini", ProviderKind.GEMINI, "https://generativelanguage.googleapis.com/v1beta", model = "gemini-2.5-flash"),
        ProviderConfig("preset-openrouter", "OpenRouter", ProviderKind.OPENAI_COMPAT, "https://openrouter.ai/api/v1", model = "openai/gpt-4o-mini"),
        ProviderConfig("preset-groq", "Groq", ProviderKind.OPENAI_COMPAT, "https://api.groq.com/openai/v1", model = "llama-3.3-70b-versatile"),
        ProviderConfig("preset-ollama", "Ollama (local)", ProviderKind.OPENAI_COMPAT, "http://localhost:11434/v1", model = "llama3.1")
    )
}

@Serializable
data class AppSettings(
    val providers: List<ProviderConfig> = ProviderPresets.defaults(),
    val activeProviderId: String? = "preset-openai",
    val tinyFishApiKey: String = "",
    val distro: String = "arch",
    val whsearchCommand: String = ""
) {
    fun activeProvider(): ProviderConfig? = providers.firstOrNull { it.id == activeProviderId } ?: providers.firstOrNull()
}

enum class ChatRole(val wire: String) {
    SYSTEM("system"), USER("user"), ASSISTANT("assistant"), TOOL("tool");

    companion object {
        fun fromWire(value: String): ChatRole = entries.firstOrNull { it.wire == value } ?: USER
    }
}

@Serializable
data class ToolCall(
    val id: String,
    val name: String,
    val arguments: String
)

data class ImageAttachment(
    val mimeType: String,
    val dataBase64: String
)

data class ChatMessage(
    val role: ChatRole,
    val content: String,
    val toolCallId: String? = null,
    val toolName: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
    val images: List<ImageAttachment> = emptyList()
)

data class AssistantTurn(
    val text: String,
    val toolCalls: List<ToolCall> = emptyList()
)

data class ToolDef(
    val name: String,
    val description: String,
    val parameters: JsonObject
)

data class ToolResult(
    val content: String,
    val isError: Boolean = false,
    val images: List<ImageAttachment> = emptyList()
) {
    companion object {
        fun ok(text: String) = ToolResult(text, false)
        fun err(text: String) = ToolResult(text, true)
    }
}

data class Session(
    val id: Long = 0,
    val title: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

data class MessageRecord(
    val id: Long = 0,
    val sessionId: Long,
    val seq: Int = 0,
    val role: String,
    val content: String,
    val toolName: String? = null,
    val toolCallId: String? = null,
    val toolCallsJson: String? = null,
    val createdAtMs: Long
)

data class MemoryItem(
    val id: Long = 0,
    val kind: String,
    val content: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

data class TaskItem(
    val id: Long = 0,
    val title: String,
    val status: String = "todo",
    val detail: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val sortOrder: Int = 0
)

data class SkillItem(
    val id: Long = 0,
    val name: String,
    val description: String = "",
    val instructions: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

data class ReminderItem(
    val id: Long = 0,
    val title: String,
    val triggerAtMs: Long,
    val createdAtMs: Long
)