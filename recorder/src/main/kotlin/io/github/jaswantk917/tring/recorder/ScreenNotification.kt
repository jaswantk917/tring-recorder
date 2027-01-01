package io.github.jaswantk917.tring.recorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log

/**
 * Persistent ongoing call notification (and status-bar call chip when foreground service starts)
 * while [Screening] holds a call in `AUDIO_PROCESSING` (Tap & Talk, Voicemail, or Screening).
 * Guarantees a 1-tap return into [ScreenActivity] after pressing Back or Home.
 */
internal object ScreenNotification {
    private const val TAG = "ScreenNotification"
    private const val CHANNEL_ID = "screen_ongoing"
    private const val ID_LIVE = 4102

    fun show(service: ScreenService, live: Screening.Live, startedWallMs: Long) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            service.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = service.getSystemService(NotificationManager::class.java)
        ensureChannel(nm)

        val open = openIntent(service)
        val hangUp = actionIntent(service, ScreenActionReceiver.ACTION_HANG_UP)
        val pickUp = actionIntent(service, ScreenActionReceiver.ACTION_PICK_UP)
        val subtitle = subtitleFor(live)

        val person = Person.Builder()
            .setName(live.who.ifBlank { "Live call" })
            .setImportant(true)
            .build()

        val callStyleNotification = runCatching {
            val builder = Notification.Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_live_call)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .setContentText(subtitle)
                .setUsesChronometer(true)
                .setWhen(startedWallMs)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setStyle(Notification.CallStyle.forOngoingCall(person, hangUp))
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(service, android.R.drawable.ic_menu_call),
                        "Voice",
                        pickUp,
                    ).build(),
                )
            builder.build()
        }.getOrNull()

        if (callStyleNotification != null) {
            val startedFgs = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    service.startForeground(ID_LIVE, callStyleNotification, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
                } else {
                    service.startForeground(ID_LIVE, callStyleNotification)
                }
                true
            }.onFailure {
                Log.w(TAG, "phoneCall FGS unavailable; posting standard ongoing notification", it)
            }.getOrDefault(false)
            if (startedFgs) return
        }

        // Crash-proof fallback: standard ongoing notification without CallStyle FGS requirement
        runCatching {
            val fallback = Notification.Builder(service, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_live_call)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentTitle(live.who.ifBlank { "Live call" })
                .setContentText(subtitle)
                .setUsesChronometer(true)
                .setWhen(startedWallMs)
                .setContentIntent(open)
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(service, android.R.drawable.ic_menu_call),
                        "Voice",
                        pickUp,
                    ).build(),
                )
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(service, android.R.drawable.ic_menu_close_clear_cancel),
                        "Hang up",
                        hangUp,
                    ).build(),
                )
                .build()
            nm.notify(ID_LIVE, fallback)
        }.onFailure { Log.w(TAG, "couldn't post ongoing screening notification", it) }
    }

    fun clear(context: Context) {
        if (context is ScreenService) {
            runCatching { context.stopForeground(android.app.Service.STOP_FOREGROUND_REMOVE) }
        } else {
            runCatching { ScreenService.current?.stopForeground(android.app.Service.STOP_FOREGROUND_REMOVE) }
        }
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(ID_LIVE) }
    }

    internal fun openIntent(context: Context): PendingIntent {
        val intent = Intent(context, ScreenActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        return PendingIntent.getActivity(
            context,
            ID_LIVE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun actionIntent(context: Context, action: String): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            action.hashCode(),
            Intent(context, ScreenActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun ensureChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "Live Tap & Talk and screening", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Keeps an active Tap & Talk, voicemail, or screened call one tap away"
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    internal fun subtitleFor(live: Screening.Live): String = when (live.stage) {
        Screening.Stage.Meeting -> "Tap & Talk · silent · Tap to return"
        Screening.Stage.Message -> "Taking a message · Tap to return"
        Screening.Stage.Greeting -> "Greeting caller · Tap to return"
        Screening.Stage.Listening -> "Listening · Tap to return"
        Screening.Stage.Deciding -> "Screening call · Tap to return"
        Screening.Stage.Ringing -> "Ringing · Tap to return"
        Screening.Stage.Connected, Screening.Stage.Ended -> "Live call"
    }
}
