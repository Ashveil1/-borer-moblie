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

fun lastSentenceEnd(text: String): Int {
    var result = -1
    text.forEachIndexed { index, ch ->
        if (ch == '.' || ch == '!' || ch == '?' || ch == '\n' || ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F') result = index
    }
    return result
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
    val inner = trimmed.trim('[', ']', '(', ')', ' ').uppercase()
    return inner in setOf("BLANK_AUDIO", "INAUDIBLE", "SILENCE", "NO SPEECH", "EMPTY_AUDIO", "AUDIO")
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
