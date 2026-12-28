package com.pulsetv.app.coordinator

import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.network.DiscoveryResult
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.network.TvDiscoveryManager
import com.pulsetv.core.network.WifiTransportMonitor
import com.pulsetv.core.network.isLocalNetworkPermissionError
import com.pulsetv.core.protocol.ClientIdentity
import com.pulsetv.core.protocol.DEFAULT_PAIRING_PORT
import com.pulsetv.core.protocol.DEFAULT_REMOTE_PORT
import com.pulsetv.core.protocol.PairingResult
import com.pulsetv.core.protocol.PairingStartResult
import com.pulsetv.core.protocol.TvPairingSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Handles bounded mDNS and explicit user-triggered `/24` TV discovery scans. */
internal class DiscoveryController(
    private val discoveryManager: TvDiscoveryManager,
    private val wifiTransportMonitor: WifiTransportMonitor,
    private val scope: CoroutineScope,
    private val onStateChange: (DiscoveryUiState) -> Unit
) {
    private val discoveryJob = AtomicReference<Job?>(null)

    fun start(explicitSubnetScan: Boolean) {
        val nextJob =
            scope.launch {
                val result =
                    if (explicitSubnetScan) {
                        performExplicitSubnetScan() ?: return@launch
                    } else {
                        onStateChange(DiscoveryUiState.Scanning(isSubnetScan = false))
                        discoveryManager.discoverViaMdns()
                    }
                applyResult(result, explicitSubnetScan)
            }
        discoveryJob.getAndSet(nextJob)?.cancel()
    }

    private suspend fun performExplicitSubnetScan(): DiscoveryResult? {
        val route = wifiTransportMonitor.routeState.value
        if (route is NetworkRouteState.LocalNetworkRestricted) {
            onStateChange(
                DiscoveryUiState.Error(
                    message = "Local network permission denied. Allow Nearby devices in App Info.",
                    isLocalNetworkDenied = true
                )
            )
            return null
        }
        val localIpv4 = (route as? NetworkRouteState.WifiAvailable)?.localIpv4
        if (localIpv4 == null) {
            onStateChange(DiscoveryUiState.Error("Connect to Wi-Fi with an IPv4 address to scan your /24 subnet."))
            return null
        }
        onStateChange(DiscoveryUiState.Scanning(isSubnetScan = true))
        return discoveryManager.scanSubnetExplicitly(
            localIpv4 = localIpv4,
            socketFactory = route.socketFactory,
            port = DEFAULT_REMOTE_PORT
        )
    }

    private fun applyResult(
        result: DiscoveryResult,
        isSubnetScan: Boolean
    ) {
        when (result) {
            is DiscoveryResult.Found -> onStateChange(DiscoveryUiState.Results(result.devices, isSubnetScan))
            is DiscoveryResult.LocalNetworkDenied -> {
                wifiTransportMonitor.reportLocalNetworkDenied(result.detail)
                onStateChange(
                    DiscoveryUiState.Error(
                        message = "Local network permission denied. Allow Nearby devices in App Info.",
                        isLocalNetworkDenied = true
                    )
                )
            }
            DiscoveryResult.Empty -> {
                val msg =
                    if (isSubnetScan) {
                        "No Android TV found on your Wi-Fi /24 subnet."
                    } else {
                        "No TV discovered via mDNS. Enter the TV IP manually or run subnet recovery."
                    }
                onStateChange(DiscoveryUiState.Error(msg))
            }
        }
    }
}

