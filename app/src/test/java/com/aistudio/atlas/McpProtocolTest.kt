package com.aistudio.atlas

import com.aistudio.atlas.data.mcp.McpStdioClient
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpProtocolTest {
    @Test
    fun buildRequestAndEncode() {
        val params = buildJsonObject { put("query", kotlinx.serialization.json.JsonPrimitive("news")) }
        val line = McpStdioClient.encode(McpStdioClient.buildRequest(7, "tools/call", params))
        assertFalse(line.contains("\n"))
        assertTrue(line.contains("\"method\":\"tools/call\""))
        assertTrue(McpStdioClient.matchesId("""{"jsonrpc":"2.0","id":7,"result":{}}""", 7))
        assertFalse(McpStdioClient.matchesId("""{"jsonrpc":"2.0","id":8,"result":{}}""", 7))
    }

    @Test
    fun extractToolText() {
        val body = """{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"RESULT-ONE"},{"type":"text","text":"RESULT-TWO"}],"isError":false}}"""
        assertEquals("RESULT-ONE\nRESULT-TWO", McpStdioClient.extractToolText(body))
        assertFalse(McpStdioClient.toolIsError(body))
    }

    @Test
    fun toolErrorFlag() {
        val body = """{"jsonrpc":"2.0","id":4,"result":{"content":[{"type":"text","text":"boom"}],"isError":true}}"""
        assertTrue(McpStdioClient.toolIsError(body))
        assertEquals("boom", McpStdioClient.extractToolText(body))
    }
}