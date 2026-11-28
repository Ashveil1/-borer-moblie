package com.example.live

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class LiveAudioEngine(
    private val context: Context
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _inputLevel = MutableStateFlow(0f)
    val inputLevel: StateFlow<Float> = _inputLevel.asStateFlow()

    private val _outputLevel = MutableStateFlow(0f)
    val outputLevel: StateFlow<Float> = _outputLevel.asStateFlow()

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val speakerEnabled = AtomicBoolean(true)

    private var recordJob: Job? = null
    private var playJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var previousAudioMode: Int? = null
    private var previousSpeakerphone: Boolean? = null

    @Volatile
    private var playChannel: Channel<ByteArray> = Channel(Channel.UNLIMITED)

    private val trackLock = Any()

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
        if (isMuted) _inputLevel.value = 0f
    }

    fun setSpeakerOutputEnabled(enabled: Boolean) {
        speakerEnabled.set(enabled)
        if (!enabled) {
            interruptPlayback()
        }
    }

    fun setSpeakerphoneOn(on: Boolean) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = on
        }
    }

    @SuppressLint("MissingPermission")
    fun start(
        onMicPcmChunk: (ByteArray, Int) -> Unit,
        onMicError: (String) -> Unit
    ) {
        if (!running.compareAndSet(false, true)) return

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            runCatching {
                previousAudioMode = am.mode
                @Suppress("DEPRECATION")
                previousSpeakerphone = am.isSpeakerphoneOn
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            }
        }

        playChannel.close()
        playChannel = Channel(Channel.UNLIMITED)
        ensureAudioTrack()

        playJob = engineScope.launch {
            val ch = playChannel
            for (pcm in ch) {
                if (!running.get() || !speakerEnabled.get()) continue
                val track = synchronized(trackLock) { audioTrack } ?: continue
                _outputLevel.value = computeRmsNormalized(pcm, pcm.size)
                runCatching {
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play()
                    }
                    track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                }
            }
            _outputLevel.value = 0f
        }

        recordJob = engineScope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(INPUT_FRAME_BYTES * 4)

            val rec = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    INPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
            }.getOrNull()

            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release()
                onMicError("Unable to initialize microphone AudioRecord")
                return@launch
            }
            audioRecord = rec

            runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                }
            }
            runCatching {
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                }
            }

            runCatching { rec.startRecording() }.onFailure { t ->
                onMicError("Microphone start failed: ${t.message}")
                return@launch
            }

            val buf = ByteArray(INPUT_FRAME_BYTES)
            while (isActive && running.get()) {
                val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (n > 0) {
                    if (!muted.get()) {
                        _inputLevel.value = computeRmsNormalized(buf, n)
                        onMicPcmChunk(buf, n)
                    } else {
                        _inputLevel.value = 0f
                    }
                } else if (n < 0) {
                    break
                }
            }
            _inputLevel.value = 0f
        }
    }

    fun enqueueAudioOutput(pcmBytes: ByteArray) {
        if (!running.get() || !speakerEnabled.get() || pcmBytes.isEmpty()) return
        playChannel.trySend(pcmBytes)
    }

    fun interruptPlayback() {
        while (playChannel.tryReceive().isSuccess) {
            // drain buffered PCM chunks immediately on barge-in
        }
        _outputLevel.value = 0f
        synchronized(trackLock) {
            val track = audioTrack ?: return
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
                track.flush()
                if (running.get()) {
                    track.play()
                }
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return

        recordJob?.cancel()
        recordJob = null
        playChannel.close()
        playJob?.cancel()
        playJob = null

        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null

        runCatching {
            audioRecord?.let { r ->
                if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) r.stop()
                r.release()
            }
        }
        audioRecord = null

        synchronized(trackLock) {
            runCatching {
                audioTrack?.let { t ->
                    t.pause()
                    t.flush()
                    t.release()
                }
            }
            audioTrack = null
        }

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            runCatching {
                previousAudioMode?.let { am.mode = it }
                @Suppress("DEPRECATION")
                previousSpeakerphone?.let { am.isSpeakerphoneOn = it }
            }
        }
        previousAudioMode = null
        previousSpeakerphone = null
        _inputLevel.value = 0f
        _outputLevel.value = 0f
    }

    private fun ensureAudioTrack() {
        synchronized(trackLock) {
            if (audioTrack != null) return
            val minBuf = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4800)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            runCatching { track.play() }
            audioTrack = track
        }
    }

    private fun computeRmsNormalized(bytes: ByteArray, length: Int): Float {
        if (length < 2) return 0f
        val samples = length / 2
        val bb = ByteBuffer.wrap(bytes, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        var sumSq = 0.0
        for (i in 0 until samples) {
            val s = bb.short.toDouble() / 32768.0
            sumSq += s * s
        }
        val rms = sqrt(sumSq / samples)
        return (rms * 4.5).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        private const val INPUT_FRAME_BYTES = 1280 // 40ms @ 16kHz 16-bit mono
    }
}
