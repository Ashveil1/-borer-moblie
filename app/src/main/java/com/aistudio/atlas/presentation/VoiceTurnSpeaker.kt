package com.aistudio.atlas.presentation

import com.aistudio.atlas.data.voice.VoiceSpeaker
import com.aistudio.atlas.data.voice.lastSentenceEnd
import com.aistudio.atlas.data.voice.stripMarkdownForSpeech

class VoiceTurnSpeaker(
    private val speakerProvider: () -> VoiceSpeaker?,
    private val onSpeaking: () -> Unit,
    private val onPieceQueued: () -> Unit,
    private val onSpeechDrained: () -> Unit
) {
    private var expectingDone = false
    private var turnFinished = false
    private var ttsStarted = false
    private var spokenUpTo = 0
    private var spokenCharsTotal = 0
    private var muted = false
    private val maxSpokenChars = 1800

    fun beginTurn() {
        muted = false
        turnFinished = false
        ttsStarted = false
        spokenUpTo = 0
        spokenCharsTotal = 0
        expectingDone = true
    }

    fun onToolStart() {
        spokenUpTo = 0
    }

    fun onAssistantTurnEnded(full: String) {
        flushRemaining(full)
        spokenUpTo = 0
    }

    fun onStreamDelta(fullText: String) {
        if (muted) return
        if (fullText.length < spokenUpTo) spokenUpTo = 0
        val window = fullText.substring(spokenUpTo)
        var cut = lastSentenceEnd(window)
        if (cut < 0) {
            if (window.length < 120) return
            val space = window.lastIndexOf(' ', 119)
            if (space <= 60) return
            cut = space
        }
        val rawPiece = window.substring(0, cut + 1)
        spokenUpTo += rawPiece.length
        val piece = stripMarkdownForSpeech(rawPiece)
        if (piece.isBlank()) return
        speakPiece(piece)
    }

    fun speakPiece(piece: String) {
        if (muted || spokenCharsTotal >= maxSpokenChars) return
        val capped = piece.take(maxSpokenChars - spokenCharsTotal)
        if (capped.isBlank()) return
        spokenCharsTotal += capped.length
        val flush = !ttsStarted
        ttsStarted = true
        expectingDone = true
        onSpeaking()
        val speaker = speakerProvider()
        if (speaker == null) return
        speaker.speak(capped.trim(), flush = flush)
        onPieceQueued()
    }

    fun finishTurn(full: String) {
        if (muted) {
            turnFinished = true
            return
        }
        flushRemaining(full)
        turnFinished = true
        val speaker = speakerProvider()
        if (speaker == null || (!speaker.hasPending() && speaker.isReady())) {
            expectingDone = false
            onSpeechDrained()
        }
    }

    private fun flushRemaining(full: String) {
        if (muted) return
        if (full.length < spokenUpTo) spokenUpTo = 0
        val remaining = full.substring(spokenUpTo)
        if (remaining.isBlank()) return
        val piece = stripMarkdownForSpeech(remaining)
        if (piece.isNotBlank()) speakPiece(piece)
        spokenUpTo = full.length
    }

    fun stop() {
        muted = true
        expectingDone = false
        turnFinished = false
        ttsStarted = false
        spokenUpTo = 0
        spokenCharsTotal = 0
        speakerProvider()?.stop()
    }

    fun onTtsDone() {
        if (!expectingDone || !turnFinished) return
        expectingDone = false
        onSpeechDrained()
    }

    fun onTtsError() {
        if (!expectingDone || !turnFinished) return
        expectingDone = false
        onSpeechDrained()
    }
}
