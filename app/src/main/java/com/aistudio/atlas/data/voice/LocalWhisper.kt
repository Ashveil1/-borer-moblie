package com.aistudio.atlas.data.voice

import android.content.Context
import java.io.File

class LocalWhisper(
    private val context: Context,
    private val debugLog: (String) -> Unit = {}
) {
    private val lock = Any()
    private var handle = 0L
    private var nativeUnavailable = false
    private val modelFile = File(context.filesDir, "models/ggml-tiny-q5_1.bin")

    fun transcribe(pcm: ShortArray, language: String): String? {
        if (pcm.isEmpty()) return ""
        synchronized(lock) {
            if (!ensureLoaded()) return null
            val current = handle
            if (current == 0L) return null
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            return try {
                WhisperBridge.nativeDecode(current, pcm, pcm.size, threads, language, false, null)
            } catch (t: Throwable) {
                debugLog("local whisper decode threw: " + t.javaClass.simpleName + ": " + t.message)
                null
            }
        }
    }

    fun close() {
        synchronized(lock) {
            if (handle != 0L) {
                runCatching { WhisperBridge.nativeFree(handle) }
                handle = 0L
            }
        }
    }

    private fun ensureLoaded(): Boolean {
        if (handle != 0L) return true
        if (nativeUnavailable) return false
        try {
            if (!modelFile.isFile || modelFile.length() != MODEL_SIZE) {
                val parent = modelFile.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                val tmp = File(modelFile.parentFile, modelFile.name + ".tmp")
                context.assets.open(MODEL_ASSET).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                if (tmp.length() != MODEL_SIZE) {
                    tmp.delete()
                    debugLog("local whisper model copy incomplete size=" + tmp.length())
                    return false
                }
                if (modelFile.exists()) modelFile.delete()
                if (!tmp.renameTo(modelFile)) {
                    tmp.delete()
                    debugLog("local whisper model rename failed")
                    return false
                }
            }
            val loaded = WhisperBridge.nativeLoad(modelFile.absolutePath)
            if (loaded == 0L) {
                debugLog("local whisper model load failed")
                return false
            }
            handle = loaded
            debugLog("local whisper ready size=" + modelFile.length())
            return true
        } catch (t: Throwable) {
            if (t is UnsatisfiedLinkError || t is ExceptionInInitializerError) {
                nativeUnavailable = true
            }
            debugLog("local whisper init failed: " + t.javaClass.simpleName + ": " + t.message)
            return false
        }
    }

    companion object {
        const val MODEL_ASSET = "whisper-tiny-q5_1.bin"
        const val MODEL_SIZE = 32_152_673L
    }
}
