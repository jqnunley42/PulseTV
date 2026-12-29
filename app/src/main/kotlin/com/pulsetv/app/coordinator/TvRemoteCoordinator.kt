package com.pulsetv.app.coordinator

import android.util.Log
import com.pulsetv.core.data.DefaultAppShortcuts
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.data.PulseTvDataContainer
import com.pulsetv.core.data.VaultHealthState
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.network.SmartWakeCoordinator
import com.pulsetv.core.network.SmartWakeResult
import com.pulsetv.core.network.TvDiscoveryManager
import com.pulsetv.core.network.WakeOnLanSender
import com.pulsetv.core.network.WifiTransportMonitor
import com.pulsetv.core.network.isLocalNetworkPermissionError
import com.pulsetv.core.protocol.DEFAULT_REMOTE_PORT
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.RemoteSessionState
import com.pulsetv.core.protocol.TvKeyCodes
import com.pulsetv.core.protocol.TvRemoteSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Application-scoped singleton coordinator owning the warm Remote v2 socket pool, interactive Pairing v2,
 * Wi-Fi roaming teardown, 2-step Smart Wake-on-LAN, Glance widget bridge, and opt-in ADB controls.
 *
 * Uses NO foreground service. While backgrounded, warm sockets remain alive only for tiered idle windows
 * (`90s` UI minimize, `25s` widget burst, `2s` widget power-off) before suspending background callbacks.
 */
