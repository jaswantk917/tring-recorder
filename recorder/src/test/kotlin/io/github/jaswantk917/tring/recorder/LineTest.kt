package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineTest {
    @Test
    fun `a line heard below half sure is unclear`() = assertTrue(Line(false, 0, "बस", 0.49f).unsure)

    @Test
    fun `a line heard half sure or better is kept plain`() = assertFalse(Line(true, 0, "अच्छा यहाँ पे पेड़ बैठ सकता है", 0.5f).unsure)

    @Test
    fun `an old line without a confidence is kept plain`() = assertFalse(Line(null, 0, "hello").unsure)

    @Test
    fun `a saved line reads with nobody named, whatever side was guessed`() {
        assertEquals(Line(null, 1_000, "हलो", 0.9f), Line.read("T\t1000\t0.9\tहलो"))
        assertEquals(Line(null, 2_000, "हाँ", 0.8f), Line.read("Y\t2000\t0.8\tहाँ"))
    }

    @Test
    fun `a row from before confidences is not read`() = assertNull(Line.read("T\t1000\tहलो"))

    @Test
    fun `lines of the same minute make one paragraph, in order`() {
        val first = Line(null, 2_000, "हलो")
        val second = Line(null, 59_999, "हाँ")
        assertEquals(listOf(Minute(0, listOf(first, second))), Minute.of(listOf(first, second)))
    }

    @Test
    fun `a new minute starts a new paragraph and a silent minute shows nothing`() {
        val minutes = Minute.of(listOf(Line(null, 59_999, "a"), Line(null, 60_000, "b"), Line(null, 185_000, "c")))
        assertEquals(listOf(0, 1, 3), minutes.map { it.index })
        assertEquals(listOf(0, 60_000, 180_000), minutes.map { it.atMs })
    }

    @Test
    fun `no lines make no paragraphs`() = assertEquals(emptyList<Minute>(), Minute.of(emptyList()))

    @Test
    fun `a sided line preserves caller and user sides when keepSide is enabled`() {
        assertEquals(Line(true, 1_000, "Order at gate", 1f), Line.read("T\t1000\t1.0\tOrder at gate", keepSide = true))
        assertEquals(Line(false, 2_500, "You: Leave with guard", 1f), Line.read("Y\t2500\t1.0\tYou: Leave with guard", keepSide = true))
        assertEquals(Line(null, 3_000, "Plain note", 0.9f), Line.read("-\t3000\t0.9\tPlain note", keepSide = true))
    }

    @Test
    fun `bubbleText strips You prefix only on user turns`() {
        assertEquals("Leave with guard", Line(false, 2_000, "You: Leave with guard").bubbleText)
        assertEquals("You: quoted by caller", Line(true, 1_000, "You: quoted by caller").bubbleText)
    }

    @Test
    fun `Notes preserves 2-sided Tap & Talk transcripts while keeping plain notes backward compatible`() {
        val root = java.nio.file.Files.createTempDirectory("notes-test").toFile().apply { deleteOnExit() }
        val notes = Notes(null, root)

        // Plain call note (no keepSides): sides stay null for backward compatibility
        notes.saveTranscript(10L, listOf(Line(true, 0, "Hello"), Line(false, 2_000, "Hi")))
        val plain = notes.transcript(10L)!!
        assertEquals(listOf(null, null), plain.map { it.them })

        // Tap & Talk note (keepSides = true): sides survive disk round-trip
        val chat = listOf(
            Line(true, 1_000, "Swiggy order at gate"),
            Line(false, 3_000, "You: Please leave with guard"),
            Line(true, 5_500, "Okay sir"),
        )
        notes.saveTranscript(20L, chat, keepSides = true)
        notes.markTapTalk(20L)
        assertTrue(notes.isTapTalk(20L))
        assertFalse(notes.isMessage(20L))

        val restored = notes.transcript(20L)!!
        assertEquals(listOf(true, false, true), restored.map { it.them })
        assertEquals("Please leave with guard", restored[1].bubbleText)
        assertEquals("Swiggy order at gate\nYou: Please leave with guard\nOkay sir", Minute.plain(restored))

        // Voicemail marker is distinct from Tap & Talk, and forget clears both
        notes.markMessage(30L)
        assertTrue(notes.isMessage(30L))
        assertFalse(notes.isTapTalk(30L))

        notes.forget(20L)
        assertFalse(notes.isTapTalk(20L))
        assertNull(notes.transcript(20L))
    }
}
