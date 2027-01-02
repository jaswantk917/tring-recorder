package io.github.jaswantk917.tring.recorder

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyDriverPolishTest {
    @Test
    fun `AppFont parses persisted names and falls back to BOLD`() {
        assertEquals(AppFont.BOLD, AppFont.parse(null))
        assertEquals(AppFont.BOLD, AppFont.parse("UNKNOWN"))
        assertEquals(AppFont.BOLD, AppFont.parse("BOLD"))
        assertEquals(AppFont.NORMAL, AppFont.parse("NORMAL"))
        assertEquals(AppFont.SYSTEM, AppFont.parse("SYSTEM"))
        assertEquals(listOf("Bold", "Normal", "System"), AppFont.entries.map { it.label })
    }

    @Test
    fun `Bold Normal and System typographies enforce expected weights and FontSynthesis None`() {
        val bold = recorderTypography(AppFont.BOLD)
        val normal = recorderTypography(AppFont.NORMAL)
        val system = recorderTypography(AppFont.SYSTEM)

        // Normal and System regular/header weights are lighter than Bold
        assertTrue(normal.titleMedium.fontWeight!!.weight < bold.titleMedium.fontWeight!!.weight)
        assertTrue(normal.headlineLarge.fontWeight!!.weight < bold.headlineLarge.fontWeight!!.weight)
        assertTrue(normal.labelLargeEmphasized.fontWeight!!.weight < bold.labelLargeEmphasized.fontWeight!!.weight)
        assertTrue(system.headlineLarge.fontWeight!!.weight < bold.headlineLarge.fontWeight!!.weight)

        // System uses the phone's default typeface while preserving bold unread/emphasized weights
        assertEquals(FontFamily.Default, system.bodyLarge.fontFamily)
        assertEquals(FontFamily.Default, system.headlineLarge.fontFamily)
        assertEquals(FontFamily.Default, system.titleMediumEmphasized.fontFamily)
        assertEquals(700, system.titleMediumEmphasized.fontWeight!!.weight)
        assertEquals(700, system.titleSmallEmphasized.fontWeight!!.weight)
        assertEquals(600, system.bodyLargeEmphasized.fontWeight!!.weight)
        assertEquals(600, system.bodyMediumEmphasized.fontWeight!!.weight)

        // Explicit FontSynthesis.None protects against double-bolding under Android Bold Text
        assertEquals(FontSynthesis.None, bold.titleMedium.fontSynthesis)
        assertEquals(FontSynthesis.None, bold.bodyLarge.fontSynthesis)
        assertEquals(FontSynthesis.None, normal.titleMedium.fontSynthesis)
        assertEquals(FontSynthesis.None, normal.titleMediumEmphasized.fontSynthesis)
        assertEquals(FontSynthesis.None, system.titleMedium.fontSynthesis)
        assertEquals(FontSynthesis.None, system.titleMediumEmphasized.fontSynthesis)
        assertEquals(FontSynthesis.None, system.bodyLargeEmphasized.fontSynthesis)
    }

    @Test
    fun `unplayed ID tracking ignores pre-existing recordings and clears when opened or played`() {
        // Fresh install / pre-existing recordings start with empty unplayed set
        val empty = UiPrefs.parseUnplayedIds(null)
        assertTrue(empty.isEmpty())
        assertFalse(101L in empty)

        // Newly saved voicemail / Tap & Talk entries are marked unplayed
        val withOne = UiPrefs.addUnplayed(empty, 501L)
        val withTwo = UiPrefs.addUnplayed(withOne, 502L)
        assertTrue(501L in withTwo)
        assertTrue(502L in withTwo)
        assertFalse(101L in withTwo) // older pre-existing call stays read

        // Round-trip through SharedPreferences String set encoding ignores malformed / negative values
        val encoded = UiPrefs.encodeUnplayedIds(withTwo) + setOf("bad", "-5")
        val decoded = UiPrefs.parseUnplayedIds(encoded)
        assertEquals(setOf(501L, 502L), decoded)

        // Opening or playing clears only that id
        val afterPlayingFirst = UiPrefs.removeUnplayed(decoded, 501L)
        assertFalse(501L in afterPlayingFirst)
        assertTrue(502L in afterPlayingFirst)
    }

    @Test
    fun `Screening Live state preserves composer draft and ending flags`() {
        val initial = Screening.Live(who = "Swiggy", stage = Screening.Stage.Meeting, meetingSession = true)
        assertEquals("", initial.draft)
        assertFalse(initial.ending)

        val withDraft = initial.copy(draft = "Leave at security gate")
        assertEquals("Leave at security gate", withDraft.draft)

        val ending = withDraft.copy(ending = true, draft = "", canReply = false)
        assertTrue(ending.ending)
        assertEquals("", ending.draft)
        assertFalse(ending.canReply)
    }

    @Test
    fun `ContextBucket maps quick reply context sets accurately`() {
        assertEquals(MeetingReplies.ContextBucket.Delivery, MeetingReplies.ContextBucket.from(setOf(MeetingReplies.CallContext.Delivery)))
        assertEquals(MeetingReplies.ContextBucket.Ride, MeetingReplies.ContextBucket.from(setOf(MeetingReplies.CallContext.Ride)))
        assertEquals(MeetingReplies.ContextBucket.General, MeetingReplies.ContextBucket.from(setOf(MeetingReplies.CallContext.General)))
        assertEquals(
            MeetingReplies.ContextBucket.All,
            MeetingReplies.ContextBucket.from(setOf(MeetingReplies.CallContext.General, MeetingReplies.CallContext.Delivery, MeetingReplies.CallContext.Ride)),
        )
    }
}
