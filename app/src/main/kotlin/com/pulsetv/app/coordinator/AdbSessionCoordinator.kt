package com.pulsetv.app.coordinator

import com.pulsetv.core.adb.AdbConnectResult
import com.pulsetv.core.adb.AdbIdentity
import com.pulsetv.core.adb.AdbIdentityGenerator
import com.pulsetv.core.adb.AdbTvClient
import com.pulsetv.core.adb.DEFAULT_ADB_PORT
import com.pulsetv.core.data.IdentityVaultRepository
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.data.StoredAdbIdentity
import com.pulsetv.core.data.UserPreferences
import com.pulsetv.core.data.VaultHealthState
import com.pulsetv.core.network.WifiTransportMonitor
import com.pulsetv.core.network.isLocalNetworkPermissionError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

/**
 * Manages the strictly opt-in ADB-over-TCP client on port 5555.
 *
 * Connections are NEVER probed automatically and are strictly gated on both
 * [UserPreferences.enableAdbControls] and [UserPreferences.adbWarningAccepted].
 */
class AdbSessionCoordinator(
    private val identityVaultRepository: IdentityVaultRepository,
    private val wifiTransportMonitor: WifiTransportMonitor,
    private val vaultHealthProvider: () -> VaultHealthState,
    private val onEvent: (String) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : Closeable {
    private val mutex = Mutex()
    private val clientLock = Any()
    private val generation = AtomicLong(0L)
    private var activeClient: AdbTvClient? = null
    private var inFlightClient: AdbTvClient? = null
    private var activeHost: String? = null

    private val _state = MutableStateFlow(AdbUiState())
    val state: StateFlow<AdbUiState> = _state.asStateFlow()

    /** Executes an allowlisted [AdbAction] only when opt-in controls and warning gate are enabled. */
    suspend fun perform(
        action: AdbAction,
        profile: PairedTvProfile?,
        preferences: UserPreferences
    ) = withContext(ioDispatcher) {
        if (!preferences.enableAdbControls || !preferences.adbWarningAccepted) {
            onEvent("Enable ADB Controls and accept the security warning in Settings first.")
            return@withContext
        }
        val host = profile?.preferredHost?.takeIf { it.isNotBlank() }
        if (host == null) {
            onEvent("Pair a TV before using ADB controls.")
            return@withContext
        }
        val requestGen = generation.get()
        mutex.withLock {
            if (generation.get() != requestGen) return@withLock
            _state.update { it.copy(isBusy = true, statusMessage = null) }
            try {
                val client = ensureConnectedLocked(host, preferences.allowVpnCustomRoute, requestGen) ?: return@withLock
                executeActionLocked(client, action)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: IllegalArgumentException) {
                handleAdbError("Invalid ADB parameter: ${ex.message ?: "rejected"}")
            } catch (ex: SecurityException) {
                val detail = "ADB local network access denied (${ex.javaClass.simpleName})"
                wifiTransportMonitor.reportLocalNetworkDenied(detail)
                handleAdbError("Local network permission denied for ADB.")
            } catch (ex: IOException) {
                if (isLocalNetworkPermissionError(ex)) {
                    wifiTransportMonitor.reportLocalNetworkDenied("ADB local network access denied")
                    handleAdbError("Local network permission denied for ADB.")
                } else {
                    closeClientLocked()
                    handleAdbError("ADB connection interrupted. Tap Refresh to reconnect.")
                }
            } finally {
                _state.update { it.copy(isBusy = false) }
            }
        }
    }

    /** Clears active ADB client and UI snapshot (called when ADB toggle is turned off or TV is reset). */
    fun resetAndClose() {
        generation.incrementAndGet()
        val old: AdbTvClient?
        val pending: AdbTvClient?
        synchronized(clientLock) {
            old = activeClient
            pending = inFlightClient
            activeClient = null
            inFlightClient = null
            activeHost = null
        }
        _state.value = AdbUiState()
        if (old != null || pending != null) {
            scope.launch(ioDispatcher + NonCancellable) {
                old?.close()
                if (pending !== old) {
                    pending?.close()
                }
            }
        }
    }

    override fun close() {
        resetAndClose()
    }

    private suspend fun ensureConnectedLocked(
        host: String,
        allowVpnCustomRoute: Boolean,
        requestGen: Long
    ): AdbTvClient? {
        val existing =
            synchronized(clientLock) {
                activeClient?.takeIf { activeHost == host }
            }
        if (existing != null && _state.value.connectionState is AdbConnectionState.Connected) {
            return existing
        }
        val socketFactory = wifiTransportMonitor.selectSocketFactory(allowVpnCustomRoute)
        val identity = if (socketFactory != null) loadOrCreateAdbIdentity() else null
        return when {
            socketFactory == null -> {
                _state.update {
                    it.copy(
                        connectionState = AdbConnectionState.Failed("Wi-Fi required for ADB"),
                        statusMessage = "Connect to Wi-Fi to reach ADB port $DEFAULT_ADB_PORT."
                    )
                }
                null
            }
            identity == null -> {
                _state.update {
                    it.copy(
                        connectionState = AdbConnectionState.Failed("Keystore reset required"),
                        statusMessage = "Security keystore requires reset before creating an ADB key."
                    )
                }
                null
            }
            else -> connectNewClientLocked(host, socketFactory, identity, requestGen)
        }
    }

    private suspend fun connectNewClientLocked(
        host: String,
        socketFactory: SocketFactory,
        identity: AdbIdentity,
        requestGen: Long
    ): AdbTvClient? {
        closeClientLocked()
        if (generation.get() != requestGen) return null
        _state.update { it.copy(connectionState = AdbConnectionState.Connecting) }
        val candidate =
            AdbTvClient(
                host = host,
                port = DEFAULT_ADB_PORT,
                identity = identity,
                socketFactory = socketFactory
            )
        synchronized(clientLock) {
            if (generation.get() != requestGen) {
                candidate.close()
                return null
            }
            inFlightClient = candidate
        }
        return try {
            handleConnectResult(candidate.connect(), candidate, host, requestGen)
        } finally {
            synchronized(clientLock) {
                if (inFlightClient === candidate) {
                    inFlightClient = null
                }
            }
        }
    }

    private fun handleConnectResult(
        result: AdbConnectResult,
        candidate: AdbTvClient,
        host: String,
        requestGen: Long
    ): AdbTvClient? {
        if (generation.get() != requestGen) {
            candidate.close()
            return null
        }
        return when (result) {
            is AdbConnectResult.Connected -> {
                synchronized(clientLock) {
                    if (generation.get() != requestGen) {
                        candidate.close()
                        return null
                    }
                    activeClient = candidate
                    activeHost = host
                }
                _state.update {
                    it.copy(
                        connectionState = AdbConnectionState.Connected(result.banner.ifBlank { host }),
                        statusMessage = "ADB connected"
                    )
                }
                candidate
            }

            AdbConnectResult.AuthorizationRequired -> {
                candidate.close()
                _state.update {
                    it.copy(
                        connectionState = AdbConnectionState.AuthorizationRequired,
                        statusMessage = "Approve the USB/Network Debugging dialog on your TV, then tap Refresh."
                    )
                }
                null
            }

            is AdbConnectResult.Failed -> {
                candidate.close()
                _state.update {
                    it.copy(
                        connectionState = AdbConnectionState.Failed(result.message),
                        statusMessage = result.message
                    )
                }
                null
            }
        }
    }

    private suspend fun executeActionLocked(
        client: AdbTvClient,
        action: AdbAction
    ) {
        when (action) {
            AdbAction.RefreshStatus -> {
                val foreground = client.getForegroundPackage()
                val packages = client.listThirdPartyPackages()
                _state.update {
                    it.copy(
                        foregroundPackage = foreground,
                        installedPackages = packages,
                        statusMessage = "Refreshed (${packages.size} apps)"
                    )
                }
            }

            is AdbAction.LaunchPackage -> {
                client.launchPackage(action.packageName)
                _state.update { it.copy(statusMessage = "Launched ${action.packageName}") }
            }

            is AdbAction.ForceStopPackage -> {
                client.forceStopPackage(action.packageName)
                val foreground = client.getForegroundPackage()
                _state.update {
                    it.copy(
                        foregroundPackage = foreground,
                        statusMessage = "Stopped ${action.packageName}"
                    )
                }
            }

            is AdbAction.SendKey -> {
                client.sendKeyEvent(action.keyCode)
                _state.update { it.copy(statusMessage = "Sent ADB key ${action.keyCode}") }
            }

            AdbAction.RebootTv -> {
                client.reboot()
                closeClientLocked()
                _state.update {
                    it.copy(
                        connectionState = AdbConnectionState.Idle,
                        foregroundPackage = null,
                        statusMessage = "Reboot command sent to TV"
                    )
                }
            }
        }
    }

    private suspend fun loadOrCreateAdbIdentity(): AdbIdentity? {
        if (vaultHealthProvider() !is VaultHealthState.Healthy) return null
        val stored = identityVaultRepository.getAdbIdentity()
        if (stored != null) {
            return decodeStoredIdentity(stored)
        }
        val generated = AdbIdentityGenerator.generate()
        return try {
            val encoder = Base64.getEncoder()
            identityVaultRepository.saveAdbIdentity(
                StoredAdbIdentity(
                    privateKeyPkcs8Base64 = encoder.encodeToString(generated.privateKeyPkcs8),
                    publicKeyX509Base64 = encoder.encodeToString(generated.publicKeyX509)
                )
            )
            generated
        } catch (ignored: IllegalStateException) {
            null
        }
    }

    private fun decodeStoredIdentity(stored: StoredAdbIdentity): AdbIdentity? =
        try {
            val decoder = Base64.getDecoder()
            AdbIdentity(
                privateKeyPkcs8 = decoder.decode(stored.privateKeyPkcs8Base64),
                publicKeyX509 = decoder.decode(stored.publicKeyX509Base64)
            )
        } catch (ignored: IllegalArgumentException) {
            null
        }

    private fun handleAdbError(message: String) {
        _state.update {
            it.copy(
                connectionState = AdbConnectionState.Failed(message),
                statusMessage = message
            )
        }
        onEvent(message)
    }

    private fun closeClientLocked() {
        val old: AdbTvClient?
        val pending: AdbTvClient?
        synchronized(clientLock) {
            old = activeClient
            pending = inFlightClient
            activeClient = null
            inFlightClient = null
            activeHost = null
        }
        old?.close()
        if (pending !== old) {
            pending?.close()
        }
    }
}
