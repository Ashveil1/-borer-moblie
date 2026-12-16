package com.aistudio.atlas.data.voice

object WhisperBridge {
    init {
        System.loadLibrary("atlasspeech")
    }

    external fun nativeLoad(path: String): Long

    external fun nativeDecode(
        handle: Long,
        pcm: ShortArray,
        count: Int,
        threads: Int,
        language: String,
        translate: Boolean,
        prompt: String?
    ): String?

    external fun nativeFree(handle: Long)
}
