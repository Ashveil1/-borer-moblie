package com.aistudio.atlas

import com.aistudio.atlas.domain.agent.ContextWindows
import com.aistudio.atlas.domain.agent.trimToolResult
import com.aistudio.atlas.domain.model.ChatMessage
import com.aistudio.atlas.domain.model.ChatRole
import com.aistudio.atlas.domain.model.ImageAttachment
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.ProviderKind
import com.aistudio.atlas.domain.model.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextWindowsTest {

    private fun config(model: String, window: Int = 0, kind: ProviderKind = ProviderKind.OPENAI_COMPAT) =
        ProviderConfig(id = "t", name = "t", kind = kind, baseUrl = "https://api.openai.com/v1", model = model, contextWindowTokens = window)

    @Test
    fun windowHeuristics() {
        assertEquals(400_000, ContextWindows.windowFor(config("gpt-5")))
        assertEquals(200_000, ContextWindows.windowFor(config("claude-sonnet-4-5", kind = ProviderKind.ANTHROPIC)))
        assertEquals(1_000_000, ContextWindows.windowFor(config("gemini-2.5-flash", kind = ProviderKind.GEMINI)))
        assertEquals(128_000, ContextWindows.windowFor(config("some-other-model")))
        assertEquals(32_000, ContextWindows.windowFor(config("gpt-5", window = 32_000)))
    }

    @Test
    fun thresholdIsThreeQuarters() {
        assertEquals(96_000, ContextWindows.compactionThreshold(128_000))
    }

    @Test
    fun tokenEstimate() {
        assertEquals(100, ContextWindows.estimateText("x".repeat(400)))
        val withImage = ChatMessage(ChatRole.USER, "hi", images = listOf(ImageAttachment("image/jpeg", "AAAA")))
        assertTrue(ContextWindows.estimateMessageTokens(withImage) >= 1200)
        val withCall = ChatMessage(
            ChatRole.ASSISTANT, "",
            toolCalls = listOf(ToolCall("c1", "screen_tap", "{\"x\":678,\"y\":100}"))
        )
        assertTrue(ContextWindows.estimateMessageTokens(withCall) > 0)
    }

    @Test
    fun trimKeepsHeadAndTail() {
        assertEquals("short", trimToolResult("short"))
        val long = "a".repeat(9_000) + "MIDDLE" + "b".repeat(10_000)
        val trimmed = trimToolResult(long)
        assertTrue(trimmed.startsWith("aaaaaaaa"))
        assertTrue(trimmed.endsWith("bbbbbbbbbb"))
        assertTrue(trimmed.contains("truncated"))
        assertTrue(!trimmed.contains("MIDDLE"))
    }
}