package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSearchTest {
    private data class FakeCall(
        val id: Long,
        val who: String,
        val durationMs: Long,
        val how: String? = null,
        val meta: CallMeta? = null,
    )

    private val calls = listOf(
        FakeCall(
            id = 1,
            who = "Asha Didi",
            durationMs = 7 * 60_000L,
            how = "You called",
            meta = CallMeta(
                isMessage = false,
                summary = "• Pay electricity bill tonight",
                transcriptText = "हाँ दीदी छह बजे तक पहुँच जाऊँगा",
            ),
        ),
        FakeCall(
            id = 2,
            who = "Courier",
            durationMs = 45_000L,
            how = null,
            meta = CallMeta(
                isMessage = true,
                summary = "• Parcel waiting at gate",
                transcriptText = "Your parcel is at gate 2",
            ),
        ),
        FakeCall(
            id = 3,
            who = "Unknown caller",
            durationMs = 4 * 60_000L,
            how = "Screened, then you picked up",
            meta = CallMeta(
                isMessage = false,
                summary = "• Bank confirmation call",
                transcriptText = "Calling regarding credit card delivery",
            ),
        ),
        FakeCall(
            id = 4,
            who = "Mummy",
            durationMs = 2 * 60_000L,
            how = "You picked up",
            meta = CallMeta(isMessage = false, summary = "• Diwali plans"),
        ),
        FakeCall(
            id = 5,
            who = "Swiggy delivery",
            durationMs = 35_000L,
            how = null,
            meta = CallMeta(
                isMessage = false,
                isTapTalk = true,
                summary = "• Left order with guard",
                transcriptText = "Sir order at gate You: Please leave with guard",
            ),
        ),
    )

    private fun runFilter(query: String, filter: CallFilter): List<Long> {
        val terms = CallSearch.parseTerms(query)
        return calls.filter { CallSearch.matches(it.who, it.durationMs, it.how, it.meta, terms, filter) }.map { it.id }
    }

    @Test
    fun filtersByCategory() {
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), runFilter("", CallFilter.All))
        assertEquals(listOf(5L), runFilter("", CallFilter.TapTalk))
        assertEquals(listOf(2L), runFilter("", CallFilter.Messages))
        assertEquals(listOf(3L), runFilter("", CallFilter.Screened))
        assertEquals(listOf(1L, 3L), runFilter("", CallFilter.Long))
    }

    @Test
    fun searchesCallerNameSummaryAndTranscript() {
        assertEquals(listOf(1L), runFilter("asha", CallFilter.All))
        assertEquals(listOf(1L), runFilter("electricity bill", CallFilter.All))
        assertEquals(listOf(2L), runFilter("gate 2", CallFilter.All))
        assertEquals(listOf(1L), runFilter("पहुँच", CallFilter.All))
        assertEquals(listOf(3L), runFilter("credit card", CallFilter.Screened))
        assertEquals(emptyList<Long>(), runFilter("credit card", CallFilter.Messages))
        assertEquals(listOf(5L), runFilter("guard", CallFilter.TapTalk))
        assertEquals(emptyList<Long>(), runFilter("guard", CallFilter.Messages))
        assertEquals(listOf(1L), runFilter("asha bill", CallFilter.Long))
    }

    @Test
    fun callKindLabelsAreConciseAndAccurate() {
        assertEquals("Tap & Talk", CallSearch.callKindLabel(null, isMessage = false, isTapTalk = true))
        assertEquals("Tap & Talk", CallSearch.callKindLabel(null, isMessage = true, isTapTalk = true))
        assertEquals("Message", CallSearch.callKindLabel(null, isMessage = true))
        assertEquals("Message", CallSearch.callKindLabel("You picked up", isMessage = true))
        assertEquals("You called", CallSearch.callKindLabel("You called", isMessage = false))
        assertEquals("Picked up", CallSearch.callKindLabel("You picked up", isMessage = false))
        assertEquals("Screened", CallSearch.callKindLabel("Screened, then you picked up", isMessage = false))
        assertNull(CallSearch.callKindLabel(null, isMessage = false))
    }

    @Test
    fun playbackSpeedCyclesCleanly() {
        assertEquals(1.25f, CallSearch.nextSpeed(1f), 0.001f)
        assertEquals(1.5f, CallSearch.nextSpeed(1.25f), 0.001f)
        assertEquals(2f, CallSearch.nextSpeed(1.5f), 0.001f)
        assertEquals(1f, CallSearch.nextSpeed(2f), 0.001f)
        assertEquals("1x", CallSearch.speedLabel(1f))
        assertEquals("1.25x", CallSearch.speedLabel(1.25f))
        assertEquals("1.5x", CallSearch.speedLabel(1.5f))
        assertEquals("2x", CallSearch.speedLabel(2f))
    }

    @Test
    fun shareTextIncludesHeaderSummaryAndTranscript() {
        val text = CallSearch.formatShareText(
            who = "Asha Didi",
            at = 0L,
            durationMs = 7 * 60_000L,
            summary = "• Bring sweets",
            lines = listOf(Line(null, 0, "See you at 6"), Line(null, 65_000, "Don't forget sweets")),
            dateFormatter = { "Today · 3:15 PM" },
        )
        assertTrue(text.startsWith("Asha Didi · Today · 3:15 PM (7 min)"))
        assertTrue("In short\n• Bring sweets" in text)
        assertTrue("What was said\nSee you at 6\n\nDon't forget sweets" in text)
    }

    @Test
    fun formatsStorageBytesReadable() {
        assertEquals("0 MB", CallSearch.formatStorageBytes(0))
        assertEquals("512 KB", CallSearch.formatStorageBytes(512_000))
        assertEquals("14.5 MB", CallSearch.formatStorageBytes(14_500_000))
        assertEquals("1.25 GB", CallSearch.formatStorageBytes(1_250_000_000))
    }

    @Test
    fun callAssistReadyRequiresEnabledPreferenceAndRuntimeCapabilities() {
        assertTrue(CallAssist.isReady(enabled = true, speechSupported = true, shellConnected = true, audioWorks = true))
        assertFalse(CallAssist.isReady(enabled = false, speechSupported = true, shellConnected = true, audioWorks = true))
        assertFalse(CallAssist.isReady(enabled = true, speechSupported = false, shellConnected = true, audioWorks = true))
        assertFalse(CallAssist.isReady(enabled = true, speechSupported = true, shellConnected = false, audioWorks = true))
        assertFalse(CallAssist.isReady(enabled = true, speechSupported = true, shellConnected = true, audioWorks = false))
    }

    @Test
    fun ivrIsDisabledWhileHoldRemainsAllowed() {
        assertFalse(CallAssist.IVR_ENABLED)
        assertFalse(CallAssist.isModeAllowed(CallAssist.Mode.Ivr))
        assertFalse(CallAssist.isModeAllowed(CallAssist.Mode.Off))
        assertTrue(CallAssist.isModeAllowed(CallAssist.Mode.Hold))
    }
}
