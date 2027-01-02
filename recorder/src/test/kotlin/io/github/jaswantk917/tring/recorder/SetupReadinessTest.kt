package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupReadinessTest {

    @Test
    fun `isRecordingReady depends solely on Shizuku readiness`() {
        assertTrue(isRecordingReady(shizukuReady = true))
        assertFalse(isRecordingReady(shizukuReady = false))
    }

    @Test
    fun `RecorderOnboardingState is ready through Shizuku alone without Mic`() {
        val shizukuOnly = RecorderOnboardingState(
            tringInstalled = true,
            micGranted = false,
            notificationsGranted = false,
            contactsGranted = false,
            shizukuInstalled = true,
            shizukuStatus = Shell.Status.Ready,
        )
        assertTrue(shizukuOnly.shizukuReady)
        assertTrue(shizukuOnly.recordingReady)
    }

    @Test
    fun `RecorderOnboardingState is not ready whenever Shizuku is not Ready regardless of Mic`() {
        val nonReadyStatuses = listOf(
            Shell.Status.NotRunning,
            Shell.Status.NeedsPermission,
            Shell.Status.Starting,
            Shell.Status.NoCallAudio,
        )
        for (status in nonReadyStatuses) {
            val state = RecorderOnboardingState(
                tringInstalled = true,
                micGranted = false,
                notificationsGranted = true,
                contactsGranted = true,
                shizukuInstalled = true,
                shizukuStatus = status,
            )
            assertFalse("status=$status should not be shizukuReady", state.shizukuReady)
            assertFalse("status=$status without mic should not be ready", state.recordingReady)
            assertFalse(
                "status=$status with mic granted should still not be ready without Shizuku",
                state.copy(micGranted = true).recordingReady,
            )
        }
    }
}
