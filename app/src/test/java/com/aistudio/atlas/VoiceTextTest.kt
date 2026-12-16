package com.aistudio.atlas

import com.aistudio.atlas.data.voice.chunkForSpeech
import com.aistudio.atlas.data.voice.isLikelyEcho
import com.aistudio.atlas.data.voice.lastSentenceEnd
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

    @Test
    fun echoDetection() {
        assertTrue(isLikelyEcho("เปิดไฟล์ให้หน่อย", "กำลังเปิดไฟล์ให้หน่อยครับ"))
        assertTrue(isLikelyEcho("the cat sits on the mat", "Well, the cat sits on the mat today."))
        assertTrue(!isLikelyEcho("หยุดก่อน เปลี่ยนไปเปิดยูทูบ", "กำลังเปิดไฟล์เอกสารให้ครับ"))
        assertTrue(!isLikelyEcho("ok", "ok fine then"))
    }

    @Test
    fun lastSentenceEndFindsBoundary() {
        assertEquals(5, lastSentenceEnd("hello. world"))
        assertEquals(-1, lastSentenceEnd("hello world"))
        assertEquals(3, lastSentenceEnd("hi?\nnext"))
    }
}