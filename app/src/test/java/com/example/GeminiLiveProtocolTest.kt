package com.example

import com.example.data.ApiKind
import com.example.data.ProviderProfile
import com.example.provider.GeminiLiveEvent
import com.example.provider.GeminiLiveProtocol
import com.example.provider.LiveFunctionResponse
import com.example.provider.ToolDef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GeminiLiveProtocolTest {

    @Test
    fun buildWebSocketUrl_normalizesHttpHttpsAndCustomWs() {
        val httpsProfile = ProviderProfile(
            id = "live1",
            name = "Gemini Live",
            baseUrl = "https://generativelanguage.googleapis.com",
            model = "gemini-3.8-live",
            apiKey = "AIzaTest+Key",
            api = ApiKind.GEMINI_LIVE
        )
        val wsUrl = GeminiLiveProtocol.buildWebSocketUrl(httpsProfile)
        assertTrue(wsUrl.startsWith("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"))
        assertTrue(wsUrl.contains("key=AIzaTest%2BKey"))

        val customWsProfile = httpsProfile.copy(
            baseUrl = "ws://127.0.0.1:8080/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            apiKey = "k1"
        )
        assertEquals(
            "ws://127.0.0.1:8080/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=k1",
            GeminiLiveProtocol.buildWebSocketUrl(customWsProfile)
        )
    }

    @Test
    fun buildSetupMessage_enforcesAudioTranscriptionAndConditionalThinkingLevel() {
        val standardProfile = ProviderProfile(
            id = "live-std",
            name = "Gemini Live",
            baseUrl = GeminiLiveProtocol.DEFAULT_BASE_URL,
            model = "gemini-3.8-live",
            apiKey = "k-test",
            api = ApiKind.GEMINI_LIVE,
            voiceName = "Aoede",
            reasoningEffort = "high" // Must be omitted for gemini-3.8-live!
        )
        val zeroArgTool = ToolDef(
            name = "status",
            description = "Get status",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", JsonObject(emptyMap()))
            }
        )
        val argTool = ToolDef(
            name = "read_file",
            description = "Read a file",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("path", buildJsonObject {
                        put("type", "string")
                        put("description", "File path")
                    })
                })
                put("required", buildJsonArray { add(JsonPrimitive("path")) })
            }
        )

        val setupStd = GeminiLiveProtocol.buildSetupMessage(
            profile = standardProfile,
            systemInstruction = "Be helpful",
            tools = listOf(zeroArgTool, argTool),
            enableInputTranscription = true
        )["setup"]!!.jsonObject

        assertEquals("models/gemini-3.8-live", setupStd["model"]!!.jsonPrimitive.content)
        val genCfgStd = setupStd["generationConfig"]!!.jsonObject
        assertEquals(listOf("AUDIO"), genCfgStd["responseModalities"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(
            "Aoede",
            genCfgStd["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content
        )
        assertNull("gemini-3.8-live must omit thinkingConfig", genCfgStd["thinkingConfig"])
        assertNotNull(setupStd["outputAudioTranscription"])
        assertNotNull(setupStd["inputAudioTranscription"])

        val decls = setupStd["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals(2, decls.size)
        assertNull("Zero-arg tool must omit empty parameters", decls[0].jsonObject["parameters"])
        val readParams = decls[1].jsonObject["parameters"]!!.jsonObject
        assertEquals("OBJECT", readParams["type"]!!.jsonPrimitive.content)
        assertEquals(
            "STRING",
            readParams["properties"]!!.jsonObject["path"]!!.jsonObject["type"]!!.jsonPrimitive.content
        )

        // Extended thinking model MUST include thinkingConfig when reasoningEffort is low/medium/high
        val thinkingProfile = standardProfile.copy(
            model = "gemini-3.8-live-extended-thinking",
            reasoningEffort = "medium"
        )
        val setupThink = GeminiLiveProtocol.buildSetupMessage(
            profile = thinkingProfile,
            systemInstruction = "",
            tools = emptyList(),
            enableInputTranscription = true
        )["setup"]!!.jsonObject
        val thinkingCfg = setupThink["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject
        assertEquals("medium", thinkingCfg["thinkingLevel"]!!.jsonPrimitive.content)
        assertEquals(true, thinkingCfg["includeThoughts"]!!.jsonPrimitive.booleanOrNull)
    }

    @Test
    fun realtimeAndClientMessages_encodePayloadsCorrectly() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val audioMsg = GeminiLiveProtocol.buildRealtimeAudioMessage(pcm)
        val audioObj = audioMsg["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audioObj["mimeType"]!!.jsonPrimitive.content)
        assertArrayEquals(pcm, Base64.getDecoder().decode(audioObj["data"]!!.jsonPrimitive.content))

        val endMsg = GeminiLiveProtocol.buildRealtimeAudioStreamEndMessage()
        assertEquals(true, endMsg["realtimeInput"]!!.jsonObject["audioStreamEnd"]!!.jsonPrimitive.booleanOrNull)

        val jpeg = byteArrayOf(-1, -40, -1, -39)
        val videoMsg = GeminiLiveProtocol.buildRealtimeVideoFrameMessage(jpeg)
        val videoObj = videoMsg["realtimeInput"]!!.jsonObject["video"]!!.jsonObject
        assertEquals("image/jpeg", videoObj["mimeType"]!!.jsonPrimitive.content)
        assertArrayEquals(jpeg, Base64.getDecoder().decode(videoObj["data"]!!.jsonPrimitive.content))

        val toolResp = GeminiLiveProtocol.buildToolResponseMessage(
            listOf(
                LiveFunctionResponse(id = "c1", name = "notes", output = "saved", isError = false),
                LiveFunctionResponse(id = "c2", name = "shell", output = "denied", isError = true)
            )
        )["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray
        assertEquals("saved", toolResp[0].jsonObject["response"]!!.jsonObject["output"]!!.jsonPrimitive.content)
        assertEquals("denied", toolResp[1].jsonObject["response"]!!.jsonObject["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun parseServerEvents_handlesAllLiveServerMessages() {
        val b64Audio = Base64.getEncoder().encodeToString(byteArrayOf(10, 20, 30))

        assertEquals(
            listOf(GeminiLiveEvent.SetupComplete),
            GeminiLiveProtocol.parseServerEvents("""{"setupComplete":{}}""")
        )

        val turnEvents = GeminiLiveProtocol.parseServerEvents(
            """
            {
              "serverContent": {
                "interrupted": true,
                "inputTranscription": {"text": "hello gemini", "finished": true},
                "outputTranscription": {"text": "Hi there!", "finished": false},
                "modelTurn": {
                  "parts": [
                    {"text": "thinking step", "thought": true},
                    {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$b64Audio"}}
                  ]
                },
                "turnComplete": true
              },
              "usageMetadata": {
                "promptTokenCount": 120,
                "responseTokenCount": 45,
                "cachedContentTokenCount": 10,
                "totalTokenCount": 165
              }
            }
            """.trimIndent()
        )

        assertTrue(turnEvents.any { it is GeminiLiveEvent.Interrupted })
        assertTrue(turnEvents.any { it is GeminiLiveEvent.InputTranscript && it.text == "hello gemini" && it.finished })
        assertTrue(turnEvents.any { it is GeminiLiveEvent.OutputTranscript && it.text == "Hi there!" && !it.finished })
        assertTrue(turnEvents.any { it is GeminiLiveEvent.ModelText && it.isThought && it.text == "thinking step" })
        val audioEv = turnEvents.filterIsInstance<GeminiLiveEvent.AudioOutput>().single()
        assertArrayEquals(byteArrayOf(10, 20, 30), audioEv.pcmBytes)
        assertTrue(turnEvents.any { it is GeminiLiveEvent.TurnComplete })
        val usageEv = turnEvents.filterIsInstance<GeminiLiveEvent.UsageUpdate>().single()
        assertEquals(165, usageEv.usage.totalTokens)

        val toolEvents = GeminiLiveProtocol.parseServerEvents(
            """
            {
              "toolCall": {
                "functionCalls": [
                  {"id": "fc_1", "name": "notes", "args": {"action": "list"}}
                ]
              },
              "toolCallCancellation": {"ids": ["fc_old"]},
              "goAway": {"timeLeft": "30s"}
            }
            """.trimIndent()
        )
        val calls = toolEvents.filterIsInstance<GeminiLiveEvent.ToolCalls>().single().calls
        assertEquals(1, calls.size)
        assertEquals("fc_1", calls[0].id)
        assertEquals("notes", calls[0].name)
        assertTrue(calls[0].arguments.contains("list"))
        assertEquals(
            listOf("fc_old"),
            toolEvents.filterIsInstance<GeminiLiveEvent.ToolCallsCancelled>().single().ids
        )
        assertEquals(
            "30s",
            toolEvents.filterIsInstance<GeminiLiveEvent.GoAway>().single().timeLeft
        )

        val errEvents = GeminiLiveProtocol.parseServerEvents("""{"error": {"message": "Quota exceeded"}}""")
        assertEquals(1, errEvents.size)
        assertEquals("Quota exceeded", (errEvents[0] as GeminiLiveEvent.ServerError).message)
    }
}
