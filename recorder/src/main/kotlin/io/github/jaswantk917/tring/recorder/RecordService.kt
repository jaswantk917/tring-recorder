package io.github.jaswantk917.tring.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * Lightweight foreground service hosting Shizuku call recording and background mixdown when
 * AccessibilityService is turned off. Immediately elevates to foreground on [onStartCommand]
 * and calls [stopSelf] cleanly once recording stops and mixdown completes (or startup fails).
 */
class RecordService : Service(), RecordingEngine.Host {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        RecordingEngine.registerHost(this)
        RecordingEngine.ensureRecovered(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val who = intent?.getStringExtra(RecordingEngine.EXTRA_WHO).orEmpty()
        promoteToForeground(buildNotification(who))

        val seq = intent?.getLongExtra(EXTRA_SEQ, -1L) ?: -1L
        if (intent == null || (seq >= 0L && RecordingEngine.isStartSuperseded(seq))) {
            onRecordingIdle()
            return START_NOT_STICKY
        }

        val request = RecordingEngine.parseRequest(intent)
        RecordingEngine.startAsync(applicationContext, request, fromAccessibility = false)
        return START_NOT_STICKY
    }

    override fun onRecordingSaving(who: String) {
        main.post {
            if (isRunning && RecordingEngine.currentPhase() == RecordingEngine.Phase.Idle && RecordingEngine.isBusy()) {
                runCatching {
                    getSystemService(NotificationManager::class.java)?.notify(NOTE_ID, buildNotification(who, saving = true))
                }
            }
        }
    }

    override fun onRecordingIdle() {
        main.post {
            if (!RecordingEngine.isBusy()) {
                stopSelf()
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "foreground service timed out (type=$fgsType), stopping recording")
        RecordingEngine.stop(applicationContext)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        RecordingEngine.unregisterHost(this)
        main.removeCallbacksAndMessages(null)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                startForeground(NOTE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
            } catch (e: SecurityException) {
                Log.w(TAG, "phoneCall FGS rejected, falling back to dataSync", e)
                runCatching {
                    startForeground(NOTE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                }.onFailure { Log.w(TAG, "dataSync FGS fallback failed", it) }
            } catch (e: Exception) {
                Log.w(TAG, "phoneCall FGS failed, trying dataSync", e)
                runCatching {
                    startForeground(NOTE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                }.onFailure { Log.w(TAG, "dataSync FGS fallback failed", it) }
            }
        } else {
            runCatching { startForeground(NOTE_ID, notification) }
                .onFailure { Log.w(TAG, "couldn't enter foreground", it) }
        }
    }

    private fun buildNotification(who: String, saving: Boolean = false): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            val channel = NotificationChannel(CHANNEL, "Call recording", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
        val open = PendingIntent.getActivity(
            this,
            NOTE_ID,
            Intent(this, RecordingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (saving) "Saving call" else "Recording call")
            .apply {
                if (who.isNotBlank()) setContentText(who)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
                }
            }
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "RecordService"
        private const val CHANNEL = "recording"
        private const val NOTE_ID = 4105
        private const val EXTRA_SEQ = "seq"

        @Volatile var isRunning: Boolean = false
            private set

        fun startIntent(context: Context, request: RecordingEngine.Request, seq: Long): Intent =
            Intent(context, RecordService::class.java)
                .putExtra(RecordingEngine.EXTRA_WHO, request.who)
                .putExtra(RecordingEngine.EXTRA_NUMBER, request.number)
                .putExtra(RecordingEngine.EXTRA_SAVED, request.saved)
                .apply { request.outgoing?.let { putExtra(RecordingEngine.EXTRA_OUTGOING, it) } }
                .putExtra(RecordingEngine.EXTRA_SCREENED, request.screened)
                .putExtra(EXTRA_SEQ, seq)
    }
}
