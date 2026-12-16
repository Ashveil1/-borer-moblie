package com.aistudio.atlas.data.voice

interface VoiceSpeaker {
    fun speak(text: String, flush: Boolean = false)
    fun hasPending(): Boolean
    fun isReady(): Boolean
    fun stop()
    fun shutdown()
}
