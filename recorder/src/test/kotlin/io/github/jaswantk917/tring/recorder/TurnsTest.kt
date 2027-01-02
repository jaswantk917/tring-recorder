package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TurnsTest {
    /** [script]: one char per 20 ms frame: Y you, T them, . nobody */
    private fun turns(script: String) = Turns.from(
        FloatArray(script.length) { if (script[it] == 'T') 1f else 0f },
        BooleanArray(script.length) { script[it] != '.' },
    )

    @Test
    fun `each person's stretch is a turn`() {
        val t = turns(".....YYYYYYYYYYYYYYYYYYYY" + ".".repeat(30) + "TTTTTTTTTTTTTTTTTTTT.....")
        assertEquals(listOf(false, true), t.map { it.them })
        assertEquals(0, t[0].startMs) // 150 ms early, but not before the start
        assertEquals(500 + 150, t[0].endMs)
        assertEquals(1100 - 150, t[1].startMs)
        assertEquals(1500 + 100, t[1].endMs) // not past the end
    }

    @Test
    fun `a short pause doesn't split a turn, a long one does`() {
        assertEquals(1, turns("YYYYYYYYYYYYYYYYYYYY" + ".".repeat(30) + "YYYYYYYYYYYYYYYYYYYY").size)
        assertEquals(2, turns("YYYYYYYYYYYYYYYYYYYY" + ".".repeat(40) + "YYYYYYYYYYYYYYYYYYYY").size)
    }

    @Test
    fun `a cough isn't a turn`() = assertEquals(listOf(false), turns("YYYYYYYYYYYYYYYYYYYY.....TTTTT.....YYYYYYYYYYYYYYYYYYYY").map { it.them }.distinct())

    @Test
    fun `padding stops halfway to the neighbour`() {
        val t = turns("YYYYYYYYYYYYYYYYYYYY.....TTTTTTTTTTTTTTTTTTTT")
        assertEquals(450, t[0].endMs)
        assertEquals(450, t[1].startMs)
    }

    @Test
    fun `turns survive a round trip through a file`() {
        val t = turns(".....YYYYYYYYYYYYYYYYYYYY.....TTTTTTTTTTTTTTTTTTTT.....")
        val file = File.createTempFile("turns", ".txt").apply { deleteOnExit() }
        Turns.write(t, file)
        assertEquals(t, Turns.read(file))
    }

    @Test
    fun `a recording is listed under who the call was with`() {
        assertEquals("Asha", Recordings.who("Asha · 21 Nov, 3.16 pm.m4a"))
        assertEquals("+91 98765 43210", Recordings.who("+91 98765 43210 · 21 Nov, 3.16 pm.m4a"))
        assertEquals("Call", Recordings.who(" · 21 Nov, 3.16 pm.m4a"))
    }

    @Test
    fun `what they said while screened comes first, as them, and the call follows`() {
        val call = listOf(Turn(0, 900, them = false), Turn(1_200, 2_000, them = true))
        assertEquals(
            listOf(Turn(0, 4_000, them = true), Turn(4_000, 4_900, them = false), Turn(5_200, 6_000, them = true)),
            Turns.withLead(4_000, call),
        )
    }

    @Test
    fun `no screening, the call's turns are unchanged`() {
        val call = listOf(Turn(0, 900, them = false))
        assertEquals(call, Turns.withLead(0, call))
    }

    @Test
    fun `fromPcm produces empty turns on pure silence and real turns on speech bursts`() {
        val silence = Pcm.bytes(Pcm.silence(2_000))
        assertEquals(emptyList<Turn>(), Turns.fromPcm(silence))

        // 1s silence + 1s voice tone + 1.2s silence + 1s voice tone + 0.8s silence = 5s total
        val tone = ShortArray(Pcm.RATE) { i -> (6_000 * kotlin.math.sin(2 * kotlin.math.PI * 440 * i / Pcm.RATE)).toInt().toShort() }
        val raw = Pcm.silence(1_000) + tone + Pcm.silence(1_200) + tone + Pcm.silence(800)
        val turns = Turns.fromPcm(Pcm.bytes(raw), them = true)

        assertEquals(2, turns.size)
        assertEquals(listOf(true, true), turns.map { it.them })
        val bars = Timeline.bars(turns, lengthMs = 5_000, count = 25)
        // Waveform must rise during speech bursts and drop to rest in silence (not flat)
        assertTrue("expected non-flat waveform", bars.max() > 0.6f && bars.min() == 0.1f)
    }

    @Test
    fun `fromPcm detects continuous speech without getting suppressed by adaptive noise floor`() {
        val continuous = ShortArray(Pcm.RATE * 2) { i -> (4_500 * kotlin.math.sin(2 * kotlin.math.PI * 300 * i / Pcm.RATE)).toInt().toShort() }
        val turns = Turns.fromPcm(Pcm.bytes(continuous), them = true)
        assertEquals(1, turns.size)
        assertEquals(0, turns[0].startMs)
        assertEquals(2_000, turns[0].endMs)
    }
}
