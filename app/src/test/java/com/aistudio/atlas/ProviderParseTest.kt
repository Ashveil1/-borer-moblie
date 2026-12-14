package com.aistudio.atlas

import com.aistudio.atlas.data.provider.AnthropicClient
import com.aistudio.atlas.data.provider.GeminiClient
import com.aistudio.atlas.data.provider.OpenAiCompatClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderParseTest {

    @Test
    fun openAiParsesTextAndToolCalls() {
        val body = """
            {"choices":[{"message":{"content":"hello","tool_calls":[
              {"id":"call_1","type":"function","function":{"name":"fs_list","arguments":"{\"path\":\".\"}"}}
            ]}}]}
        """.trimIndent()
        val turn = OpenAiCompatClient.parseResponse(body)
        assertEquals("hello", turn.text)
        assertEquals(1, turn.toolCalls.size)
        assertEquals("call_1", turn.toolCalls[0].id)
        assertEquals("fs_list", turn.toolCalls[0].name)
        assertTrue(turn.toolCalls[0].arguments.contains("."))
    }

    @Test
    fun anthropicParsesTextAndToolUse() {
        val body = """
            {"content":[
              {"type":"text","text":"hi "},
              {"type":"tool_use","id":"toolu_1","name":"web_search","input":{"query":"news","limit":3}}
            ]}
        """.trimIndent()
        val turn = AnthropicClient.parseResponse(body)
        assertEquals("hi", turn.text)
        assertEquals(1, turn.toolCalls.size)
        assertEquals("toolu_1", turn.toolCalls[0].id)
        assertEquals("web_search", turn.toolCalls[0].name)
        assertTrue(turn.toolCalls[0].arguments.contains("news"))
    }

    @Test
    fun geminiParsesTextAndFunctionCall() {
        val body = """
            {"candidates":[{"content":{"parts":[
              {"text":"done"},
              {"functionCall":{"name":"time_now","args":{"zone":"Asia/Bangkok"}}}
            ]}}]}
        """.trimIndent()
        val turn = GeminiClient.parseResponse(body)
        assertEquals("done", turn.text)
        assertEquals(1, turn.toolCalls.size)
        assertEquals("time_now", turn.toolCalls[0].name)
        assertTrue(turn.toolCalls[0].arguments.contains("Asia/Bangkok"))
    }

    @Test
    fun modelListsParse() {
        assertEquals(listOf("a-model", "b-model"), OpenAiCompatClient.parseModelList("""{"data":[{"id":"b-model"},{"id":"a-model"}]}"""))
        assertEquals(listOf("claude-x"), AnthropicClient.parseModelList("""{"data":[{"id":"claude-x"}]}"""))
        assertEquals(listOf("gemini-2.5-flash"), GeminiClient.parseModelList("""{"models":[{"name":"models/gemini-2.5-flash"}]}"""))
    }
}