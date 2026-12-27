package com.pulsetv.core.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlin.coroutines.resume

/** Android TV Remote Protocol v2 control port. */
const val REMOTE_CONTROL_PORT: Int = 6466

/** Android TV Remote Protocol v2 pairing port. */
const val PAIRING_PORT: Int = 6467

/** Default ADB TCP port that automatic discovery and subnet scanning must never probe. */
const val ADB_DEFAULT_PORT: Int = 5555

/** mDNS / DNS-SD service type advertised by Android TV Remote Protocol v2 hosts. */
const val NSD_SERVICE_TYPE: String = "_androidtvremote2._tcp."

private const val MULTICAST_LOCK_TAG: String = "PulseTV:mdns"
private const val DEFAULT_DIRECT_TIMEOUT_MS: Int = 200
private const val DEFAULT_MDNS_TIMEOUT_MS: Long = 5_000L
private const val LEGACY_RESOLVE_TIMEOUT_MS: Long = 2_000L
private const val DEFAULT_SCAN_CONCURRENCY: Int = 32
private const val DEFAULT_SCAN_TIMEOUT_MS: Int = 350
private const val FIRST_HOST_OCTET: Int = 1
private const val LAST_HOST_OCTET: Int = 254
private const val IPV4_BYTE_MASK: Int = 0xFF

/** Discovery tier that located a TV endpoint. */
enum class DiscoverySource {
    CACHED_DIRECT,
    MDNS,
    SUBNET_SCAN
}

/** Discovered Android TV Remote endpoint. */
data class DiscoveredTv(
    val name: String,
    val host: String,
    val port: Int,
    val source: DiscoverySource
)

/** Outcome of an mDNS or explicit subnet discovery attempt. */
sealed interface DiscoveryResult {
    /** One or more endpoints responded. */
    data class Found(
        val devices: List<DiscoveredTv>
    ) : DiscoveryResult

    /** OS denied local network or multicast access during discovery. */
    data class LocalNetworkDenied(
        val detail: String
    ) : DiscoveryResult

    /** Discovery completed with no reachable TVs. */
    data object Empty : DiscoveryResult
}

internal sealed interface TcpProbeOutcome {
    data object Open : TcpProbeOutcome

    data object Closed : TcpProbeOutcome

    data class LocalNetworkDenied(
        val detail: String
    ) : TcpProbeOutcome
}

/**
 * Enumerates peer IPv4 addresses `.1..254` in the `/24` subnet of [localIpv4], excluding [localIpv4] itself.
 */
fun enumerateSubnetHosts(localIpv4: Inet4Address): List<String> {
    val bytes = localIpv4.address
    val prefix =
        "${bytes[0].toInt() and IPV4_BYTE_MASK}." +
            "${bytes[1].toInt() and IPV4_BYTE_MASK}." +
            "${bytes[2].toInt() and IPV4_BYTE_MASK}"
    val selfOctet = bytes[3].toInt() and IPV4_BYTE_MASK
    return (FIRST_HOST_OCTET..LAST_HOST_OCTET)
        .filter { octet -> octet != selfOctet }
        .map { octet -> "$prefix.$octet" }
}

internal suspend fun probeTcpPort(
    host: String,
    port: Int,
    socketFactory: SocketFactory,
    timeoutMs: Int,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO
): TcpProbeOutcome =
    withContext(ioDispatcher) {
        try {
            socketFactory.createSocket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                TcpProbeOutcome.Open
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: SecurityException) {
            TcpProbeOutcome.LocalNetworkDenied(ex.message ?: "Local network permission denied")
        } catch (ex: IOException) {
            if (isLocalNetworkPermissionError(ex)) {
                TcpProbeOutcome.LocalNetworkDenied(ex.message ?: "Local network permission denied")
            } else {
                TcpProbeOutcome.Closed
            }
        }
    }

