package com.aistudio.atlas

import com.aistudio.atlas.data.voice.chunkForSpeech
import com.aistudio.atlas.data.voice.stripMarkdownForSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTextTest {
    @Test
    fun stripsMarkdownAndCode() {
        val input = "# Title\n\nThis is **bold** and [a link](https://example.com) plus `code`.\n\n```kotlin\nval x = 1\n```\n\n- item one\n- item two"
        val spoken = stripMarkdownForSpeech(input)
        assertTrue(!spoken.contains("**"))
        assertTrue(!spoken.contains("```"))
        assertTrue(!spoken.contains("val x"))
        assertTrue(spoken.contains("code omitted"))
        assertTrue(spoken.contains("a link"))
        assertTrue(spoken.contains("item one"))
        assertEquals("Title", spoken.lineSequence().first())
    }

    @Test
    fun chunksLongTextWithinLimitAndKeepsContent() {
        val long = "Sentence one is here. " + "word ".repeat(400) + "Final sentence here."
        val chunks = chunkForSpeech(long, 200)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 200 })
        assertEquals(long.trim(), chunks.joinToString(" "))
        assertEquals(listOf("short text"), chunkForSpeech("short text", 600))
    }
}