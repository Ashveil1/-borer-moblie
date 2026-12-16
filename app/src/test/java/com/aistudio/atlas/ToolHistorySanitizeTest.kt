package com.aistudio.atlas

import com.aistudio.atlas.domain.agent.sanitizeToolHistory
import com.aistudio.atlas.domain.model.ChatMessage
import com.aistudio.atlas.domain.model.ChatRole
import com.aistudio.atlas.domain.model.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolHistorySanitizeTest {

    private fun assistantWithCall(id: String, name: String) = ChatMessage(
        ChatRole.ASSISTANT, "", toolCalls = listOf(ToolCall(id, name, "{}"))
    )

    private fun toolResult(id: String, name: String, text: String = "result") = ChatMessage(
        ChatRole.TOOL, text, toolCallId = id, toolName = name
    )

    @Test
    fun danglingCallGetsSyntheticResult() {
        val history = listOf(
            ChatMessage(ChatRole.USER, "hi"),
            assistantWithCall("c1", "screen_tap"),
            ChatMessage(ChatRole.USER, "next prompt")
        )
        val cleaned = sanitizeToolHistory(history)
        assertEquals(4, cleaned.size)
        assertEquals(ChatRole.TOOL, cleaned[2].role)
        assertEquals("c1", cleaned[2].toolCallId)
        assertTrue(cleaned[2].content.contains("interrupted"))
        assertEquals("next prompt", cleaned[3].content)
    }

    @Test
    fun completeHistoryUnchanged() {
        val history = listOf(
            assistantWithCall("c1", "screen_tap"),
            toolResult("c1", "screen_tap", "tapped"),
            ChatMessage(ChatRole.ASSISTANT, "done")
        )
        val cleaned = sanitizeToolHistory(history)
        assertEquals(history, cleaned)
    }

    @Test
    fun orphanToolResultDropped() {
        val history = listOf(
            ChatMessage(ChatRole.USER, "hi"),
            toolResult("ghost", "screen_tap"),
            ChatMessage(ChatRole.ASSISTANT, "hello")
        )
        val cleaned = sanitizeToolHistory(history)
        assertEquals(2, cleaned.size)
        assertTrue(cleaned.none { it.role == ChatRole.TOOL })
    }

    @Test
    fun longToolResultTrimmed() {
        val long = "x".repeat(20_000)
        val history = listOf(assistantWithCall("c1", "shell_exec"), toolResult("c1", "shell_exec", long))
        val cleaned = sanitizeToolHistory(history)
        assertTrue(cleaned[1].content.length < long.length)
        assertTrue(cleaned[1].content.contains("truncated"))
    }
}