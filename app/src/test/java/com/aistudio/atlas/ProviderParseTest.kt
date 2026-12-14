package com.aistudio.atlas

import com.aistudio.atlas.data.provider.AnthropicClient
import com.aistudio.atlas.data.provider.GeminiClient
import com.aistudio.atlas.data.provider.OpenAiCompatClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderParseTest {

    @Test
    fun openAiStreamTextDelta() {
        val delta = OpenAiCompatClient.parseStreamData("""{"choices":[{"delta":{"content":"Hel"}}]}""")
        assertEquals("Hel", delta?.textDelta)
        assertTrue(delta?.toolCalls.isNullOrEmpty())
        assertNull(OpenAiCompatClient.parseStreamData("[DONE]"))
    }

    @Test
    fun openAiStreamToolCallFragments() {
        val first = OpenAiCompatClient.parseStreamData(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"fs_list","arguments":"{\"pa"}}]}}]}"""
        )
        assertEquals("call_1", first?.toolCalls?.firstOrNull()?.id)
        assertEquals("fs_list", first?.toolCalls?.firstOrNull()?.name)
        assertEquals("{\"pa", first?.toolCalls?.firstOrNull()?.argumentsDelta)
        val second = OpenAiCompatClient.parseStreamData(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"th\":\".\"}"}}]}}]}"""
        )
        assertEquals("th\":\".\"}", second?.toolCalls?.firstOrNull()?.argumentsDelta)
    }

    @Test
    fun anthropicStreamEvents() {
        val start = AnthropicClient.parseStreamEvent(
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_9","name":"web_search","input":{}}}"""
        )
        assertEquals("toolu_9", start?.toolCalls?.firstOrNull()?.id)
        assertEquals("web_search", start?.toolCalls?.firstOrNull()?.name)
        val args = AnthropicClient.parseStreamEvent(
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"query\":\"news\"}"}}"""
        )
        assertEquals("{\"query\":\"news\"}", args?.toolCalls?.firstOrNull()?.argumentsDelta)
        val text = AnthropicClient.parseStreamEvent(
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hi"}}"""
        )
        assertEquals("hi", text?.textDelta)
    }

    @Test
    fun geminiStreamChunks() {
        val (first, nextIndex) = GeminiClient.parseStreamData(
            """{"candidates":[{"content":{"parts":[{"text":"Hel"}]}}]}""", 0
        )
        assertEquals("Hel", first?.textDelta)
        assertEquals(0, nextIndex)
        val (second, afterIndex) = GeminiClient.parseStreamData(
            """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"time_now","args":{"zone":"Asia/Bangkok"}}}]}}]}""", nextIndex
        )
        assertEquals(1, afterIndex)
        assertEquals("time_now", second?.toolCalls?.firstOrNull()?.name)
        assertEquals(0, second?.toolCalls?.firstOrNull()?.index)
        assertTrue(second?.toolCalls?.firstOrNull()?.argumentsDelta?.contains("Asia/Bangkok") == true)
    }

    @Test
    fun modelListsParse() {
        assertEquals(listOf("a-model", "b-model"), OpenAiCompatClient.parseModelList("""{"data":[{"id":"b-model"},{"id":"a-model"}]}"""))
        assertEquals(listOf("claude-x"), AnthropicClient.parseModelList("""{"data":[{"id":"claude-x"}]}"""))
        assertEquals(listOf("gemini-2.5-flash"), GeminiClient.parseModelList("""{"models":[{"name":"models/gemini-2.5-flash"}]}"""))
    }
}