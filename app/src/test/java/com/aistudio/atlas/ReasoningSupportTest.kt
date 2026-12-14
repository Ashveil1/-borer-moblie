package com.aistudio.atlas

import com.aistudio.atlas.data.provider.ReasoningSupport
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.ProviderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningSupportTest {

    private fun config(kind: ProviderKind, base: String, model: String, effort: String) =
        ProviderConfig(id = "t", name = "t", kind = kind, baseUrl = base, model = model, reasoningEffort = effort)

    @Test
    fun autoAndOffNeverSupport() {
        assertFalse(ReasoningSupport.supports(config(ProviderKind.OPENAI_COMPAT, "https://api.openai.com/v1", "gpt-5", "auto")))
        assertFalse(ReasoningSupport.supports(config(ProviderKind.ANTHROPIC, "https://api.anthropic.com/v1", "claude-sonnet-4-5", "off")))
    }

    @Test
    fun openAiSupportMatrix() {
        assertTrue(ReasoningSupport.supports(config(ProviderKind.OPENAI_COMPAT, "https://api.openai.com/v1", "gpt-5-mini", "medium")))
        assertTrue(ReasoningSupport.supports(config(ProviderKind.OPENAI_COMPAT, "https://api.openai.com/v1", "o3-mini", "low")))
        assertFalse(ReasoningSupport.supports(config(ProviderKind.OPENAI_COMPAT, "https://api.openai.com/v1", "gpt-4o", "high")))
        assertTrue(ReasoningSupport.supports(config(ProviderKind.OPENAI_COMPAT, "https://openrouter.ai/api/v1", "deepseek/deepseek-r1", "high")))
        assertFalse(ReasoningSupport.supports(config(ProviderKind.OPENAI_COMPAT, "http://localhost:11434/v1", "llama3.1", "high")))
    }

    @Test
    fun anthropicAndGeminiMatrix() {
        assertTrue(ReasoningSupport.supports(config(ProviderKind.ANTHROPIC, "https://api.anthropic.com/v1", "claude-sonnet-4-5", "high")))
        assertFalse(ReasoningSupport.supports(config(ProviderKind.ANTHROPIC, "https://api.anthropic.com/v1", "claude-3-5-sonnet-latest", "high")))
        assertTrue(ReasoningSupport.supports(config(ProviderKind.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash", "low")))
        assertTrue(ReasoningSupport.supports(config(ProviderKind.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "gemini-3-flash-preview", "medium")))
        assertFalse(ReasoningSupport.supports(config(ProviderKind.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "gemini-1.5-pro", "high")))
    }

    @Test
    fun thinkingPayloads() {
        assertEquals(
            4096,
            ReasoningSupport.anthropicBudget(config(ProviderKind.ANTHROPIC, "https://api.anthropic.com/v1", "claude-sonnet-4-5", "high"))
        )
        assertNull(ReasoningSupport.anthropicBudget(config(ProviderKind.ANTHROPIC, "https://api.anthropic.com/v1", "claude-3-5-sonnet-latest", "high")))
        val gem25 = ReasoningSupport.geminiThinking(config(ProviderKind.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-pro", "low"))
        assertTrue(gem25.toString().contains("1024"))
        val gem3 = ReasoningSupport.geminiThinking(config(ProviderKind.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "gemini-3-flash-preview", "medium"))
        assertTrue(gem3.toString().contains("HIGH"))
    }
}