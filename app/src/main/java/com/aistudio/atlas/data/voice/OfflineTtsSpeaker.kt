package com.aistudio.atlas.data.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue

class OfflineTtsSpeaker(
    private val context: Context,
    private val modelStore: TtsModelStore,
    private val debugLog: (String) -> Unit = {},
    private val doneCallback: () -> Unit,
    private val errorCallback: () -> Unit,
    private val statusCallback: (String) -> Unit = {}
) : VoiceSpeaker {
    private data class SynthRequest(val text: String, val epoch: Long)
    private data class AudioClip(val chars: Int, val samples: FloatArray, val sampleRate: Int, val epoch: Long)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val isThaiUi = Locale.getDefault().language == "th"
    private val lock = Any()
    private var epoch = 0L
    private var pending = 0
    @Volatile private var running = true
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var lastStatus = ""
    private val synthQueue = LinkedBlockingQueue<SynthRequest>()
    private val playbackQueue = LinkedBlockingQueue<AudioClip>()

    // Touched only on the synth thread. Keep one engine per language so mixed
    // Thai/English replies do not reload a 100 MB model on every sentence.
    private val engines = mutableMapOf<String, OfflineTts>()

    private val synthThread = Thread({ synthLoop() }, "atlas-tts-synth").apply {
        isDaemon = true
        start()
    }
    private val playbackThread = Thread({ playbackLoop() }, "atlas-tts-play").apply {
        isDaemon = true
        start()
    }

    override fun speak(text: String, flush: Boolean) {
        val clean = text.trim()
        if (clean.isEmpty() || !running) return
        val myEpoch: Long
        synchronized(lock) {
            if (flush) {
                epoch++
                pending = 0
                synthQueue.clear()
                playbackQueue.clear()
                stopTrackLocked()
            }
            pending++
            myEpoch = epoch
        }
        synthQueue.offer(SynthRequest(clean, myEpoch))
    }

    override fun hasPending(): Boolean = synchronized(lock) { pending > 0 }

    override fun isReady(): Boolean = running

    override fun stop() {
        synchronized(lock) {
            epoch++
            pending = 0
            synthQueue.clear()
            playbackQueue.clear()
            stopTrackLocked()
        }
        lastStatus = ""
        postStatus("")
    }

    override fun shutdown() {
        if (!running) return
        running = false
        stop()
        synthThread.interrupt()
        playbackThread.interrupt()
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
        try {
            while (running) {
                val request = try {
                    synthQueue.take()
                } catch (_: InterruptedException) {
                    break
                }
                val currentEpoch = synchronized(lock) { epoch }
                if (request.epoch != currentEpoch) continue
                try {
                    val language = detectTtsLanguage(request.text)
                    val synthStarted = System.currentTimeMillis()
                    val generated = synthesize(request.text, language, request.epoch)
                    if (generated == null || generated.samples.isEmpty()) {
                        finishFailed(request.epoch, "empty audio for lang=" + language)
                        continue
                    }
                    debugLog(
                        "offline tts synth chars=" + request.text.length + " lang=" + language +
                            " samples=" + generated.samples.size + " sr=" + generated.sampleRate +
                            " ms=" + (System.currentTimeMillis() - synthStarted)
                    )
                    val clip = AudioClip(request.text.length, generated.samples, generated.sampleRate, request.epoch)
                    val queued = synchronized(lock) {
                        if (epoch == request.epoch) {
                            playbackQueue.offer(clip)
                            true
                        } else {
                            false
                        }
                    }
                    if (!queued) continue
                } catch (t: Throwable) {
                    finishFailed(request.epoch, t.javaClass.simpleName + ": " + t.message)
                }
            }
        } finally {
            releaseEngines()
        }
    }

    private fun synthesize(text: String, language: String, requestEpoch: Long): GeneratedAudio? {
        if (synchronized(lock) { epoch } != requestEpoch) return null
        ensureEngine(language)
        val current = engines[language] ?: throw IllegalStateException("TTS engine not loaded")
        val chunks = chunkForSpeech(text, MAX_SYNTH_CHARS)
        if (chunks.isEmpty()) return null
        if (chunks.size == 1) return current.generate(chunks[0], 0, 1.0f)
        val parts = ArrayList<FloatArray>(chunks.size)
        var sampleRate = 0
        for (chunk in chunks) {
            if (synchronized(lock) { epoch } != requestEpoch) return null
            val audio = current.generate(chunk, 0, 1.0f)
            if (audio.samples.isEmpty()) continue
            if (sampleRate == 0) sampleRate = audio.sampleRate
            parts += audio.samples
        }
        if (parts.isEmpty()) return GeneratedAudio(FloatArray(0), sampleRate)
        val total = parts.sumOf { it.size }
        val all = FloatArray(total)
        var offset = 0
        for (part in parts) {
            part.copyInto(all, offset)
            offset += part.size
        }
        return GeneratedAudio(all, sampleRate)
    }

    private fun ensureEngine(language: String) {
        if (engines.containsKey(language)) return
        val title = when (language) {
            "th" -> if (isThaiUi) "เสียงไทย" else "Thai voice"
            else -> if (isThaiUi) "เสียงอังกฤษ" else "English voice"
        }
        setStatus(if (isThaiUi) "กำลังเตรียม" + title + "…" else "Preparing " + title + "…")
        val dir = modelStore.ensure(language) { percent ->
            val message = if (isThaiUi) "กำลังดาวน์โหลด" + title + " " + percent + "%"
            else "Downloading " + title + " " + percent + "%"
            setStatus(message)
        }
        setStatus(if (isThaiUi) "กำลังโหลดเสียงพูด…" else "Loading voice…")
        val vits = OfflineTtsVitsModelConfig(
            model = File(dir, "model.onnx").absolutePath,
            lexicon = "",
            tokens = File(dir, "tokens.txt").absolutePath,
            dataDir = "",
            dictDir = "",
            noiseScale = 0.667f,
            noiseScaleW = 0.8f,
            lengthScale = 1.0f
        )
        val modelConfig = OfflineTtsModelConfig(
            vits = vits,
            numThreads = 4,
            debug = false,
            provider = "cpu"
        )
        val config = OfflineTtsConfig(
            model = modelConfig,
            ruleFsts = "",
            ruleFars = "",
            maxNumSentences = 1,
            silenceScale = 0.2f
        )
        // Models live in filesDir, so use the filesystem constructor.
        // Passing AssetManager would make sherpa-onnx resolve the absolute
        // model/tokens paths as APK asset names and fail to create the engine.
        val created = OfflineTts(assetManager = null, config = config)
        engines[language] = created
        debugLog("offline tts ready lang=" + language + " sampleRate=" + created.sampleRate())
    }

    private fun releaseEngines() {
        val current = engines.values.toList()
        engines.clear()
        for (tts in current) {
            try {
                tts.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun playbackLoop() {
        while (running) {
            val clip = try {
                playbackQueue.take()
            } catch (_: InterruptedException) {
                break
            }
            val currentEpoch = synchronized(lock) { epoch }
            if (clip.epoch != currentEpoch) continue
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
            postStatus("")
            if (notify) {
                val callback = if (ok) doneCallback else errorCallback
                mainHandler.post { callback() }
            }
        }
    }

    private fun playClip(clip: AudioClip): Boolean {
        val samples = clip.samples
        if (samples.isEmpty()) return true
        val sampleRate = clip.sampleRate.coerceAtLeast(8000)
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        val bufferBytes = maxOf(minBuffer * 2, 16 * 1024)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (t: Throwable) {
            debugLog("tts track create failed: " + t.javaClass.simpleName + ": " + t.message)
            return false
        }
        val playStarted = System.currentTimeMillis()
        val epochAtStart = clip.epoch
        var stale = false
        synchronized(lock) {
            if (epoch == epochAtStart) {
                activeTrack = track
            } else {
                stale = true
            }
        }
        if (stale) {
            try {
                track.release()
            } catch (_: Exception) {
            }
            return false
        }
        var completed = false
        try {
            track.play()
            postStatus("")
            var offset = 0
            var aborted = false
            while (offset < samples.size) {
                val count = minOf(2048, samples.size - offset)
                val written = track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) {
                    debugLog("tts play write failed chars=" + clip.chars + " offset=" + offset + " result=" + written)
                    aborted = true
                    break
                }
                offset += written
                if (synchronized(lock) { epoch != epochAtStart }) {
                    aborted = true
                    break
                }
            }
            if (!aborted) {
                val deadline = System.currentTimeMillis() + 120_000L
                while (System.currentTimeMillis() < deadline) {
                    if (synchronized(lock) { epoch != epochAtStart }) break
                    if (track.playbackHeadPosition >= samples.size) {
                        completed = true
                        break
                    }
                    try {
                        Thread.sleep(20)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                if (completed) {
                    try {
                        Thread.sleep(60)
                    } catch (_: InterruptedException) {
                    }
                }
            }
            debugLog(
                "offline tts play chars=" + clip.chars + " samples=" + samples.size +
                    " completed=" + completed + " aborted=" + aborted +
                    " ms=" + (System.currentTimeMillis() - playStarted)
            )
        } catch (t: Throwable) {
            debugLog("tts playback failed: " + t.javaClass.simpleName + ": " + t.message)
        } finally {
            try {
                track.pause()
                track.flush()
                track.stop()
            } catch (_: Exception) {
            }
            try {
                track.release()
            } catch (_: Exception) {
            }
            synchronized(lock) {
                if (activeTrack === track) activeTrack = null
            }
        }
        return completed && synchronized(lock) { epoch == epochAtStart }
    }

    private fun finishFailed(failedEpoch: Long, reason: String) {
        debugLog("offline tts failed: " + reason)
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
        lastStatus = ""
        postStatus("")
        if (notifyError) mainHandler.post { errorCallback() }
    }

    private fun setStatus(message: String) {
        if (lastStatus == message) return
        lastStatus = message
        postStatus(message)
    }

    private fun postStatus(message: String) {
        mainHandler.post {
            if (running) statusCallback(message)
        }
    }

    companion object {
        private const val MAX_SYNTH_CHARS = 240
    }
}
