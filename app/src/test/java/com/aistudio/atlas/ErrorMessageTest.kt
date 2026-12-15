package com.aistudio.atlas

import com.aistudio.atlas.domain.agent.friendlyErrorMessage
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorMessageTest {
    @Test
    fun dnsFailureThai() {
        val text = friendlyErrorMessage(
            "OpenAI-compatible (OpenRouter) stream request failed: UnknownHostException: Unable to resolve host \"openrouter.ai\"",
            thai = true
        )
        assertTrue(text.contains("DNS"))
        assertTrue(text.contains("UnknownHostException") || text.contains("openrouter.ai"))
    }

    @Test
    fun dnsFailureEnglish() {
        val text = friendlyErrorMessage("request failed after 3 attempts: UnknownHostException: Unable to resolve host", thai = false)
        assertTrue(text.contains("DNS"))
        assertTrue(text.lowercase().contains("check"))
    }

    @Test
    fun authFailure() {
        val text = friendlyErrorMessage("OpenAI-compatible HTTP 401: bad key", thai = false)
        assertTrue(text.lowercase().contains("api key"))
    }
}