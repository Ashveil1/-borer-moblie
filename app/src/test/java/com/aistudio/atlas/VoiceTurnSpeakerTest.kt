package com.aistudio.atlas

import com.aistudio.atlas.data.voice.VoiceSpeaker
import com.aistudio.atlas.presentation.VoiceTurnSpeaker
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTurnSpeakerTest {
    private class FakeSpeaker : VoiceSpeaker {
        val spoken = mutableListOf<Pair<String, Boolean>>()
        var pending = false
        var ready = true
        override fun speak(text: String, flush: Boolean) {
            spoken += text to flush
            pending = true
        }
        override fun hasPending(): Boolean = pending
        override fun isReady(): Boolean = ready
        override fun stop() {
            pending = false
        }
        override fun shutdown() = Unit
    }

    @Test
    fun streamsSentencesAndFlushesRemainder() {
        val speaker = FakeSpeaker()
        var drained = 0
        val turn = VoiceTurnSpeaker({ speaker }, {}, {}, { drained++ })
        turn.beginTurn()
        turn.onStreamDelta("Hello there.")
        turn.onStreamDelta("Hello there. This is a test")
        assertEquals(listOf("Hello there." to true), speaker.spoken)
        turn.finishTurn("Hello there. This is a test")
        assertEquals(
            listOf("Hello there." to true, "This is a test" to false),
            speaker.spoken
        )
        assertEquals(0, drained)
        speaker.pending = false
        turn.onTtsDone()
        assertEquals(1, drained)
    }

    @Test
    fun decimalPointDoesNotSplitSentencePrematurely() {
        val speaker = FakeSpeaker()
        val turn = VoiceTurnSpeaker({ speaker }, {}, {}, {})
        turn.beginTurn()
        turn.onStreamDelta("Pi is 3.")
        turn.onStreamDelta("Pi is 3.14 today")
        assertEquals(emptyList<Pair<String, Boolean>>(), speaker.spoken)
        turn.onStreamDelta("Pi is 3.14 today. Next")
        assertEquals(listOf("Pi is 3.14 today." to true), speaker.spoken)
    }

    @Test
    fun stopMutesRemainingStreamUntilNextTurn() {
        val speaker = FakeSpeaker()
        var drained = 0
        val turn = VoiceTurnSpeaker({ speaker }, {}, {}, { drained++ })
        turn.beginTurn()
        turn.onStreamDelta("First sentence.")
        turn.stop()
        val spokenBefore = speaker.spoken.toList()
        turn.onStreamDelta("First sentence. Still streaming")
        turn.onAssistantTurnEnded("First sentence. Still streaming")
        turn.finishTurn("First sentence. Still streaming")
        assertEquals(spokenBefore, speaker.spoken)
        assertEquals(0, drained)
        turn.beginTurn()
        turn.onStreamDelta("New reply.")
        assertEquals(
            listOf("First sentence." to true, "New reply." to true),
            speaker.spoken
        )
    }

    @Test
    fun speaksPreambleBeforeToolAndResetsForNextTurn() {
        val speaker = FakeSpeaker()
        val turn = VoiceTurnSpeaker({ speaker }, {}, {}, {})
        turn.beginTurn()
        turn.onStreamDelta("Checking screen now")
        assertEquals(emptyList<Pair<String, Boolean>>(), speaker.spoken)
        turn.onAssistantTurnEnded("Checking screen now")
        turn.onToolStart()
        assertEquals(listOf("Checking screen now" to true), speaker.spoken)
        turn.onStreamDelta("The button is here. Tap")
        turn.finishTurn("The button is here. Tap it.")
        assertEquals(
            listOf(
                "Checking screen now" to true,
                "The button is here." to false,
                "Tap it." to false
            ),
            speaker.spoken
        )
    }
}
