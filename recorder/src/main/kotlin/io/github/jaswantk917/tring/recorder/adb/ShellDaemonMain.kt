package io.github.jaswantk917.tring.recorder.adb

import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.github.jaswantk917.tring.recorder.ShellService
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets

/**
 * Pure CLI argument parser and command builder for [ShellDaemonMain], separated so unit tests
 * can verify argument parsing, PID path isolation, and shell-safe quoting without `app_process`.
 */
internal object ShellDaemonConfigParser {
    data class Config(
        val packageName: String,
        val authority: String,
        val ownerUid: Int,
        val token: String,
        val versionCode: Int,
    ) {
        val userId: Int
            get() = ownerUid / PER_USER_RANGE

        val pidFilePath: String
            get() = pidFilePathForUid(ownerUid)
    }

    const val NICE_NAME = "tring_shell"
    private const val PER_USER_RANGE = 100_000

    fun pidFilePathForUid(ownerUid: Int): String = "/data/local/tmp/tring_shell_${ownerUid}.pid"

    fun parse(args: Array<String>): Config? {
        var pkg: String? = null
        var authority: String? = null
        var uid: Int? = null
        var token: String? = null
        var version: Int? = null

        var i = 0
        while (i < args.size) {
            val key = args[i]
            val value = args.getOrNull(i + 1)
            when (key) {
                "--pkg" -> {
                    pkg = value
                    i += 2
                }
                "--authority" -> {
                    authority = value
                    i += 2
                }
                "--uid" -> {
                    uid = value?.toIntOrNull()
                    i += 2
                }
                "--token" -> {
                    token = value
                    i += 2
                }
                "--version" -> {
                    version = value?.toIntOrNull()
                    i += 2
                }
                else -> i += 1
            }
        }

        val resolvedPkg = pkg?.takeIf { it.isNotBlank() } ?: return null
        val resolvedAuthority = authority?.takeIf { it.isNotBlank() }
            ?: ShellBridgeContract.authorityFor(resolvedPkg)
        val resolvedUid = uid?.takeIf { it >= 0 } ?: return null
        val resolvedToken = token?.takeIf { it.length == ShellBridgeSecurity.TOKEN_HEX_LENGTH }
            ?: return null
        val resolvedVersion = version?.takeIf { it > 0 } ?: return null

        return Config(
            packageName = resolvedPkg,
            authority = resolvedAuthority,
            ownerUid = resolvedUid,
            token = resolvedToken,
            versionCode = resolvedVersion,
        )
    }

    /** POSIX single-quote escaping so paths or args containing special characters cannot expand. */
    fun shellQuote(raw: String): String = "'" + raw.replace("'", "'\\''") + "'"

    /**
     * Builds the detached `app_process` command executed over ADB shell to spawn [ShellDaemonMain]
     * from Tring++'s own installed APK (`sourceDir`).
     */
    fun buildLaunchCommand(apkPath: String, config: Config): String {
        val mainClass = ShellDaemonMain::class.java.name
        return buildString {
            append("trap '' HUP; cd /; ")
            append("CLASSPATH=").append(shellQuote(apkPath)).append(' ')
            append("nohup setsid app_process /system/bin ")
            append("--nice-name=").append(NICE_NAME).append(' ')
            append(shellQuote(mainClass)).append(' ')
            append("--pkg ").append(shellQuote(config.packageName)).append(' ')
            append("--authority ").append(shellQuote(config.authority)).append(' ')
            append("--uid ").append(config.ownerUid).append(' ')
            append("--token ").append(shellQuote(config.token)).append(' ')
            append("--version ").append(config.versionCode).append(' ')
            append(">/dev/null 2>&1 </dev/null &")
        }
    }
}

/**
 * Entry point spawned via `app_process` as UID 2000 (`com.android.shell`) directly from Tring++'s
 * installed APK. Hosts [ShellService], pushes its [IBinder] to [ShellBridgeProvider], and watches
 * Tring++'s UID via `IActivityManager.registerUidObserver` so it automatically re-attaches after
 * LMK kills without needing Wi-Fi or ADB again.
 */
