package io.github.jaswantk917.tring.recorder

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.accessibility.AccessibilityEvent

/**
 * Optional fallback Accessibility service that lets Android grant microphone access during a call
 * on devices without Shizuku. Scoped strictly to Tring in `@xml/call_recorder` and never reads
 * screen content. All recording lifecycle, backend selection (preferring Shizuku when available),
 * deduplication, and mixdown are delegated to [RecordingEngine].
 */
class CallRecorder : AccessibilityService() {
    private val commands = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(RecordingEngine.EXTRA_ON, false)) {
                RecordingEngine.startAsync(applicationContext, RecordingEngine.parseRequest(intent), fromAccessibility = true)
            } else {
                RecordingEngine.stop(applicationContext)
            }
        }
    }

    override fun onServiceConnected() {
        connected = true
        RecordingEngine.ensureRecovered(applicationContext)
        // Tring is another app, so the receiver must be exported; RecordingEngine only records while a call holds the audio
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(commands, IntentFilter(RecordingEngine.ACTION_RECORD), RECEIVER_EXPORTED)
        } else {
            registerReceiver(commands, IntentFilter(RecordingEngine.ACTION_RECORD))
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        connected = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        connected = false
        RecordingEngine.onAccessibilityDestroyed(applicationContext)
        runCatching { unregisterReceiver(commands) }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    companion object {
        @Volatile var connected: Boolean = false
            private set

        // Contract with Tring's Recorder.kt; canonical definitions live in RecordingEngine
        const val ACTION_RECORD = RecordingEngine.ACTION_RECORD
        const val ACTION_STATE = RecordingEngine.ACTION_STATE
        const val EXTRA_ON = RecordingEngine.EXTRA_ON
        const val EXTRA_WHO = RecordingEngine.EXTRA_WHO
        const val EXTRA_NUMBER = RecordingEngine.EXTRA_NUMBER
        const val EXTRA_SAVED = RecordingEngine.EXTRA_SAVED
        const val EXTRA_OUTGOING = RecordingEngine.EXTRA_OUTGOING
        const val EXTRA_SCREENED = RecordingEngine.EXTRA_SCREENED
        const val EXTRA_STATE = RecordingEngine.EXTRA_STATE
        const val STATE_RECORDING = RecordingEngine.STATE_RECORDING
        const val STATE_OFF = RecordingEngine.STATE_OFF
        const val STATE_NEEDS_SETUP = RecordingEngine.STATE_NEEDS_SETUP
    }
}
