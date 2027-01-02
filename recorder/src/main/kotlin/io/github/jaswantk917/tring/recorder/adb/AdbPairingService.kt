package io.github.jaswantk917.tring.recorder.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.util.Log
import io.github.jaswantk917.tring.recorder.R
import io.github.jaswantk917.tring.recorder.SetupActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Reactive UI state emitted by [AdbPairingService] for `OnboardingScreen` and `SetupActivity`. */
sealed interface PairingUiState {
    data object Idle : PairingUiState
    data object Searching : PairingUiState
    data class CodeReady(val port: Int) : PairingUiState
    data object Pairing : PairingUiState
    data object Connecting : PairingUiState
    data object Connected : PairingUiState
    data class Error(val message: String) : PairingUiState
}

/**
 * `shortService` foreground service that listens for local Android Wireless Debugging pairing
 * advertisements (`_adb-tls-pairing._tcp`) and exposes a heads-up `RemoteInput` inline-reply
 * notification so users can enter the 6-digit pairing code directly over Android Settings.
 *
 * Also supports manual in-app pairing via [pairManual] when notifications are muted or split
 * screen is preferred. Never opens passive TCP sockets to `_adb-tls-pairing._tcp` ports.
 */
class AdbPairingService : Service() {
    private var pairingMdns: AdbMdns? = null

    @Volatile
    private var discoveredHost: String = AdbMdns.LOOPBACK_HOST

