package io.github.jaswantk917.tring.recorder

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Looper
import android.util.Log
import io.github.jaswantk917.tring.recorder.adb.ShellAutoStarter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The connection to [ShellService] via either Tring++'s built-in Wireless Debugging daemon or an
 * optional external Shizuku service. Without it, calls simply ring as they always did.
 */
object Shell {
    enum class Status { NotRunning, NeedsPermission, Starting, NoCallAudio, Ready }
    enum class Backend { None, BuiltIn, Shizuku }

    private val _status = MutableStateFlow(Status.NotRunning)
    val status: StateFlow<Status> = _status

    private val _backend = MutableStateFlow(Backend.None)
    val backend: StateFlow<Backend> = _backend

    @Volatile var service: IScreenShell? = null
        private set

    /** no call is taken unless its sound can be opened: a silent answer with no voice is the worst outcome */
    @Volatile var audioWorks = false
        private set

    @Volatile private var app: Context? = null
    @Volatile private var allowedBeside = false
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
            if (isBuiltInLive()) {
                lock.withLock {
                    binding = false
                    changed.signalAll()
                }
                unbindShizukuQuietly()
                return
            }
            val shell = binder?.takeIf(::isBinderLive)?.let(IScreenShell.Stub::asInterface)
            if (shell == null) {
                lock.withLock {
                    binding = false
                    changed.signalAll()
                }
                refresh()
                return
            }
            runCatching { binder.linkToDeath({ lost(deadBinder = binder, fromBackend = Backend.Shizuku) }, 0) }
            val pkg = app?.packageName
            val allowed = if (pkg != null) {
                runCatching { shell.allowBeside(pkg) }
                    .onFailure { Log.w(TAG, "couldn't allow the call service", it) }
                    .isSuccess
            } else {
                false
            }
            val works = runCatching { shell.audioReady() }.getOrDefault(false)
            Log.i(TAG, "Shizuku shell connected; call audio opens: $works")
            val stillAlive = isBinderLive(binder)
            var supersededByBuiltIn = false
            lock.withLock {
                binding = false
                if (_backend.value == Backend.BuiltIn && liveService() != null) {
                    supersededByBuiltIn = true
                } else if (stillAlive) {
                    service = shell
                    audioWorks = works
                    allowedBeside = allowed
                    _backend.value = Backend.Shizuku
                }
                changed.signalAll()
            }
            if (supersededByBuiltIn) {
                unbindShizukuQuietly()
            } else {
                refresh()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = lost(fromBackend = Backend.Shizuku)
    }

    /**
     * Attaches the [IScreenShell] binder pushed by our built-in `ShellDaemonMain` through
     * `ShellBridgeProvider`. Takes precedence over external Shizuku and wakes any [awaitService]
     * waiters immediately.
     */
    fun onLocalBinder(binder: IBinder, daemonVersion: Int = BuildConfig.VERSION_CODE) {
        val shell = binder.takeIf(::isBinderLive)?.let(IScreenShell.Stub::asInterface) ?: return
        val pkg = app?.packageName
        val allowed = if (pkg != null) {
            runCatching { shell.allowBeside(pkg) }
                .onFailure { Log.w(TAG, "couldn't allow the call service (built-in)", it) }
                .isSuccess
        } else {
            false
        }
        val works = runCatching { shell.audioReady() }.getOrDefault(false)
        Log.i(TAG, "built-in shell v$daemonVersion connected; call audio opens: $works")
        if (!isBinderLive(binder)) return
        runCatching { binder.linkToDeath({ lost(deadBinder = binder, fromBackend = Backend.BuiltIn) }, 0) }
        var hadShizuku = false
        lock.withLock {
            hadShizuku = _backend.value == Backend.Shizuku || binding
            service = shell
            audioWorks = works
            allowedBeside = allowed
            binding = false
            _backend.value = Backend.BuiltIn
            _status.value = if (works) Status.Ready else Status.NoCallAudio
            changed.signalAll()
        }
        if (hadShizuku) unbindShizukuQuietly()
    }

    private fun lost(deadBinder: IBinder? = null, fromBackend: Backend? = null) {
        val actuallyLost = lock.withLock {
            if (deadBinder != null) {
                val currentBinder = runCatching { service?.asBinder() }.getOrNull()
                if (currentBinder !== deadBinder) return
            }
            if (fromBackend != null && _backend.value != fromBackend && service != null) {
                if (fromBackend == Backend.Shizuku) {
                    binding = false
                    changed.signalAll()
                }
                return
            }
            val hadService = service != null
            service = null
            audioWorks = false
            allowedBeside = false
            binding = false
            _backend.value = Backend.None
            changed.signalAll()
            hadService
        }
        if (actuallyLost) onLost()
        refresh()
    }

