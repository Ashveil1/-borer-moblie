package com.aistudio.atlas.domain.agent

import com.aistudio.atlas.domain.model.ChatMessage
import com.aistudio.atlas.domain.model.ProviderConfig

object ContextWindows {

    fun windowFor(config: ProviderConfig): Int {
        if (config.contextWindowTokens > 0) return config.contextWindowTokens
        val model = config.model.trim().lowercase()
        return when {
            model.contains("gemini") -> 1_000_000
            model.contains("gpt-5") -> 400_000
            model.matches(Regex(".*\\bo[34].*")) -> 200_000
            model.contains("claude") -> 200_000
            model.contains("gpt-4o") -> 128_000
            else -> 128_000
        }
    }

    fun compactionThreshold(windowTokens: Int): Int = windowTokens * 3 / 4

    fun estimateTokens(messages: List<ChatMessage>): Int = messages.sumOf { estimateMessageTokens(it) }

    fun estimateMessageTokens(message: ChatMessage): Int {
        var total = estimateText(message.content)
        message.toolCalls.forEach { call ->
            total += estimateText(call.name) + estimateText(call.arguments) + 8
        }
        total += message.images.size * 1200
        return total
    }

    fun estimateText(text: String): Int =
        if (text.isEmpty()) 0 else ((text.length + 3) / 4).coerceAtLeast(1)
}

fun trimToolResult(content: String, maxChars: Int = 12_000): String {
    if (content.length <= maxChars) return content
    val head = 8_000
    val tail = 3_000
    return content.take(head) +
        "\n[tool output truncated for model context: middle omitted, full output remains in chat history]\n" +
        content.takeLast(tail)
}