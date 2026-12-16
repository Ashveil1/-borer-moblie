package com.aistudio.atlas

import com.aistudio.atlas.data.voice.buildWavHeader
import com.aistudio.atlas.data.voice.parseWavPcm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WavPcmTest {
    @Test
    fun parses16BitMonoPcmWav() {
        val pcm = byteArrayOf(
            0x00, 0x00,
            0xFF.toByte(), 0x7F,
            0x00, 0x80.toByte(),
            0x00, 0x40
        )
        val bytes = buildWavHeader(pcm.size, 24000) + pcm
        val parsed = parseWavPcm(bytes)
        assertNotNull(parsed)
        val audio = parsed ?: error("wav did not parse")
        assertEquals(24000, audio.sampleRate)
        assertEquals(4, audio.samples.size)
        assertEquals(0f, audio.samples[0], 0.0001f)
        assertEquals(32767f / 32768f, audio.samples[1], 0.0001f)
        assertEquals(-1f, audio.samples[2], 0.0001f)
        assertEquals(0.5f, audio.samples[3], 0.0001f)
    }

    @Test
    fun rejectsNonPcmOrTruncatedWav() {
        assertNull(parseWavPcm(ByteArray(10)))
        assertNull(parseWavPcm("not a wav".toByteArray()))
        val stereo = buildWavHeader(4, 16000).also { it[22] = 2 }
        assertNull(parseWavPcm(stereo + byteArrayOf(0, 0, 0, 0)))
    }
}
