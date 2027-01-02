package io.github.jaswantk917.tring.recorder

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RecordingEngineTest {
    @Test
    fun `Shizuku is preferred over Accessibility when both are ready`() {
        val plan = RecordingEngine.planBackends(
            shizukuAvailable = true,
            accessibilityConnected = true,
            fromAccessibility = true,
            micPermissionGranted = true,
        )
        assertEquals(listOf(RecordingEngine.Backend.Shizuku, RecordingEngine.Backend.Accessibility), plan)
    }

    @Test
    fun `Shizuku works with Accessibility off and without microphone permission`() {
        val plan = RecordingEngine.planBackends(
            shizukuAvailable = true,
            accessibilityConnected = false,
            fromAccessibility = false,
            micPermissionGranted = false,
        )
        assertEquals(listOf(RecordingEngine.Backend.Shizuku), plan)
    }

    @Test
    fun `Shizuku skips Accessibility fallback when microphone permission is missing`() {
        val plan = RecordingEngine.planBackends(
            shizukuAvailable = true,
            accessibilityConnected = true,
            fromAccessibility = true,
            micPermissionGranted = false,
        )
        assertEquals(listOf(RecordingEngine.Backend.Shizuku), plan)
    }

    @Test
    fun `falls back to Accessibility when Shizuku is unavailable and Accessibility is connected with mic`() {
        val plan = RecordingEngine.planBackends(
            shizukuAvailable = false,
            accessibilityConnected = true,
            fromAccessibility = false,
            micPermissionGranted = true,
        )
        assertEquals(listOf(RecordingEngine.Backend.Accessibility), plan)
    }

    @Test
    fun `falls back to Accessibility when invoked directly from CallRecorder with mic granted`() {
        val plan = RecordingEngine.planBackends(
            shizukuAvailable = false,
            accessibilityConnected = false,
            fromAccessibility = true,
            micPermissionGranted = true,
        )
        assertEquals(listOf(RecordingEngine.Backend.Accessibility), plan)
    }

    @Test
    fun `returns empty plan (NeedsSetup) when neither Shizuku nor Accessibility is ready`() {
        assertEquals(
            emptyList<RecordingEngine.Backend>(),
            RecordingEngine.planBackends(
                shizukuAvailable = false,
                accessibilityConnected = false,
                fromAccessibility = false,
                micPermissionGranted = false,
            ),
        )
        assertEquals(
            emptyList<RecordingEngine.Backend>(),
            RecordingEngine.planBackends(
                shizukuAvailable = false,
                accessibilityConnected = false,
                fromAccessibility = false,
                micPermissionGranted = true,
            ),
        )
        assertEquals(
            emptyList<RecordingEngine.Backend>(),
            RecordingEngine.planBackends(
                shizukuAvailable = false,
                accessibilityConnected = true,
                fromAccessibility = true,
                micPermissionGranted = false,
            ),
        )
    }

    @Test
    fun `deduplication blocks second start while Starting and replies AlreadyRecording while Recording`() {
        val guard = RecordingEngine.SessionGuard<String>()
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
        assertFalse(guard.isBusy())

        val first = guard.tryBegin()
        assertTrue(first is RecordingEngine.BeginResult.Proceed)
        val sessionId = (first as RecordingEngine.BeginResult.Proceed).sessionId
        assertEquals(RecordingEngine.Phase.Starting, guard.currentPhase())
        assertTrue(guard.isBusy())

        // Duplicate broadcast (e.g. both RecordReceiver and CallRecorder firing) while Starting
        assertEquals(RecordingEngine.BeginResult.AlreadyStarting, guard.tryBegin())

        assertTrue(guard.completeStart(sessionId, "call-1", RecordingEngine.Backend.Shizuku))
        assertEquals(RecordingEngine.Phase.Recording, guard.currentPhase())

        // Duplicate broadcast while Recording replies idempotently without starting a second take
        assertEquals(RecordingEngine.BeginResult.AlreadyRecording, guard.tryBegin())
    }

    @Test
    fun `stop during Starting cancels in-flight startup so completeStart is rejected cleanly`() {
        val guard = RecordingEngine.SessionGuard<String>()
        val sessionId = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId

        val stopped = guard.stop()
        assertNull(stopped.take)
        assertTrue(stopped.cancelledStarting)
        assertTrue(stopped.becameIdle)
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
        assertFalse(guard.isStarting(sessionId))
        assertFalse(guard.completeStart(sessionId, "stale-take", RecordingEngine.Backend.Shizuku))
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
    }

    @Test
    fun `stop during Recording tracks mixdown and allows next call to start before mixdown finishes`() {
        val guard = RecordingEngine.SessionGuard<String>()
        val s1 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.completeStart(s1, "call-1", RecordingEngine.Backend.Shizuku))

        val stop1 = guard.stop()
        assertEquals("call-1", stop1.take)
        assertFalse(stop1.cancelledStarting)
        assertFalse(stop1.becameIdle)
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
        // RecordService must stay alive while call-1 is still mixing down
        assertTrue(guard.isBusy())

        // Call-2 starts while call-1's mixdown is still running
        val s2 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.completeStart(s2, "call-2", RecordingEngine.Backend.Shizuku))

        // Call-1 finishes mixdown: engine is STILL busy because call-2 is recording
        assertFalse(guard.finishMixdown())
        assertTrue(guard.isBusy())

        // Call-2 stops and finishes mixdown: now engine is completely idle
        val stop2 = guard.stop()
        assertEquals("call-2", stop2.take)
        assertFalse(stop2.becameIdle)
        assertTrue(guard.finishMixdown())
        assertFalse(guard.isBusy())
    }

    @Test
    fun `Accessibility destroy stops Accessibility recording but leaves Shizuku recording untouched`() {
        val guard = RecordingEngine.SessionGuard<String>()
        val s1 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.completeStart(s1, "shizuku-call", RecordingEngine.Backend.Shizuku))

        val ignored = guard.stop(recordCommandSeq = false, onlyBackend = RecordingEngine.Backend.Accessibility)
        assertNull(ignored.take)
        assertEquals(RecordingEngine.Phase.Recording, guard.currentPhase())

        // Stop the Shizuku call normally
        assertEquals("shizuku-call", guard.stop().take)
        assertTrue(guard.finishMixdown())

        // Now start an Accessibility fallback call
        val s2 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.completeStart(s2, "acc-call", RecordingEngine.Backend.Accessibility))

        val stopped = guard.stop(recordCommandSeq = false, onlyBackend = RecordingEngine.Backend.Accessibility)
        assertEquals("acc-call", stopped.take)
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
    }

    @Test
    fun `stop command supersedes queued older start command sequence`() {
        val guard = RecordingEngine.SessionGuard<String>()
        val queuedStart = guard.nextCommandSeq()
        assertFalse(guard.isStartSuperseded(queuedStart))

        // User hangs up before RecordService.onStartCommand executes
        guard.stop(recordCommandSeq = true)
        assertTrue(guard.isStartSuperseded(queuedStart))

        // Subsequent new call gets a newer sequence and is allowed
        val nextStart = guard.nextCommandSeq()
        assertFalse(guard.isStartSuperseded(nextStart))
    }

    @Test
    fun `concurrent tryBegin calls across threads elect strictly one winner`() {
        val guard = RecordingEngine.SessionGuard<String>()
        val workers = 8
        val ready = CountDownLatch(workers)
        val go = CountDownLatch(1)
        val done = CountDownLatch(workers)
        val results = CopyOnWriteArrayList<RecordingEngine.BeginResult>()

        repeat(workers) {
            thread {
                ready.countDown()
                go.await(2, TimeUnit.SECONDS)
                results += guard.tryBegin()
                done.countDown()
            }
        }
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        go.countDown()
        assertTrue(done.await(2, TimeUnit.SECONDS))

        assertEquals(1, results.count { it is RecordingEngine.BeginResult.Proceed })
        assertEquals(workers - 1, results.count { it == RecordingEngine.BeginResult.AlreadyStarting })
    }

    @Test
    fun `call audio mode helper recognizes only in-call and in-communication modes`() {
        assertTrue(RecordingEngine.isCallAudioMode(AudioManager.MODE_IN_CALL))
        assertTrue(RecordingEngine.isCallAudioMode(AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(RecordingEngine.isCallAudioMode(AudioManager.MODE_NORMAL))
        assertFalse(RecordingEngine.isCallAudioMode(AudioManager.MODE_RINGTONE))
    }

    @Test
    fun `broadcast contract constants match Tring Recorder exactly`() {
        assertEquals("io.github.jaswantk917.tring.recorder.RECORD", RecordingEngine.ACTION_RECORD)
        assertEquals("io.github.jaswantk917.tring.RECORDING", RecordingEngine.ACTION_STATE)
        assertEquals("on", RecordingEngine.EXTRA_ON)
        assertEquals("who", RecordingEngine.EXTRA_WHO)
        assertEquals("number", RecordingEngine.EXTRA_NUMBER)
        assertEquals("saved", RecordingEngine.EXTRA_SAVED)
        assertEquals("outgoing", RecordingEngine.EXTRA_OUTGOING)
        assertEquals("screened", RecordingEngine.EXTRA_SCREENED)
        assertEquals("state", RecordingEngine.EXTRA_STATE)
        assertEquals("recording", RecordingEngine.STATE_RECORDING)
        assertEquals("off", RecordingEngine.STATE_OFF)
        assertEquals("needs_setup", RecordingEngine.STATE_NEEDS_SETUP)

        assertEquals(RecordingEngine.ACTION_RECORD, CallRecorder.ACTION_RECORD)
        assertEquals(RecordingEngine.ACTION_STATE, CallRecorder.ACTION_STATE)
        assertEquals(RecordingEngine.STATE_RECORDING, CallRecorder.STATE_RECORDING)
        assertEquals(RecordingEngine.STATE_OFF, CallRecorder.STATE_OFF)
        assertEquals(RecordingEngine.STATE_NEEDS_SETUP, CallRecorder.STATE_NEEDS_SETUP)
    }
}