    @Volatile
    private var discoveredPort: Int = -1

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                stopDiscovery()
                cancelNotifications(this)
                _state.value = PairingUiState.Idle
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_REPLY_CODE -> {
                val results = RemoteInput.getResultsFromIntent(intent)
                val rawCode = results?.getCharSequence(KEY_PAIRING_CODE)?.toString().orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, discoveredPort)
                val host = intent.getStringExtra(EXTRA_HOST) ?: discoveredHost
                promoteToForeground(
                    buildStatusNotification(
                        this,
                        title = "Pairing Tring++…",
                        text = "Verifying 6-digit pairing code",
                        ongoing = true,
                    ),
                )
                submitPairingCode(
                    context = applicationContext,
                    host = host,
                    port = port,
                    rawCode = rawCode,
                    service = this,
                )
                return START_NOT_STICKY
            }

            ACTION_START_SEARCH, null -> {
                discoveredPort = -1
                discoveredHost = AdbMdns.LOOPBACK_HOST
                _state.value = PairingUiState.Searching
                promoteToForeground(buildSearchingNotification(this))
                startDiscovery()
                return START_NOT_STICKY
            }

            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.i(TAG, "shortService timed out (type=$fgsType); stopping pairing search")
        stopDiscovery()
        if (_state.value is PairingUiState.Searching || _state.value is PairingUiState.CodeReady) {
            _state.value = PairingUiState.Error("Pairing search timed out — tap Start pairing again")
        }
        stopForegroundSafely()
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        stopDiscovery()
        stopForegroundSafely()
        super.onDestroy()
    }

    private fun startDiscovery() {
        stopDiscovery()
        val mdns = AdbMdns(
            context = applicationContext,
            serviceType = AdbMdns.SERVICE_TYPE_PAIRING,
            onEndpointFound = { host, port ->
                if (pairingInFlight.get()) return@AdbMdns
                if (discoveredPort == port && _state.value == PairingUiState.CodeReady(port)) {
                    return@AdbMdns
                }
                discoveredHost = host
                discoveredPort = port
                _state.value = PairingUiState.CodeReady(port)
                notifySafe(
                    this,
                    NOTE_ID,
                    buildCodeReadyNotification(
                        context = this,
                        host = host,
                        port = port,
                        title = "Wireless debugging ready",
                        text = "Enter the 6-digit pairing code shown on screen",
                    ),
                )
            },
            onEndpointLost = { lostPort ->
                if (pairingInFlight.get()) return@AdbMdns
                if (discoveredPort == lostPort) {
                    discoveredPort = -1
                    if (_state.value is PairingUiState.CodeReady) {
                        _state.value = PairingUiState.Searching
                        notifySafe(this, NOTE_ID, buildSearchingNotification(this))
                    }
                }
            },
        )
        pairingMdns = mdns
        mdns.start()
    }

    internal fun stopDiscovery() {
        pairingMdns?.stop()
        pairingMdns = null
    }

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                startForeground(
                    NOTE_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
                )
            }.onFailure { e ->
                Log.w(TAG, "shortService FGS promotion failed; posting notification directly", e)
                notifySafe(this, NOTE_ID, notification)
            }
        } else {
            runCatching { startForeground(NOTE_ID, notification) }
                .onFailure { e ->
                    Log.w(TAG, "startForeground failed; posting notification directly", e)
                    notifySafe(this, NOTE_ID, notification)
                }
        }
    }

    private fun stopForegroundSafely() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    companion object {
        private const val TAG = "AdbPairingService"
        private const val CHANNEL_ID = "wireless_setup_pairing"
        private const val NOTE_ID = 4110
        private const val NOTE_ID_DONE = 4111
        private const val KEY_PAIRING_CODE = "pairing_code"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_HOST = "host"

        const val ACTION_START_SEARCH = "io.github.jaswantk917.tring.recorder.adb.ACTION_START_SEARCH"
        const val ACTION_REPLY_CODE = "io.github.jaswantk917.tring.recorder.adb.ACTION_REPLY_CODE"
        const val ACTION_CANCEL = "io.github.jaswantk917.tring.recorder.adb.ACTION_CANCEL"

        private val _state = MutableStateFlow<PairingUiState>(PairingUiState.Idle)
        val state: StateFlow<PairingUiState> = _state

        @Volatile
        private var activeInstance: AdbPairingService? = null
        private val pairingInFlight = AtomicBoolean(false)
        private val pairingExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "tring-adb-pairing").apply { isDaemon = true }
        }

        fun startSearch(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, AdbPairingService::class.java).setAction(ACTION_START_SEARCH)
            runCatching {
                appCtx.startForegroundService(intent)
            }.onFailure { e ->
                Log.w(TAG, "couldn't start AdbPairingService", e)
                _state.value = PairingUiState.Error(
                    "Couldn't start pairing listener — try Enter port & code manually",
                )
            }
        }

        fun stopSearch(context: Context) {
            val appCtx = context.applicationContext
            activeInstance?.stopDiscovery()
            runCatching { appCtx.stopService(Intent(appCtx, AdbPairingService::class.java)) }
            cancelNotifications(appCtx)
            if (_state.value is PairingUiState.Searching || _state.value is PairingUiState.CodeReady) {
                _state.value = PairingUiState.Idle
            }
        }

        /** Alias for [stopSearch] so UI callers can use either name cleanly. */
        fun stop(context: Context) = stopSearch(context)

        /**
         * Pairs using an explicitly entered [port] and 6-digit [code] from in-app UI (split screen
         * or muted-notification fallback) and immediately connects [ShellDaemonMain].
         */
        fun pairManual(
            context: Context,
            port: Int,
            code: String,
            host: String = AdbMdns.LOOPBACK_HOST,
        ) {
            submitPairingCode(
                context = context.applicationContext,
                host = host,
                port = port,
                rawCode = code,
                service = activeInstance,
            )
        }

        fun resetState() {
            if (!pairingInFlight.get()) {
                _state.value = PairingUiState.Idle
            }
        }

        fun isPaired(context: Context): Boolean = ShellAutoStarter.isPaired(context)

        internal fun sanitizePairingCode(raw: String): String =
            raw.filter { it.isDigit() }

        private fun submitPairingCode(
            context: Context,
            host: String,
            port: Int,
            rawCode: String,
            service: AdbPairingService?,
        ) {
            val code = sanitizePairingCode(rawCode)
            if (!AdbMdnsFilter.isValidPort(port)) {
                val msg = "Enter a valid pairing port (1–65535)"
                _state.value = PairingUiState.Error(msg)
                service?.let {
                    notifySafe(it, NOTE_ID, buildSearchingNotification(it))
                }
                return
            }
            if (code.length != 6) {
                val msg = "Enter the 6-digit pairing code"
                _state.value = PairingUiState.Error(msg)
                service?.let {
                    notifySafe(
                        it,
                        NOTE_ID,
                        buildCodeReadyNotification(
                            context = it,
                            host = host,
                            port = port,
                            title = msg,
                            text = "Tap Reply and enter all 6 digits",
                        ),
                    )
                }
                return
            }
            if (!pairingInFlight.compareAndSet(false, true)) return

            _state.value = PairingUiState.Pairing
            service?.let {
                notifySafe(
                    it,
                    NOTE_ID,
                    buildStatusNotification(
                        it,
                        title = "Pairing Tring++…",
                        text = "Verifying 6-digit pairing code",
                        ongoing = true,
                    ),
                )
            }

            pairingExecutor.execute {
                try {
                    val key = AdbKey.loadOrCreate(context)
                    AdbPairingClient.pair(
                        host = host,
                        port = port,
                        pairingCode = code,
                        key = key,
                    )

                    // Pairing succeeded! Persist paired state and stop pairing mDNS immediately.
                    ShellAutoStarter.setPaired(context, true)
                    service?.stopDiscovery()

                    _state.value = PairingUiState.Connecting
                    service?.let {
                        notifySafe(
                            it,
                            NOTE_ID,
                            buildStatusNotification(
                                it,
                                title = "Connecting Tring++…",
                                text = "Starting two-sided call audio helper",
                                ongoing = true,
                            ),
                        )
                    }

                    val connected = ShellAutoStarter.tryAutoStart(context)
                    if (connected) {
                        _state.value = PairingUiState.Connected
                        service?.stopForegroundSafely()
                        notifySafe(
                            context,
                            NOTE_ID_DONE,
                            buildStatusNotification(
                                context,
                                title = "Tring++ connected",
                                text = "Two-sided call audio is ready",
                                ongoing = false,
                                autoCancel = true,
                                timeoutAfterMs = 8_000L,
                            ),
                        )
                        service?.stopSelf()
                    } else {
                        val msg = "Paired! Turn on Wireless debugging and tap Reconnect"
                        _state.value = PairingUiState.Error(msg)
                        service?.stopForegroundSafely()
                        notifySafe(
                            context,
                            NOTE_ID_DONE,
                            buildStatusNotification(
                                context,
                                title = "Pairing saved",
                                text = "Open Tring++ and tap Reconnect while Wireless debugging is on",
                                ongoing = false,
                                autoCancel = true,
                                timeoutAfterMs = 10_000L,
                            ),
                        )
                        service?.stopSelf()
                    }
                } catch (_: AdbPairingException.InvalidCode) {
                    val msg = "Code didn't match — try again"
                    _state.value = PairingUiState.Error(msg)
                    if (service != null) {
                        notifySafe(
                            service,
                            NOTE_ID,
                            buildCodeReadyNotification(
                                context = service,
                                host = host,
                                port = port,
                                title = msg,
                                text = "Check the 6-digit code in Wireless debugging and reply again",
                            ),
                        )
                    }
                } catch (_: AdbPairingException.UnsupportedAndroidVersion) {
                    val msg = "Built-in wireless setup needs Android 13 or newer"
                    _state.value = PairingUiState.Error(msg)
                    service?.stopForegroundSafely()
                    service?.stopSelf()
                } catch (e: Throwable) {
                    Log.w(TAG, "pairing failed on $host:$port", e)
                    val msg = "Couldn't pair — make sure the pairing dialog is still open"
                    _state.value = PairingUiState.Error(msg)
                    if (service != null && service.discoveredPort > 0) {
                        notifySafe(
                            service,
                            NOTE_ID,
                            buildCodeReadyNotification(
                                context = service,
                                host = host,
                                port = service.discoveredPort,
                                title = "Pairing didn't go through — try again",
                                text = "Make sure the 6-digit code window is open and reply again",
                            ),
                        )
                    }
                } finally {
                    pairingInFlight.set(false)
                }
            }
        }

        private fun ensureChannel(context: Context): NotificationManager {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Wireless setup",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Lets you type the 6-digit Wireless debugging pairing code without leaving Settings"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
            return nm
        }

        private fun openSetupIntent(context: Context): PendingIntent {
            val intent = Intent(context, SetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            return PendingIntent.getActivity(
                context,
                NOTE_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun cancelAction(context: Context): Notification.Action {
            val cancelIntent = PendingIntent.getService(
                context,
                NOTE_ID + 2,
                Intent(context, AdbPairingService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
                "Cancel",
                cancelIntent,
            ).build()
        }

        private fun buildSearchingNotification(context: Context): Notification {
            ensureChannel(context)
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.recorder_launcher_monochrome)
                .setContentTitle("Waiting for Wireless debugging")
                .setContentText("Open Developer options → Wireless debugging → Pair device with pairing code")
                .setStyle(
                    Notification.BigTextStyle().bigText(
                        "Open Developer options → Wireless debugging → Pair device with pairing code",
                    ),
                )
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .setContentIntent(openSetupIntent(context))
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    }
                }
                .addAction(cancelAction(context))
                .build()
        }

        private fun buildCodeReadyNotification(
            context: Context,
            host: String,
            port: Int,
            title: String,
            text: String,
        ): Notification {
            ensureChannel(context)
            val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
                .setLabel("Enter 6-digit pairing code")
                .build()
            // Explicit Intent + FLAG_MUTABLE is required on Android 12–17 for RemoteInput delivery.
            val replyIntent = Intent(context, AdbPairingService::class.java)
                .setAction(ACTION_REPLY_CODE)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)
            val mutableFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val replyPendingIntent = PendingIntent.getService(
                context,
                NOTE_ID + 1,
                replyIntent,
                mutableFlags,
            )
            val replyAction = Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_menu_send),
                "Enter 6-digit pairing code",
                replyPendingIntent,
            )
                .addRemoteInput(remoteInput)
                .setAllowGeneratedReplies(false)
                .build()

            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.recorder_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(false)
                .setCategory(Notification.CATEGORY_STATUS)
                .setContentIntent(openSetupIntent(context))
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    }
                }
                .addAction(replyAction)
                .addAction(cancelAction(context))
                .build()
        }

        private fun buildStatusNotification(
            context: Context,
            title: String,
            text: String,
            ongoing: Boolean,
            autoCancel: Boolean = false,
            timeoutAfterMs: Long = 0L,
        ): Notification {
            ensureChannel(context)
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.recorder_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(ongoing)
                .setAutoCancel(autoCancel)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .setContentIntent(openSetupIntent(context))
                .apply {
                    if (timeoutAfterMs > 0L) setTimeoutAfter(timeoutAfterMs)
                    if (ongoing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    }
                }
                .build()
        }

        private fun notifySafe(context: Context, id: Int, notification: Notification) {
            runCatching {
                ensureChannel(context).notify(id, notification)
            }.onFailure { e ->
                Log.w(TAG, "couldn't post pairing notification", e)
            }
        }

        private fun cancelNotifications(context: Context) {
            runCatching {
                val nm = context.getSystemService(NotificationManager::class.java)
                nm.cancel(NOTE_ID)
            }
        }
    }
}