internal suspend fun scanHosts(
    hosts: List<String>,
    port: Int,
    socketFactory: SocketFactory,
    maxConcurrency: Int = DEFAULT_SCAN_CONCURRENCY,
    connectTimeoutMs: Int = DEFAULT_SCAN_TIMEOUT_MS,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO
): DiscoveryResult {
    require(port != ADB_DEFAULT_PORT) { "Refusing to auto-probe ADB port $ADB_DEFAULT_PORT" }
    require(maxConcurrency > 0) { "maxConcurrency must be positive" }
    require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive" }

    val semaphore = Semaphore(maxConcurrency)
    val deniedDetail = AtomicReference<String?>(null)

    val found =
        coroutineScope {
            hosts
                .map { host ->
                    async(ioDispatcher) {
                        semaphore.withPermit {
                            val outcome = probeTcpPort(host, port, socketFactory, connectTimeoutMs, ioDispatcher)
                            when (outcome) {
                                TcpProbeOutcome.Open ->
                                    DiscoveredTv(
                                        name = host,
                                        host = host,
                                        port = port,
                                        source = DiscoverySource.SUBNET_SCAN
                                    )
                                TcpProbeOutcome.Closed -> null
                                is TcpProbeOutcome.LocalNetworkDenied -> {
                                    deniedDetail.compareAndSet(null, outcome.detail)
                                    null
                                }
                            }
                        }
                    }
                }.awaitAll()
                .filterNotNull()
        }

    return when {
        found.isNotEmpty() -> DiscoveryResult.Found(found)
        deniedDetail.get() != null -> DiscoveryResult.LocalNetworkDenied(deniedDetail.get().orEmpty())
        else -> DiscoveryResult.Empty
    }
}

/**
 * Three-tier Android TV discovery engine:
 * 1. Direct TCP probe to the cached/static IP (<200 ms).
 * 2. Bounded mDNS (`_androidtvremote2._tcp.`) scan with scoped `MulticastLock`.
 * 3. Explicit user-triggered `/24` TCP sweep (never auto-probing ADB port `5555`).
 */
