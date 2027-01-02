package io.github.jaswantk917.tring.recorder.adb

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.jaswantk917.tring.recorder.BuildConfig
import io.github.jaswantk917.tring.recorder.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Connects to Android's local Wireless Debugging daemon (`_adb-tls-connect._tcp`) using the
 * persisted [AdbKey], grants Tring++'s required shell capabilities, and spawns the detached
 * UID-2000 [ShellDaemonMain] process from Tring++'s own installed APK.
 *
 * Also handles hands-free Shizuku Next–style reconnection after reboot or app upgrade once Wi-Fi
 * connects via [ShellBootReceiver] + [ShellAutoStartWorker].
 */
object ShellAutoStarter {
    private const val TAG = "ShellAutoStarter"
    private const val PREFS_NAME = "tring_adb_shell"
    private const val KEY_PAIRED = "paired"
    private const val SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled"
    private const val UNIQUE_WORK_NAME = "tring_shell_wifi_autostart"

    private const val DISCOVER_TIMEOUT_MS = 12_000L
    private const val ATTACH_TIMEOUT_MS = 4_000L
    private const val QUICK_RECONNECT_COOLDOWN_MS = 3_000L
    private const val MAX_PORT_ATTEMPTS = 2

    private val _isConnecting = MutableStateFlow(false)
    val isConnecting: StateFlow<Boolean> = _isConnecting

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private val inFlight = AtomicBoolean(false)
    private val lastQuickAttemptMs = AtomicLong(0L)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tring-shell-autostart").apply { isDaemon = true }
    }

    /**
     * Critical `adbd` cgroup safety rule:
     * Only auto-disable `adb_wifi_enabled` after launching [ShellDaemonMain] when USB Debugging
     * (`adb_enabled == 1`) is enabled AND `WRITE_SECURE_SETTINGS` is granted.
     *
     * When `adb_enabled == 0`, clearing `adb_wifi_enabled` causes Android `init` to stop `adbd`
     * and kill `adbd`'s entire cgroup — terminating our freshly spawned [ShellDaemonMain].
     */
    internal fun shouldAutoDisableWifiAdb(
        adbEnabled: Int,
        hasWriteSecureSettings: Boolean,
    ): Boolean = adbEnabled == 1 && hasWriteSecureSettings

    fun isPaired(context: Context): Boolean {
        val appCtx = context.applicationContext
        val flag = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PAIRED, false)
        return flag && AdbKey.hasKey(appCtx)
    }

    fun setPaired(context: Context, paired: Boolean) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PAIRED, paired)
            .apply()
        if (!paired) {
            _lastError.value = null
        }
    }

    fun isConnected(): Boolean =
        Shell.service?.let { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }
            ?: false

    fun hasWriteSecureSettings(context: Context): Boolean =
        context.applicationContext.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun isWifiConnected(context: Context): Boolean = runCatching {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }.getOrDefault(false)

    /**
     * Connects to local Wireless Debugging at [host]:[port], applies shell grants, spawns
     * detached [ShellDaemonMain], waits up to 4s for [ShellBridgeProvider] to receive its
     * [android.os.IBinder], and applies the safe `adb_wifi_enabled` cgroup guard.
     */
    fun connectAndLaunch(
        context: Context,
        host: String = AdbMdns.LOOPBACK_HOST,
        port: Int,
    ): Boolean {
        if (!AdbMdnsFilter.isValidPort(port)) {
            _lastError.value = "Invalid Wireless debugging port"
            return false
        }
        val appCtx = context.applicationContext
        val pkg = appCtx.packageName
        val apkPath = appCtx.applicationInfo.sourceDir
        val token = ShellBridgeProvider.getOrCreateLaunchToken(appCtx)
        val config = ShellDaemonConfigParser.Config(
            packageName = pkg,
            authority = ShellBridgeContract.authorityFor(pkg),
            ownerUid = Process.myUid(),
            token = token,
            versionCode = BuildConfig.VERSION_CODE,
        )
        val epochBefore = ShellBridgeProvider.attachmentEpoch()

        val key = runCatching { AdbKey.loadOrCreate(appCtx) }.getOrElse { e ->
            Log.w(TAG, "couldn't load ADB key", e)
            _lastError.value = "Couldn't load wireless setup key"
            return false
        }

        val spawned = runCatching {
            AdbClient(host = host, port = port, key = key).use { client ->
                client.connect()
                val quotedPkg = ShellDaemonConfigParser.shellQuote(pkg)

                // 1. Grant MANAGE_ONGOING_CALLS so live call audio/screening works immediately
                runCatching {
                    client.shell("appops set $quotedPkg MANAGE_ONGOING_CALLS allow", timeoutMs = 5_000L)
                }.onFailure { Log.w(TAG, "appops MANAGE_ONGOING_CALLS failed", it) }

                // 2. Best-effort WRITE_SECURE_SETTINGS for hands-free reboot auto-start (Android 13–16)
                runCatching {
                    client.shell(
                        "pm grant $quotedPkg android.permission.WRITE_SECURE_SETTINGS",
                        timeoutMs = 5_000L,
                    )
                }.onFailure { Log.i(TAG, "WRITE_SECURE_SETTINGS grant skipped: ${it.message}") }

                // 3. Best-effort prevent 7-day idle ADB authorization expiry
                runCatching {
                    client.shell("settings put global adb_allowed_connection_time 0", timeoutMs = 5_000L)
                }.onFailure { Log.i(TAG, "adb_allowed_connection_time update skipped: ${it.message}") }

                // 4. Spawn detached UID-2000 daemon from our own APK
                val launchCmd = ShellDaemonConfigParser.buildLaunchCommand(apkPath, config)
                client.shell(launchCmd, timeoutMs = 5_000L)
            }
            true
        }.onFailure { e ->
            Log.w(TAG, "ADB connect/launch failed on $host:$port", e)
            _lastError.value = "Couldn't connect to Wireless debugging"
        }.getOrDefault(false)

        if (!spawned) return false

        val attached = ShellBridgeProvider.awaitAttachment(epochBefore, ATTACH_TIMEOUT_MS) ||
            isConnected()
        if (!attached) {
            Log.w(TAG, "daemon spawned on $host:$port but ShellBridgeProvider did not attach in ${ATTACH_TIMEOUT_MS}ms")
            _lastError.value = "Started background helper, waiting for it to attach"
            return false
        }

        _lastError.value = null
        maybeDisableWifiAdb(appCtx)
        return true
    }

    /**
     * Blocking auto-start flow: if paired and not yet connected, optionally enables
     * `adb_wifi_enabled` (Android 17 `MANAGE_DEBUGGING`-safe), discovers `_adb-tls-connect._tcp`
     * with stale-port retry, and runs [connectAndLaunch].
     */
    fun tryAutoStart(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (isConnected()) {
            _lastError.value = null
            return true
        }
        if (!isPaired(appCtx)) return false
        if (!inFlight.compareAndSet(false, true)) {
            return isConnected()
        }

        _isConnecting.value = true
        try {
            if (isConnected()) return true

            // Best-effort enable Wireless Debugging on Android 13–16 when WRITE_SECURE_SETTINGS
            // is granted. Android 17's MANAGE_DEBUGGING throws SecurityException here; runCatching
            // keeps it crash-free while ADB Wi-Fi 2.0 handles trusted networks natively.
            if (hasWriteSecureSettings(appCtx)) {
                runCatching {
                    Settings.Global.putInt(appCtx.contentResolver, SETTING_ADB_WIFI_ENABLED, 1)
                }.onFailure { e ->
                    Log.i(TAG, "couldn't toggle adb_wifi_enabled=1 (non-fatal): ${e.message}")
                }
            }

            val triedPorts = HashSet<Int>()
            val deadlineMs = SystemClock.elapsedRealtime() + DISCOVER_TIMEOUT_MS

            for (attempt in 1..MAX_PORT_ATTEMPTS) {
                if (isConnected()) {
                    _lastError.value = null
                    return true
                }
                val remainingMs = deadlineMs - SystemClock.elapsedRealtime()
                if (remainingMs <= 0L) break

                val port = AdbMdns.discoverPort(
                    context = appCtx,
                    serviceType = AdbMdns.SERVICE_TYPE_CONNECT,
                    timeoutMs = remainingMs,
                    excludePorts = triedPorts,
                ) ?: break

                triedPorts.add(port)
                if (connectAndLaunch(appCtx, AdbMdns.LOOPBACK_HOST, port)) {
                    return true
                }
                Log.i(TAG, "port $port failed (attempt $attempt/$MAX_PORT_ATTEMPTS); retrying discovery")
            }

            if (isConnected()) {
                _lastError.value = null
                return true
            }
            if (_lastError.value == null) {
                _lastError.value = if (isWifiConnected(appCtx)) {
                    "Turn on Wireless debugging to reconnect"
                } else {
                    "Connect to Wi-Fi and turn on Wireless debugging to reconnect"
                }
            }
            return false
        } finally {
            _isConnecting.value = false
            inFlight.set(false)
        }
    }

    /** Runs [tryAutoStart] asynchronously on a dedicated background thread. */
    fun tryAutoStartAsync(context: Context, onComplete: ((Boolean) -> Unit)? = null) {
        val appCtx = context.applicationContext
        if (isConnected()) {
            onComplete?.invoke(true)
            return
        }
        if (!isPaired(appCtx)) {
            onComplete?.invoke(false)
            return
        }
        executor.execute {
            val ok = tryAutoStart(appCtx)
            onComplete?.invoke(ok)
        }
    }

    /**
     * Non-blocking, single-flight, rate-limited reconnect trigger safe to invoke from
     * `Shell.awaitService` during incoming/outgoing call startup.
     */
    fun triggerQuickReconnect(context: Context) {
        val appCtx = context.applicationContext
        if (isConnected() || !isPaired(appCtx) || inFlight.get()) return
        val now = SystemClock.elapsedRealtime()
        val prev = lastQuickAttemptMs.get()
        if (now - prev < QUICK_RECONNECT_COOLDOWN_MS) return
        if (!lastQuickAttemptMs.compareAndSet(prev, now)) return
        tryAutoStartAsync(appCtx)
    }

    /**
     * Non-blocking startup hook for `RecordingsActivity`: if paired and disconnected, immediately
     * tries to reconnect when on Wi-Fi, or schedules [ShellAutoStartWorker] to fire once Wi-Fi
     * becomes available.
     */
    fun ensureStarted(context: Context) {
        val appCtx = context.applicationContext
        if (isConnected() || !isPaired(appCtx)) return
        if (isWifiConnected(appCtx)) {
            tryAutoStartAsync(appCtx)
        } else {
            scheduleOnWifi(appCtx)
        }
    }

    /**
     * Enqueues a Wi-Fi-constrained [ShellAutoStartWorker] via WorkManager so after reboot or app
     * upgrade, [ShellDaemonMain] launches hands-free as soon as Wi-Fi connects (never starting a
     * foreground service from `BOOT_COMPLETED`).
     */
    fun scheduleOnWifi(context: Context, replace: Boolean = false) {
        val appCtx = context.applicationContext
        if (!isPaired(appCtx)) return
        runCatching {
            val wifiRequest = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val constraints = Constraints.Builder()
                .setRequiredNetworkRequest(wifiRequest, NetworkType.CONNECTED)
                .build()
            val work = OneTimeWorkRequestBuilder<ShellAutoStartWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
                .build()
            val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(appCtx).enqueueUniqueWork(UNIQUE_WORK_NAME, policy, work)
        }.onFailure { e ->
            Log.w(TAG, "couldn't schedule Wi-Fi auto-start worker", e)
        }
    }

    private fun maybeDisableWifiAdb(context: Context) {
        val hasWriteSecure = hasWriteSecureSettings(context)
        val adbEnabled = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0)
        }.getOrDefault(0)
        if (shouldAutoDisableWifiAdb(adbEnabled, hasWriteSecure)) {
            runCatching {
                Settings.Global.putInt(context.contentResolver, SETTING_ADB_WIFI_ENABLED, 0)
            }.onFailure { e ->
                // Android 17 requires MANAGE_DEBUGGING to modify adb_wifi_enabled; never crash.
                Log.i(TAG, "couldn't auto-disable adb_wifi_enabled (non-fatal): ${e.message}")
            }
        }
    }
}

/**
 * Wi-Fi-constrained [CoroutineWorker] enqueued on `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` (or
 * app launch while offline) to start [ShellDaemonMain] automatically once Wi-Fi connects.
 */
class ShellAutoStartWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        if (!ShellAutoStarter.isPaired(ctx) || ShellAutoStarter.isConnected()) {
            return@withContext Result.success()
        }
        if (!ShellAutoStarter.isWifiConnected(ctx)) {
            return@withContext Result.retry()
        }
        val ok = ShellAutoStarter.tryAutoStart(ctx)
        when {
            ok -> Result.success()
            runAttemptCount < MAX_RETRIES -> Result.retry()
            else -> Result.failure()
        }
    }

    private companion object {
        const val MAX_RETRIES = 3
    }
}

/**
 * Listens for `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` and enqueues a Wi-Fi-constrained
 * [ShellAutoStartWorker] — never calling `startForegroundService` from boot.
 */
class ShellBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appCtx = context.applicationContext
        if (ShellAutoStarter.isPaired(appCtx)) {
            ShellAutoStarter.scheduleOnWifi(appCtx, replace = true)
        }
    }
}
