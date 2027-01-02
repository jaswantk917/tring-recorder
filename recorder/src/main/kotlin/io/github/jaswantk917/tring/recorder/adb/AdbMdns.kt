package io.github.jaswantk917.tring.recorder.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure filtering and normalization helpers for [AdbMdns] so local-device validation can be
 * unit-tested without an Android [NsdManager].
 */
internal object AdbMdnsFilter {
    /** Wrapper giving value-based equality/hashing for raw IP address byte arrays. */
    internal class AddressBytes(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is AddressBytes && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    /**
     * Unwraps IPv4-mapped IPv6 addresses (`::ffff:a.b.c.d`) to their 4-byte IPv4 representation
     * so IPv4 and dual-stack sockets compare equal cleanly.
     */
    fun normalizeAddressBytes(raw: ByteArray): ByteArray {
        if (raw.size == 16 &&
            raw[0] == 0.toByte() && raw[1] == 0.toByte() &&
            raw[2] == 0.toByte() && raw[3] == 0.toByte() &&
            raw[4] == 0.toByte() && raw[5] == 0.toByte() &&
            raw[6] == 0.toByte() && raw[7] == 0.toByte() &&
            raw[8] == 0.toByte() && raw[9] == 0.toByte() &&
            raw[10] == 0xFF.toByte() && raw[11] == 0xFF.toByte()
        ) {
            return raw.copyOfRange(12, 16)
        }
        return raw.copyOf()
    }

    fun isValidPort(port: Int): Boolean = port in 1..65_535

    /**
     * Returns true iff [candidate] is loopback or matches one of this device's active local
     * [NetworkInterface] addresses. Prevents ever pairing with or connecting to another Android
     * device on the same Wi-Fi network.
     */
    fun isLocalDeviceAddress(candidate: InetAddress, localAddresses: Set<AddressBytes>): Boolean {
        if (candidate.isLoopbackAddress) return true
        val normalized = AddressBytes(normalizeAddressBytes(candidate.address))
        return normalized in localAddresses
    }

    fun isAnyLocalDeviceAddress(
        candidates: Collection<InetAddress>,
        localAddresses: Set<AddressBytes>,
    ): Boolean = candidates.any { isLocalDeviceAddress(it, localAddresses) }

    fun collectLocalAddresses(): Set<AddressBytes> {
        val result = HashSet<AddressBytes>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val up = runCatching { iface.isUp }.getOrDefault(true)
                if (!up) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    result.add(AddressBytes(normalizeAddressBytes(addr.address)))
                }
            }
        }
        return result
    }
}

/**
 * Discovers local Android Wireless Debugging services (`_adb-tls-pairing._tcp` and
 * `_adb-tls-connect._tcp`) via [NsdManager].
 *
 * Key safety invariants:
 * - Only reports endpoints whose resolved IP matches this device's local [NetworkInterface]
 *   addresses (or loopback), never another phone on the same Wi-Fi.
 * - Uses [NsdManager.registerServiceInfoCallback] on API 34+ and a strictly serialized resolve
 *   queue on API < 34 to avoid `FAILURE_ALREADY_ACTIVE`.
 * - Never opens passive TCP sockets to `_adb-tls-pairing._tcp` ports (respects Android's
 *   20-attempt pairing cap).
 * - Supports stale-port discovery bouncing via [restart] and race-free idempotent [stop].
 */
