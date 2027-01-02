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
    fun `deduplication blocks second start while Starting and replies AlreadyRecording while Recording`() {
        val guard = RecordingEngine.SessionGuard<String>()
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
        assertFalse(guard.isBusy())

        val first = guard.tryBegin()
        assertTrue(first is RecordingEngine.BeginResult.Proceed)
        val sessionId = (first as RecordingEngine.BeginResult.Proceed).sessionId
        assertEquals(RecordingEngine.Phase.Starting, guard.currentPhase())
        assertTrue(guard.isBusy())

        // Duplicate broadcast while Starting is ignored cleanly
        assertEquals(RecordingEngine.BeginResult.AlreadyStarting, guard.tryBegin())

        assertTrue(guard.completeStart(sessionId, "call-1"))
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
        assertFalse(guard.completeStart(sessionId, "stale-take"))
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
    }

    @Test
    fun `stop during Recording tracks mixdown and allows next call to start before mixdown finishes`() {
        val guard = RecordingEngine.SessionGuard<String>()
        val s1 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.completeStart(s1, "call-1"))

        val stop1 = guard.stop()
        assertEquals("call-1", stop1.take)
        assertFalse(stop1.cancelledStarting)
        assertFalse(stop1.becameIdle)
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
        // RecordService must stay alive while call-1 is still mixing down
        assertTrue(guard.isBusy())

        // Call-2 starts while call-1's mixdown is still running
        val s2 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.completeStart(s2, "call-2"))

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
    fun `abortStart returns to Idle and reports idle only when no mixdown is running`() {
        val guard = RecordingEngine.SessionGuard<String>()
        val s1 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.abortStart(s1))
        assertEquals(RecordingEngine.Phase.Idle, guard.currentPhase())
        assertFalse(guard.isBusy())

        // Start call-1 and enter mixdown, then abort call-2 startup
        val s2 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.completeStart(s2, "call-1"))
        assertEquals("call-1", guard.stop().take)

        val s3 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertFalse(guard.abortStart(s3))
        assertTrue(guard.isBusy())
        assertTrue(guard.finishMixdown())
        assertFalse(guard.isBusy())
    }

    @Test
    fun `stop while Idle is a no-op and stays busy while mixdown runs`() {
        val guard = RecordingEngine.SessionGuard<String>()
        val idleStop = guard.stop()
        assertNull(idleStop.take)
        assertFalse(idleStop.cancelledStarting)
        assertTrue(idleStop.becameIdle)

        val s1 = (guard.tryBegin() as RecordingEngine.BeginResult.Proceed).sessionId
        assertTrue(guard.completeStart(s1, "call-1"))
        assertEquals("call-1", guard.stop().take)

        val duringMixdown = guard.stop()
        assertNull(duringMixdown.take)
        assertFalse(duringMixdown.cancelledStarting)
        assertFalse(duringMixdown.becameIdle)
        assertTrue(guard.finishMixdown())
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
    }
}
