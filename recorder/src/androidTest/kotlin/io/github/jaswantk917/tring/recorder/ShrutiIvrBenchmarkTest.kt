package io.github.jaswantk917.tring.recorder

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Benchmarks Tring++'s bundled offline [Shruti] ASR + [IvrParser] on real 16 kHz mono PCM call
 * recordings pushed to `files/ivr_test/` — runs ~10-20x faster than real time on Pixel 9.
 */
class ShrutiIvrBenchmarkTest {
    @Test
    fun benchmarkShrutiAndIvrParserOnRealCalls() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.filesDir, "ivr_test")
        val clips = dir.listFiles { f -> f.extension == "pcm" }?.sortedBy { it.name }.orEmpty()
        assumeTrue("Push 16kHz mono .pcm files to ${dir.absolutePath}", clips.isNotEmpty())

        val keywords = listOf(
            "press", "English", "Hindi", "dabaen", "dabaiye", "star", "hash",
            "JioTunes", "recharge", "balance", "prepaid", "postpaid", "customer care",
            "credit card", "debit card", "UPI", "main menu", "previous menu",
        )
        val sb = StringBuilder()
        sb.appendLine("=== SHRUTI + IVRPARSER BENCHMARK (real PCM, 10s rolling windows) ===")

        for (clip in clips) {
            val raw = clip.readBytes()
            val samples = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val floats = FloatArray(samples.remaining()) { samples.get(it) / 32_768f }
            val totalSec = floats.size / 16_000
            sb.appendLine()
            sb.appendLine("--- CLIP: ${clip.name} (${totalSec}s) ---")

            val windowSamples = 10 * 16_000
            val fullText = StringBuilder()
            var start = 0
            val maxSamples = minOf(floats.size, 120 * 16_000)
            while (start < maxSamples) {
                val end = minOf(start + windowSamples, maxSamples)
                if (end - start < 16_000) break
                val chunk = floats.copyOfRange(start, end)
                val t0 = System.currentTimeMillis()
                val heard = runBlocking { Shruti.transcribe(ctx, chunk, keywords) }
                val ms = System.currentTimeMillis() - t0
                if (heard.text.isNotBlank()) {
                    if (fullText.isNotEmpty()) fullText.append(' ')
                    fullText.append(heard.text)
                }
                val opts = IvrParser.parse(fullText.toString())
                sb.appendLine("[${start / 16_000}s-${end / 16_000}s | ${ms}ms | conf=${"%.2f".format(heard.confidence)}] ${heard.text}")
                if (opts.isNotEmpty()) {
                    sb.appendLine("  -> IVR_OPTIONS: ${opts.joinToString { "${it.digit}:${it.label}" }}")
                }
                start = end
            }
            sb.appendLine("FINAL_OPTIONS: ${IvrParser.parse(fullText.toString()).joinToString { "${it.digit}:${it.label}" }}")
        }

        val report = File(dir, "shruti_report.txt")
        report.writeText(sb.toString())
        Log.i("ShrutiIvrBenchmark", sb.toString())
    }
}
