package com.aistudio.atlas.data.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sqrt

fun buildWavHeader(dataSize: Int, sampleRate: Int = 16000): ByteArray {
    val out = ByteArrayOutputStream()
    fun le16(value: Int) {
        out.write(value and 0xff)
        out.write((value shr 8) and 0xff)
    }
    fun le32(value: Int) {
        for (shift in 0..3) out.write((value shr (8 * shift)) and 0xff)
    }
    out.write("RIFF".toByteArray(Charsets.US_ASCII))
    le32(36 + dataSize)
    out.write("WAVE".toByteArray(Charsets.US_ASCII))
    out.write("fmt ".toByteArray(Charsets.US_ASCII))
    le32(16)
    le16(1)
    le16(1)
    le32(sampleRate)
    le32(sampleRate * 2)
    le16(2)
    le16(16)
    out.write("data".toByteArray(Charsets.US_ASCII))
    le32(dataSize)
    return out.toByteArray()
}

fun pcm16BytesToShorts(bytes: ByteArray): ShortArray {
    val count = bytes.size / 2
    val out = ShortArray(count)
    for (i in 0 until count) {
        val lo = bytes[i * 2].toInt() and 0xff
        val hi = bytes[i * 2 + 1].toInt()
        out[i] = ((hi shl 8) or lo).toShort()
    }
    return out
}

class VadRecorder(
    private val context: Context,
    private val onLevel: (Float) -> Unit,
    private val onSpeechEnd: (File, ShortArray) -> Unit,
    private val onError: (String) -> Unit
) {
    @Volatile private var running = false
    @Volatile private var cancelled = false
    private var thread: Thread? = null
    private val pcm = ByteArrayOutputStream()

    fun start(file: File) {
        if (running) return
        cancelled = false
        synchronized(pcm) { pcm.reset() }
        running = true
        thread = Thread { runLoop(file) }.apply {
            isDaemon = true
            start()
        }
    }

    fun cancel() {
        cancelled = true
        running = false
    }

    private fun runLoop(file: File) {
        var recorder: AudioRecord? = null
        try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                if (!cancelled) onError("microphone permission not granted")
                return
            }
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                (minBuffer * 2).coerceAtLeast(CHUNK_SAMPLES * 2)
            )
            recorder = audioRecord
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                if (!cancelled) onError("audio recorder not initialized")
                return
            }
            audioRecord.startRecording()
            val buffer = ShortArray(CHUNK_SAMPLES)
            var heardMs = 0L
            var firstSpeechByte = -1
            var lastSpeechByte = 0
            var startedAt = System.currentTimeMillis()
            var lastSpeechAt = startedAt
            while (running) {
                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read <= 0) continue
                val frameStart = synchronized(pcm) {
                    val offset = pcm.size()
                    for (i in 0 until read) {
                        pcm.write(buffer[i].toInt() and 0xff)
                        pcm.write((buffer[i].toInt() shr 8) and 0xff)
                    }
                    offset
                }
                var sumSq = 0.0
                for (i in 0 until read) {
                    val value = buffer[i] / 32768.0
                    sumSq += value * value
                }
                val rms = sqrt(sumSq / read)
                onLevel((rms * 3).toFloat().coerceIn(0f, 1f))
                val now = System.currentTimeMillis()
                val frameMs = read * 1000L / SAMPLE_RATE
                heardMs = nextSpeechHeardMs(
                    currentMs = heardMs,
                    rms = rms,
                    msSinceSpeech = now - lastSpeechAt,
                    frameMs = frameMs,
                    threshold = SPEECH_RMS_THRESHOLD,
                    resetAfterMs = SPEECH_RESET_MS,
                    minSpeechMs = MIN_SPEECH_MS
                )
                if (rms > SPEECH_RMS_THRESHOLD) {
                    if (firstSpeechByte < 0) firstSpeechByte = frameStart
                    lastSpeechByte = frameStart + read * 2
                    lastSpeechAt = now
                } else if (heardMs == 0L) {
                    firstSpeechByte = -1
                    lastSpeechByte = 0
                }
                if (heardMs >= MIN_SPEECH_MS && now - lastSpeechAt > SILENCE_END_MS) break
                if (now - startedAt > MAX_RECORD_MS) {
                    if (heardMs >= MIN_SPEECH_MS) break
                    // Idle timeout: drop buffered noise and keep listening on the
                    // same AudioRecord so there is no dead gap between retries.
                    synchronized(pcm) { pcm.reset() }
                    heardMs = 0L
                    firstSpeechByte = -1
                    lastSpeechByte = 0
                    startedAt = now
                    lastSpeechAt = now
                }
            }
            if (!cancelled && heardMs >= MIN_SPEECH_MS) {
                val raw = synchronized(pcm) { pcm.toByteArray() }
                val data = trimSpeechPcm(raw, firstSpeechByte, lastSpeechByte, SAMPLE_RATE)
                file.parentFile?.mkdirs()
                file.writeBytes(buildWavHeader(data.size, SAMPLE_RATE) + data)
                onSpeechEnd(file, pcm16BytesToShorts(data))
            } else if (!cancelled) {
                onError("no speech detected")
            }
        } catch (e: Exception) {
            if (!cancelled) onError(e.message ?: "recording failed")
        } finally {
            running = false
            try {
                recorder?.stop()
            } catch (_: Exception) {
            }
            recorder?.release()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SAMPLES = 1600
        private const val SPEECH_RMS_THRESHOLD = 0.02
        private const val MIN_SPEECH_MS = 500L
        private const val SILENCE_END_MS = 600L
        private const val SPEECH_RESET_MS = 600L
        private const val MAX_RECORD_MS = 30_000L
    }
}