class TvDiscoveryManager(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val appContext: Context = context.applicationContext
    private val nsdManager: NsdManager? = appContext.getSystemService(NsdManager::class.java)
    private val wifiManager: WifiManager? = appContext.getSystemService(WifiManager::class.java)

    /** Tier 1 fast TCP reachability probe against [host]:[port]. */
    suspend fun probeDirect(
        host: String,
        port: Int = REMOTE_CONTROL_PORT,
        socketFactory: SocketFactory,
        timeoutMs: Int = DEFAULT_DIRECT_TIMEOUT_MS,
        onLocalNetworkDenied: ((String) -> Unit)? = null
    ): Boolean =
        when (val outcome = probeTcpPort(host, port, socketFactory, timeoutMs, ioDispatcher)) {
            TcpProbeOutcome.Open -> true
            TcpProbeOutcome.Closed -> false
            is TcpProbeOutcome.LocalNetworkDenied -> {
                onLocalNetworkDenied?.invoke(outcome.detail)
                false
            }
        }

    /**
     * Tier 2 bounded mDNS scan. Acquires `WifiManager.MulticastLock` only during the scan window
     * and guarantees both lock release and discovery shutdown in `finally`.
     */
    suspend fun discoverViaMdns(timeoutMs: Long = DEFAULT_MDNS_TIMEOUT_MS): DiscoveryResult {
        val manager = nsdManager ?: return DiscoveryResult.Empty
        val discovered = ConcurrentHashMap<String, DiscoveredTv>()
        val deniedDetail = AtomicReference<String?>(null)
        val startFailedSignal = CompletableDeferred<Unit>()
        val activeCallbacks = CopyOnWriteArrayList<NsdManager.ServiceInfoCallback>()
        val legacyQueue = Channel<NsdServiceInfo>(capacity = Channel.UNLIMITED)
        val resolveMutex = Mutex()
        val stopped = AtomicBoolean(false)
        val multicastLock = acquireMulticastLock(deniedDetail)
        var discoveryListener: NsdManager.DiscoveryListener? = null

        return try {
            if (deniedDetail.get() != null) {
                DiscoveryResult.LocalNetworkDenied(deniedDetail.get().orEmpty())
            } else {
                coroutineScope {
                    val legacyWorker =
                        launch(ioDispatcher) {
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                for (serviceInfo in legacyQueue) {
                                    resolveLegacyService(manager, serviceInfo, resolveMutex, discovered, deniedDetail)
                                }
                            }
                        }
                    val listener =
                        createDiscoveryListener(
                            manager = manager,
                            activeCallbacks = activeCallbacks,
                            legacyQueue = legacyQueue,
                            discovered = discovered,
                            deniedDetail = deniedDetail,
                            startFailedSignal = startFailedSignal,
                            stopped = stopped
                        )
                    discoveryListener = listener
                    startDiscoverySafely(manager, listener, deniedDetail)
                    if (deniedDetail.get() == null) {
                        withTimeoutOrNull(timeoutMs) { startFailedSignal.await() }
                    }
                    legacyQueue.close()
                    legacyWorker.cancel()
                }
                toDiscoveryResult(discovered, deniedDetail.get())
            }
        } finally {
            stopped.set(true)
            legacyQueue.close()
            cleanupMdnsResources(manager, discoveryListener, activeCallbacks, multicastLock)
        }
    }

    /**
     * Tier 3 explicit user-triggered `/24` sweep for [port]. Never probes ADB port `5555`.
     */
    suspend fun scanSubnetExplicitly(
        localIpv4: Inet4Address,
        socketFactory: SocketFactory,
        port: Int = REMOTE_CONTROL_PORT,
        maxConcurrency: Int = DEFAULT_SCAN_CONCURRENCY,
        connectTimeoutMs: Int = DEFAULT_SCAN_TIMEOUT_MS
    ): DiscoveryResult {
        require(port != ADB_DEFAULT_PORT) { "Refusing to auto-probe ADB port $ADB_DEFAULT_PORT" }
        val hosts = enumerateSubnetHosts(localIpv4)
        return scanHosts(
            hosts = hosts,
            port = port,
            socketFactory = socketFactory,
            maxConcurrency = maxConcurrency,
            connectTimeoutMs = connectTimeoutMs,
            ioDispatcher = ioDispatcher
        )
    }

    private fun acquireMulticastLock(deniedDetail: AtomicReference<String?>): WifiManager.MulticastLock? =
        try {
            wifiManager?.createMulticastLock(MULTICAST_LOCK_TAG)?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (ex: SecurityException) {
            deniedDetail.compareAndSet(null, ex.message ?: "Multicast permission denied")
            null
        }

    private fun startDiscoverySafely(
        manager: NsdManager,
        listener: NsdManager.DiscoveryListener,
        deniedDetail: AtomicReference<String?>
    ) {
        try {
            manager.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (ex: SecurityException) {
            deniedDetail.compareAndSet(null, ex.message ?: "NSD discovery permission denied")
        } catch (ex: IllegalArgumentException) {
            deniedDetail.compareAndSet(null, ex.message ?: "NSD discovery unavailable")
        }
    }

    private fun createDiscoveryListener(
        manager: NsdManager,
        activeCallbacks: CopyOnWriteArrayList<NsdManager.ServiceInfoCallback>,
        legacyQueue: Channel<NsdServiceInfo>,
        discovered: ConcurrentHashMap<String, DiscoveredTv>,
        deniedDetail: AtomicReference<String?>,
        startFailedSignal: CompletableDeferred<Unit>,
        stopped: AtomicBoolean
    ): NsdManager.DiscoveryListener =
        object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(
                serviceType: String,
                errorCode: Int
            ) {
                startFailedSignal.complete(Unit)
            }

            override fun onStopDiscoveryFailed(
                serviceType: String,
                errorCode: Int
            ) = Unit

            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (stopped.get()) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    registerApi34ServiceCallback(
                        manager,
                        serviceInfo,
                        activeCallbacks,
                        discovered,
                        deniedDetail,
                        stopped
                    )
                } else {
                    legacyQueue.trySend(serviceInfo)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
        }

    private fun registerApi34ServiceCallback(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        activeCallbacks: CopyOnWriteArrayList<NsdManager.ServiceInfoCallback>,
        discovered: ConcurrentHashMap<String, DiscoveredTv>,
        deniedDetail: AtomicReference<String?>,
        stopped: AtomicBoolean
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || stopped.get()) return
        val callback =
            object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit

                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    recordDiscoveredService(updated, discovered)
                }

                override fun onServiceLost() = Unit

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
        try {
            activeCallbacks.add(callback)
            manager.registerServiceInfoCallback(serviceInfo, ioDispatcher.asExecutor(), callback)
            if (stopped.get() && activeCallbacks.remove(callback)) {
                unregisterCallbackApi34Safely(manager, callback)
            }
        } catch (ex: SecurityException) {
            activeCallbacks.remove(callback)
            deniedDetail.compareAndSet(null, ex.message ?: "NSD callback permission denied")
        } catch (ignored: IllegalArgumentException) {
            activeCallbacks.remove(callback)
        }
    }

    private suspend fun resolveLegacyService(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        resolveMutex: Mutex,
        discovered: ConcurrentHashMap<String, DiscoveredTv>,
        deniedDetail: AtomicReference<String?>
    ) {
        resolveMutex.withLock {
            withTimeoutOrNull(LEGACY_RESOLVE_TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
                    val completed = AtomicBoolean(false)
                    val resolveListener =
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(
                                info: NsdServiceInfo,
                                errorCode: Int
                            ) {
                                if (completed.compareAndSet(false, true)) {
                                    continuation.resume(Unit)
                                }
                            }

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                recordDiscoveredService(info, discovered)
                                if (completed.compareAndSet(false, true)) {
                                    continuation.resume(Unit)
                                }
                            }
                        }
                    try {
                        @Suppress("DEPRECATION")
                        manager.resolveService(serviceInfo, resolveListener)
                    } catch (ex: SecurityException) {
                        deniedDetail.compareAndSet(null, ex.message ?: "NSD resolve permission denied")
                        if (completed.compareAndSet(false, true)) {
                            continuation.resume(Unit)
                        }
                    } catch (ignored: IllegalArgumentException) {
                        if (completed.compareAndSet(false, true)) {
                            continuation.resume(Unit)
                        }
                    }
                }
            }
        }
    }

    private fun recordDiscoveredService(
        info: NsdServiceInfo,
        discovered: ConcurrentHashMap<String, DiscoveredTv>
    ) {
        val hostAddress = extractPreferredHostAddress(info) ?: return
        val host = hostAddress.hostAddress ?: return
        val port = info.port.takeIf { it > 0 } ?: REMOTE_CONTROL_PORT
        val name = info.serviceName?.takeIf { it.isNotBlank() } ?: host
        discovered["$host:$port"] =
            DiscoveredTv(
                name = name,
                host = host,
                port = port,
                source = DiscoverySource.MDNS
            )
    }

    private fun extractPreferredHostAddress(info: NsdServiceInfo): InetAddress? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val addresses = info.hostAddresses
            addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
        } else {
            @Suppress("DEPRECATION")
            info.host
        }

    private fun unregisterCallbackApi34Safely(
        manager: NsdManager,
        callback: NsdManager.ServiceInfoCallback
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        try {
            manager.unregisterServiceInfoCallback(callback)
        } catch (ignored: IllegalArgumentException) {
            // Callback was already unregistered.
        } catch (ignored: SecurityException) {
            // Permission revoked during teardown.
        }
    }

    private fun cleanupMdnsResources(
        manager: NsdManager,
        listener: NsdManager.DiscoveryListener?,
        activeCallbacks: CopyOnWriteArrayList<NsdManager.ServiceInfoCallback>,
        multicastLock: WifiManager.MulticastLock?
    ) {
        try {
            activeCallbacks.forEach { callback ->
                unregisterCallbackApi34Safely(manager, callback)
            }
            activeCallbacks.clear()
            if (listener != null) {
                try {
                    manager.stopServiceDiscovery(listener)
                } catch (ignored: IllegalArgumentException) {
                    // Listener was already stopped or never started.
                } catch (ignored: SecurityException) {
                    // Permission revoked during teardown.
                }
            }
        } finally {
            try {
                if (multicastLock?.isHeld == true) {
                    multicastLock.release()
                }
            } catch (ignored: IllegalStateException) {
                // Lock already released by system during shutdown.
            }
        }
    }

    private fun toDiscoveryResult(
        discovered: ConcurrentHashMap<String, DiscoveredTv>,
        deniedDetail: String?
    ): DiscoveryResult =
        when {
            discovered.isNotEmpty() -> DiscoveryResult.Found(discovered.values.sortedBy { it.host })
            deniedDetail != null -> DiscoveryResult.LocalNetworkDenied(deniedDetail)
            else -> DiscoveryResult.Empty
        }
}