/** Manages interactive Pairing v2 sessions, retryable PIN verification, and clean teardown. */
internal class PairingController(
    private val wifiTransportMonitor: WifiTransportMonitor,
    private val scope: CoroutineScope,
    private val allowVpnProvider: () -> Boolean,
    private val clientIdentityProvider: suspend () -> ClientIdentity?,
    private val currentState: () -> PairingUiState,
    private val onStateChange: (PairingUiState) -> Unit,
    private val onPaired: suspend (PairedTvProfile) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val mutex = Mutex()
    private val pairingJob = AtomicReference<Job?>(null)
    private val inFlightSession = AtomicReference<TvPairingSession?>(null)
    private val cancelEpoch = AtomicLong(0L)
    private var activeSession: TvPairingSession? = null
    private var pendingMeta: PendingMeta? = null

    fun startPairing(
        host: String,
        displayName: String,
        macAddress: String?
    ) {
        val cleanHost = host.trim()
        val cleanName = displayName.trim().ifEmpty { cleanHost }
        val cleanMac = macAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanHost.isEmpty()) {
            onStateChange(PairingUiState.Failed("Enter a valid TV IP or hostname."))
            return
        }
        val requestEpoch = cancelEpoch.incrementAndGet()
        val staleInFlight = inFlightSession.getAndSet(null)
        if (staleInFlight != null) {
            scope.launch(ioDispatcher + NonCancellable) { staleInFlight.close() }
        }
        val nextJob =
            scope.launch(ioDispatcher) {
                mutex.withLock {
                    if (cancelEpoch.get() != requestEpoch) return@withLock
                    runStartLocked(cleanHost, cleanName, cleanMac, requestEpoch)
                }
            }
        pairingJob.getAndSet(nextJob)?.cancel()
    }

    suspend fun submitPin(pin: String) {
        val normalized = pin.trim()
        mutex.withLock {
            val session = activeSession
            val meta = pendingMeta
            val current = currentState()
            if (session == null || meta == null || current !is PairingUiState.AwaitingPin) {
                onStateChange(PairingUiState.Failed("Start pairing before entering a PIN."))
                return
            }
            onStateChange(current.copy(isSubmitting = true, pinError = null))
            val result =
                try {
                    session.submitPin(normalized)
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: GeneralSecurityException) {
                    PairingResult.Failed("Certificate verification failed (${ex.javaClass.simpleName}).", ex)
                } catch (ex: IllegalStateException) {
                    PairingResult.Failed("Pairing session error (${ex.javaClass.simpleName}).", ex)
                }
            handlePinResult(result, meta, current)
        }
    }

    fun cancelPairing() {
        cancelEpoch.incrementAndGet()
        val staleInFlight = inFlightSession.getAndSet(null)
        if (staleInFlight != null) {
            scope.launch(ioDispatcher + NonCancellable) { staleInFlight.close() }
        }
        pairingJob.getAndSet(null)?.cancel()
        onStateChange(PairingUiState.Idle)
        scope.launch(ioDispatcher + NonCancellable) {
            mutex.withLock {
                closeLocked()
            }
        }
    }

    private suspend fun runStartLocked(
        host: String,
        displayName: String,
        macAddress: String?,
        requestEpoch: Long
    ) {
        closeLocked()
        val socketFactory = wifiTransportMonitor.selectSocketFactory(allowVpnProvider())
        if (socketFactory == null) {
            onStateChange(
                PairingUiState.Failed("Connect to Wi-Fi (or enable VPN routing in Settings) to pair.", host)
            )
            return
        }
        val identity = resolveClientIdentity(host) ?: return
        if (cancelEpoch.get() != requestEpoch) return
        onStateChange(PairingUiState.Connecting(host, displayName))
        val session =
            TvPairingSession(
                host = host,
                port = DEFAULT_PAIRING_PORT,
                clientName = "PulseTV",
                clientIdentity = identity,
                socketFactory = socketFactory
            )
        inFlightSession.set(session)
        val start =
            try {
                session.startPairing()
            } finally {
                inFlightSession.compareAndSet(session, null)
            }
        if (cancelEpoch.get() != requestEpoch) {
            session.close()
            return
        }
        when (start) {
            is PairingStartResult.AwaitingPin -> {
                activeSession = session
                pendingMeta = PendingMeta(host, displayName.ifBlank { start.serverName }, macAddress)
                onStateChange(PairingUiState.AwaitingPin(host, start.serverName.ifBlank { displayName }))
            }
            is PairingStartResult.Failed -> {
                session.close()
                if (start.cause?.let(::isLocalNetworkPermissionError) == true) {
                    wifiTransportMonitor.reportLocalNetworkDenied("Pairing local network access denied")
                }
                onStateChange(PairingUiState.Failed(start.reason, host))
            }
        }
    }

    private suspend fun handlePinResult(
        result: PairingResult,
        meta: PendingMeta,
        current: PairingUiState.AwaitingPin
    ) {
        when (result) {
            is PairingResult.Paired -> {
                closeLocked()
                val profile =
                    PairedTvProfile(
                        id = "tv-${result.serverPin.certSha256Hex.take(12)}",
                        displayName = meta.displayName.ifBlank { result.serverName },
                        cachedIp = meta.host,
                        staticIpOverride = null,
                        macAddress = meta.macAddress,
                        pinnedCertSha256Hex = result.serverPin.certSha256Hex,
                        pinnedSpkiSha256Hex = result.serverPin.spkiSha256Hex,
                        lastConnectedEpochMs = System.currentTimeMillis()
                    )
                onPaired(profile)
            }
            is PairingResult.InvalidPinFormat ->
                onStateChange(current.copy(pinError = result.message, isSubmitting = false))
            is PairingResult.InvalidPinChecksum ->
                onStateChange(current.copy(pinError = result.message, isSubmitting = false))
            is PairingResult.RejectedByTv -> {
                closeLocked()
                onStateChange(
                    PairingUiState.Failed(
                        "TV rejected pairing (status ${result.statusCode}). Try starting again.",
                        meta.host
                    )
                )
            }
            is PairingResult.Failed -> {
                closeLocked()
                onStateChange(PairingUiState.Failed(result.reason, meta.host))
            }
        }
    }

    private suspend fun resolveClientIdentity(host: String): ClientIdentity? =
        try {
            val identity = clientIdentityProvider()
            if (identity == null) {
                onStateChange(PairingUiState.Failed("Security keystore reset required before pairing.", host))
            }
            identity
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: GeneralSecurityException) {
            onStateChange(
                PairingUiState.Failed("Failed to load client certificate (${ex.javaClass.simpleName}).", host)
            )
            null
        } catch (ex: IllegalStateException) {
            onStateChange(
                PairingUiState.Failed("Failed to load client identity (${ex.javaClass.simpleName}).", host)
            )
            null
        }

    private fun closeLocked() {
        val old = activeSession
        activeSession = null
        pendingMeta = null
        old?.close()
    }

    private data class PendingMeta(
        val host: String,
        val displayName: String,
        val macAddress: String?
    )
}
