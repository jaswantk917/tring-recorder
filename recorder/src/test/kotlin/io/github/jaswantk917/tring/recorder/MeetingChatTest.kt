package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class MeetingChatTest {
    @Test
    fun `partial caller speech updates one live bubble until you reply`() {
        val chat = MeetingTranscript()
        val first = chat.onCallerWords("Sir Swiggy", elapsedMs = 1_000)
        assertEquals(1, first.size)
        assertTrue((first[0] as MeetingTranscript.Entry.Caller).live)

        val updated = chat.onCallerWords("Sir Swiggy order at main gate", elapsedMs = 2_000)
        assertEquals(1, updated.size)
        assertEquals("Sir Swiggy order at main gate", updated[0].text)
        assertEquals(1_000, updated[0].atMs)
    }

    @Test
    fun `sending a reply splits the next caller words into a fresh bubble`() {
        val chat = MeetingTranscript()
        chat.onCallerWords("Swiggy order at gate", elapsedMs = 1_500)

        val (replyId, afterReply) = chat.addReply("Please leave with guard", elapsedMs = 3_000, recordedVoice = true)
        assertEquals(2, afterReply.size)
        assertFalse((afterReply[0] as MeetingTranscript.Entry.Caller).live)
        val you = afterReply[1] as MeetingTranscript.Entry.You
        assertEquals(replyId, you.id)
        assertEquals(MeetingTranscript.ReplyState.Preparing, you.state)
        assertTrue(you.recordedVoice)

        val afterSpeaking = chat.updateReply(replyId, MeetingTranscript.ReplyState.Spoken)
        assertEquals(MeetingTranscript.ReplyState.Spoken, (afterSpeaking[1] as MeetingTranscript.Entry.You).state)

        val next = chat.onCallerWords("Swiggy order at gate Okay sir handing to guard", elapsedMs = 6_000)
        assertEquals(3, next.size)
        val third = next[2] as MeetingTranscript.Entry.Caller
        assertEquals("Okay sir handing to guard", third.text)
        assertTrue(third.live)
    }

    @Test
    fun `recognizer reset recovers without crashing`() {
        val chat = MeetingTranscript()
        chat.onCallerWords("Longer initial sentence from caller", elapsedMs = 1_000)
        chat.addReply("One moment", elapsedMs = 2_000)

        val afterReset = chat.onCallerWords("Hello?", elapsedMs = 4_000)
        assertEquals(3, afterReset.size)
        assertEquals("Hello?", afterReset[2].text)
    }

    @Test
    fun `saved transcript lines prefix user replies cleanly`() {
        val chat = MeetingTranscript()
        chat.onCallerWords("Are you home?", elapsedMs = 500)
        chat.addReply("In a meeting, call you back", elapsedMs = 2_000)
        chat.onCallerWords("Are you home? Okay talk later", elapsedMs = 4_500)

        val saved = chat.toSavedLines()
        assertEquals(3, saved.size)
        assertEquals("Are you home?", saved[0].text)
        assertEquals(true, saved[0].them)
        assertEquals("You: In a meeting, call you back", saved[1].text)
        assertEquals(false, saved[1].them)
        assertEquals("Okay talk later", saved[2].text)
        assertEquals(true, saved[2].them)
    }

    @Test
    fun `quick replies prioritize context-specific chips before shared fillers`() {
        val delivery = MeetingReplies.forContext(MeetingReplies.CallContext.Delivery)
        assertEquals("leave_guard", delivery.first().id)
        assertTrue(delivery.any { it.id == "one_moment" })

        val ride = MeetingReplies.forContext(MeetingReplies.CallContext.Ride)
        assertEquals("coming_2_min", ride.first().id)
        assertTrue(ride.any { it.id == "got_it" })

        val general = MeetingReplies.forContext(MeetingReplies.CallContext.General)
        assertEquals("in_meeting", general.first().id)
        assertEquals(MeetingReplies.CallContext.General, MeetingReplies.CallContext.parse("unknown"))
    }

    @Test
    fun `voice language cycles Auto to English to Hindi and back`() {
        val a = MeetingSpeaker.VoiceLang.Auto
        assertEquals(MeetingSpeaker.VoiceLang.English, a.next())
        assertEquals(MeetingSpeaker.VoiceLang.Hindi, a.next().next())
        assertEquals(MeetingSpeaker.VoiceLang.Auto, a.next().next().next())
    }

    @Test
    fun `trimAndNormalize rejects silence and short blips`() {
        assertEquals(0, Pcm.trimAndNormalize(ShortArray(Pcm.RATE)).size)
        assertEquals(0, Pcm.trimAndNormalize(ShortArray(1_000) { 8_000 }).size)
    }

    @Test
    fun `trimAndNormalize trims silence, normalizes quiet speech, and fades edges`() {
        val leadSilence = ShortArray(Pcm.RATE) // 1s silence
        val tone = ShortArray(Pcm.RATE) { i -> (1_200 * sin(2 * PI * 440 * i / Pcm.RATE)).toInt().toShort() } // 1s quiet voice
        val tailSilence = ShortArray(Pcm.RATE) // 1s silence
        val raw = leadSilence + tone + tailSilence

        val cleaned = Pcm.trimAndNormalize(raw)
        assertTrue("expected silence trimmed, got ${cleaned.size}", cleaned.size in (Pcm.RATE * 1.1).toInt()..(Pcm.RATE * 1.4).toInt())
        assertEquals(0, cleaned.first().toInt())
        assertTrue(abs(cleaned.last().toInt()) < 50)

        var sqSum = 0.0
        for (s in cleaned) {
            val f = s / 32768.0
            sqSum += f * f
        }
        val rms = sqrt(sqSum / cleaned.size)
        assertTrue("expected lifted PSTN loudness, rms=$rms", rms > 0.10)
    }

    @Test
    fun `durationMs computes length for 16kHz 16-bit mono PCM`() {
        assertEquals(0L, Pcm.durationMs(0))
        assertEquals(2_000L, Pcm.durationMs(Pcm.RATE * 2L * 2L))
    }

    @Test
    fun `reply gate allows one speaking plus one pending reply and rejects a third until promoted`() {
        val gate = ReplyGate<String>()
        assertFalse(gate.isFull)

        val (r1, item1) = gate.submit { queued ->
            assertFalse(queued)
            "first"
        }
        assertEquals(ReplyGate.Result.StartNow, r1)
        assertEquals("first", item1)
        assertTrue(gate.hasActive)
        assertFalse(gate.hasPending)
        assertFalse(gate.isFull)

        val (r2, item2) = gate.submit { queued ->
            assertTrue(queued)
            "second"
        }
        assertEquals(ReplyGate.Result.QueuedNext, r2)
        assertEquals("second", item2)
        assertTrue(gate.hasActive)
        assertTrue(gate.hasPending)
        assertTrue(gate.isFull)

        var thirdCreated = false
        val (r3, item3) = gate.submit {
            thirdCreated = true
            "third"
        }
        assertEquals(ReplyGate.Result.Full, r3)
        assertEquals(null, item3)
        assertFalse(thirdCreated)
        assertTrue(gate.isFull)

        val promoted = gate.completeActive()
        assertEquals("second", promoted)
        assertTrue(gate.hasActive)
        assertFalse(gate.hasPending)
        assertFalse(gate.isFull)

        val (r4, item4) = gate.submit { queued ->
            assertTrue(queued)
            "third"
        }
        assertEquals(ReplyGate.Result.QueuedNext, r4)
        assertEquals("third", item4)
        assertTrue(gate.isFull)

        assertEquals("third", gate.completeActive())
        assertFalse(gate.isFull)
        assertEquals(null, gate.completeActive())
        assertFalse(gate.hasActive)
        assertFalse(gate.hasPending)
    }

    @Test
    fun `reply gate clear resets active and pending slots`() {
        val gate = ReplyGate<String>()
        gate.submit { "a" }
        gate.submit { "b" }
        assertTrue(gate.isFull)

        gate.clear()
        assertFalse(gate.isFull)
        assertFalse(gate.hasActive)
        assertFalse(gate.hasPending)
        assertEquals(ReplyGate.Result.StartNow, gate.submit { "c" }.first)
    }

    @Test
    fun `screen notification subtitles reflect Tap & Talk and screening stages`() {
        val tapTalk = Screening.Live(who = "Swiggy", stage = Screening.Stage.Meeting, meetingSession = true)
        assertTrue(ScreenNotification.subtitleFor(tapTalk).contains("Tap & Talk"))
        val message = Screening.Live(who = "Mom", stage = Screening.Stage.Message)
        assertTrue(ScreenNotification.subtitleFor(message).contains("Tap to return"))
    }

    @Test
    fun `custom quick replies add edit delete and survive JSON round trip`() {
        val initial = MeetingReplies.StoredReplies()
        val added = MeetingReplies.withAddedCustom(
            stored = initial,
            label = "At reception",
            spoken = "Please leave it at reception, thank you.",
            contexts = setOf(MeetingReplies.CallContext.Delivery),
            idGenerator = { "custom_reception" },
        )!!
        val (afterAdd, created) = added
        assertEquals("custom_reception", created.id)
        assertTrue(created.custom)
        assertEquals("At reception", created.label)

        val resolvedAfterAdd = MeetingReplies.resolve(afterAdd)
        assertEquals(MeetingReplies.defaults.size + 1, resolvedAfterAdd.size)
        assertTrue(MeetingReplies.forContext(resolvedAfterAdd, MeetingReplies.CallContext.Delivery).any { it.id == "custom_reception" })
        assertFalse(MeetingReplies.forContext(resolvedAfterAdd, MeetingReplies.CallContext.Ride).any { it.id == "custom_reception" })

        // Edit custom reply label, phrase, and context bucket to All
        val (afterEdit, edited) = MeetingReplies.withUpdated(
            stored = afterAdd,
            id = created.id,
            label = "Front desk",
            spoken = "Please drop it at the front desk.",
            contexts = MeetingReplies.ContextBucket.All.contexts,
        )
        assertTrue(edited)

        // JSON persistence round-trip
        val json = MeetingReplies.serializeStored(afterEdit)
        val restored = MeetingReplies.parseStored(json)
        val restoredList = MeetingReplies.resolve(restored)
        val restoredCustom = restoredList.first { it.id == created.id }
        assertEquals("Front desk", restoredCustom.label)
        assertEquals("Please drop it at the front desk.", restoredCustom.spoken)
        assertTrue(restoredCustom.custom)
        assertTrue(MeetingReplies.forContext(restoredList, MeetingReplies.CallContext.Ride).any { it.id == created.id })

        // Built-in replies cannot be deleted via deleteCustom, custom replies can
        assertFalse(MeetingReplies.withDeletedCustom(restored, "leave_guard").second)
        val (afterDelete, deleted) = MeetingReplies.withDeletedCustom(restored, created.id)
        assertTrue(deleted)
        assertEquals(MeetingReplies.defaults.size, MeetingReplies.resolve(afterDelete).size)
    }

    @Test
    fun `built-in quick replies can be edited and reset back to defaults`() {
        val initial = MeetingReplies.StoredReplies()
        val (edited, changed) = MeetingReplies.withUpdated(
            stored = initial,
            id = "leave_guard",
            label = "Drop with security",
            spoken = "Please drop the parcel with building security.",
            contexts = setOf(MeetingReplies.CallContext.Delivery),
        )
        assertTrue(changed)
        assertTrue("leave_guard" in edited.overrides)

        val roundTripped = MeetingReplies.parseStored(MeetingReplies.serializeStored(edited))
        val updatedReply = MeetingReplies.resolve(roundTripped).first { it.id == "leave_guard" }
        assertEquals("Drop with security", updatedReply.label)
        assertFalse(updatedReply.custom)

        val (resetOne, wasReset) = MeetingReplies.withResetBuiltIn(roundTripped, "leave_guard")
        assertTrue(wasReset)
        assertFalse("leave_guard" in resetOne.overrides)
        assertEquals("Leave with guard", MeetingReplies.resolve(resetOne).first { it.id == "leave_guard" }.label)

        // Malformed JSON falls back safely without losing built-in defaults
        assertEquals(MeetingReplies.defaults, MeetingReplies.resolve(MeetingReplies.parseStored("{bad json")))
    }

    @Test
    fun `blank custom quick replies are rejected and all replies are recordable without 5-item cap`() {
        assertEquals(null, MeetingReplies.withAddedCustom(MeetingReplies.StoredReplies(), "   ", "Hello", setOf(MeetingReplies.CallContext.General)))
        assertEquals(null, MeetingReplies.withAddedCustom(MeetingReplies.StoredReplies(), "Label", "   ", setOf(MeetingReplies.CallContext.General)))

        val custom = MeetingReplies.QuickReply("custom_1", "Custom", "Custom spoken phrase", setOf(MeetingReplies.CallContext.General), custom = true)
        val allReplies = MeetingReplies.defaults + custom
        assertTrue("expected more than 5 built-in replies", MeetingReplies.defaults.size > 5)
        assertTrue("every built-in and custom reply must be recordable", allReplies.all(MeetingReplies::isRecordable))
    }

    @Test
    fun `voice language parses persisted names safely with Auto fallback`() {
        assertEquals(MeetingSpeaker.VoiceLang.Auto, MeetingSpeaker.VoiceLang.parse(null))
        assertEquals(MeetingSpeaker.VoiceLang.Auto, MeetingSpeaker.VoiceLang.parse("unknown"))
        assertEquals(MeetingSpeaker.VoiceLang.English, MeetingSpeaker.VoiceLang.parse("English"))
        assertEquals(MeetingSpeaker.VoiceLang.Hindi, MeetingSpeaker.VoiceLang.parse("hindi"))
        for (lang in MeetingSpeaker.VoiceLang.entries) {
            assertEquals(lang, MeetingSpeaker.VoiceLang.parse(lang.name))
        }
    }

    @Test
    fun `terminal goodbye submission starts when idle and replaces queued reply when full`() {
        val gate = ReplyGate<String>()
        val idle = gate.submitTerminal { queued ->
            assertFalse(queued)
            "goodbye-now"
        }
        assertEquals(ReplyGate.Result.StartNow, idle.result)
        assertEquals("goodbye-now", idle.item)
        assertEquals(null, idle.replacedPending)

        gate.clear()
        gate.submit { "speaking" }
        gate.submit { "queued-old" }
        assertTrue(gate.isFull)

        val terminal = gate.submitTerminal { queued ->
            assertTrue(queued)
            "goodbye-next"
        }
        assertEquals(ReplyGate.Result.QueuedNext, terminal.result)
        assertEquals("goodbye-next", terminal.item)
        assertEquals("queued-old", terminal.replacedPending)
        assertEquals("goodbye-next", gate.completeActive())
    }

    @Test
    fun `meeting transcript removes displaced queued entry cleanly`() {
        val chat = MeetingTranscript()
        chat.onCallerWords("At gate", elapsedMs = 500)
        val (firstId, _) = chat.addReply("Coming", elapsedMs = 1_000, initialState = MeetingTranscript.ReplyState.Speaking)
        val (queuedId, _) = chat.addReply("Wait", elapsedMs = 1_500, initialState = MeetingTranscript.ReplyState.Queued)
        val afterRemove = chat.removeEntry(queuedId)
        assertEquals(2, afterRemove.size)
        assertTrue(afterRemove.any { it.id == firstId })
        assertFalse(afterRemove.any { it.id == queuedId })
    }
}
