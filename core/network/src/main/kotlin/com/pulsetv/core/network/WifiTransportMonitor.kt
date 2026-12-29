package com.pulsetv.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.shareIn
import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import javax.net.SocketFactory

/**
 * Debounces bursts of rapid Wi-Fi roaming callbacks (such as 2.4 GHz to 5 GHz handoffs)
 * so callers reconnect once after the network settles.
 */
class RoamingEventCoalescer(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS
) {
    private val rawEvents =
        MutableSharedFlow<RoamingEvent>(
            extraBufferCapacity = EVENT_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )

    /** Debounced stream emitting only the latest [RoamingEvent] after [debounceMs] of quiet time. */
    @OptIn(FlowPreview::class)
    val events: Flow<RoamingEvent> = rawEvents.debounce(debounceMs)

    /** Submits a new raw roaming event into the debounce window. */
    fun submit(event: RoamingEvent) {
        rawEvents.tryEmit(event)
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 250L
        private const val EVENT_BUFFER_CAPACITY: Int = 64
    }
}

/**
 * Computes the directed IPv4 subnet broadcast address for [address] and [prefixLength].
 * Returns `null` for prefix lengths outside `1..30` where a directed subnet broadcast does not apply.
 */
internal fun computeSubnetBroadcast(
    address: Inet4Address,
    prefixLength: Int
): Inet4Address? {
    if (prefixLength !in MIN_BROADCAST_PREFIX_LENGTH..MAX_BROADCAST_PREFIX_LENGTH) return null
    val ipInt = ByteBuffer.wrap(address.address).int
    val mask = -1 shl (IPV4_BITS - prefixLength)
    val broadcastInt = ipInt or mask.inv()
    val bytes = ByteBuffer.allocate(IPV4_BYTES).putInt(broadcastInt).array()
    return InetAddress.getByAddress(bytes) as Inet4Address
}

private const val MIN_BROADCAST_PREFIX_LENGTH: Int = 1
private const val MAX_BROADCAST_PREFIX_LENGTH: Int = 30
private const val IPV4_BITS: Int = 32
private const val IPV4_BYTES: Int = 4

/**
 * Monitors Wi-Fi, VPN, and cellular transports and exposes explicit Wi-Fi [SocketFactory] binding
 * plus debounced [RoamingEvent] notifications.
 */
