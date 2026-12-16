package com.aistudio.atlas.data.voice

import android.content.Context
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import java.util.concurrent.LinkedBlockingQueue

class AndroidTtsSpeaker(
    context: Context,
    private val debugLog: (String) -> Unit = {},
    private val doneCallback: () -> Unit,
    private val errorCallback: () -> Unit,
    private val fallbackFactory: () -> VoiceSpeaker
) : VoiceSpeaker {
    private data class SynthRequest(val text: String, val epoch: Long)
    private data class EarlyRequest(val text: String, val epoch: Long)
    private data class AudioClip(val chars: Int, val samples: FloatArray, val sampleRate: Int, val epoch: Long)

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val synthesizer = AndroidTtsSynthesizer(appContext, debugLog) { ok -> onSynthesizerReady(ok) }
    private val lock = Any()
    private var epoch = 0L
    private var pending = 0
    @Volatile private var running = true
    @Volatile private var activeTrack: AudioTrack? = null
    private val synthQueue = LinkedBlockingQueue<SynthRequest>()
    private val playbackQueue = LinkedBlockingQueue<AudioClip>()
    private val earlyRequests = mutableListOf<EarlyRequest>()

    private var initialized = false
    private var initFinished = false
    private var fallback: VoiceSpeaker? = null
    private var synthThread: Thread? = null
    private var playbackThread: Thread? = null

    private fun onSynthesizerReady(ok: Boolean) {
        synchronized(lock) {
            if (initFinished) return
            initFinished = true
            if (!running) return
            if (ok) {
                initialized = true
                val replay = earlyRequests.filter { it.epoch == epoch }.map { SynthRequest(it.text, it.epoch) }
                earlyRequests.clear()
                startThreadsLocked()
                replay.forEach { synthQueue.offer(it) }
            } else {
                val replay = earlyRequests.filter { it.epoch == epoch }.map { it.text }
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
                    replay.forEachIndexed { index, text -> created.speak(text, flush = index == 0) }
                } else {
                    debugLog("system tts unavailable and offline fallback failed")
                    mainHandler.post { if (running) errorCallback() }
                }
            }
        }
    }

    private fun startThreadsLocked() {
        if (synthThread != null) return
        val synth = Thread({ synthLoop() }, "atlas-system-tts-synth").apply { isDaemon = true }
        val play = Thread({ playbackLoop() }, "atlas-system-tts-play").apply { isDaemon = true }
        synthThread = synth
        playbackThread = play
        synth.start()
        play.start()
    }

    override fun speak(text: String, flush: Boolean) {
        val clean = text.trim()
        if (clean.isEmpty()) return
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
                synthQueue.clear()
                playbackQueue.clear()
                stopTrackLocked()
                synthesizer.cancel()
            }
            pending++
            val request = SynthRequest(clean, epoch)
            if (initialized) {
                synthQueue.offer(request)
            } else {
                earlyRequests += EarlyRequest(clean, epoch)
            }
        }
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
        synchronized(lock) {
            val fb = fallback
            if (fb != null) {
                fb.stop()
                return
            }
            epoch++
            pending = 0
            earlyRequests.clear()
            synthQueue.clear()
            playbackQueue.clear()
            stopTrackLocked()
            synthesizer.cancel()
        }
    }

    override fun shutdown() {
        if (!running) return
        var synth: Thread? = null
        var play: Thread? = null
        var delegate: VoiceSpeaker? = null
        synchronized(lock) {
            running = false
            delegate = fallback
            if (delegate == null) {
                epoch++
                pending = 0
                earlyRequests.clear()
                synthQueue.clear()
                playbackQueue.clear()
                stopTrackLocked()
                synthesizer.cancel()
            }
            synth = synthThread
            play = playbackThread
            synthThread = null
            playbackThread = null
        }
        if (delegate != null) {
            delegate.shutdown()
            synthesizer.shutdown()
            return
        }
        synthesizer.shutdown()
        synth?.interrupt()
        play?.interrupt()
    }

    private fun stopTrackLocked() {
        val track = activeTrack
        activeTrack = null
        if (track != null) {
            try {
                track.pause()
                track.flush()
                track.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun synthLoop() {
        while (running) {
            val request = try {
                synthQueue.take()
            } catch (_: InterruptedException) {
                break
            }
            if (synchronized(lock) { epoch } != request.epoch) continue
            val language = detectTtsLanguage(request.text)
            val started = System.currentTimeMillis()
            val pcm = try {
                synthesizer.synthesize(request.text, language)
            } catch (t: Throwable) {
                debugLog("system tts synth threw: " + t.javaClass.simpleName + ": " + t.message)
                null
            }
            if (pcm == null) {
                if (synchronized(lock) { epoch } != request.epoch) continue
                finishFailed(request.epoch, "synth failed lang=" + language)
                continue
            }
            if (synchronized(lock) { epoch } != request.epoch) continue
            debugLog(
                "system tts synth chars=" + request.text.length + " lang=" + language +
                    " samples=" + pcm.samples.size + " sr=" + pcm.sampleRate +
                    " ms=" + (System.currentTimeMillis() - started)
            )
            val clip = AudioClip(request.text.length, pcm.samples, pcm.sampleRate, request.epoch)
            synchronized(lock) {
                if (epoch == request.epoch) playbackQueue.offer(clip)
            }
        }
    }

    private fun finishFailed(failedEpoch: Long, reason: String) {
        debugLog("system tts failed: " + reason)
        var notifyError = false
        var current = false
        synchronized(lock) {
            current = failedEpoch == epoch
            if (current) {
                pending = (pending - 1).coerceAtLeast(0)
                notifyError = pending == 0
            }
        }
        if (!current) return
        if (notifyError) mainHandler.post { if (running) errorCallback() }
    }

    private fun playbackLoop() {
        while (running) {
            val clip = try {
                playbackQueue.take()
            } catch (_: InterruptedException) {
                break
            }
            if (synchronized(lock) { epoch } != clip.epoch) continue
            val ok = playClip(clip)
            var notify = false
            var current = false
            synchronized(lock) {
                current = epoch == clip.epoch
                if (current) {
                    pending = (pending - 1).coerceAtLeast(0)
                    notify = pending == 0
                }
            }
            if (!current) continue
            if (notify) {
                val callback = if (ok) doneCallback else errorCallback
                mainHandler.post { if (running) callback() }
            }
        }
    }

    private fun playClip(clip: AudioClip): Boolean = playPcmClip(
        samples = clip.samples,
        sampleRate = clip.sampleRate,
        chars = clip.chars,
        tag = "system tts",
        log = debugLog,
        isStale = { synchronized(lock) { epoch != clip.epoch } },
        attach = { track ->
            synchronized(lock) {
                if (epoch != clip.epoch) {
                    false
                } else {
                    activeTrack = track
                    true
                }
            }
        },
        detach = { track -> synchronized(lock) { if (activeTrack === track) activeTrack = null } }
    )
}
