package com.aistudio.atlas.data.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

fun playPcmClip(
    samples: FloatArray,
    sampleRate: Int,
    chars: Int,
    tag: String,
    log: (String) -> Unit,
    isStale: () -> Boolean,
    attach: (AudioTrack) -> Boolean,
    detach: (AudioTrack) -> Unit
): Boolean {
    if (samples.isEmpty()) return true
    val rate = sampleRate.coerceAtLeast(8000)
    val minBuffer = AudioTrack.getMinBufferSize(
        rate,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_FLOAT
    )
    val bufferBytes = maxOf(minBuffer * 2, 16 * 1024)
    val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    val format = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
        .setSampleRate(rate)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()
    val track = try {
        AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    } catch (t: Throwable) {
        log(tag + " track create failed: " + t.javaClass.simpleName + ": " + t.message)
        return false
    }
    val started = System.currentTimeMillis()
    if (!attach(track)) {
        runCatching { track.release() }
        return false
    }
    var completed = false
    try {
        track.play()
        var offset = 0
        var aborted = false
        while (offset < samples.size) {
            val count = minOf(2048, samples.size - offset)
            val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) {
                log(tag + " play write failed chars=" + chars + " offset=" + offset + " result=" + written)
                aborted = true
                break
            }
            offset += written
            if (isStale()) {
                aborted = true
                break
            }
        }
        if (!aborted) {
            val deadline = System.currentTimeMillis() + 120_000L
            while (System.currentTimeMillis() < deadline) {
                if (isStale()) break
                if (track.playbackHeadPosition >= samples.size) {
                    completed = true
                    break
                }
                try {
                    Thread.sleep(20)
                } catch (_: InterruptedException) {
                    break
                }
            }
            if (completed) {
                try {
                    Thread.sleep(60)
                } catch (_: InterruptedException) {
                }
            }
        }
        log(
            tag + " play chars=" + chars + " samples=" + samples.size +
                " completed=" + completed + " aborted=" + aborted +
                " ms=" + (System.currentTimeMillis() - started)
        )
    } catch (t: Throwable) {
        log(tag + " playback failed: " + t.javaClass.simpleName + ": " + t.message)
    } finally {
        try {
            track.pause()
            track.flush()
            track.stop()
        } catch (_: Exception) {
        }
        runCatching { track.release() }
        detach(track)
    }
    return completed && !isStale()
}
