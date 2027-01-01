package io.github.jaswantk917.tring.recorder

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** 16 kHz mono PCM, the format of the call line. */
object Pcm {
    const val RATE = 16_000

    class Wav(val rate: Int, val samples: ShortArray)

    /** the first channel of a 16-bit WAV, wherever its chunks sit; null for anything else */
    fun readWav(bytes: ByteArray): Wav? {
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var at = 12
        var rate = 0
        var channels = 0
        while (at + 8 <= bytes.size) {
            val name = String(bytes, at, 4, Charsets.US_ASCII)
            val size = data.getInt(at + 4)
            if (size < 0) return null
            val body = at + 8
            if (name == "fmt " && body + 16 <= bytes.size) {
                if (data.getShort(body + 14).toInt() != 16) return null
                channels = data.getShort(body + 2).toInt()
                rate = data.getInt(body + 4)
            } else if (name == "data") {
                if (rate <= 0 || channels <= 0) return null
                val end = min(body.toLong() + size, bytes.size.toLong()).toInt()
                val count = (end - body) / (2 * channels)
                return Wav(rate, ShortArray(count) { data.getShort(body + it * 2 * channels) })
            }
            at = body + size + (size and 1)
        }
        return null
    }

    fun resample(samples: ShortArray, from: Int, to: Int = RATE): ShortArray {
        if (from == to || samples.isEmpty()) return samples
        val out = ShortArray((samples.size.toLong() * to / from).toInt())
        for (i in out.indices) {
            val position = i.toDouble() * from / to
            val left = position.toInt().coerceAtMost(samples.lastIndex)
            val right = (left + 1).coerceAtMost(samples.lastIndex)
            val part = position - left
            out[i] = (samples[left] * (1 - part) + samples[right] * part).toInt().toShort()
        }
        return out
    }

    fun silence(ms: Int) = ShortArray(RATE * ms / 1_000)

    /** a soft-edged 1 kHz beep, so it doesn't click on the phone line */
    fun beep(ms: Int = 350): ShortArray {
        val count = RATE * ms / 1_000
        val edge = RATE / 100
        return ShortArray(count) { i ->
            val fade = minOf(1.0, i.toDouble() / edge, (count - i).toDouble() / edge)
            (BEEP_LEVEL * fade * sin(2 * PI * 1_000 * i / RATE)).toInt().toShort()
        }
    }

    fun bytes(samples: ShortArray): ByteArray {
        val out = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        out.asShortBuffer().put(samples)
        return out.array()
    }

    fun durationMs(byteCount: Long): Long = if (byteCount <= 0L) 0L else (byteCount / 2L) * 1_000L / RATE

    /**
     * Cleans a microphone recording for the phone line: removes low-frequency handling rumble,
     * trims leading/trailing silence (keeping a short natural pad), normalizes speech loudness so
     * callers hear it clearly over PSTN, and applies soft limiting + click-free edge fades.
     * Returns an empty array if no usable speech was captured.
     */
    fun trimAndNormalize(samples: ShortArray): ShortArray {
        if (samples.size < MIN_SPEECH_SAMPLES) return ShortArray(0)
        // 1-pole high-pass (~80 Hz) removes DC offset and handheld mic thumps
        val a = 1f / (1f + 2f * PI.toFloat() * 80f / RATE)
        val clean = FloatArray(samples.size)
        var prevIn = 0f
        var prevOut = 0f
        for (i in samples.indices) {
            val x = samples[i] / 32768f
            prevOut = a * (prevOut + x - prevIn)
            prevIn = x
            clean[i] = prevOut
        }

        val frameSize = RATE / 50 // 20 ms
        val frameCount = clean.size / frameSize
        if (frameCount == 0) return ShortArray(0)
        val frameRms = FloatArray(frameCount)
        var peakRms = 0f
        for (f in 0 until frameCount) {
            var sum = 0f
            val base = f * frameSize
            for (i in 0 until frameSize) {
                val v = clean[base + i]
                sum += v * v
            }
            val rms = kotlin.math.sqrt(sum / frameSize)
            frameRms[f] = rms
            if (rms > peakRms) peakRms = rms
        }
        if (peakRms < MIN_VOICE_RMS) return ShortArray(0)

        val threshold = maxOf(MIN_VOICE_RMS * 0.7f, peakRms * 0.08f)
        val firstFrame = frameRms.indexOfFirst { it >= threshold }
        val lastFrame = frameRms.indexOfLast { it >= threshold }
        if (firstFrame < 0 || lastFrame < firstFrame) return ShortArray(0)

        val speechFrames = lastFrame - firstFrame + 1
        if (speechFrames * frameSize < MIN_SPEECH_SAMPLES) return ShortArray(0)

        val padSamples = RATE * TRIM_PAD_MS / 1_000
        val start = (firstFrame * frameSize - padSamples).coerceAtLeast(0)
        val end = ((lastFrame + 1) * frameSize + padSamples).coerceAtMost(clean.size)
        val length = end - start

        // Level by active frames only so pauses don't drag loudness up or down
        var activeSqSum = 0.0
        var activeCount = 0
        for (f in firstFrame..lastFrame) {
            if (frameRms[f] >= threshold) {
                activeSqSum += frameRms[f] * frameRms[f]
                activeCount++
            }
        }
        val activeRms = if (activeCount > 0) kotlin.math.sqrt(activeSqSum / activeCount).toFloat() else peakRms
        val gain = (TARGET_VOICE_RMS / activeRms.coerceAtLeast(1e-4f)).coerceIn(0.4f, MAX_VOICE_GAIN)
        val fadeSamples = (RATE * EDGE_FADE_MS / 1_000).coerceAtMost(length / 4)

        return ShortArray(length) { idx ->
            var v = clean[start + idx] * gain
            // Soft knee limiter above 0.82 so peaks never harshly clip on cellular codecs
            val absV = kotlin.math.abs(v)
            if (absV > LIMIT_KNEE) {
                val excess = absV - LIMIT_KNEE
                val limited = LIMIT_KNEE + (LIMIT_CEIL - LIMIT_KNEE) * (excess / (excess + (LIMIT_CEIL - LIMIT_KNEE)))
                v = if (v >= 0f) limited else -limited
            }
            if (fadeSamples > 0) {
                val fadeIn = if (idx < fadeSamples) idx.toFloat() / fadeSamples else 1f
                val fadeOut = if (idx >= length - fadeSamples) (length - 1 - idx).toFloat() / fadeSamples else 1f
                v *= minOf(fadeIn, fadeOut)
            }
            (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
    }

    private const val BEEP_LEVEL = 8_000
    private const val MIN_SPEECH_SAMPLES = RATE * 300 / 1_000
    private const val TRIM_PAD_MS = 120
    private const val EDGE_FADE_MS = 12
    private const val MIN_VOICE_RMS = 0.012f
    private const val TARGET_VOICE_RMS = 0.18f
    private const val MAX_VOICE_GAIN = 8f
    private const val LIMIT_KNEE = 0.82f
    private const val LIMIT_CEIL = 0.94f
}