class TvRemoteCoordinator(
    private val dataContainer: PulseTvDataContainer,
    private val wifiTransportMonitor: WifiTransportMonitor,
    discoveryManager: TvDiscoveryManager,
    private val wolSender: WakeOnLanSender,
    private val smartWakeCoordinator: SmartWakeCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope =
        CoroutineScope(
            SupervisorJob() +
                ioDispatcher +
                CoroutineExceptionHandler { _, throwable ->
                    Log.e("PulseTV", "Unhandled coordinator error: ${throwable.javaClass.simpleName}")
                }
        )
) : RemoteCoordinatorPort {
    private val _state = MutableStateFlow(CoordinatorState())
    override val state: StateFlow<CoordinatorState> = _state.asStateFlow()

    private val _events =
        MutableSharedFlow<TvUiEvent>(
            extraBufferCapacity = EVENT_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
    override val events: SharedFlow<TvUiEvent> = _events.asSharedFlow()

    private val _widgetSnapshot = MutableStateFlow(WidgetSnapshot.EMPTY)
    val widgetSnapshot: StateFlow<WidgetSnapshot> = _widgetSnapshot.asStateFlow()

    private val widgetSynchronizerRef = AtomicReference<WidgetStateSynchronizer?>(null)
    private val uiObserverCount = AtomicInteger(0)
    private val heldLongPressKeys: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    private val identityProvider =
        ClientIdentityProvider(
            repository = dataContainer.identityVaultRepository,
            vaultHealthProvider = { dataContainer.vault.healthState.value },
            onFingerprintChanged = { fp -> _state.update { it.copy(clientCertFingerprintHex = fp) } }
        )

    private val dhcpDriftRecovery =
        DhcpDriftRecoveryHelper.create(
            discoveryManager = discoveryManager,
            socketFactoryProvider = {
                wifiTransportMonitor.selectSocketFactory(_state.value.preferences.allowVpnCustomRoute)
            },
            ioDispatcher = ioDispatcher
        )

    private val sessionPool =
        RemoteSessionPool(
            wifiTransportMonitor = wifiTransportMonitor,
            scope = scope,
            allowVpnProvider = { _state.value.preferences.allowVpnCustomRoute },
            enableImeProvider = { _state.value.preferences.enableImeSync },
            clientIdentityProvider = identityProvider::getOrCreate,
            isUiBackgrounded = { uiObserverCount.get() == 0 },
            onSessionState = ::handleSessionStateChanged,
            onTelemetry = { telemetry -> _state.update { it.copy(telemetry = telemetry) } },
            onIdleDisconnected = {
                pushCurrentWidgetSnapshot()
                if (uiObserverCount.get() == 0) {
                    wifiTransportMonitor.suspendMonitoring()
                }
            }
        )

    private val discoveryController =
        DiscoveryController(
            discoveryManager = discoveryManager,
            wifiTransportMonitor = wifiTransportMonitor,
            scope = scope,
            onStateChange = { next -> _state.update { it.copy(discoveryState = next) } }
        )

    private val pairingController =
        PairingController(
            wifiTransportMonitor = wifiTransportMonitor,
            scope = scope,
            allowVpnProvider = { _state.value.preferences.allowVpnCustomRoute },
            clientIdentityProvider = identityProvider::getOrCreate,
            currentState = { _state.value.pairingState },
            onStateChange = { next -> _state.update { it.copy(pairingState = next) } },
            onPaired = ::handlePairedProfile,
            ioDispatcher = ioDispatcher
        )

    val adb: AdbSessionCoordinator =
        AdbSessionCoordinator(
            identityVaultRepository = dataContainer.identityVaultRepository,
            wifiTransportMonitor = wifiTransportMonitor,
            vaultHealthProvider = { dataContainer.vault.healthState.value },
            scope = scope,
            onEvent = ::emitMessage,
            ioDispatcher = ioDispatcher
        )

    private val backupCoordinator =
        PortableBackupCoordinator(
            dataContainer = dataContainer,
            identityProvider = identityProvider,
            ioDispatcher = ioDispatcher
        )

    private val extraControlsController =
        ExtraControlsController(
            profileRepository = dataContainer.tvProfileRepository,
            scope = scope,
            ioDispatcher = ioDispatcher,
            backupCoordinator = backupCoordinator,
            host =
                object : ExtraControlsHost {
                    override fun currentState(): CoordinatorState = _state.value

                    override fun isUiActive(): Boolean = uiObserverCount.get() > 0

                    override suspend fun onActiveProfileChanged(selected: PairedTvProfile) {
                        adb.resetAndClose()
                        _state.update { it.copy(profile = selected) }
                        ensureSessionStartedIfEligible(forceRecreate = true)
                    }

                    override suspend fun onDisposeActiveSession() {
                        sessionPool.dispose()
                        adb.resetAndClose()
                    }

                    override fun onSleepTimerSecondsChanged(remainingSec: Int?) {
                        _state.update { it.copy(sleepTimerRemainingSec = remainingSec) }
                    }

                    override suspend fun sendKey(
                        keyCode: Int,
                        direction: KeyDirection
                    ): Boolean = this@TvRemoteCoordinator.sendKey(keyCode, direction)

                    override suspend fun pushWidgetSnapshot() {
                        pushCurrentWidgetSnapshot()
                    }

                    override fun emitMessage(text: String) {
                        this@TvRemoteCoordinator.emitMessage(text)
                    }
                }
        )

    init {
        startObservers()
    }

    /** Registers the Glance widget synchronizer and immediately schedules a snapshot push. */
    fun setWidgetSynchronizer(sync: WidgetStateSynchronizer) {
        widgetSynchronizerRef.set(sync)
        scope.launch { pushCurrentWidgetSnapshot() }
    }

    fun currentWidgetSnapshot(): WidgetSnapshot = _widgetSnapshot.value

    suspend fun pushCurrentWidgetSnapshot(forceWifiNeeded: Boolean = false) {
        val snapshot = WidgetSnapshotMapper.map(_state.value, forceWifiNeeded)
        _widgetSnapshot.value = snapshot
        widgetSynchronizerRef.get()?.pushSnapshot(snapshot)
    }

    override fun setUiActive(active: Boolean) {
        if (active) onUiStarted() else onUiStopped()
    }

    fun onUiStarted() {
        if (uiObserverCount.incrementAndGet() == 1) {
            wifiTransportMonitor.resumeMonitoring()
            sessionPool.cancelIdleTimer()
            scope.launch { ensureSessionStartedIfEligible() }
        }
    }

    fun onUiStopped() {
        heldLongPressKeys.clear()
        val remaining = uiObserverCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        if (remaining == 0) sessionPool.scheduleIdleDisconnect(IDLE_DISCONNECT_TIMEOUT_MS)
    }

    suspend fun dispatchWidgetKey(keyCode: Int): Boolean =
        withContext(ioDispatcher) {
            if (keyCode !in TvKeyCodes.MIN_KEY_CODE..TvKeyCodes.MAX_KEY_CODE) {
                false
            } else {
                dispatchWidgetCommand { session -> session.sendKey(keyCode, KeyDirection.SHORT) }
            }
        }

    suspend fun dispatchWidgetPower(): Boolean =
        withContext(ioDispatcher) {
            wifiTransportMonitor.resumeMonitoring()
            val profile = resolveProfileForWidgetDispatch() ?: return@withContext false
            if (WidgetSnapshotMapper.isWifiBlocked(_state.value)) {
                pushCurrentWidgetSnapshot(forceWifiNeeded = true)
                return@withContext false
            }
            val wasAwake = _state.value.telemetry.isAwake == true
            val target = sessionPool.readySession() ?: sessionPool.connectFast(profile, WIDGET_FAST_CONNECT_TIMEOUT_MS)
            when {
                target != null -> {
                    val sent = target.sendKey(TvKeyCodes.POWER, KeyDirection.SHORT)
                    val timeoutMs =
                        if (wasAwake) WIDGET_POWER_OFF_IDLE_TIMEOUT_MS else WIDGET_IDLE_DISCONNECT_TIMEOUT_MS
                    afterWidgetDispatch(timeoutMs)
                    sent
                }
                !profile.macAddress.isNullOrBlank() -> runSmartWakeAndPower(profile)
                else -> {
                    pushCurrentWidgetSnapshot()
                    false
                }
            }
        }

    suspend fun dispatchWidgetAppLink(uri: String): Boolean =
        withContext(ioDispatcher) {
            if (!DefaultAppShortcuts.isValidAppLinkUri(uri)) {
                false
            } else {
                dispatchWidgetCommand { session -> session.launchAppLink(uri) }
            }
        }

    override suspend fun sendKey(
        keyCode: Int,
        direction: KeyDirection
    ): Boolean =
        withContext(ioDispatcher) {
            if (keyCode !in TvKeyCodes.MIN_KEY_CODE..TvKeyCodes.MAX_KEY_CODE) {
                emitMessage("Keycode must be between ${TvKeyCodes.MIN_KEY_CODE} and ${TvKeyCodes.MAX_KEY_CODE}.")
                return@withContext false
            }
            when (direction) {
                KeyDirection.START_LONG -> heldLongPressKeys.add(keyCode)
                KeyDirection.END_LONG -> heldLongPressKeys.remove(keyCode)
                KeyDirection.SHORT -> Unit
            }
            val ready = sessionPool.readySession()
            if (ready != null) {
                ready.sendKey(keyCode, direction)
            } else {
                when (direction) {
                    KeyDirection.SHORT -> dispatchWidgetKey(keyCode)
                    KeyDirection.START_LONG ->
                        dispatchWidgetCommand { session ->
                            val effectiveDir =
                                if (heldLongPressKeys.contains(keyCode)) {
                                    KeyDirection.START_LONG
                                } else {
                                    KeyDirection.SHORT
                                }
                            session.sendKey(keyCode, effectiveDir)
                        }
                    KeyDirection.END_LONG -> false
                }
            }
        }

    override suspend fun triggerSmartPower(): Boolean =
        withContext(ioDispatcher) {
            wifiTransportMonitor.resumeMonitoring()
            val profile = _state.value.profile
            when {
                profile == null -> {
                    emitMessage("Pair a TV before sending Power.")
                    false
                }
                WidgetSnapshotMapper.isWifiBlocked(_state.value) -> {
                    emitMessage("Connect to Wi-Fi or enable VPN routing in Settings.")
                    false
                }
                else -> {
                    val ready = sessionPool.readySession()
                    when {
                        ready != null -> ready.sendKey(TvKeyCodes.POWER, KeyDirection.SHORT)
                        !profile.macAddress.isNullOrBlank() -> runSmartWakeAndPower(profile)
                        else -> {
                            val fast = sessionPool.connectFast(profile, WIDGET_FAST_CONNECT_TIMEOUT_MS)
                            fast?.sendKey(TvKeyCodes.POWER, KeyDirection.SHORT) ?: run {
                                emitMessage(
                                    "TV appears offline. Add a MAC address in Settings to enable Wake-on-LAN."
                                )
                                false
                            }
                        }
                    }
                }
            }
        }

    override suspend fun launchAppLink(uri: String): Boolean =
        withContext(ioDispatcher) {
            if (!DefaultAppShortcuts.isValidAppLinkUri(uri)) {
                emitMessage("Invalid deep-link URI or package name.")
                return@withContext false
            }
            sessionPool.readySession()?.launchAppLink(uri) ?: dispatchWidgetAppLink(uri)
        }

    override suspend fun sendText(text: String): Boolean =
        withContext(ioDispatcher) {
            if (text.isEmpty()) return@withContext false
            val ready = sessionPool.readySession()
            if (ready != null) {
                ready.sendText(text)
            } else {
                val sent = dispatchWidgetCommand { session -> session.sendText(text) }
                if (!sent) {
                    emitMessage("Connect to TV before sending text.")
                }
                sent
            }
        }

    override suspend fun sendWolPacket(): Boolean =
        withContext(ioDispatcher) {
            wifiTransportMonitor.resumeMonitoring()
            val mac =
                _state.value.profile
                    ?.macAddress
                    ?.takeIf { it.isNotBlank() }
            if (mac == null) {
                emitMessage("Set a TV MAC address in Settings first.")
                return@withContext false
            }
            val broadcast = (wifiTransportMonitor.routeState.value as? NetworkRouteState.WifiAvailable)?.subnetBroadcast
            wolSender.sendMagicPacket(mac, broadcast).fold(
                onSuccess = {
                    emitMessage("Wake-on-LAN packet sent.")
                    true
                },
                onFailure = { err ->
                    if (isLocalNetworkPermissionError(err)) {
                        wifiTransportMonitor.reportLocalNetworkDenied("WoL local network access denied")
                    }
                    emitMessage("Failed to send Wake-on-LAN packet: ${err.message ?: err.javaClass.simpleName}")
                    false
                }
            )
        }

    override fun startDiscovery(explicitSubnetScan: Boolean) {
        wifiTransportMonitor.resumeMonitoring()
        discoveryController.start(explicitSubnetScan)
    }

    fun startMdnsDiscovery() {
        startDiscovery(explicitSubnetScan = false)
    }

    fun runExplicitSubnetRecoveryScan() {
        startDiscovery(explicitSubnetScan = true)
    }

    override suspend fun dispatchPairing(action: PairingAction) =
        withContext(ioDispatcher) {
            when (action) {
                is PairingAction.Start ->
                    pairingController.startPairing(action.host, action.displayName, action.macAddress)
                is PairingAction.SubmitPin -> pairingController.submitPin(action.pin)
                PairingAction.Cancel -> pairingController.cancelPairing()
            }
        }

    fun startPairing(
        host: String,
        displayName: String,
        macAddress: String? = null
    ) {
        pairingController.startPairing(host, displayName, macAddress)
    }

    suspend fun submitPairingPin(pin: String) =
        withContext(ioDispatcher) {
            pairingController.submitPin(pin)
        }

    fun cancelPairing() {
        pairingController.cancelPairing()
    }

    override suspend fun performAdbAction(action: AdbAction) =
        withContext(ioDispatcher) {
            adb.perform(action, _state.value.profile, _state.value.preferences)
        }

    override suspend fun updatePreference(action: PreferenceAction) =
        withContext(ioDispatcher) {
            when (PreferenceActionHandler.applyPreferenceAction(dataContainer.preferencesRepository, action)) {
                PreferenceSideEffect.ENSURE_SESSION -> if (uiObserverCount.get() > 0) ensureSessionStartedIfEligible()
                PreferenceSideEffect.RECREATE_SESSION ->
                    if (uiObserverCount.get() > 0) ensureSessionStartedIfEligible(forceRecreate = true)
                PreferenceSideEffect.CLOSE_ADB -> adb.resetAndClose()
                PreferenceSideEffect.NONE -> Unit
            }
        }

    override suspend fun manageShortcut(action: ShortcutAction): Result<Unit> =
        withContext(ioDispatcher) {
            PreferenceActionHandler.applyShortcutAction(dataContainer.preferencesRepository, action) {
                emitMessage("Pinned to top of Quick Apps & Widget.")
            }
        }

    override suspend fun updateProfileNetwork(
        staticIp: String?,
        macAddress: String?
    ) = withContext(ioDispatcher) {
        if (dataContainer.vault.healthState.value !is VaultHealthState.Healthy) {
            emitMessage("Reset the security keystore before modifying TV profile settings.")
            return@withContext
        }
        try {
            dataContainer.tvProfileRepository.updateStaticIp(staticIp)
            dataContainer.tvProfileRepository.updateMacAddress(macAddress)
            emitMessage("Saved TV network settings.")
            if (uiObserverCount.get() > 0) ensureSessionStartedIfEligible()
        } catch (ex: IllegalStateException) {
            emitMessage("Could not save network settings: ${ex.message ?: "vault unavailable"}")
        }
    }

    override suspend fun resetVaultOrPairing(resetCorruptedVault: Boolean) =
        withContext(ioDispatcher) {
            extraControlsController.cancelSleepTimer()
            sessionPool.dispose()
            adb.resetAndClose()
            identityProvider.clearCache()
            if (resetCorruptedVault) {
                dataContainer.vault.acknowledgeAndResetCorruptedVault()
                emitMessage("Security keystore reset. Pair your TV again.")
            } else {
                dataContainer.tvProfileRepository.clearProfile()
                dataContainer.identityVaultRepository.clearAllIdentities()
                emitMessage("Cleared pairing cache and certificates.")
            }
            _state.update { it.copy(pairingState = PairingUiState.Idle) }
            pushCurrentWidgetSnapshot()
        }

    override suspend fun performExtraAction(action: ExtraControlAction) =
        withContext(ioDispatcher) {
            extraControlsController.perform(action)
        }

    suspend fun resetCorruptedVault() {
        resetVaultOrPairing(resetCorruptedVault = true)
    }

    suspend fun forgetTvAndResetPairing() {
        resetVaultOrPairing(resetCorruptedVault = false)
    }

    private fun startObservers() {
        scope.launch {
            dataContainer.vault.healthState.collectLatest { health ->
                _state.update { it.copy(vaultHealth = health) }
                if (health is VaultHealthState.Healthy) {
                    val existing = dataContainer.identityVaultRepository.getClientIdentity()
                    _state.update { it.copy(clientCertFingerprintHex = existing?.sha256FingerprintHex) }
                } else {
                    identityProvider.clearCache()
                    sessionPool.dispose()
                }
            }
        }
        scope.launch {
            dataContainer.tvProfileRepository.profile.collectLatest { profile ->
                _state.update { it.copy(profile = profile) }
                if (profile == null) sessionPool.dispose()
                if (profile != null && uiObserverCount.get() > 0) ensureSessionStartedIfEligible()
            }
        }
        scope.launch {
            dataContainer.tvProfileRepository.profiles.collectLatest { savedProfiles ->
                _state.update { it.copy(profiles = savedProfiles) }
            }
        }
        scope.launch {
            dataContainer.preferencesRepository.preferences.collectLatest { prefs ->
                _state.update { it.copy(preferences = prefs) }
                if (!prefs.enableAdbControls || !prefs.adbWarningAccepted) adb.resetAndClose()
            }
        }
        scope.launch {
            dataContainer.preferencesRepository.appShortcuts.collectLatest { shortcuts ->
                _state.update { it.copy(appShortcuts = shortcuts) }
            }
        }
        observeConnectivityAndWidget()
    }

    private fun observeConnectivityAndWidget() {
        scope.launch {
            wifiTransportMonitor.routeState.collectLatest { route ->
                _state.update { it.copy(networkRoute = route) }
                if (route is NetworkRouteState.LocalNetworkRestricted) sessionPool.disconnectIfActive()
            }
        }
        scope.launch {
            wifiTransportMonitor.roamingEvents.collectLatest { event ->
                if (uiObserverCount.get() <= 0) return@collectLatest
                val allowVpn = _state.value.preferences.allowVpnCustomRoute
                val canRoute =
                    event.route is NetworkRouteState.WifiAvailable ||
                        (event.route is NetworkRouteState.VpnOrCustomAvailable && allowVpn)
                if (!canRoute) return@collectLatest
                val reconnected = _state.value.profile != null && sessionPool.forceReconnectIfNeeded(event.reason)
                if (!reconnected) ensureSessionStartedIfEligible()
            }
        }
        scope.launch {
            adb.state.collectLatest { adbUi -> _state.update { it.copy(adbState = adbUi) } }
        }
        scope.launch {
            _state
                .map { WidgetSnapshotMapper.map(it) }
                .distinctUntilChanged()
                .collectLatest { snapshot ->
                    _widgetSnapshot.value = snapshot
                    widgetSynchronizerRef.get()?.pushSnapshot(snapshot)
                }
        }
    }

    private suspend fun handlePairedProfile(profile: PairedTvProfile) {
        try {
            dataContainer.tvProfileRepository.saveProfile(profile)
        } catch (ex: IllegalStateException) {
            emitMessage("Could not save paired TV: ${ex.message ?: "security keystore unavailable"}")
            _state.update {
                it.copy(
                    pairingState =
                        PairingUiState.Failed(
                            "Security keystore unavailable while saving pairing.",
                            profile.preferredHost
                        )
                )
            }
            return
        }
        _state.update {
            it.copy(
                profile = profile,
                pairingState = PairingUiState.Paired(profile.displayName, profile.preferredHost)
            )
        }
        ensureSessionStartedIfEligible(forceRecreate = true)
        pushCurrentWidgetSnapshot()
    }

    private suspend fun dispatchWidgetCommand(command: suspend (TvRemoteSession) -> Boolean): Boolean {
        wifiTransportMonitor.resumeMonitoring()
        val profile = resolveProfileForWidgetDispatch() ?: return false
        if (WidgetSnapshotMapper.isWifiBlocked(_state.value)) {
            pushCurrentWidgetSnapshot(forceWifiNeeded = true)
            return false
        }
        val target = sessionPool.readySession() ?: sessionPool.connectFast(profile, WIDGET_FAST_CONNECT_TIMEOUT_MS)
        if (target == null) {
            pushCurrentWidgetSnapshot()
            return false
        }
        val result = command(target)
        afterWidgetDispatch(WIDGET_IDLE_DISCONNECT_TIMEOUT_MS)
        return result
    }

    private suspend fun resolveProfileForWidgetDispatch(): PairedTvProfile? {
        _state.value.profile?.let { return it }
        if (dataContainer.vault.healthState.value !is VaultHealthState.Healthy) return null
        val prefs = dataContainer.preferencesRepository.preferences.first()
        val hydrated = dataContainer.tvProfileRepository.getProfile()
        _state.update { current ->
            current.copy(
                profile = current.profile ?: hydrated,
                preferences = prefs,
                networkRoute = wifiTransportMonitor.routeState.value
            )
        }
        return _state.value.profile
    }

    private suspend fun afterWidgetDispatch(idleTimeoutMs: Long = WIDGET_IDLE_DISCONNECT_TIMEOUT_MS) {
        if (uiObserverCount.get() == 0) sessionPool.scheduleIdleDisconnect(idleTimeoutMs)
        pushCurrentWidgetSnapshot()
    }

    private fun handleSessionStateChanged(next: RemoteSessionState) {
        _state.update { it.copy(sessionState = next) }
        val isSecondRetry = next is RemoteSessionState.Reconnecting && next.attempt == DHCP_RECOVERY_TRIGGER_ATTEMPT
        val canScanWifi = uiObserverCount.get() > 0 && _state.value.networkRoute is NetworkRouteState.WifiAvailable
        if (isSecondRetry && canScanWifi) {
            scope.launch { attemptDhcpDriftRecovery() }
        }
    }

    private suspend fun attemptDhcpDriftRecovery() {
        val profile = _state.value.profile ?: return
        if (!profile.staticIpOverride.isNullOrBlank()) return
        val identity = identityProvider.getOrCreate() ?: return
        val verifiedNewIp = dhcpDriftRecovery.findVerifiedDriftedIp(profile, identity) ?: return
        if (_state.value.profile?.id == profile.id) {
            dataContainer.tvProfileRepository.updateCachedIp(verifiedNewIp)
            emitMessage("TV IP updated to $verifiedNewIp (certificate verified).")
        }
    }

    private suspend fun runSmartWakeAndPower(profile: PairedTvProfile): Boolean {
        val broadcast = (wifiTransportMonitor.routeState.value as? NetworkRouteState.WifiAvailable)?.subnetBroadcast
        _state.update { it.copy(isSmartWaking = true) }
        return try {
            val result =
                smartWakeCoordinator.wakeAndWaitForPort(
                    host = profile.preferredHost,
                    macAddress = profile.macAddress,
                    subnetBroadcast = broadcast,
                    port = DEFAULT_REMOTE_PORT,
                    pollIntervalMs = SMART_WAKE_POLL_INTERVAL_MS,
                    maxWaitMs = SMART_WAKE_MAX_WAIT_MS
                )
            handleSmartWakeResult(result, profile)
        } finally {
            _state.update { it.copy(isSmartWaking = false) }
            afterWidgetDispatch(WIDGET_IDLE_DISCONNECT_TIMEOUT_MS)
        }
    }

    private suspend fun handleSmartWakeResult(
        wakeResult: SmartWakeResult,
        profile: PairedTvProfile
    ): Boolean =
        when (wakeResult) {
            SmartWakeResult.PortReady -> {
                val session = sessionPool.connectFast(profile, WIDGET_FAST_CONNECT_TIMEOUT_MS) ?: return false
                session.sendKey(TvKeyCodes.WAKEUP, KeyDirection.SHORT)
                session.sendKey(TvKeyCodes.POWER, KeyDirection.SHORT)
            }
            SmartWakeResult.TimedOut -> {
                emitMessage("TV did not wake within ${SMART_WAKE_MAX_WAIT_MS / MS_PER_SECOND}s.")
                false
            }
            is SmartWakeResult.LocalNetworkDenied -> {
                wifiTransportMonitor.reportLocalNetworkDenied(wakeResult.detail)
                emitMessage("Local network access denied while waking TV.")
                false
            }
            is SmartWakeResult.InvalidMac -> {
                emitMessage("Invalid MAC address saved in Settings.")
                false
            }
        }

    private suspend fun ensureSessionStartedIfEligible(forceRecreate: Boolean = false) {
        val profile = _state.value.profile ?: return
        if (WidgetSnapshotMapper.isWifiBlocked(_state.value)) return
        sessionPool.ensureStarted(profile, forceRecreate)
    }

    private fun emitMessage(text: String) {
        _events.tryEmit(TvUiEvent.Message(text))
    }

    companion object {
        const val IDLE_DISCONNECT_TIMEOUT_MS: Long = 90_000L
        const val WIDGET_IDLE_DISCONNECT_TIMEOUT_MS: Long = 25_000L
        const val WIDGET_POWER_OFF_IDLE_TIMEOUT_MS: Long = 2_000L
        const val WIDGET_FAST_CONNECT_TIMEOUT_MS: Long = 2_500L
        const val SMART_WAKE_POLL_INTERVAL_MS: Long = 500L
        const val SMART_WAKE_MAX_WAIT_MS: Long = 10_000L
        private const val DHCP_RECOVERY_TRIGGER_ATTEMPT: Int = 2
        private const val EVENT_BUFFER_CAPACITY: Int = 16
        private const val MS_PER_SECOND: Long = 1_000L
    }
}
