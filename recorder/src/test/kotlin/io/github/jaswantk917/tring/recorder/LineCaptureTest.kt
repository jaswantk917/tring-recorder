package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class LineCaptureTest {

    @Test
    fun `header round-trips all valid strategies and channel counts in little-endian`() {
        val valid = listOf(
            LineCapture.STRATEGY_DUAL_UPLINK_DOWNLINK to 2,
            LineCapture.STRATEGY_VOICE_CALL_MONO to 1,
            LineCapture.STRATEGY_VOICE_CALL_STEREO to 2,
            LineCapture.STRATEGY_DUAL_MIC_DOWNLINK to 2,
            LineCapture.STRATEGY_MIC to 1,
            LineCapture.STRATEGY_MIC to 2,
        )
        for ((strategy, channels) in valid) {
            val encoded = LineCapture.encodeHeader(strategy, channels)
            assertEquals(LineCapture.HEADER_BYTES, encoded.size)
            assertEquals("TRCR", String(encoded, 0, 4, Charsets.US_ASCII))
            val bb = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(LineCapture.HEADER_VERSION, bb.getInt(4))
            assertEquals(strategy, bb.getInt(8))
            assertEquals(channels, bb.getInt(12))

            val decoded = LineCapture.decodeHeader(encoded)
            assertNotNull("expected valid header for strategy=$strategy ch=$channels", decoded)
            assertEquals(LineCapture.Header(LineCapture.HEADER_VERSION, strategy, channels), decoded)
        }
    }

    @Test
    fun `header decoder rejects corrupt, truncated, unsupported, or mismatched headers`() {
        assertNull(LineCapture.decodeHeader(ByteArray(0)))
        assertNull(LineCapture.decodeHeader(ByteArray(15)))

        val badMagic = LineCapture.encodeHeader(LineCapture.STRATEGY_DUAL_UPLINK_DOWNLINK, 2)
        badMagic[3] = 'X'.code.toByte()
        assertNull(LineCapture.decodeHeader(badMagic))

        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(LineCapture.STRATEGY_DUAL_UPLINK_DOWNLINK, 2, version = 0)))
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(LineCapture.STRATEGY_DUAL_UPLINK_DOWNLINK, 2, version = 2)))
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(0, 2)))
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(6, 2)))
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(LineCapture.STRATEGY_MIC, 0)))
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(LineCapture.STRATEGY_MIC, 3)))

        // Strategy / channel consistency
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(LineCapture.STRATEGY_DUAL_UPLINK_DOWNLINK, 1)))
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(LineCapture.STRATEGY_DUAL_MIC_DOWNLINK, 1)))
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(LineCapture.STRATEGY_VOICE_CALL_MONO, 2)))
        assertNull(LineCapture.decodeHeader(LineCapture.encodeHeader(LineCapture.STRATEGY_VOICE_CALL_STEREO, 1)))
    }

    @Test
    fun `strategy labels and dual-track classification are accurate`() {
        val labels = (1..5).map { LineCapture.strategyLabel(it) }
        assertEquals(5, labels.toSet().size)
        assertTrue(labels.all { it.isNotBlank() && !it.startsWith("unknown") })
        assertTrue(LineCapture.strategyLabel(99).startsWith("unknown"))

        assertTrue(LineCapture.isDualTrack(LineCapture.STRATEGY_DUAL_UPLINK_DOWNLINK))
        assertTrue(LineCapture.isDualTrack(LineCapture.STRATEGY_DUAL_MIC_DOWNLINK))
        assertFalse(LineCapture.isDualTrack(LineCapture.STRATEGY_VOICE_CALL_MONO))
        assertFalse(LineCapture.isDualTrack(LineCapture.STRATEGY_VOICE_CALL_STEREO))
        assertFalse(LineCapture.isDualTrack(LineCapture.STRATEGY_MIC))
        assertFalse(LineCapture.isDualTrack(0))
    }

    @Test
    fun `dual-track analysis attributes alternating You and Them turns cleanly`() {
        // 50 frames = 1 second each: silence, You, silence, Them, silence, You, silence
        val stereo = buildStereo(
            silenceFrames(25),
            toneStereoFrames(50, youAmp = 9_000, themAmp = 0),
            silenceFrames(45),
            toneStereoFrames(50, youAmp = 0, themAmp = 4_500),
            silenceFrames(45),
            toneStereoFrames(50, youAmp = 8_000, themAmp = 0),
            silenceFrames(25),
        )

        val result = LineCapture.mixDualPcm(stereo)
        assertEquals(listOf(false, true, false), result.turns.map { it.them })
        assertEquals(stereo.size / 2, result.pcm.size)
        assertTrue(result.turns[0].startMs in 300..550)
        assertTrue(result.turns[1].startMs in 2_100..2_500)
        assertTrue(result.turns[2].startMs in 4_000..4_450)
    }

    @Test
    fun `dual-track analysis produces no turns on pure silence or steady low room hiss`() {
        val pureSilence = ShortArray(Mixdown.FRAME * 2 * 100)
        val silentResult = LineCapture.mixDualPcm(pureSilence)
        assertTrue(silentResult.turns.isEmpty())
        assertFalse(silentResult.analysis.talking.any { it })

        // Steady -56 dBFS room noise on both channels must never trigger false speech
        val frames = 100
        val youEnergy = FloatArray(frames) { 2.5e-6f }
        val themEnergy = FloatArray(frames) { 2.5e-6f }
        val analysis = LineCapture.analyzeDualChannels(youEnergy, themEnergy)
        assertFalse(analysis.talking.any { it })
        assertTrue(Turns.from(analysis.caller, analysis.talking).isEmpty())
    }

    @Test
    fun `dual-track attributes speakerphone bleed on mic to Them when downlink is active`() {
        // Strategy 4 scenario: You speak loudly on ch0; later Them speaks on ch1 (digital downlink)
        // with weaker speakerphone acoustic bleed leaking into ch0 (mic).
        val stereo = buildStereo(
            silenceFrames(25),
            toneStereoFrames(50, youAmp = 10_000, themAmp = 0),
            silenceFrames(45),
            // Them on downlink (amp 5_000) bleeding weakly into mic (amp 900)
            toneStereoFrames(50, youAmp = 900, themAmp = 5_000, youHz = 440.0, themHz = 440.0),
            silenceFrames(25),
        )

        val result = LineCapture.mixDualPcm(stereo)
        assertEquals(listOf(false, true), result.turns.map { it.them })
    }

    @Test
    fun `dual-track detects continuous monologue without suppression and respects leadMs`() {
        // 2 seconds of continuous Them speech (no silence frames at all)
        val stereo = toneStereoFrames(100, youAmp = 0, themAmp = 5_000)
        val result = LineCapture.mixDualPcm(stereo, leadMs = 3_000)
        assertEquals(2, result.turns.size)
        assertEquals(Turn(0, 3_000, them = true), result.turns[0])
        assertEquals(true, result.turns[1].them)
        assertEquals(3_000, result.turns[1].startMs)
        assertEquals(5_000, result.turns[1].endMs)
    }

    @Test
    fun `dual-track lifts quiet caller cleanly without earpiece 64x distortion`() {
        assertTrue(LineCapture.DUAL_YOU_MAX_GAIN in 6f..12f)
        assertTrue(LineCapture.DUAL_THEM_MAX_GAIN in 8f..12f)

        val quietAmp = 1_200 // ~ -29 dBFS
        val stereo = buildStereo(
            silenceFrames(20),
            toneStereoFrames(80, youAmp = 0, themAmp = quietAmp, themHz = 350.0),
            silenceFrames(20),
        )
        val result = LineCapture.mixDualPcm(stereo)
        assertEquals(listOf(true), result.turns.map { it.them })

        // Measure output RMS in the middle of the speech region (after leveler settles)
        val startSample = 50 * Mixdown.FRAME
        val endSample = 90 * Mixdown.FRAME
        val outRms = rms(result.pcm, startSample, endSample)
        val inRms = quietAmp / sqrt(2.0) / 32768.0
        assertTrue("expected quiet caller to be lifted (in=$inRms out=$outRms)", outRms > inRms * 2.0)
        assertTrue("expected output not to clip/distort (out=$outRms)", outRms < 0.6f)
    }

    @Test
    fun `softClip is transparent below knee, odd-symmetric, monotonic, and strictly bounded`() {
        for (x in listOf(-0.8f, -0.5f, -0.1f, 0f, 0.1f, 0.5f, 0.8f)) {
            assertEquals(x, LineCapture.softClip(x), 1e-6f)
        }
        var prev = -1f
        for (step in -200..200) {
            val x = step / 20f // -10.0 .. +10.0
            val y = LineCapture.softClip(x)
            assertTrue("softClip($x)=$y must stay strictly inside (-1, 1)", abs(y) < 0.97f)
            assertTrue("softClip must be monotonic at $x: $y < $prev", y >= prev - 1e-6f)
            assertEquals(-y, LineCapture.softClip(-x), 1e-6f)
            prev = y
        }
    }

    @Test
    fun `double-talk at near full scale never overflows or hard-clips`() {
        // Both channels near full scale simultaneously
        val stereo = buildStereo(
            silenceFrames(10),
            toneStereoFrames(60, youAmp = 28_000, themAmp = 28_000, youHz = 300.0, themHz = 520.0),
            silenceFrames(10),
        )
        val result = LineCapture.mixDualPcm(stereo)
        val maxAbs = result.pcm.maxOf { abs(it.toInt()) }
        assertTrue("expected strong audible signal, got maxAbs=$maxAbs", maxAbs > 10_000)
        // Strictly inside soft-clip ceiling (0.96 * 32767 = 31456), never hitting hard clip 32767
        assertTrue("expected soft-clipped ceiling < 32000, got maxAbs=$maxAbs", maxAbs < 32_000)
    }

    @Test
    fun `cancel deletes scratch and leaves keep and stats untouched`() {
        val dir = java.nio.file.Files.createTempDirectory("line-capture-cancel-test").toFile()
        try {
            val scratch = File(dir, "call-1.pcm").apply { writeBytes(ByteArray(1_024) { 7 }) }
            val keep = File(dir, "last-call.pcm").apply { writeText("previous-call") }
            val stats = File(dir, "calls.log").apply { writeText("existing-entry\n") }

            val capture = LineCapture(scratch = scratch, keep = keep, stats = stats)
            capture.cancel(shell = null)

            assertFalse("scratch must be deleted on cancel", scratch.exists())
            assertEquals("previous-call", keep.readText())
            assertEquals("existing-entry\n", stats.readText())
            assertEquals(0, capture.strategy)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun silenceFrames(frames: Int): ShortArray = ShortArray(frames * Mixdown.FRAME * 2)

    private fun toneStereoFrames(
        frames: Int,
        youAmp: Int,
        themAmp: Int,
        youHz: Double = 320.0,
        themHz: Double = 480.0,
    ): ShortArray {
        val samples = frames * Mixdown.FRAME
        val out = ShortArray(samples * 2)
        for (i in 0 until samples) {
            out[i * 2] = (youAmp * sin(2.0 * PI * youHz * i / Mixdown.RATE)).toInt().toShort()
            out[i * 2 + 1] = (themAmp * sin(2.0 * PI * themHz * i / Mixdown.RATE)).toInt().toShort()
        }
        return out
    }

    private fun buildStereo(vararg parts: ShortArray): ShortArray {
        val total = parts.sumOf { it.size }
        val out = ShortArray(total)
        var pos = 0
        for (part in parts) {
            System.arraycopy(part, 0, out, pos, part.size)
            pos += part.size
        }
        return out
    }

    private fun rms(samples: ShortArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (i in from until to) {
            val v = samples[i] / 32768.0
            sum += v * v
        }
        return sqrt(sum / (to - from))
    }
}
