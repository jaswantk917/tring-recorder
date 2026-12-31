package io.github.jaswantk917.tring.recorder

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Short mono 16 kHz microphone recorder for recording your own voice greetings and quick replies
 * in Settings. Exposes live loudness [level] (0..1) and [elapsedMs] while recording.
 */
@SuppressLint("MissingPermission")
internal class VoiceRecorder(
    private val maxMs: Long = MAX_MS,
    private val onLimitReached: (ShortArray) -> Unit = {},
) {
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs

    @Volatile private var running = false
    private var worker: Thread? = null
    private val lock = Any()
    private var captured = ShortArray(0)
    private var length = 0

    /** Starts capturing from the phone mic; returns false if no microphone could be opened. */
    fun start(): Boolean {
        if (running) return true
        val record = open() ?: return false
        synchronized(lock) {
            captured = ShortArray(Pcm.RATE * 4)
            length = 0
        }
        _level.value = 0f
        _elapsedMs.value = 0L
        running = true
        val startedAt = SystemClock.elapsedRealtime()
        worker = thread(name = "voice-prompt-rec") {
            val frame = ShortArray(Pcm.RATE / 50) // 20 ms
            var hitLimit = false
            try {
                record.startRecording()
                while (running) {
                    val read = record.read(frame, 0, frame.size)
                    if (read <= 0) continue
                    append(frame, read)
                    var sum = 0f
                    for (i in 0 until read) {
                        val s = frame[i] / 32768f
                        sum += s * s
                    }
                    val rms = sqrt(sum / read)
                    // Smooth bar response: quick attack, gentle decay
                    val scaled = (rms * 5.2f).coerceIn(0f, 1f)
                    val prev = _level.value
                    _level.value = if (scaled > prev) scaled else (prev * 0.72f + scaled * 0.28f)
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    _elapsedMs.value = elapsed
                    if (elapsed >= maxMs) {
                        running = false
                        hitLimit = true
                        break
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "voice prompt capture failed", e)
            } finally {
                runCatching { record.stop() }
                record.release()
                _level.value = 0f
            }
            if (hitLimit) {
                val snapshot = synchronized(lock) { captured.copyOf(length) }
                onLimitReached(snapshot)
            }
        }
        return true
    }

    /** Stops recording and returns the raw captured 16 kHz mono samples. */
    fun stop(): ShortArray {
        running = false
        worker?.join(1_500)
        worker = null
        _level.value = 0f
        return synchronized(lock) { captured.copyOf(length) }
    }

    /** Stops recording and discards everything captured. */
    fun cancel() {
        running = false
        worker?.join(1_500)
        worker = null
        synchronized(lock) {
            captured = ShortArray(0)
            length = 0
        }
        _level.value = 0f
        _elapsedMs.value = 0L
    }

    private fun append(frame: ShortArray, count: Int) {
        synchronized(lock) {
            val needed = length + count
            if (needed > captured.size) {
                captured = captured.copyOf(maxOf(needed, captured.size * 2))
            }
            System.arraycopy(frame, 0, captured, length, count)
            length = needed
        }
    }

    private fun open(): AudioRecord? {
        for (source in listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val record = runCatching {
                val format = AudioFormat.Builder()
                    .setSampleRate(Pcm.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
                val minBuf = AudioRecord.getMinBufferSize(Pcm.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    .coerceAtLeast(Pcm.RATE / 5)
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf * 2)
                    .build()
            }.getOrNull()
            if (record?.state == AudioRecord.STATE_INITIALIZED) return record
            record?.release()
        }
        return null
    }

    companion object {
        private const val TAG = "VoiceRecorder"
        const val MAX_MS = 20_000L
    }
}
