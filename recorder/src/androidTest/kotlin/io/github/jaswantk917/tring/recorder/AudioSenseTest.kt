package io.github.jaswantk917.tring.recorder

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** Verifies Silero VAD ONNX + 4 KB HoldClassifier on real device audio (silence, music chord, TTS speech). */
class AudioSenseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun sileroVadSeparatesSilenceMusicAndSpeech() = runBlocking {
        AudioSense.open(context).use { sense ->
            // 1. Silence (1.2 s) -> Silence
            val quiet = Pcm.bytes(Pcm.silence(1_200))
            assertEquals(AudioSense.Kind.Silence, sense.feedPcm16(quiet))

            // 2. Instrumental hold-music chord (C-major triad, 1.8 s) -> HoldMusic (non-speech)
            val n = (Pcm.RATE * 1.8).toInt()
            val chord = ShortArray(n) { i ->
                val t = i.toDouble() / Pcm.RATE
                val s = (sin(2 * PI * 261.63 * t) + sin(2 * PI * 329.63 * t) + sin(2 * PI * 392.0 * t)) / 3.0
                (s * 0.25 * 32767).toInt().toShort()
            }
            assertEquals(AudioSense.Kind.HoldMusic, sense.feedPcm16(Pcm.bytes(chord)))

            // 3. Real Hindi TTS speech -> Speech
            val spoken = Pcm.bytes(TestSpeech.say(context, TestSpeech.FIRST))
            var sawSpeech = false
            var at = 0
            while (at < spoken.size) {
                val end = minOf(at + 1_280, spoken.size)
                if (sense.feedPcm16(spoken.copyOfRange(at, end)) == AudioSense.Kind.Speech) sawSpeech = true
                at = end
            }
            assertTrue("expected Silero VAD to detect Speech in TTS clip (last prob=${sense.lastSpeechProb})", sawSpeech)
        }
    }

    @Test
    fun holdClassifierAssetLoadsAndScoresOnDevice() {
        val model = HoldClassifier.load(context)
        assertEquals(
            HoldClassifier.Kind.HoldLoop,
            model.classify("Your call is important to us, please stay on the line").kind,
        )
        assertEquals(
            HoldClassifier.Kind.Human,
            model.classify("Hello sir, my name is Priya, how may I help you today?").kind,
        )
    }
}
