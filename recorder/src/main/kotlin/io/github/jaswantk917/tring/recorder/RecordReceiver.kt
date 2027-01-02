package io.github.jaswantk917.tring.recorder

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import kotlin.concurrent.thread

/**
 * Receives Tring's explicit [RecordingEngine.ACTION_RECORD] broadcasts even when the optional
 * Accessibility fallback service is completely off, keeping Shizuku recording free of banking
 * and UPI Accessibility blocks.
 */
class RecordReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != RecordingEngine.ACTION_RECORD) return
        val app = context.applicationContext
        if (intent.getBooleanExtra(RecordingEngine.EXTRA_ON, false)) {
            when (RecordingEngine.currentPhase()) {
                RecordingEngine.Phase.Recording -> {
                    RecordingEngine.reportRecording(app)
                    return
                }
                RecordingEngine.Phase.Starting -> return
                RecordingEngine.Phase.Idle -> Unit
            }
            val request = RecordingEngine.parseRequest(intent)
            val seq = RecordingEngine.nextCommandSeq()
            val serviceIntent = RecordService.startIntent(app, request, seq)
            try {
                app.startForegroundService(serviceIntent)
            } catch (e: Exception) {
                val blocked = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) ||
                    e is IllegalStateException || e is SecurityException
                if (!blocked) throw e
                Log.w(TAG, "foreground service start blocked, running via goAsync fallback", e)
                val pending = goAsync()
                thread(name = "record-fallback") {
                    try {
                        RecordingEngine.start(app, request, fromAccessibility = false)
                    } finally {
                        pending?.finish()
                    }
                }
            }
        } else {
            RecordingEngine.stop(app)
        }
    }

    companion object {
        private const val TAG = "RecordReceiver"
    }
}