    fun start(context: Context) {
        val appContext = context.applicationContext
        val first = lock.withLock {
            if (app != null) {
                false
            } else {
                app = appContext
                true
            }
        }
        ensureAllowedBesideIfConnected(appContext)
        if (!first) {
            if (liveService() == null) refresh()
            return
        }
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { lost(fromBackend = Backend.Shizuku) }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        var current = liveService()
        if (service != null && current == null) {
            lock.withLock {
                if (service != null && liveService() == null) {
                    service = null
                    audioWorks = false
                    allowedBeside = false
                    binding = false
                    _backend.value = Backend.None
                }
            }
            current = null
        }

        // Built-in Wireless Debugging daemon takes precedence when live; never double-bind Shizuku.
        if (_backend.value == Backend.BuiltIn && current != null) {
            val next = if (audioWorks) Status.Ready else Status.NoCallAudio
            val prev = _status.value
            _status.value = next
            if (next != prev) {
                lock.withLock { changed.signalAll() }
            }
            return
        }

        val shizukuAlive = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)
        val next = when {
            !shizukuAlive -> {
                if (_backend.value == Backend.Shizuku) {
                    lock.withLock {
                        if (_backend.value == Backend.Shizuku && liveService() == null) {
                            _backend.value = Backend.None
                        }
                    }
                }
                Status.NotRunning
            }
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> Status.NeedsPermission
            current != null -> if (audioWorks) Status.Ready else Status.NoCallAudio
            else -> {
                val shouldBind = lock.withLock {
                    if (!binding && service == null && app != null && _backend.value != Backend.BuiltIn) {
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
     * Ensures either our built-in Wireless Debugging daemon or external Shizuku is connected and
     * waits up to [timeoutMs] using a [Condition] (never busy-looping).
     *
     * When paired for built-in Wireless Debugging, triggers a non-blocking quick reconnect first
     * while also letting Shizuku connect if installed & running, returning immediately once EITHER
     * backend delivers a live [IScreenShell]. Returns immediately without blocking if called on the
     * main thread or when neither backend is configured.
     */
    fun awaitService(context: Context, timeoutMs: Long = 1_500L): IScreenShell? {
        start(context)
        liveService()?.let { return it }
        refresh()
        liveService()?.let { return it }
        if (timeoutMs <= 0L) return null

        val paired = runCatching { ShellAutoStarter.isPaired(context) }.getOrDefault(false)
        val status = _status.value
        val shizukuInstalled = if (status == Status.NotRunning) isShizukuInstalled(context) else true
        if (status == Status.NeedsPermission && !paired) return null
        if (status == Status.NotRunning && !paired && !shizukuInstalled) return null

        val onMainThread = runCatching { Looper.getMainLooper() == Looper.myLooper() }.getOrDefault(false)
        if (onMainThread) {
            if (paired) runCatching { ShellAutoStarter.triggerQuickReconnect(context) }
            return liveService()
        }

        if (paired) {
            runCatching { ShellAutoStarter.triggerQuickReconnect(context) }
        }

        val nowNs = System.nanoTime()
        val totalDeadlineNs = nowNs + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val binderDeadlineNs = nowNs + TimeUnit.MILLISECONDS.toNanos(minOf(timeoutMs, COLD_START_BINDER_WAIT_MS))
        val bound = lock.withLock {
            if (paired) {
                while (liveService() == null) {
                    val remainingNs = totalDeadlineNs - System.nanoTime()
                    if (remainingNs <= 0L) break
                    try {
                        changed.awaitNanos(remainingNs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return null
                    }
                }
            } else {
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
            }
            service
        }
        return bound?.takeIf { isBinderLive(runCatching { it.asBinder() }.getOrNull()) }
    }

    fun askPermission() {
        runCatching { Shizuku.requestPermission(REQUEST) }
    }

    fun isShizukuInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    private fun ensureAllowedBesideIfConnected(context: Context) {
        val current = liveService() ?: return
        if (allowedBeside) return
        val pkg = context.packageName
        Thread({
            if (runCatching { current.allowBeside(pkg) }.isSuccess) {
                allowedBeside = true
            }
        }, "shell-allow-beside").apply { isDaemon = true }.start()
    }

    private fun unbindShizukuQuietly() {
        if (app != null) {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }

    private fun isBuiltInLive(): Boolean =
        _backend.value == Backend.BuiltIn && liveService() != null

    private fun isBinderLive(binder: IBinder?): Boolean =
        binder != null && runCatching { binder.isBinderAlive && binder.pingBinder() }.getOrDefault(false)

    private fun liveService(): IScreenShell? =
        service?.takeIf { isBinderLive(runCatching { it.asBinder() }.getOrNull()) }

    private const val TAG = "Shell"
    private const val REQUEST = 41
    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val COLD_START_BINDER_WAIT_MS = 600L
}
