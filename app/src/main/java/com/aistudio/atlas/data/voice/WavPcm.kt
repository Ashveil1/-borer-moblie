package com.aistudio.atlas.data.voice

class PcmAudio(val samples: FloatArray, val sampleRate: Int)

fun parseWavPcm(bytes: ByteArray): PcmAudio? {
    if (bytes.size < 44) return null
    if (ascii(bytes, 0) != "RIFF" || ascii(bytes, 8) != "WAVE") return null
    var offset = 12
    var format = 0
    var channels = 0
    var sampleRate = 0
    var bits = 0
    var dataStart = -1
    var dataSize = 0
    while (offset + 8 <= bytes.size) {
        val id = ascii(bytes, offset)
        val size = readIntLe(bytes, offset + 4)
        val body = offset + 8
        if (id == "fmt ") {
            if (size < 16 || body + 16 > bytes.size) return null
            format = readShortLe(bytes, body)
            channels = readShortLe(bytes, body + 2)
            sampleRate = readIntLe(bytes, body + 4)
            bits = readShortLe(bytes, body + 14)
        } else if (id == "data") {
            dataStart = body
            dataSize = if (size < 0 || body + size > bytes.size) bytes.size - body else size
            break
        }
        val next = body + size + (size and 1)
        if (next <= offset) break
        offset = next
    }
    if (format != 1 || channels != 1 || sampleRate !in 8000..96000 || bits != 16 || dataStart < 0) {
        return null
    }
    val count = dataSize / 2
    val samples = FloatArray(count) { index ->
        val raw = readShortLe(bytes, dataStart + index * 2)
        val signed = if (raw >= 32768) raw - 65536 else raw
        signed / 32768f
    }
    return PcmAudio(samples, sampleRate)
}

private fun ascii(bytes: ByteArray, offset: Int): String {
    if (offset < 0 || offset + 4 > bytes.size) return ""
    return String(bytes, offset, 4, Charsets.US_ASCII)
}

private fun readShortLe(bytes: ByteArray, offset: Int): Int {
    val lo = bytes[offset].toInt() and 0xff
    val hi = bytes[offset + 1].toInt() and 0xff
    return (hi shl 8) or lo
}

private fun readIntLe(bytes: ByteArray, offset: Int): Int {
    var value = 0
    for (i in 0..3) {
        value = value or ((bytes[offset + i].toInt() and 0xff) shl (8 * i))
    }
    return value
}
