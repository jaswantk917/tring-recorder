package io.github.jaswantk917.tring.recorder

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * Classifies live 16 kHz mono call downlink into Silence, HoldMusic (non-speech audio like hold
 * music or ringback), or Speech, using MIT-licensed Silero VAD v5 on ONNX Runtime (~2.1 MB).
 *
 * Processes 512-sample (32 ms) frames with <1 ms CPU latency; falls back cleanly to RMS energy
 * if the ONNX model cannot be opened.
 */
class AudioSense private constructor(
    private val env: OrtEnvironment?,
    private val session: OrtSession?,
) : AutoCloseable {
    enum class Kind { Silence, HoldMusic, Speech }

    private val context = FloatArray(CONTEXT_SAMPLES)
    private val state = FloatArray(STATE_SIZE)
    private val inputBuf = FloatArray(CONTEXT_SAMPLES + CHUNK_SAMPLES)
    private val pending = FloatArray(CHUNK_SAMPLES)
    private var pendingCount = 0

    // Smoothed counters (in 32 ms frames) so brief clicks or breaths don't flip state
    private var speechFrames = 0
    private var musicFrames = 0
    private var silentFrames = 0

    @Volatile var current: Kind = Kind.Silence
        private set

    @Volatile var lastSpeechProb: Float = 0f
        private set

    /** feeds 16-bit little-endian mono 16 kHz PCM bytes; returns the updated audio state */
    fun feedPcm16(bytes: ByteArray, length: Int = bytes.size): Kind {
        var i = 0
        while (i + 1 < length) {
            val lo = bytes[i].toInt() and 0xff
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort() / 32768f
            pending[pendingCount++] = sample
            if (pendingCount == CHUNK_SAMPLES) {
                step(pending)
                pendingCount = 0
            }
            i += 2
        }
        return current
    }

    /** feeds a 512-sample float frame in [-1, 1] */
    internal fun step(chunk: FloatArray): Kind {
        var sumSq = 0.0
        for (s in chunk) sumSq += s * s
        val rms = sqrt(sumSq / chunk.size).toFloat()

        val speechProb = if (env != null && session != null) {
            runSilero(env, session, chunk)
        } else {
            // Simple fallback if ONNX is unavailable in a pure JVM test
            if (rms >= FALLBACK_SPEECH_RMS) 0.7f else 0f
        }
        lastSpeechProb = speechProb

        when {
            rms < SILENCE_RMS -> {
                silentFrames++
                speechFrames = (speechFrames - 1).coerceAtLeast(0)
                musicFrames = (musicFrames - 1).coerceAtLeast(0)
                if (silentFrames >= SILENCE_HOLD_FRAMES) current = Kind.Silence
            }
            speechProb >= SPEECH_PROB -> {
                speechFrames++
                silentFrames = 0
                musicFrames = (musicFrames - 2).coerceAtLeast(0)
                if (speechFrames >= SPEECH_MIN_FRAMES) current = Kind.Speech
            }
            speechProb <= MUSIC_MAX_SPEECH_PROB && rms >= MUSIC_RMS -> {
                musicFrames++
                silentFrames = 0
                speechFrames = (speechFrames - 1).coerceAtLeast(0)
                if (musicFrames >= MUSIC_MIN_FRAMES) current = Kind.HoldMusic
            }
            else -> {
                silentFrames = 0
            }
        }
        return current
    }

    fun reset() {
        context.fill(0f)
        state.fill(0f)
        pendingCount = 0
        speechFrames = 0
        musicFrames = 0
        silentFrames = 0
        current = Kind.Silence
        lastSpeechProb = 0f
    }

    private fun runSilero(env: OrtEnvironment, session: OrtSession, chunk: FloatArray): Float {
        System.arraycopy(context, 0, inputBuf, 0, CONTEXT_SAMPLES)
        System.arraycopy(chunk, 0, inputBuf, CONTEXT_SAMPLES, CHUNK_SAMPLES)
        System.arraycopy(chunk, CHUNK_SAMPLES - CONTEXT_SAMPLES, context, 0, CONTEXT_SAMPLES)
        return try {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(inputBuf), INPUT_SHAPE).use { x ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(state), STATE_SHAPE).use { h ->
                    OnnxTensor.createTensor(env, LongBuffer.wrap(SR_VALUE), SR_SHAPE).use { sr ->
                        session.run(mapOf("input" to x, "state" to h, "sr" to sr)).use { out ->
                            @Suppress("UNCHECKED_CAST")
                            val prob = ((out[0].value as Array<FloatArray>)[0][0]).coerceIn(0f, 1f)
                            @Suppress("UNCHECKED_CAST")
                            val nextState = out[1].value as Array<Array<FloatArray>>
                            var dst = 0
                            for (a in nextState) {
                                for (b in a) {
                                    System.arraycopy(b, 0, state, dst, b.size)
                                    dst += b.size
                                }
                            }
                            prob
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Silero VAD frame failed", e)
            0f
        }
    }

    override fun close() {
        runCatching { session?.close() }
    }

    companion object {
        const val ASSET_PATH = "hold/silero_vad.onnx"
        const val CHUNK_SAMPLES = 512
        private const val CONTEXT_SAMPLES = 64
        private const val STATE_SIZE = 2 * 1 * 128
        private val INPUT_SHAPE = longArrayOf(1, (CONTEXT_SAMPLES + CHUNK_SAMPLES).toLong())
        private val STATE_SHAPE = longArrayOf(2, 1, 128)
        private val SR_SHAPE = longArrayOf()
        private val SR_VALUE = longArrayOf(Pcm.RATE.toLong())

        private const val SILENCE_RMS = 0.004f
        private const val MUSIC_RMS = 0.012f
        private const val FALLBACK_SPEECH_RMS = 0.025f
        private const val SPEECH_PROB = 0.50f
        private const val MUSIC_MAX_SPEECH_PROB = 0.28f
        // ~380 ms of speech before flipping to Speech; ~960 ms of non-speech audio for HoldMusic
        private const val SPEECH_MIN_FRAMES = 12
        private const val MUSIC_MIN_FRAMES = 30
        private const val SILENCE_HOLD_FRAMES = 25
        private const val TAG = "AudioSense"

        fun open(context: Context): AudioSense = try {
            val env = OrtEnvironment.getEnvironment()
            val bytes = context.assets.open(ASSET_PATH).use { it.readBytes() }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setInterOpNumThreads(1)
            }
            AudioSense(env, env.createSession(bytes, opts))
        } catch (e: Exception) {
            Log.w(TAG, "Silero VAD unavailable, using RMS fallback", e)
            AudioSense(null, null)
        }

        internal fun fallbackOnly() = AudioSense(null, null)
    }
}
