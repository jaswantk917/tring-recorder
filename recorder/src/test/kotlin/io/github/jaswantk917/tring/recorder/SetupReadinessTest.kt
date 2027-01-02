package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupReadinessTest {

    @Test
    fun `isRecordingReady covers every combination of Shizuku, Microphone, and Accessibility`() {
        // Shizuku alone makes call recording ready even when Accessibility and Mic are completely off
        assertTrue(isRecordingReady(shizukuReady = true, micGranted = false, accessibilityOn = false))
        assertTrue(isRecordingReady(shizukuReady = true, micGranted = true, accessibilityOn = false))
        assertTrue(isRecordingReady(shizukuReady = true, micGranted = false, accessibilityOn = true))
        assertTrue(isRecordingReady(shizukuReady = true, micGranted = true, accessibilityOn = true))

        // Without Shizuku, both Microphone and Accessibility are required for the fallback path
        assertTrue(isRecordingReady(shizukuReady = false, micGranted = true, accessibilityOn = true))
        assertFalse(isRecordingReady(shizukuReady = false, micGranted = true, accessibilityOn = false))
        assertFalse(isRecordingReady(shizukuReady = false, micGranted = false, accessibilityOn = true))
        assertFalse(isRecordingReady(shizukuReady = false, micGranted = false, accessibilityOn = false))
    }

    @Test
    fun `RecorderOnboardingState is ready through Shizuku alone without Accessibility or Mic`() {
        val shizukuOnly = RecorderOnboardingState(
            tringInstalled = true,
            micGranted = false,
            notificationsGranted = false,
            contactsGranted = false,
            accessibilityOn = false,
            shizukuInstalled = true,
            shizukuStatus = Shell.Status.Ready,
        )
        assertTrue(shizukuOnly.shizukuReady)
        assertTrue(shizukuOnly.recordingReady)
    }

    @Test
    fun `RecorderOnboardingState requires Mic and Accessibility when Shizuku is not ready`() {
        val nonReadyStatuses = listOf(
            Shell.Status.NotRunning,
            Shell.Status.NeedsPermission,
            Shell.Status.Starting,
            Shell.Status.NoCallAudio,
        )
        for (status in nonReadyStatuses) {
            val neither = RecorderOnboardingState(
                tringInstalled = true,
                micGranted = false,
                notificationsGranted = true,
                contactsGranted = true,
                accessibilityOn = false,
                shizukuInstalled = true,
                shizukuStatus = status,
            )
            assertFalse("status=$status should not be shizukuReady", neither.shizukuReady)
            assertFalse("status=$status with no mic/accessibility should not be ready", neither.recordingReady)
            assertFalse(
                "status=$status with mic only should not be ready",
                neither.copy(micGranted = true).recordingReady,
            )
            assertFalse(
                "status=$status with accessibility only should not be ready",
                neither.copy(accessibilityOn = true).recordingReady,
            )
            assertTrue(
                "status=$status with mic + accessibility fallback should be ready",
                neither.copy(micGranted = true, accessibilityOn = true).recordingReady,
            )
        }
    }
}
