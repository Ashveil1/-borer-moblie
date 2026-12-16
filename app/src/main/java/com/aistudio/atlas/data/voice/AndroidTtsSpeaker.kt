package com.aistudio.atlas.data.voice

import android.content.Context
import android.os.Handler
import android.os.Looper

class AndroidTtsSpeaker(
    context: Context,
    private val debugLog: (String) -> Unit = {},
    private val doneCallback: () -> Unit,
    private val errorCallback: () -> Unit,
    private val fallbackFactory: () -> VoiceSpeaker
) : VoiceSpeaker {
    private data class EarlyRequest(val text: String, val language: String, val epoch: Long, val flush: Boolean)
    private data class Utterance(val chars: Int, val language: String, val epoch: Long, val requestedAt: Long)

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var epoch = 0L
    private var pending = 0
    @Volatile private var running = true
    private var initialized = false
    private var initFinished = false
    private var fallback: VoiceSpeaker? = null
    private var seq = 0L
    private val earlyRequests = mutableListOf<EarlyRequest>()
    private val utterances = mutableMapOf<String, Utterance>()

    private val engine = AndroidTtsEngine(
        context = appContext,
        debugLog = debugLog,
        onReady = { ok -> onEngineReady(ok) },
        onStart = { utteranceId -> onUtteranceStart(utteranceId) },
        onDone = { utteranceId -> onUtteranceDone(utteranceId) },
        onFailed = { utteranceId, reason -> onUtteranceFailed(utteranceId, reason) }
    )

    private fun onEngineReady(ok: Boolean) {
        synchronized(lock) {
            if (initFinished) return
            initFinished = true
            if (!running) return
            if (ok) {
                initialized = true
                val replay = earlyRequests.filter { it.epoch == epoch }
                earlyRequests.clear()
                replay.forEach { request ->
                    enqueueLocked(request.text, request.language, request.epoch, request.flush)
                }
            } else {
                val replay = earlyRequests.filter { it.epoch == epoch }
                earlyRequests.clear()
                pending = 0
                val created = try {
                    fallbackFactory()
                } catch (t: Throwable) {
                    debugLog("offline tts fallback failed: " + t.javaClass.simpleName + ": " + t.message)
                    null
                }
                fallback = created
                if (created != null) {
                    debugLog("system tts unavailable, using offline tts")
                    replay.forEachIndexed { index, request ->
                        created.speak(request.text, flush = index == 0 || request.flush)
                    }
                } else {
                    debugLog("system tts unavailable and offline fallback failed")
                    mainHandler.post { if (running) errorCallback() }
                }
            }
        }
    }

    override fun speak(text: String, flush: Boolean) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val language = detectTtsLanguage(clean)
        synchronized(lock) {
            if (!running) return
            val fb = fallback
            if (fb != null) {
                fb.speak(clean, flush)
                return
            }
            if (flush) {
                epoch++
                pending = 0
                earlyRequests.clear()
                utterances.clear()
            }
            pending++
            val myEpoch = epoch
            if (initialized) {
                enqueueLocked(clean, language, myEpoch, flush)
            } else {
                earlyRequests += EarlyRequest(clean, language, myEpoch, flush)
            }
        }
    }

    private fun enqueueLocked(text: String, language: String, myEpoch: Long, flush: Boolean) {
        seq++
        val utteranceId = "atlas-" + myEpoch + "-" + seq
        utterances[utteranceId] = Utterance(text.length, language, myEpoch, System.currentTimeMillis())
        if (!engine.speak(text, language, utteranceId, flush)) {
            utterances.remove(utteranceId)
            pending = (pending - 1).coerceAtLeast(0)
            val notify = pending == 0
            mainHandler.post { if (running && notify) errorCallback() }
        }
    }

    private fun onUtteranceStart(utteranceId: String) {
        val info = synchronized(lock) { utterances[utteranceId] } ?: return
        debugLog(
            "system tts start chars=" + info.chars + " lang=" + info.language +
                " waitMs=" + (System.currentTimeMillis() - info.requestedAt)
        )
    }

    private fun onUtteranceDone(utteranceId: String) {
        var notify = false
        val info = synchronized(lock) {
            val pendingInfo = utterances.remove(utteranceId)
            if (pendingInfo == null || pendingInfo.epoch != epoch) return@synchronized null
            pending = (pending - 1).coerceAtLeast(0)
            notify = pending == 0
            pendingInfo
        } ?: return
        debugLog(
            "system tts play chars=" + info.chars + " lang=" + info.language +
                " completed=true aborted=false ms=" + (System.currentTimeMillis() - info.requestedAt)
        )
        if (notify) mainHandler.post { if (running) doneCallback() }
    }

    private fun onUtteranceFailed(utteranceId: String, reason: String) {
        var notify = false
        val info = synchronized(lock) {
            val pendingInfo = utterances.remove(utteranceId)
            if (pendingInfo == null || pendingInfo.epoch != epoch) return@synchronized null
            pending = (pending - 1).coerceAtLeast(0)
            notify = pending == 0
            pendingInfo
        } ?: return
        debugLog(
            "system tts play failed chars=" + info.chars + " lang=" + info.language +
                " reason=" + reason
        )
        if (notify) mainHandler.post { if (running) errorCallback() }
    }

    override fun hasPending(): Boolean = synchronized(lock) {
        val fb = fallback
        if (fb != null) fb.hasPending() else pending > 0
    }

    override fun isReady(): Boolean = synchronized(lock) {
        val fb = fallback
        if (fb != null) fb.isReady() else running
    }

    override fun stop() {
        val fb = synchronized(lock) {
            val delegate = fallback
            if (delegate == null) {
                epoch++
                pending = 0
                earlyRequests.clear()
                utterances.clear()
            }
            delegate
        }
        if (fb != null) {
            fb.stop()
            return
        }
        engine.stop()
    }

    override fun shutdown() {
        if (!running) return
        val delegate: VoiceSpeaker?
        synchronized(lock) {
            running = false
            delegate = fallback
            if (delegate == null) {
                epoch++
                pending = 0
                earlyRequests.clear()
                utterances.clear()
            }
        }
        if (delegate != null) {
            delegate.shutdown()
            engine.shutdown()
            return
        }
        engine.shutdown()
    }
}