object ShellDaemonMain {
    private const val TAG = "ShellDaemonMain"
    private const val SHELL_PACKAGE = "com.android.shell"
    private const val UID_OBSERVER_DESCRIPTOR = "android.app.IUidObserver"
    private const val REATTACH_DEBOUNCE_MS = 250L
    private const val INITIAL_ATTACH_ATTEMPTS = 6
    private const val INITIAL_ATTACH_RETRY_MS = 350L
    private const val PROCESS_STATE_CACHED_CUTOFF = 16 // <= 15 are active/service/receiver/fg states

    // Strong references prevent ART GC from prematurely unlinking DeathRecipients or our Binder.
    private var shellService: ShellService? = null
    private var activityManager: Any? = null
    private var uidObserverProxy: Any? = null
    private var uidObserverBinder: Binder? = null
    private var uidObserverToken: IBinder? = null

    @Volatile
    private var appToken: IBinder? = null
    private var appDeathRecipient: IBinder.DeathRecipient? = null
    private var mainHandler: Handler? = null
    private var activeConfig: ShellDaemonConfigParser.Config? = null

    private val reattachRunnable = Runnable {
        val cfg = activeConfig ?: return@Runnable
        if (isAppTokenAlive()) return@Runnable
        pushBinderToProvider(cfg, maxAttempts = 2)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val config = ShellDaemonConfigParser.parse(args)
        if (config == null) {
            Log.e(TAG, "invalid daemon arguments; exiting")
            System.exit(2)
            return
        }
        activeConfig = config

        runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
            .onFailure { Log.w(TAG, "HiddenApiBypass failed", it) }

        enforceSingleInstance(config.pidFilePath)
        registerPidCleanupHook(config.pidFilePath)

        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        mainHandler = Handler(Looper.getMainLooper())

        runCatching {
            Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null)
        }.onFailure {
            Log.e(TAG, "ActivityThread.systemMain failed", it)
        }

        Log.i(
            TAG,
            "starting tring_shell daemon uid=${Process.myUid()} pid=${Process.myPid()} ownerUid=${config.ownerUid} version=${config.versionCode}",
        )

        shellService = ShellService()
        activityManager = resolveActivityManager()

        registerUidObserver(config)
        val attached = pushBinderToProvider(config, maxAttempts = INITIAL_ATTACH_ATTEMPTS)
        if (!attached) {
            Log.w(TAG, "initial attach did not complete immediately; waiting for owner UID active")
        }