class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val onEndpointFound: (host: String, port: Int) -> Unit,
    private val onEndpointLost: ((port: Int) -> Unit)? = null,
) {
    private enum class DiscoveryState { IDLE, STARTING, RUNNING, STOPPING, STOPPED }

    private val appContext = context.applicationContext
    private val nsdManager: NsdManager? = appContext.getSystemService(NsdManager::class.java)
    private val wifiManager: WifiManager? = appContext.getSystemService(WifiManager::class.java)

    private val lock = Any()
    private var state = DiscoveryState.IDLE
    private var stopRequested = false
    private var restartRequested = false
    private var generation = 0
    private var activeListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private var worker: ExecutorService? = null
    private val pendingResolves = ArrayDeque<NsdServiceInfo>()
    private var resolveInFlight = false

    // API 34+ active ServiceInfoCallbacks keyed by serviceName
    private val infoCallbacks = HashMap<String, Any>()

    // Track resolved local ports by serviceName to emit clean loss notifications
    private val resolvedPorts = HashMap<String, Int>()

    fun start() {
        val manager = nsdManager ?: run {
            Log.w(TAG, "NsdManager unavailable for $serviceType")
            return
        }
        val listener: NsdManager.DiscoveryListener
        synchronized(lock) {
            if (state == DiscoveryState.STARTING || state == DiscoveryState.RUNNING) return
            if (state == DiscoveryState.STOPPING) {
                restartRequested = true
                stopRequested = false
                return
            }
            stopRequested = false
            restartRequested = false
            generation += 1
            val gen = generation
            state = DiscoveryState.STARTING
            if (worker == null || worker!!.isShutdown) {
                worker = Executors.newSingleThreadExecutor { r ->
                    Thread(r, "adb-mdns-$serviceType").apply { isDaemon = true }
                }
            }
            acquireMulticastLockLocked()
            listener = createDiscoveryListener(gen)
            activeListener = listener
        }
        runCatching {
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { e ->
            Log.w(TAG, "discoverServices($serviceType) failed", e)
            synchronized(lock) {
                if (activeListener === listener) {
                    activeListener = null
                    state = DiscoveryState.STOPPED
                }
                releaseMulticastLockLocked()
            }
        }
    }

    /**
     * Bounces discovery to clear stale cached mDNS ports (e.g. after Wireless Debugging toggles
     * off and back on with a new ephemeral port).
     */
    fun restart() {
        val shouldStartNow: Boolean
        synchronized(lock) {
            if (state == DiscoveryState.IDLE || state == DiscoveryState.STOPPED) {
                shouldStartNow = true
            } else {
                restartRequested = true
                stopRequested = false
                shouldStartNow = false
            }
        }
        if (shouldStartNow) {
            start()
        } else {
            stopInternal(keepRestartFlag = true)
        }
    }

    fun stop() {
        stopInternal(keepRestartFlag = false)
    }

    private fun stopInternal(keepRestartFlag: Boolean) {
        val manager = nsdManager
        val listenerToStop: NsdManager.DiscoveryListener?
        val callbacksToClear: List<Any>
        val executorToShutdown: ExecutorService?

        synchronized(lock) {
            if (!keepRestartFlag) {
                restartRequested = false
            }
            pendingResolves.clear()
            resolveInFlight = false
            resolvedPorts.clear()
            callbacksToClear = infoCallbacks.values.toList()
            infoCallbacks.clear()

            when (state) {
                DiscoveryState.IDLE, DiscoveryState.STOPPED -> {
                    listenerToStop = null
                    executorToShutdown = if (keepRestartFlag) null else worker.also { worker = null }
                    if (!keepRestartFlag) releaseMulticastLockLocked()
                }

                DiscoveryState.STARTING -> {
                    // Defer stopServiceDiscovery until onDiscoveryStarted fires so NsdManager
                    // never throws IllegalArgumentException or leaks an active discovery.
                    stopRequested = true
                    listenerToStop = null
                    executorToShutdown = null
                }

                DiscoveryState.RUNNING -> {
                    state = DiscoveryState.STOPPING
                    stopRequested = true
                    listenerToStop = activeListener
                    executorToShutdown = if (keepRestartFlag) null else worker.also { worker = null }
                }

                DiscoveryState.STOPPING -> {
                    stopRequested = true
                    listenerToStop = null
                    executorToShutdown = if (keepRestartFlag) null else worker.also { worker = null }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && manager != null) {
            for (cb in callbacksToClear) {
                runCatching {
                    manager.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
                }
            }
        }

        if (listenerToStop != null && manager != null) {
            runCatching {
                manager.stopServiceDiscovery(listenerToStop)
            }.onFailure { e ->
                Log.w(TAG, "stopServiceDiscovery($serviceType) failed", e)
                finishStopped(listenerToStop)
            }
        }

        executorToShutdown?.shutdownNow()
    }

    private fun finishStopped(listener: NsdManager.DiscoveryListener) {
        val shouldRestart: Boolean
        synchronized(lock) {
            if (activeListener !== listener) return
            activeListener = null
            state = DiscoveryState.STOPPED
            stopRequested = false
            shouldRestart = restartRequested
            restartRequested = false
            if (!shouldRestart) {
                releaseMulticastLockLocked()
                worker?.shutdownNow()
                worker = null
            }
        }
        if (shouldRestart) {
            start()
        }
    }

    private fun createDiscoveryListener(gen: Int): NsdManager.DiscoveryListener =
        object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                val mustStopNow: Boolean
                synchronized(lock) {
                    if (gen != generation || activeListener !== this) {
                        mustStopNow = true
                    } else if (stopRequested || restartRequested) {
                        state = DiscoveryState.STOPPING
                        mustStopNow = true
                    } else {
                        state = DiscoveryState.RUNNING
                        mustStopNow = false
                    }
                }
                if (mustStopNow) {
                    runCatching { nsdManager?.stopServiceDiscovery(this) }
                        .onFailure { finishStopped(this) }
                }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val isCurrent: Boolean
                synchronized(lock) {
                    isCurrent = gen == generation && state == DiscoveryState.RUNNING && !stopRequested
                }
                if (!isCurrent) return
                if (!matchesServiceType(serviceInfo.serviceType, serviceType)) return

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    registerInfoCallbackApi34(serviceInfo, gen)
                } else {
                    enqueueLegacyResolve(serviceInfo, gen)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName ?: return
                val lostPort: Int?
                val cbToUnregister: Any?
                synchronized(lock) {
                    if (gen != generation) return
                    lostPort = resolvedPorts.remove(name)
                    cbToUnregister = infoCallbacks.remove(name)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && cbToUnregister != null) {
                    runCatching {
                        nsdManager?.unregisterServiceInfoCallback(
                            cbToUnregister as NsdManager.ServiceInfoCallback,
                        )
                    }
                }
                if (lostPort != null) {
                    runCatching { onEndpointLost?.invoke(lostPort) }
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                finishStopped(this)
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "onStartDiscoveryFailed($serviceType, code=$errorCode)")
                finishStopped(this)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "onStopDiscoveryFailed($serviceType, code=$errorCode)")
                finishStopped(this)
            }
        }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerInfoCallbackApi34(serviceInfo: NsdServiceInfo, gen: Int) {
        val manager = nsdManager ?: return
        val name = serviceInfo.serviceName ?: return
        val executor: ExecutorService
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                synchronized(lock) {
                    if (infoCallbacks[name] === this) {
                        infoCallbacks.remove(name)
                    }
                }
            }

            override fun onServiceUpdated(updated: NsdServiceInfo) {
                handleResolvedService(updated, gen)
            }

            override fun onServiceLost() {
                val lostPort: Int?
                synchronized(lock) {
                    if (gen != generation) return
                    lostPort = resolvedPorts.remove(name)
                }
                if (lostPort != null) {
                    runCatching { onEndpointLost?.invoke(lostPort) }
                }
            }

            override fun onServiceInfoCallbackUnregistered() {
                synchronized(lock) {
                    if (infoCallbacks[name] === this) {
                        infoCallbacks.remove(name)
                    }
                }
            }
        }

        val previous: Any?
        synchronized(lock) {
            if (gen != generation || state != DiscoveryState.RUNNING || stopRequested) return
            executor = worker ?: return
            previous = infoCallbacks.put(name, callback)
        }
        if (previous != null) {
            runCatching {
                manager.unregisterServiceInfoCallback(previous as NsdManager.ServiceInfoCallback)
            }
        }
        runCatching {
            manager.registerServiceInfoCallback(serviceInfo, executor, callback)
        }.onFailure { e ->
            Log.w(TAG, "registerServiceInfoCallback($name) failed", e)
            synchronized(lock) {
                if (infoCallbacks[name] === callback) infoCallbacks.remove(name)
            }
        }
    }

    private fun enqueueLegacyResolve(serviceInfo: NsdServiceInfo, gen: Int) {
        synchronized(lock) {
            if (gen != generation || state != DiscoveryState.RUNNING || stopRequested) return
            pendingResolves.addLast(serviceInfo)
            if (resolveInFlight) return
            resolveInFlight = true
        }
        drainLegacyResolveQueue(gen)
    }

    private fun drainLegacyResolveQueue(gen: Int) {
        val next: NsdServiceInfo
        val executor: ExecutorService
        synchronized(lock) {
            if (gen != generation || state != DiscoveryState.RUNNING || stopRequested) {
                pendingResolves.clear()
                resolveInFlight = false
                return
            }
            val polled = pendingResolves.pollFirst()
            if (polled == null) {
                resolveInFlight = false
                return
            }
            next = polled
            executor = worker ?: run {
                pendingResolves.clear()
                resolveInFlight = false
                return
            }
        }
        runCatching {
            executor.execute { resolveSingleLegacy(next, gen, attempt = 0) }
        }.onFailure {
            synchronized(lock) { resolveInFlight = false }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveSingleLegacy(serviceInfo: NsdServiceInfo, gen: Int, attempt: Int) {
        val manager = nsdManager ?: run {
            synchronized(lock) { resolveInFlight = false }
            return
        }
        val done = CountDownLatch(1)
        val retryAlreadyActive = AtomicBoolean(false)

        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && attempt == 0) {
                    retryAlreadyActive.set(true)
                }
                done.countDown()
            }

            override fun onServiceResolved(resolved: NsdServiceInfo) {
                handleResolvedService(resolved, gen)
                done.countDown()
            }
        }

        val started = runCatching {
            manager.resolveService(serviceInfo, resolveListener)
            true
        }.getOrDefault(false)

        if (started) {
            runCatching { done.await(RESOLVE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        }

        if (retryAlreadyActive.get()) {
            val active = synchronized(lock) {
                gen == generation && state == DiscoveryState.RUNNING && !stopRequested
            }
            if (active) {
                runCatching { Thread.sleep(ALREADY_ACTIVE_BACKOFF_MS) }
                resolveSingleLegacy(serviceInfo, gen, attempt = 1)
                return
            }
        }

        drainLegacyResolveQueue(gen)
    }

    private fun handleResolvedService(serviceInfo: NsdServiceInfo, gen: Int) {
        val port = serviceInfo.port
        if (!AdbMdnsFilter.isValidPort(port)) return

        val addresses = extractAddresses(serviceInfo)
        if (addresses.isEmpty()) return

        val localAddresses = AdbMdnsFilter.collectLocalAddresses()
        if (!AdbMdnsFilter.isAnyLocalDeviceAddress(addresses, localAddresses)) {
            return
        }

        val name = serviceInfo.serviceName.orEmpty()
        var duplicate = false
        synchronized(lock) {
            if (gen != generation || state != DiscoveryState.RUNNING || stopRequested) return
            if (name.isNotEmpty()) {
                val previous = resolvedPorts.put(name, port)
                duplicate = previous == port
            }
        }
        if (duplicate) return

        // Local adbd listens on wildcard (:: / 0.0.0.0); connect over loopback 127.0.0.1
        // once ownership by this device is proven via local interface match.
        runCatching { onEndpointFound(LOOPBACK_HOST, port) }
            .onFailure { Log.w(TAG, "onEndpointFound callback failed for $serviceType:$port", it) }
    }

    @Suppress("DEPRECATION")
    private fun extractAddresses(info: NsdServiceInfo): List<InetAddress> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val list = runCatching { info.hostAddresses }.getOrNull()
            if (!list.isNullOrEmpty()) return list
        }
        return listOfNotNull(info.host)
    }

    private fun acquireMulticastLockLocked() {
        if (multicastLock?.isHeld == true) return
        runCatching {
            val ml = wifiManager?.createMulticastLock("tring-adb-mdns") ?: return
            ml.setReferenceCounted(false)
            ml.acquire()
            multicastLock = ml
        }
    }

    private fun releaseMulticastLockLocked() {
        val ml = multicastLock ?: return
        multicastLock = null
        runCatching {
            if (ml.isHeld) ml.release()
        }
    }

    companion object {
        private const val TAG = "AdbMdns"
        const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp"
        const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp"
        const val LOOPBACK_HOST = "127.0.0.1"
        private const val RESOLVE_TIMEOUT_MS = 3_000L
        private const val ALREADY_ACTIVE_BACKOFF_MS = 250L
        private const val STALE_BOUNCE_DELAY_MS = 3_500L

        internal fun matchesServiceType(reported: String?, expected: String): Boolean {
            if (reported.isNullOrBlank()) return true
            val normalizedReported = reported.trim().trimEnd('.')
            val normalizedExpected = expected.trim().trimEnd('.')
            return normalizedReported.equals(normalizedExpected, ignoreCase = true)
        }

        /**
         * One-shot blocking discovery helper for `_adb-tls-connect._tcp` (never probes TCP ports).
         * Skips any port in [excludePorts] and performs a single mDNS discovery bounce mid-timeout
         * if no fresh endpoint has arrived yet to recover from stale mDNS caches.
         */
        fun discoverPort(
            context: Context,
            serviceType: String,
            timeoutMs: Long,
            excludePorts: Set<Int> = emptySet(),
        ): Int? {
            if (timeoutMs <= 0L) return null
            val foundPort = AtomicInteger(-1)
            val latch = CountDownLatch(1)
            val mdns = AdbMdns(
                context = context,
                serviceType = serviceType,
                onEndpointFound = { _, port ->
                    if (port !in excludePorts && foundPort.compareAndSet(-1, port)) {
                        latch.countDown()
                    }
                },
            )
            try {
                mdns.start()
                val firstWait = minOf(timeoutMs, STALE_BOUNCE_DELAY_MS)
                if (latch.await(firstWait, TimeUnit.MILLISECONDS)) {
                    return foundPort.get().takeIf { AdbMdnsFilter.isValidPort(it) }
                }
                val remaining = timeoutMs - firstWait
                if (remaining > 500L) {
                    mdns.restart()
                    latch.await(remaining, TimeUnit.MILLISECONDS)
                }
                return foundPort.get().takeIf { AdbMdnsFilter.isValidPort(it) }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            } finally {
                mdns.stop()
            }
        }
    }
}
