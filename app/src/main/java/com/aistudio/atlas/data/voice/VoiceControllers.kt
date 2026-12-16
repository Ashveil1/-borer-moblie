package com.aistudio.atlas.data.voice

fun chunkForSpeech(text: String, maxChars: Int = 600): List<String> {
    val limit = maxChars.coerceAtLeast(100)
    val out = mutableListOf<String>()
    var rest = text.trim()
    while (rest.isNotEmpty()) {
        if (rest.length <= limit) {
            out += rest
            break
        }
        val window = rest.substring(0, limit)
        var cut = maxOf(
            window.lastIndexOf('\n'),
            window.lastIndexOf('.'),
            window.lastIndexOf('!'),
            window.lastIndexOf('?'),
            window.lastIndexOf(' ')
        )
        if (cut < limit / 3) cut = limit - 1
        val piece = rest.substring(0, cut + 1).trim()
        if (piece.isNotEmpty()) out += piece
        rest = rest.substring(cut + 1).trim()
    }
    return out
}

fun nextSpeechHeardMs(
    currentMs: Long,
    rms: Double,
    msSinceSpeech: Long,
    frameMs: Long,
    threshold: Double,
    resetAfterMs: Long,
    minSpeechMs: Long
): Long {
    if (rms > threshold) return currentMs + frameMs
    if (currentMs in 1 until minSpeechMs && msSinceSpeech > resetAfterMs) return 0L
    return currentMs
}

fun lastSentenceEnd(text: String): Int {
    var result = -1
    for (index in text.indices) {
        val ch = text[index]
        val boundary = when (ch) {
            '!', '?', '\n', '\u3002', '\uFF01', '\uFF1F' -> true
            '.' -> {
                val prevDigit = index > 0 && text[index - 1].isDigit()
                val nextIndex = index + 1
                val decimalPending = nextIndex >= text.length || text[nextIndex].isDigit()
                !(prevDigit && decimalPending)
            }
            else -> false
        }
        if (boundary) result = index
    }
    return result
}

private const val FIRST_CHUNK_MIN = 20
private const val FIRST_CHUNK_MAX = 90
private const val NEXT_CHUNK_MIN = 48
private const val NEXT_CHUNK_MAX = 120

fun speechChunkCut(window: String, firstChunk: Boolean = true): Int {
    val sentence = lastSentenceEnd(window)
    if (sentence >= 0) return sentence
    val minLen = if (firstChunk) FIRST_CHUNK_MIN else NEXT_CHUNK_MIN
    val maxLen = if (firstChunk) FIRST_CHUNK_MAX else NEXT_CHUNK_MAX
    if (window.length < minLen) return -1
    val limit = minOf(window.length - 1, maxLen - 1)
    for (index in limit downTo minLen / 2) {
        val ch = window[index]
        if (ch == ' ' || ch == '\n' || ch == '\t' || ch == ',' || ch == '\uFF0C' ||
            ch == ';' || ch == ':' || ch == '\u3001'
        ) return index
    }
    return if (window.length >= maxLen) limit else -1
}

fun trimSpeechPcm(
    data: ByteArray,
    firstSpeechByte: Int,
    lastSpeechByte: Int,
    sampleRate: Int = 16000
): ByteArray {
    if (firstSpeechByte < 0 || lastSpeechByte <= firstSpeechByte) return data
    val leadBytes = sampleRate * 2 * 150 / 1000
    val tailBytes = sampleRate * 2 * 350 / 1000
    val start = (firstSpeechByte - leadBytes).coerceAtLeast(0) and 1.inv()
    val end = (lastSpeechByte + tailBytes).coerceAtMost(data.size) and 1.inv()
    if (end <= start) return data
    return data.copyOfRange(start, end)
}

fun isLikelyEcho(heard: String, spoken: String): Boolean {
    val h = normalizeForEcho(heard)
    val s = normalizeForEcho(spoken)
    if (h.length < 4 || s.isEmpty()) return false
    if (s.contains(h)) return true
    val words = heard.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
    if (words.size < 3) return false
    val spokenWords = spoken.lowercase()
    var hits = 0
    for (word in words) {
        if (spokenWords.contains(word)) hits++
    }
    return hits * 10 >= words.size * 7
}

private fun normalizeForEcho(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }

fun isBlankAudioHallucination(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return true
    val bracketOnly =
        (trimmed.startsWith("(") && trimmed.endsWith(")")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]"))
    if (bracketOnly) return true
    val inner = trimmed.trim('[', ']', '(', ')', ' ').uppercase()
    if (inner in setOf(
        "BLANK_AUDIO", "INAUDIBLE", "SILENCE", "NO SPEECH", "EMPTY_AUDIO", "AUDIO",
        "THANK YOU FOR WATCHING", "THANKS FOR WATCHING", "PLEASE SUBSCRIBE"
    )) return true
    // Whisper often loops one short phrase when fed silence or noise.
    val words = Regex("[\\p{L}\\p{M}\\p{N}]+").findAll(trimmed.lowercase()).map { it.value }.toList()
    if (words.size >= 5) {
        val counts = words.groupingBy { it }.eachCount()
        val most = counts.values.maxOrNull() ?: 0
        if (counts.size <= 2) return true
        if (most >= 5 && most * 10 >= words.size * 7) return true
    }
    return false
}

fun stripMarkdownForSpeech(text: String): String {
    val fence = "\u0060\u0060\u0060"
    var out = text
    out = out.replace(Regex(fence + "[\\s\\S]*?(" + fence + "|$)"), " (code omitted) ")
    out = out.replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
    out = out.replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
    out = out.replace(Regex("https?://\\S+"), "link")
    out = out.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
    out = out.replace(Regex("(?m)^\\s*>\\s?"), "")
    out = out.replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
    out = out.replace(Regex("(?m)^\\s*\\d+[.)]\\s+"), "")
    out = out.replace(Regex("^\\s*[-*_]{3,}\\s*$", RegexOption.MULTILINE), " ")
    out = Regex("[*_\u0060~|]").replace(out, "")
    out = out.replace("|", " ")
    out = out.replace(Regex("[ \\t]+"), " ")
    out = out.replace(Regex("\\n{3,}"), "\\n\\n")
    return out.trim()
}
