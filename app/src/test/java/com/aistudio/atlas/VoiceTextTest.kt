package com.aistudio.atlas

import com.aistudio.atlas.data.voice.chunkForSpeech
import com.aistudio.atlas.data.voice.isBlankAudioHallucination
import com.aistudio.atlas.data.voice.isLikelyEcho
import com.aistudio.atlas.data.voice.lastSentenceEnd
import com.aistudio.atlas.data.voice.nextSpeechHeardMs
import com.aistudio.atlas.data.voice.buildWavHeader
import com.aistudio.atlas.data.voice.detectTtsLanguage
import com.aistudio.atlas.data.voice.pcm16BytesToShorts
import com.aistudio.atlas.data.voice.speechChunkCut
import com.aistudio.atlas.data.voice.stripMarkdownForSpeech
import com.aistudio.atlas.data.voice.trimSpeechPcm
import org.junit.Assert.assertArrayEquals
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
    fun blankAudioHallucinationsDetected() {
        org.junit.Assert.assertTrue(isBlankAudioHallucination("[BLANK_AUDIO]"))
        org.junit.Assert.assertTrue(isBlankAudioHallucination("(inaudible)"))
        org.junit.Assert.assertTrue(isBlankAudioHallucination("(thunder rumbling)"))
        org.junit.Assert.assertTrue(isBlankAudioHallucination("[Music]"))
        org.junit.Assert.assertTrue(isBlankAudioHallucination("  "))
        org.junit.Assert.assertTrue(!isBlankAudioHallucination("สวัสดีครับ"))
        org.junit.Assert.assertTrue(!isBlankAudioHallucination("open YouTube please"))
        org.junit.Assert.assertTrue(isBlankAudioHallucination("แบบนี้แบบนี้ แบบนี้ แบบนี้ แบบนี้ แบบนี้ แบบนี้"))
        org.junit.Assert.assertTrue(isBlankAudioHallucination("Thank you. Thank you. Thank you."))
        org.junit.Assert.assertTrue(!isBlankAudioHallucination("ช่วยเปิดไฟล์ให้หน่อยแล้วส่งให้เพื่อนด้วยนะครับ"))
    }

    @Test
    fun echoDetection() {
        assertTrue(isLikelyEcho("เปิดไฟล์ให้หน่อย", "กำลังเปิดไฟล์ให้หน่อยครับ"))
        assertTrue(isLikelyEcho("the cat sits on the mat", "Well, the cat sits on the mat today."))
        assertTrue(!isLikelyEcho("หยุดก่อน เปลี่ยนไปเปิดยูทูบ", "กำลังเปิดไฟล์เอกสารให้ครับ"))
        assertTrue(!isLikelyEcho("ok", "ok fine then"))
    }

    @Test
    fun wavHeaderIsWellFormed() {
        val header = buildWavHeader(3200, 16000)
        assertEquals(44, header.size)
        assertEquals("RIFF", header.copyOfRange(0, 4).decodeToString())
        assertEquals("WAVE", header.copyOfRange(8, 12).decodeToString())
        assertEquals("data", header.copyOfRange(36, 40).decodeToString())
        val dataSize = (0..3).fold(0) { acc, i -> acc or ((header[40 + i].toInt() and 0xff) shl (8 * i)) }
        assertEquals(3200, dataSize)
        val sampleRate = (0..3).fold(0) { acc, i -> acc or ((header[24 + i].toInt() and 0xff) shl (8 * i)) }
        assertEquals(16000, sampleRate)
    }

    @Test
    fun detectsTtsLanguage() {
        assertEquals("th", detectTtsLanguage("สวัสดีครับ"))
        assertEquals("en", detectTtsLanguage("hello there"))
        assertEquals("th", detectTtsLanguage("ok ดีเลย"))
    }

    @Test
    fun pcm16BytesToShortsIsLittleEndian() {
        val bytes = byteArrayOf(0x00, 0x00, 0xFF.toByte(), 0x7F, 0x00, 0x80.toByte(), 0x01)
        assertArrayEquals(shortArrayOf(0, 32767, -32768), pcm16BytesToShorts(bytes))
    }

    @Test
    fun isolatedNoiseBurstsDoNotAccumulateAsSpeech() {
        var heard = nextSpeechHeardMs(0, 0.035, 0, 100, 0.02, 600, 500)
        assertEquals(100, heard)
        heard = nextSpeechHeardMs(heard, 0.004, 700, 100, 0.02, 600, 500)
        assertEquals(0, heard)
        heard = nextSpeechHeardMs(0, 0.03, 0, 100, 0.02, 600, 500)
        repeat(4) {
            heard = nextSpeechHeardMs(heard, 0.03, 0, 100, 0.02, 600, 500)
        }
        assertEquals(500, heard)
        assertEquals(500, nextSpeechHeardMs(500, 0.004, 700, 100, 0.02, 600, 500))
    }

    @Test
    fun lastSentenceEndFindsBoundary() {
        assertEquals(5, lastSentenceEnd("hello. world"))
        assertEquals(-1, lastSentenceEnd("hello world"))
        assertEquals(3, lastSentenceEnd("hi?\nnext"))
        assertEquals(-1, lastSentenceEnd("price 1.5mm today"))
        assertEquals(-1, lastSentenceEnd("price 1."))
        assertEquals(8, lastSentenceEnd("cost 1.5. next"))
    }

    @Test
    fun speechChunkCutStreamsEarlyClauses() {
        assertEquals(2, speechChunkCut("Hi. next"))
        assertEquals(-1, speechChunkCut("hello"))
        val clause = speechChunkCut("Hello there, this is a test")
        assertTrue(clause in 10..26)
        val thai = "ก".repeat(100)
        assertEquals(89, speechChunkCut(thai))
        assertTrue(speechChunkCut("word ".repeat(6)) >= 0)
        assertEquals(-1, speechChunkCut("Hello there, this is a test", firstChunk = false))
        val spaced = "a".repeat(30) + " " + "b".repeat(30)
        assertEquals(30, speechChunkCut(spaced, firstChunk = false))
    }

    @Test
    fun trimSpeechPcmKeepsSpeechAndSlimPadding() {
        val raw = ByteArray(16000 * 2 * 3) { it.toByte() }
        val trimmed = trimSpeechPcm(raw, 32000, 64000, 16000)
        assertArrayEquals(raw.copyOfRange(27200, 75200), trimmed)
        assertEquals(raw.size, trimSpeechPcm(raw, -1, 0, 16000).size)
    }
}