class WifiTransportMonitor(
    context: Context,
    scope: CoroutineScope,
    private val clockMs: () -> Long = System::currentTimeMillis,
    debounceMs: Long = RoamingEventCoalescer.DEFAULT_DEBOUNCE_MS
) : Closeable {
    private val appContext: Context = context.applicationContext
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(ConnectivityManager::class.java)
    private val monitorScope =
        CoroutineScope(
            scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job])
        )
    private val coalescer = RoamingEventCoalescer(debounceMs)
    private val lock = Any()

    private val wifiNetworks = LinkedHashMap<Long, WifiSnapshot>()
    private val vpnNetworks = LinkedHashMap<Long, Network>()
    private val cellularNetworks = LinkedHashSet<Long>()
    private var localNetworkRestrictedDetail: String? = null
    private var registeredCallbacks = mutableListOf<ConnectivityManager.NetworkCallback>()
    private var isMonitoring: Boolean = false
    private var closed: Boolean = false

    private val _routeState = MutableStateFlow<NetworkRouteState>(NetworkRouteState.Offline)

    /** Observable current transport state. */
    val routeState: StateFlow<NetworkRouteState> = _routeState.asStateFlow()

    /** Debounced roaming events triggered by Wi-Fi, link-property, VPN, or permission changes. */
    val roamingEvents: SharedFlow<RoamingEvent> =
        coalescer.events.shareIn(
            scope = monitorScope,
            started = SharingStarted.Eagerly,
            replay = 0
        )

    init {
        resumeMonitoring()
    }

    /** Returns `true` when background [ConnectivityManager.NetworkCallback] listeners are currently registered. */
    fun isMonitoringActive(): Boolean = synchronized(lock) { isMonitoring && !closed }

    /**
     * Suspends background [ConnectivityManager.NetworkCallback] listeners when both UI and warm sockets
     * are idle so background Wi-Fi/cellular roaming never wakes the cached app process.
     */
    fun suspendMonitoring() {
        val callbacksToRemove: List<ConnectivityManager.NetworkCallback>
        synchronized(lock) {
            if (closed || !isMonitoring) return
            isMonitoring = false
            callbacksToRemove = registeredCallbacks.toList()
            registeredCallbacks.clear()
        }
        val cm = connectivityManager ?: return
        callbacksToRemove.forEach { callback ->
            unregisterCallbackSafely(cm, callback)
        }
    }

    /**
     * Synchronously refreshes active transport state (`<0.5 ms`) and re-registers network callbacks
     * if they were previously suspended during background idle.
     */
    fun resumeMonitoring() {
        val shouldRegister =
            synchronized(lock) {
                if (closed || isMonitoring) {
                    false
                } else {
                    isMonitoring = true
                    wifiNetworks.clear()
                    vpnNetworks.clear()
                    cellularNetworks.clear()
                    true
                }
            }
        if (shouldRegister) {
            seedInitialNetworkState()
            registerCallbacks()
        }
    }

    /** Records an OS local-network permission denial and surfaces [NetworkRouteState.LocalNetworkRestricted]. */
    fun reportLocalNetworkDenied(detail: String) {
        val sanitized = detail.ifBlank { "Local network permission denied" }
        synchronized(lock) {
            if (closed) return
            localNetworkRestrictedDetail = sanitized
            emitStateLocked(reason = "local_network_denied", forceEmit = true)
        }
    }

    /** Clears a previously recorded local-network denial and recomputes the active transport state. */
    fun clearLocalNetworkRestriction() {
        synchronized(lock) {
            if (closed || localNetworkRestrictedDetail == null) return
            localNetworkRestrictedDetail = null
            emitStateLocked(reason = "local_network_restriction_cleared", forceEmit = true)
        }
    }

    /**
     * Selects the [SocketFactory] for TV traffic:
     * - Active Wi-Fi `Network.socketFactory` when Wi-Fi is available.
     * - System default [SocketFactory.getDefault] when [allowVpnCustomRoute] is enabled on VPN or cellular.
     * - `null` when offline, local-network restricted, or cellular-only without [allowVpnCustomRoute].
     */
    fun selectSocketFactory(allowVpnCustomRoute: Boolean): SocketFactory? {
        if (!isMonitoringActive()) {
            seedInitialNetworkState()
        }
        return when (val state = _routeState.value) {
            is NetworkRouteState.WifiAvailable -> state.socketFactory
            is NetworkRouteState.VpnOrCustomAvailable ->
                if (allowVpnCustomRoute) SocketFactory.getDefault() else null
            NetworkRouteState.CellularOnly ->
                if (allowVpnCustomRoute) SocketFactory.getDefault() else null
            NetworkRouteState.Offline -> null
            is NetworkRouteState.LocalNetworkRestricted -> null
        }
    }

    /**
     * Explicitly binds a UDP [DatagramSocket] (such as Wake-on-LAN) to the active Wi-Fi [Network]
     * so magic packets never egress over cellular data when Android scores 5G higher than weak Wi-Fi.
     */
    @Throws(IOException::class)
    fun bindDatagramSocket(socket: DatagramSocket) {
        if (!isMonitoringActive()) {
            seedInitialNetworkState()
        }
        val wifiNetwork =
            synchronized(lock) {
                if (closed) null else wifiNetworks.values.lastOrNull()?.network
            }
        wifiNetwork?.bindSocket(socket)
    }

    /** Unregisters all [ConnectivityManager.NetworkCallback] instances and cancels internal monitoring jobs. */
    override fun close() {
        val callbacksToRemove: List<ConnectivityManager.NetworkCallback>
        synchronized(lock) {
            if (closed) return
            closed = true
            isMonitoring = false
            callbacksToRemove = registeredCallbacks.toList()
            registeredCallbacks.clear()
        }
        val cm = connectivityManager
        if (cm != null) {
            callbacksToRemove.forEach { callback ->
                unregisterCallbackSafely(cm, callback)
            }
        }
        monitorScope.cancel()
    }

    private fun seedInitialNetworkState() {
        val cm = connectivityManager ?: return
        try {
            val active = cm.activeNetwork
            val caps = active?.let(cm::getNetworkCapabilities)
            val linkProps = active?.let { readLinkPropertiesSafely(cm, it) }
            synchronized(lock) {
                if (closed) return
                wifiNetworks.clear()
                vpnNetworks.clear()
                cellularNetworks.clear()
                if (active != null && caps != null) {
                    when {
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                            wifiNetworks[active.networkHandle] = buildWifiSnapshot(active, linkProps)
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ->
                            vpnNetworks[active.networkHandle] = active
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                            cellularNetworks.add(active.networkHandle)
                    }
                }
                _routeState.value = computeCurrentStateLocked()
            }
        } catch (ex: SecurityException) {
            reportLocalNetworkDenied("Initial network state denied: ${ex.javaClass.simpleName}")
        }
    }

    private fun registerCallbacks() {
        val cm = connectivityManager ?: return
        val wifiRequest =
            NetworkRequest
                .Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
        val vpnRequest =
            NetworkRequest
                .Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
        val cellularRequest =
            NetworkRequest
                .Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .build()

        val wifiCallback = createWifiCallback(cm)
        val vpnCallback = createVpnCallback()
        val cellularCallback = createCellularCallback()

        registerSingleCallback(cm, wifiRequest, wifiCallback)
        registerSingleCallback(cm, vpnRequest, vpnCallback)
        registerSingleCallback(cm, cellularRequest, cellularCallback)
    }

    private fun registerSingleCallback(
        cm: ConnectivityManager,
        request: NetworkRequest,
        callback: ConnectivityManager.NetworkCallback
    ) {
        try {
            cm.registerNetworkCallback(request, callback)
            synchronized(lock) {
                registeredCallbacks.add(callback)
            }
        } catch (ex: SecurityException) {
            reportLocalNetworkDenied("NetworkCallback denied: ${ex.javaClass.simpleName}")
        } catch (ex: IllegalArgumentException) {
            reportLocalNetworkDenied("NetworkCallback unavailable: ${ex.javaClass.simpleName}")
        }
    }

    private fun createWifiCallback(cm: ConnectivityManager): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val linkProps = readLinkPropertiesSafely(cm, network)
                val snapshot = buildWifiSnapshot(network, linkProps)
                synchronized(lock) {
                    if (closed || !isMonitoring) return
                    wifiNetworks[network.networkHandle] = snapshot
                    emitStateLocked(reason = "wifi_available")
                }
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties
            ) {
                val updated = buildWifiSnapshot(network, linkProperties)
                synchronized(lock) {
                    if (closed || !isMonitoring) return
                    val previous = wifiNetworks[network.networkHandle]
                    wifiNetworks[network.networkHandle] = updated
                    val topologyChanged =
                        previous == null ||
                            previous.localIpv4 != updated.localIpv4 ||
                            previous.subnetBroadcast != updated.subnetBroadcast
                    if (topologyChanged) {
                        emitStateLocked(reason = "wifi_link_properties_changed", forceEmit = true)
                    }
                }
            }

            override fun onLost(network: Network) {
                synchronized(lock) {
                    if (closed || !isMonitoring) return
                    wifiNetworks.remove(network.networkHandle)
                    emitStateLocked(reason = "wifi_lost")
                }
            }
        }

    private fun createVpnCallback(): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(lock) {
                    if (closed || !isMonitoring) return
                    vpnNetworks[network.networkHandle] = network
                    emitStateLocked(reason = "vpn_available")
                }
            }

            override fun onLost(network: Network) {
                synchronized(lock) {
                    if (closed || !isMonitoring) return
                    vpnNetworks.remove(network.networkHandle)
                    emitStateLocked(reason = "vpn_lost")
                }
            }
        }

    private fun createCellularCallback(): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(lock) {
                    if (closed || !isMonitoring) return
                    cellularNetworks.add(network.networkHandle)
                    emitStateLocked(reason = "cellular_available")
                }
            }

            override fun onLost(network: Network) {
                synchronized(lock) {
                    if (closed || !isMonitoring) return
                    cellularNetworks.remove(network.networkHandle)
                    emitStateLocked(reason = "cellular_lost")
                }
            }
        }

    private fun emitStateLocked(
        reason: String,
        forceEmit: Boolean = false
    ) {
        val next = computeCurrentStateLocked()
        val previous = _routeState.value
        _routeState.value = next
        if (forceEmit || next != previous) {
            coalescer.submit(RoamingEvent(reason = reason, route = next, timestampMs = clockMs()))
        }
    }

    private fun computeCurrentStateLocked(): NetworkRouteState {
        localNetworkRestrictedDetail?.let { detail ->
            return NetworkRouteState.LocalNetworkRestricted(detail)
        }
        val activeWifi = wifiNetworks.values.lastOrNull()
        if (activeWifi != null) {
            return NetworkRouteState.WifiAvailable(
                networkId = activeWifi.network.networkHandle,
                socketFactory = activeWifi.network.socketFactory,
                localIpv4 = activeWifi.localIpv4,
                subnetBroadcast = activeWifi.subnetBroadcast
            )
        }
        val activeVpn = vpnNetworks.entries.lastOrNull()
        if (activeVpn != null) {
            return NetworkRouteState.VpnOrCustomAvailable(
                networkId = activeVpn.key,
                socketFactory = activeVpn.value.socketFactory
            )
        }
        return if (cellularNetworks.isNotEmpty()) {
            NetworkRouteState.CellularOnly
        } else {
            NetworkRouteState.Offline
        }
    }

    private fun buildWifiSnapshot(
        network: Network,
        linkProperties: LinkProperties?
    ): WifiSnapshot {
        val ipv4Link =
            linkProperties
                ?.linkAddresses
                ?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
                ?: return WifiSnapshot(network = network, localIpv4 = null, subnetBroadcast = null)
        val localIpv4 = ipv4Link.address as Inet4Address
        val broadcast = computeSubnetBroadcast(localIpv4, ipv4Link.prefixLength)
        return WifiSnapshot(
            network = network,
            localIpv4 = localIpv4,
            subnetBroadcast = broadcast
        )
    }

    private fun readLinkPropertiesSafely(
        cm: ConnectivityManager,
        network: Network
    ): LinkProperties? =
        try {
            cm.getLinkProperties(network)
        } catch (ignored: SecurityException) {
            null
        }

    private fun unregisterCallbackSafely(
        cm: ConnectivityManager,
        callback: ConnectivityManager.NetworkCallback
    ) {
        try {
            cm.unregisterNetworkCallback(callback)
        } catch (ignored: IllegalArgumentException) {
            // Callback was already unregistered or never registered.
        }
    }

    private data class WifiSnapshot(
        val network: Network,
        val localIpv4: Inet4Address?,
        val subnetBroadcast: Inet4Address?
    )
}
