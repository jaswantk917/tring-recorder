package io.github.jaswantk917.tring.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupReadinessTest {

    @Test
    fun `isRecordingReady succeeds for both BuiltIn and Shizuku backends when Ready`() {
        assertTrue(isRecordingReady(Shell.Status.Ready, Shell.Backend.BuiltIn))
        assertTrue(isRecordingReady(Shell.Status.Ready, Shell.Backend.Shizuku))
        assertFalse(isRecordingReady(Shell.Status.Ready, Shell.Backend.None))

        val nonReadyStatuses = listOf(
            Shell.Status.NotRunning,
            Shell.Status.NeedsPermission,
            Shell.Status.Starting,
            Shell.Status.NoCallAudio,
        )
        for (status in nonReadyStatuses) {
            for (backend in Shell.Backend.entries) {
                assertFalse("status=$status backend=$backend should not be ready", isRecordingReady(status, backend))
            }
        }
    }

    @Test
    fun `boolean isRecordingReady overload reflects shell readiness`() {
        assertTrue(isRecordingReady(shizukuReady = true))
        assertFalse(isRecordingReady(shizukuReady = false))
    }

    @Test
    fun `RecorderOnboardingState is ready through BuiltIn backend without Shizuku or Mic`() {
        val builtInOnly = RecorderOnboardingState(
            tringInstalled = true,
            micGranted = false,
            notificationsGranted = false,
            contactsGranted = false,
            shizukuInstalled = false,
            shizukuStatus = Shell.Status.Ready,
            shellBackend = Shell.Backend.BuiltIn,
            wirelessPaired = true,
        )
        assertTrue(builtInOnly.shellReady)
        assertTrue(builtInOnly.shizukuReady)
        assertTrue(builtInOnly.recordingReady)
    }

    @Test
    fun `RecorderOnboardingState is ready through Shizuku backend alone without Mic`() {
        val shizukuOnly = RecorderOnboardingState(
            tringInstalled = true,
            micGranted = false,
            notificationsGranted = false,
            contactsGranted = false,
            shizukuInstalled = true,
            shizukuStatus = Shell.Status.Ready,
            shellBackend = Shell.Backend.Shizuku,
        )
        assertTrue(shizukuOnly.shellReady)
        assertTrue(shizukuOnly.shizukuReady)
        assertTrue(shizukuOnly.recordingReady)
    }

    @Test
    fun `RecorderOnboardingState is not ready whenever shell is not Ready regardless of Mic or pairing`() {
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
                shellBackend = Shell.Backend.None,
                wirelessPaired = true,
            )
            assertFalse("status=$status should not be shellReady", state.shellReady)
            assertFalse("status=$status without mic should not be ready", state.recordingReady)
            assertFalse(
                "status=$status with mic granted should still not be ready without live shell",
                state.copy(micGranted = true).recordingReady,
            )
        }
    }

    @Test
    fun `backend labels distinguish BuiltIn and Shizuku cleanly`() {
        assertEquals("Two-sided call audio · Built-in", connectedBackendLabel(Shell.Backend.BuiltIn))
        assertEquals("Two-sided call audio · Shizuku", connectedBackendLabel(Shell.Backend.Shizuku))
        assertEquals("Two-sided call audio", connectedBackendLabel(Shell.Backend.None))

        assertEquals("Connected · Built-in", connectedPillLabel(Shell.Backend.BuiltIn))
        assertEquals("Connected · Shizuku", connectedPillLabel(Shell.Backend.Shizuku))
        assertEquals("Connected", connectedPillLabel(Shell.Backend.None))
    }

    @Test
    fun `Shizuku fallback stays hidden for normal users without Shizuku installed`() {
        assertFalse(shouldShowShizukuFallback(Shell.Status.NotRunning, shizukuInstalled = false))
        assertFalse(shouldShowShizukuFallback(Shell.Status.Starting, shizukuInstalled = false))
        assertFalse(shouldShowShizukuFallback(Shell.Status.Ready, shizukuInstalled = true))
        assertTrue(shouldShowShizukuFallback(Shell.Status.NotRunning, shizukuInstalled = true))
        assertTrue(shouldShowShizukuFallback(Shell.Status.NeedsPermission, shizukuInstalled = false))
    }

    @Test
    fun `parseManualPairingInput validates port range and six digit code`() {
        assertEquals(37821 to "482910", parseManualPairingInput("37821", "482910"))
        assertEquals(41234 to "012345", parseManualPairingInput(" 41234 ", "012 345"))
        assertNull(parseManualPairingInput("0", "482910"))
        assertNull(parseManualPairingInput("65536", "482910"))
        assertNull(parseManualPairingInput("abc", "482910"))
        assertNull(parseManualPairingInput("37821", "12345"))
        assertNull(parseManualPairingInput("37821", "1234567"))
    }
}
