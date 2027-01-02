package io.github.jaswantk917.tring.recorder

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The connection to [ShellService] through Shizuku. Without it, calls simply ring as they always did. */
object Shell {
    enum class Status { NotRunning, NeedsPermission, Starting, NoCallAudio, Ready }

    private val _status = MutableStateFlow(Status.NotRunning)
    val status: StateFlow<Status> = _status

    @Volatile var service: IScreenShell? = null
        private set
    /** no call is taken unless its sound can be opened: a silent answer with no voice is the worst outcome */
    @Volatile var audioWorks = false
        private set
    @Volatile private var app: Context? = null
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var binding = false
    var onLost: () -> Unit = {}

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(app!!.packageName, ShellService::class.java.name))
            .daemon(false).processNameSuffix("shell").debuggable(false).version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            val shell = binder?.takeIf { it.pingBinder() }?.let(IScreenShell.Stub::asInterface)
            if (shell == null) {
                lock.withLock {
                    binding = false
                    changed.signalAll()
                }
                refresh()
                return
            }
            runCatching { binder.linkToDeath({ lost() }, 0) }
            runCatching { shell.allowBeside(app!!.packageName) }.onFailure { Log.w(TAG, "couldn't allow the call service", it) }
            audioWorks = runCatching { shell.audioReady() }.getOrDefault(false)
            Log.i(TAG, "call audio opens: $audioWorks")
            val stillAlive = binder.pingBinder()
            lock.withLock {
                binding = false
                if (stillAlive) {
                    service = shell
                }
                changed.signalAll()
            }
            refresh()
        }

        override fun onServiceDisconnected(name: ComponentName) = lost()
    }

    private fun lost() {
        lock.withLock {
            service = null
            audioWorks = false
            binding = false
            changed.signalAll()
        }
        onLost()
        refresh()
    }

    fun start(context: Context) {
        val first = lock.withLock {
            if (app != null) {
                false
            } else {
                app = context.applicationContext
                true
            }
        }
        if (!first) {
            if (service == null) refresh()
            return
        }
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { lost() }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        val alive = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)
        val current = liveService()
        if (service != null && current == null) {
            lock.withLock {
                service = null
                audioWorks = false
                binding = false
            }
        }
        val next = when {
            !alive -> Status.NotRunning
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> Status.NeedsPermission
            current != null -> if (audioWorks) Status.Ready else Status.NoCallAudio
            else -> {
                val shouldBind = lock.withLock {
                    if (!binding && service == null && app != null) {
                        binding = true
                        true
                    } else {
                        false
                    }
                }
                if (shouldBind) {
                    runCatching { Shizuku.bindUserService(args, connection) }.onFailure {
                        lock.withLock {
                            binding = false
                            changed.signalAll()
                        }
                        Log.w(TAG, "couldn't start the shell service", it)
                    }
                }
                Status.Starting
            }
        }
        val prev = _status.value
        _status.value = next
        if (next != prev || next == Status.NeedsPermission || next == Status.Starting || current != null) {
            lock.withLock { changed.signalAll() }
        }
    }

    /**
     * Starts/refreshes Shizuku if alive & permitted and waits up to [timeoutMs] for [service] to
     * connect using a [Condition] (never busy-looping). On cold start when Shizuku is installed
     * but `ShizukuProvider.sendBinder` has not arrived yet, waits briefly (up to
     * `minOf(timeoutMs, 600L)`) for the binder callback to move out of [Status.NotRunning], then
     * up to the remaining [timeoutMs] for [service] to bind. Returns null immediately if Shizuku
     * is not installed or lacks permission, or returns the current [service] without blocking if
     * called on the main thread.
     */
    fun awaitService(context: Context, timeoutMs: Long = 1_500L): IScreenShell? {
        start(context)
        liveService()?.let { return it }
        refresh()
        liveService()?.let { return it }
        val status = _status.value
        if (status == Status.NeedsPermission || timeoutMs <= 0L) return null
        val shizukuInstalled = if (status == Status.NotRunning) isShizukuInstalled(context) else true
        if (status == Status.NotRunning && !shizukuInstalled) return null
        val onMainThread = runCatching { Looper.getMainLooper() == Looper.myLooper() }.getOrDefault(false)
        if (onMainThread) return liveService()

        val nowNs = System.nanoTime()
        val totalDeadlineNs = nowNs + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val binderDeadlineNs = nowNs + TimeUnit.MILLISECONDS.toNanos(minOf(timeoutMs, COLD_START_BINDER_WAIT_MS))
        val bound = lock.withLock {
            while (service == null && _status.value == Status.NotRunning) {
                if (!shizukuInstalled) return null
                val remainingBinderNs = binderDeadlineNs - System.nanoTime()
                if (remainingBinderNs <= 0L) return null
                try {
                    changed.awaitNanos(remainingBinderNs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
            while (service == null) {
                val current = _status.value
                if (current == Status.NotRunning || current == Status.NeedsPermission || !binding) return null
                val remainingNs = totalDeadlineNs - System.nanoTime()
                if (remainingNs <= 0L) break
                try {
                    changed.awaitNanos(remainingNs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            service
        }
        return bound?.takeIf { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }
    }

    fun askPermission() {
        runCatching { Shizuku.requestPermission(REQUEST) }
    }

    private fun isShizukuInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    private fun liveService(): IScreenShell? =
        service?.takeIf { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }

    private const val TAG = "Shell"
    private const val REQUEST = 41
    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val COLD_START_BINDER_WAIT_MS = 600L
}