        Looper.loop()
    }

    private fun enforceSingleInstance(pidPath: String) {
        val myPid = Process.myPid()
        val pidFile = File(pidPath)
        runCatching {
            if (pidFile.isFile) {
                val oldPid = pidFile.readText(StandardCharsets.UTF_8).trim().toIntOrNull()
                if (oldPid != null && oldPid > 1 && oldPid != myPid && isOurDaemonProcess(oldPid)) {
                    Log.i(TAG, "stopping previous daemon pid=$oldPid")
                    runCatching { Os.kill(oldPid, OsConstants.SIGTERM) }
                    val deadline = System.currentTimeMillis() + 350L
                    while (System.currentTimeMillis() < deadline && File("/proc/$oldPid").exists()) {
                        Thread.sleep(30L)
                    }
                    if (isOurDaemonProcess(oldPid)) {
                        runCatching { Os.kill(oldPid, OsConstants.SIGKILL) }
                    }
                }
            }
        }
        runCatching {
            pidFile.writeText("$myPid\n", StandardCharsets.UTF_8)
        }.onFailure { Log.w(TAG, "couldn't write pid lock $pidPath", it) }
    }

    private fun registerPidCleanupHook(pidPath: String) {
        val myPid = Process.myPid().toString()
        Runtime.getRuntime().addShutdownHook(
            Thread {
                runCatching {
                    val file = File(pidPath)
                    if (file.isFile && file.readText(StandardCharsets.UTF_8).trim() == myPid) {
                        file.delete()
                    }
                }
            },
        )
    }

    private fun isOurDaemonProcess(pid: Int): Boolean = runCatching {
        val cmdlineFile = File("/proc/$pid/cmdline")
        if (!cmdlineFile.isFile) return false
        val raw = cmdlineFile.readBytes().toString(StandardCharsets.UTF_8)
        raw.contains(ShellDaemonConfigParser.NICE_NAME) ||
            raw.contains(ShellDaemonMain::class.java.simpleName)
    }.getOrDefault(false)

    private fun resolveActivityManager(): Any? = runCatching {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "activity") as? IBinder ?: return null
        Class.forName("android.app.IActivityManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
    }.onFailure { Log.e(TAG, "couldn't resolve IActivityManager", it) }.getOrNull()

    private fun isAppTokenAlive(): Boolean =
        appToken?.let { runCatching { it.isBinderAlive && it.pingBinder() }.getOrDefault(false) }
            ?: false

    private fun pushBinderToProvider(
        config: ShellDaemonConfigParser.Config,
        maxAttempts: Int,
    ): Boolean {
        val am = activityManager ?: resolveActivityManager()?.also { activityManager = it } ?: return false
        val service = shellService ?: return false

        for (attempt in 1..maxAttempts) {
            val clientToken = Binder()
            var holderAcquired = false
            try {
                val holder = getContentProviderExternal(am, config.authority, config.userId, clientToken)
                if (holder == null) {
                    if (attempt < maxAttempts) Thread.sleep(INITIAL_ATTACH_RETRY_MS)
                    continue
                }
                holderAcquired = true
                val provider = holder.javaClass.getField("provider").get(holder)
                if (provider == null) {
                    if (attempt < maxAttempts) Thread.sleep(INITIAL_ATTACH_RETRY_MS)
                    continue
                }

                val extras = Bundle().apply {
                    putBinder(ShellBridgeContract.EXTRA_BINDER, service.asBinder())
                    putInt(ShellBridgeContract.EXTRA_VERSION, config.versionCode)
                    putInt(ShellBridgeContract.EXTRA_PID, Process.myPid())
                }
                val reply = callContentProvider(
                    provider = provider,
                    authority = config.authority,
                    method = ShellBridgeContract.METHOD_ATTACH,
                    arg = config.token,
                    extras = extras,
                )

                if (reply?.getBoolean(ShellBridgeContract.EXTRA_REJECTED, false) == true) {
                    Log.i(TAG, "provider rejected stale daemon; exiting")
                    System.exit(0)
                    return false
                }

                val returnedAppToken = reply?.getBinder(ShellBridgeContract.EXTRA_APP_TOKEN)
                if (returnedAppToken != null) {
                    watchAppToken(returnedAppToken)
                    Log.i(TAG, "attached to ${config.authority} on attempt $attempt")
                    return true
                }
            } catch (e: Throwable) {
                Log.w(TAG, "attach attempt $attempt/${maxAttempts} failed", e)
            } finally {
                if (holderAcquired) {
                    removeContentProviderExternal(am, config.authority, clientToken, config.userId)
                }
            }
            if (attempt < maxAttempts) {
                runCatching { Thread.sleep(INITIAL_ATTACH_RETRY_MS) }
            }
        }
        return false
    }

    private fun watchAppToken(token: IBinder) {
        appToken?.let { prev ->
            appDeathRecipient?.let { recipient ->
                runCatching { prev.unlinkToDeath(recipient, 0) }
            }
        }
        val recipient = IBinder.DeathRecipient {
            if (appToken === token) {
                appToken = null
                Log.i(TAG, "app process died; staying alive to re-attach on next start")
            }
        }
        appToken = token
        appDeathRecipient = recipient
        runCatching { token.linkToDeath(recipient, 0) }.onFailure {
            if (appToken === token) appToken = null
        }
    }

    private fun getContentProviderExternal(
        am: Any,
        authority: String,
        userId: Int,
        token: IBinder,
    ): Any? {
        val methods = am.javaClass.methods.filter { it.name == "getContentProviderExternal" }
        // API 29+: getContentProviderExternal(String name, int userId, IBinder token, String tag)
        val fourArg = methods.firstOrNull { m ->
            val p = m.parameterTypes
            p.size == 4 &&
                p[0] == String::class.java &&
                p[1] == Int::class.javaPrimitiveType &&
                IBinder::class.java.isAssignableFrom(p[2]) &&
                p[3] == String::class.java
        }
        if (fourArg != null) {
            return fourArg.invoke(am, authority, userId, token, "*cmd*")
        }
        // Fallback: getContentProviderExternal(String name, int userId, IBinder token)
        val threeArg = methods.firstOrNull { m ->
            val p = m.parameterTypes
            p.size == 3 &&
                p[0] == String::class.java &&
                p[1] == Int::class.javaPrimitiveType &&
                IBinder::class.java.isAssignableFrom(p[2])
        }
        if (threeArg != null) {
            return threeArg.invoke(am, authority, userId, token)
        }
        error("No matching getContentProviderExternal overload found on ${am.javaClass.name}")
    }

    private fun removeContentProviderExternal(
        am: Any,
        authority: String,
        token: IBinder,
        userId: Int,
    ) {
        runCatching {
            val asUser = am.javaClass.methods.firstOrNull { m ->
                m.name == "removeContentProviderExternalAsUser" && m.parameterTypes.size == 3
            }
            if (asUser != null) {
                asUser.invoke(am, authority, token, userId)
                return
            }
            val legacy = am.javaClass.methods.firstOrNull { m ->
                m.name == "removeContentProviderExternal" && m.parameterTypes.size == 2
            }
            legacy?.invoke(am, authority, token)
        }
    }

    private fun callContentProvider(
        provider: Any,
        authority: String,
        method: String,
        arg: String,
        extras: Bundle,
    ): Bundle? {
        val callMethods = provider.javaClass.methods.filter { it.name == "call" }

        // API 31+ (Android 12–17): call(AttributionSource, String authority, String method, String arg, Bundle extras)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val api31 = callMethods.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 5 &&
                    p[0] == AttributionSource::class.java &&
                    p[1] == String::class.java &&
                    p[2] == String::class.java &&
                    p[3] == String::class.java &&
                    p[4] == Bundle::class.java
            }
            if (api31 != null) {
                val attribution = AttributionSource.Builder(Os.getuid())
                    .setPackageName(SHELL_PACKAGE)
                    .apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            setPid(Process.myPid())
                        }
                    }
                    .build()
                return api31.invoke(provider, attribution, authority, method, arg, extras) as? Bundle
            }
        }

        // API 30 fallback: call(String callingPkg, String attributionTag, String authority, String method, String arg, Bundle extras)
        val api30 = callMethods.firstOrNull { m ->
            val p = m.parameterTypes
            p.size == 6 &&
                p[0] == String::class.java &&
                p[1] == String::class.java &&
                p[2] == String::class.java &&
                p[3] == String::class.java &&
                p[4] == String::class.java &&
                p[5] == Bundle::class.java
        }
        if (api30 != null) {
            return api30.invoke(provider, SHELL_PACKAGE, null, authority, method, arg, extras) as? Bundle
        }

        // API 29 fallback: call(String callingPkg, String authority, String method, String arg, Bundle extras)
        val api29 = callMethods.firstOrNull { m ->
            val p = m.parameterTypes
            p.size == 5 &&
                p[0] == String::class.java &&
                p[1] == String::class.java &&
                p[2] == String::class.java &&
                p[3] == String::class.java &&
                p[4] == Bundle::class.java
        }
        if (api29 != null) {
            return api29.invoke(provider, SHELL_PACKAGE, authority, method, arg, extras) as? Bundle
        }

        error("No compatible IContentProvider.call overload found on ${provider.javaClass.name}")
    }

    /**
     * Registers a zero-stub `IUidObserver` with `IActivityManager` so whenever Tring++ restarts
     * after an LMK kill, the daemon automatically pushes its [IScreenShell] [IBinder] again with
     * zero Wi-Fi or ADB involvement.
     */
    private fun registerUidObserver(config: ShellDaemonConfigParser.Config) {
        val am = activityManager ?: return
        runCatching {
            val iUidObserverClass = Class.forName("android.app.IUidObserver")
            val stubClass = Class.forName("android.app.IUidObserver\$Stub")
            val amClass = Class.forName("android.app.ActivityManager")

            val txActive = readStaticInt(stubClass, "TRANSACTION_onUidActive", -1)
            val txGone = readStaticInt(stubClass, "TRANSACTION_onUidGone", -1)
            val txState = readStaticInt(stubClass, "TRANSACTION_onUidStateChanged", -1)

            val flagProcState = readStaticInt(amClass, "UID_OBSERVER_PROCSTATE", 1)
            val flagGone = readStaticInt(amClass, "UID_OBSERVER_GONE", 2)
            val flagActive = readStaticInt(amClass, "UID_OBSERVER_ACTIVE", 8)
            val procUnknown = readStaticInt(amClass, "PROCESS_STATE_UNKNOWN", -1)

            val binder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == INTERFACE_TRANSACTION) {
                        reply?.writeString(UID_OBSERVER_DESCRIPTOR)
                        return true
                    }
                    when (code) {
                        txActive -> {
                            data.enforceInterface(UID_OBSERVER_DESCRIPTOR)
                            val uid = data.readInt()
                            if (uid == config.ownerUid) {
                                scheduleReattach()
                            }
                            return true
                        }

                        txState -> {
                            data.enforceInterface(UID_OBSERVER_DESCRIPTOR)
                            val uid = data.readInt()
                            val procState = data.readInt()
                            if (uid == config.ownerUid && procState in 0 until PROCESS_STATE_CACHED_CUTOFF) {
                                scheduleReattach()
                            }
                            return true
                        }

                        txGone -> {
                            data.enforceInterface(UID_OBSERVER_DESCRIPTOR)
                            val uid = data.readInt()
                            if (uid == config.ownerUid) {
                                appToken = null
                            }
                            return true
                        }
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
            uidObserverBinder = binder

            val proxy = Proxy.newProxyInstance(
                iUidObserverClass.classLoader,
                arrayOf(iUidObserverClass),
            ) { _, method, _ ->
                when (method.name) {
                    "asBinder" -> binder
                    "toString" -> "TringUidObserver"
                    "hashCode" -> System.identityHashCode(binder)
                    "equals" -> false
                    else -> null
                }
            }
            uidObserverProxy = proxy

            // Prefer API 34+ UID-filtered registration so system_server only wakes us for ownerUid.
            val forUids = am.javaClass.methods.firstOrNull { m ->
                m.name == "registerUidObserverForUids" && m.parameterTypes.size == 5
            }
            if (forUids != null) {
                val registeredFiltered = runCatching {
                    val flags = flagActive or flagGone or flagProcState
                    uidObserverToken = forUids.invoke(
                        am,
                        proxy,
                        flags,
                        procUnknown,
                        SHELL_PACKAGE,
                        intArrayOf(config.ownerUid),
                    ) as? IBinder
                    Log.i(TAG, "registered filtered IUidObserver for uid=${config.ownerUid}")
                    true
                }.onFailure {
                    Log.w(TAG, "registerUidObserverForUids failed; falling back to registerUidObserver", it)
                }.getOrDefault(false)
                if (registeredFiltered) return
            }

            // Fallback: classic registerUidObserver(observer, which, cutpoint, callingPackage)
            val classic = am.javaClass.methods.firstOrNull { m ->
                m.name == "registerUidObserver" && m.parameterTypes.size == 4
            }
            if (classic != null) {
                val flags = flagActive or flagGone
                classic.invoke(am, proxy, flags, procUnknown, SHELL_PACKAGE)
                Log.i(TAG, "registered IUidObserver for uid=${config.ownerUid}")
            }
        }.onFailure {
            Log.w(TAG, "couldn't register IUidObserver (re-attach will use ShellAutoStarter)", it)
        }
    }

    private fun scheduleReattach() {
        if (isAppTokenAlive()) return
        val handler = mainHandler ?: return
        handler.removeCallbacks(reattachRunnable)
        handler.postDelayed(reattachRunnable, REATTACH_DEBOUNCE_MS)
    }

    private fun readStaticInt(clazz: Class<*>, fieldName: String, fallback: Int): Int = runCatching {
        val field = clazz.getDeclaredField(fieldName)
        field.isAccessible = true
        field.getInt(null)
    }.getOrDefault(fallback)
}
