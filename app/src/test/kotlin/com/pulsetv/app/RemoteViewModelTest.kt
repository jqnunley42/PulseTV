package com.pulsetv.app

import app.cash.turbine.test
import com.pulsetv.app.coordinator.AdbAction
import com.pulsetv.app.coordinator.CoordinatorState
import com.pulsetv.app.coordinator.PairingAction
import com.pulsetv.app.coordinator.PairingUiState
import com.pulsetv.app.coordinator.PreferenceAction
import com.pulsetv.app.coordinator.RemoteCoordinatorPort
import com.pulsetv.app.coordinator.ShortcutAction
import com.pulsetv.app.coordinator.TvUiEvent
import com.pulsetv.app.coordinator.WidgetSnapshot
import com.pulsetv.app.ui.AdvancedControlCatalog
import com.pulsetv.app.ui.RemoteViewModel
import com.pulsetv.app.ui.UiChromeAction
import com.pulsetv.core.data.AppShortcut
import com.pulsetv.core.data.DefaultAppShortcuts
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.data.UserPreferences
import com.pulsetv.core.data.VaultHealthState
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.RemoteSessionState
import com.pulsetv.core.protocol.TvKeyCodes
import com.pulsetv.core.protocol.TvTelemetryState
import com.pulsetv.core.protocol.TvVolumeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeCoordinator: FakeRemoteCoordinator
    private lateinit var viewModel: RemoteViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeCoordinator = FakeRemoteCoordinator()
        viewModel = RemoteViewModel(fakeCoordinator)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun initialStateIsUnpairedWithDefaultPreferences() =
        runTest(testDispatcher) {
            viewModel.uiState.test {
                val initial = awaitItem()
                assertNull(initial.profile)
                assertEquals("Not paired", initial.statusLabel)
                assertFalse(initial.isAdbPanelEnabled)
                assertFalse(initial.showCellularBanner)
                assertFalse(initial.showVaultCorruptedBanner)
                assertNull(initial.volumeBadge)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun cellularFallbackBannerRespectsAllowVpnCustomRoute() =
        runTest(testDispatcher) {
            viewModel.uiState.test {
                awaitItem()
                fakeCoordinator.mutableState.update {
                    it.copy(
                        profile = sampleProfile(),
                        networkRoute = NetworkRouteState.CellularOnly,
                        preferences = UserPreferences(allowVpnCustomRoute = false)
                    )
                }
                val cellularState = awaitItem()
                assertTrue(cellularState.showCellularBanner)
                assertEquals("On cellular", cellularState.statusLabel)

                fakeCoordinator.mutableState.update {
                    it.copy(preferences = UserPreferences(allowVpnCustomRoute = true))
                }
                val vpnAllowed = awaitItem()
                assertFalse(vpnAllowed.showCellularBanner)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun triggerSmartPowerInvokesCoordinatorAndReflectsWakingState() =
        runTest(testDispatcher) {
            fakeCoordinator.mutableState.update { it.copy(profile = sampleProfile()) }
            viewModel.uiState.test {
                awaitItem()
                viewModel.triggerSmartPower()
                advanceUntilIdle()
                assertEquals(1, fakeCoordinator.smartPowerCalls)

                fakeCoordinator.mutableState.update { it.copy(isSmartWaking = true) }
                advanceUntilIdle()
                val waking = expectMostRecentItem()
                assertTrue(waking.isSmartWaking)
                assertEquals("Waking TV…", waking.statusLabel)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun pinChecksumFailureKeepsAwaitingPinStateForRetry() =
        runTest(testDispatcher) {
            fakeCoordinator.mutableState.update {
                it.copy(
                    pairingState =
                        PairingUiState.AwaitingPin(
                            host = "192.168.1.50",
                            serverName = "Living Room TCL"
                        )
                )
            }
            viewModel.uiState.test {
                awaitItem()
                viewModel.dispatchPairing(PairingAction.SubmitPin("000000"))
                advanceUntilIdle()
                val retryState = expectMostRecentItem().pairingState
                assertTrue(retryState is PairingUiState.AwaitingPin)
                val awaiting = retryState as PairingUiState.AwaitingPin
                assertEquals("Invalid checksum", awaiting.pinError)
                assertFalse(awaiting.isSubmitting)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun adbOptInWarningGateBlocksEnableUntilExplicitlyAccepted() =
        runTest(testDispatcher) {
            viewModel.uiState.test {
                val start = awaitItem()
                assertFalse(start.showAdbWarningDialog)
                assertFalse(start.isAdbPanelEnabled)

                viewModel.updatePreference(PreferenceAction.SetEnableAdbControls(true))
                val warningShown = awaitItem()
                assertTrue(warningShown.showAdbWarningDialog)
                assertFalse(warningShown.isAdbPanelEnabled)
                assertEquals(0, fakeCoordinator.preferenceActions.size)

                viewModel.confirmAdbSecurityWarning()
                advanceUntilIdle()
                val accepted = expectMostRecentItem()
                assertFalse(accepted.showAdbWarningDialog)
                assertTrue(accepted.isAdbPanelEnabled)
                assertTrue(accepted.preferences.adbWarningAccepted)
                assertTrue(accepted.preferences.enableAdbControls)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun advancedSearchFiltersAcrossCategoriesAndShortcuts() {
        val hdmiHits = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.directInputs, "hdmi 2")
        assertEquals(listOf("HDMI 2"), hdmiHits.map { it.label })

        val tclHits = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.systemControls, "tcl gear")
        assertEquals(listOf("TCL Gear"), tclHits.map { it.label })

        val mediaHits = AdvancedControlCatalog.filterButtons(AdvancedControlCatalog.mediaTransport, "record")
        assertEquals(listOf("Record"), mediaHits.map { it.label })

        assertTrue(AdvancedControlCatalog.matchesQuery("fingerprint rtt", "Diagnostics RTT Fingerprint", "Diagnostics"))
        assertFalse(AdvancedControlCatalog.matchesQuery("nonexistent", "Settings", "TCL / System"))
    }

    @Test
    fun customShortcutValidationAndDeletionFlow() =
        runTest(testDispatcher) {
            viewModel.uiState.test {
                awaitItem()
                viewModel.manageShortcut(ShortcutAction.Add(label = "", uri = "plex://"))
                assertNotNull(awaitItem().shortcutEditorError)

                viewModel.manageShortcut(ShortcutAction.Add(label = "Bad App", uri = "invalid uri with spaces"))
                assertNotNull(awaitItem().shortcutEditorError)

                viewModel.manageShortcut(ShortcutAction.Add(label = "My Plex", uri = "plex://"))
                advanceUntilIdle()
                val afterAdd = expectMostRecentItem()
                assertNull(afterAdd.shortcutEditorError)
                val added = afterAdd.appShortcuts.first { it.label == "My Plex" }

                viewModel.manageShortcut(ShortcutAction.Delete(added.id))
                advanceUntilIdle()
                val afterDelete = expectMostRecentItem()
                assertTrue(afterDelete.appShortcuts.none { it.id == added.id })
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun vaultCorruptionResetFlowClearsErrorAndOpensPairingSheet() =
        runTest(testDispatcher) {
            fakeCoordinator.mutableState.update {
                it.copy(vaultHealth = VaultHealthState.CorruptedResetRequired("Keystore invalidated"))
            }
            viewModel.uiState.test {
                advanceUntilIdle()
                val corrupted = expectMostRecentItem()
                assertTrue(corrupted.showVaultCorruptedBanner)
                assertEquals("Keystore reset required", corrupted.statusLabel)

                viewModel.resetVaultOrPairing(resetCorruptedVault = true)
                advanceUntilIdle()
                val recovered = expectMostRecentItem()
                assertFalse(recovered.showVaultCorruptedBanner)
                assertTrue(recovered.showPairingSheet)
                assertEquals(listOf(true), fakeCoordinator.resetCalls)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun volumeTelemetryUpdatesLiveBadgeAndMuteState() =
        runTest(testDispatcher) {
            viewModel.uiState.test {
                awaitItem()
                fakeCoordinator.mutableState.update {
                    it.copy(
                        profile = sampleProfile(),
                        sessionState = RemoteSessionState.Ready,
                        telemetry = TvTelemetryState(volume = TvVolumeState(level = 18, max = 100, isMuted = false))
                    )
                }
                val live = awaitItem()
                assertEquals("Connected", live.statusLabel)
                assertEquals("Vol 18", live.volumeBadge)

                fakeCoordinator.mutableState.update {
                    it.copy(telemetry = TvTelemetryState(volume = TvVolumeState(level = 18, max = 100, isMuted = true)))
                }
                assertEquals("Muted", awaitItem().volumeBadge)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun rawKeycodeLabRejectsOutOfRangeAndReleasesLongPress() =
        runTest(testDispatcher) {
            viewModel.uiState.test {
                awaitItem()
                viewModel.onChromeAction(UiChromeAction.UpdateRawKeycode("1000"))
                viewModel.sendRawKeycode(longPress = false)
                advanceUntilIdle()
                assertNotNull(expectMostRecentItem().rawKeycodeError)

                viewModel.onChromeAction(UiChromeAction.UpdateRawKeycode("176"))
                viewModel.sendRawKeycode(longPress = true)
                advanceTimeBy(700L)
                advanceUntilIdle()
                assertEquals(
                    listOf(
                        TvKeyCodes.SETTINGS to KeyDirection.START_LONG,
                        TvKeyCodes.SETTINGS to KeyDirection.END_LONG
                    ),
                    fakeCoordinator.sentKeys
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun widgetSnapshotRoundTripsThroughKotlinxSerialization() {
        val snapshot =
            WidgetSnapshot(
                tvName = "Living Room TCL",
                connectionLabel = "Connected",
                isConnected = true,
                needsWifi = false,
                volumeLabel = "Vol 18",
                isMuted = false,
                opacityPercent = 85,
                shortcuts = DefaultAppShortcuts.all.take(4)
            )
        val encoded = Json.encodeToString(WidgetSnapshot.serializer(), snapshot)
        val decoded = Json.decodeFromString(WidgetSnapshot.serializer(), encoded)
        assertEquals(snapshot, decoded)
    }

    @Test
    fun hidesBogusZeroMaxEarcVolumeAndFormatsActiveAppAndSleepTimer() =
        runTest(testDispatcher) {
            viewModel.uiState.test {
                awaitItem()
                fakeCoordinator.mutableState.update {
                    it.copy(
                        profile = sampleProfile(),
                        sessionState = RemoteSessionState.Ready,
                        sleepTimerRemainingSec = 1_500,
                        telemetry =
                            TvTelemetryState(
                                volume = TvVolumeState(level = 0, max = 0, isMuted = false),
                                foregroundPackage = "com.google.android.youtube.tv"
                            )
                    )
                }
                val live = awaitItem()
                assertNull(live.volumeBadge)
                assertEquals("YouTube", live.activeAppLabel)
                assertEquals("25m", live.sleepTimerBadge)
                assertEquals(
                    "Netflix",
                    com.pulsetv.app.ui.TvAppNameFormatter
                        .format("com.netflix.ninja")
                )
                assertEquals(
                    "Prime",
                    com.pulsetv.app.widget
                        .formatWidgetShortcutLabel("Prime Video")
                )
                assertEquals(
                    "Disney+",
                    com.pulsetv.app.widget
                        .formatWidgetShortcutLabel("Disney+")
                )
                assertEquals(
                    "MySuper…",
                    com.pulsetv.app.widget
                        .formatWidgetShortcutLabel("MySuperLongStreamingApp")
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun sendTextAndEnterAndExtraActionsForwardToCoordinator() =
        runTest(testDispatcher) {
            viewModel.sendTextAndEnter("dune")
            advanceTimeBy(200L)
            advanceUntilIdle()
            assertEquals(listOf("dune"), fakeCoordinator.sentTexts)
            assertEquals(listOf(TvKeyCodes.ENTER to KeyDirection.SHORT), fakeCoordinator.sentKeys)

            viewModel.performExtraAction(
                com.pulsetv.app.coordinator.ExtraControlAction
                    .SetSleepTimer(30)
            )
            viewModel.performExtraAction(
                com.pulsetv.app.coordinator.ExtraControlAction.RunRoutine(
                    com.pulsetv.app.coordinator.QuickRoutine.PAUSE_AND_MUTE
                )
            )
            advanceUntilIdle()
            assertEquals(2, fakeCoordinator.extraActions.size)
        }

    private fun sampleProfile(): PairedTvProfile =
        PairedTvProfile(
            displayName = "Living Room TCL",
            cachedIp = "192.168.1.50",
            macAddress = "AA:BB:CC:DD:EE:FF",
            pinnedCertSha256Hex = "a".repeat(64)
        )
}

private class FakeRemoteCoordinator : RemoteCoordinatorPort {
    val mutableState = MutableStateFlow(CoordinatorState())
    private val mutableEvents = MutableSharedFlow<TvUiEvent>(extraBufferCapacity = 8)

    override val state: StateFlow<CoordinatorState> = mutableState.asStateFlow()
    override val events: SharedFlow<TvUiEvent> = mutableEvents.asSharedFlow()

    var smartPowerCalls: Int = 0
    val sentKeys = mutableListOf<Pair<Int, KeyDirection>>()
    val sentTexts = mutableListOf<String>()
    val preferenceActions = mutableListOf<PreferenceAction>()
    val extraActions = mutableListOf<com.pulsetv.app.coordinator.ExtraControlAction>()
    val resetCalls = mutableListOf<Boolean>()

    override fun setUiActive(active: Boolean) = Unit

    override suspend fun sendKey(
        keyCode: Int,
        direction: KeyDirection
    ): Boolean {
        sentKeys.add(keyCode to direction)
        return true
    }

    override suspend fun triggerSmartPower(): Boolean {
        smartPowerCalls++
        return true
    }

    override suspend fun launchAppLink(uri: String): Boolean = true

    override suspend fun sendText(text: String): Boolean {
        sentTexts.add(text)
        return true
    }

    override suspend fun sendWolPacket(): Boolean = true

    override fun startDiscovery(explicitSubnetScan: Boolean) = Unit

    override suspend fun dispatchPairing(action: PairingAction) {
        if (action is PairingAction.SubmitPin) {
            val current = mutableState.value.pairingState
            if (current is PairingUiState.AwaitingPin && action.pin == "000000") {
                mutableState.update {
                    it.copy(pairingState = current.copy(pinError = "Invalid checksum", isSubmitting = false))
                }
            }
        }
    }

    override suspend fun performAdbAction(action: AdbAction) = Unit

    override suspend fun updatePreference(action: PreferenceAction) {
        preferenceActions.add(action)
        when (action) {
            is PreferenceAction.AcceptAdbWarningAndEnable ->
                mutableState.update {
                    it.copy(
                        preferences =
                            it.preferences.copy(
                                adbWarningAccepted = action.accepted,
                                enableAdbControls = action.accepted
                            )
                    )
                }
            is PreferenceAction.SetEnableAdbControls ->
                mutableState.update {
                    it.copy(preferences = it.preferences.copy(enableAdbControls = action.enabled))
                }
            else -> Unit
        }
    }

    override suspend fun manageShortcut(action: ShortcutAction): Result<Unit> {
        when (action) {
            is ShortcutAction.Add -> {
                val created =
                    AppShortcut(
                        id = "custom-${mutableState.value.appShortcuts.size}",
                        label = action.label.trim(),
                        uri = action.uri.trim(),
                        isBuiltIn = false
                    )
                mutableState.update { it.copy(appShortcuts = it.appShortcuts + created) }
            }
            is ShortcutAction.Update, is ShortcutAction.PinToTop -> Unit
            is ShortcutAction.Delete ->
                mutableState.update { state ->
                    state.copy(appShortcuts = state.appShortcuts.filterNot { it.id == action.id })
                }
        }
        return Result.success(Unit)
    }

    override suspend fun updateProfileNetwork(
        staticIp: String?,
        macAddress: String?
    ) = Unit

    override suspend fun resetVaultOrPairing(resetCorruptedVault: Boolean) {
        resetCalls.add(resetCorruptedVault)
        if (resetCorruptedVault) {
            mutableState.update { it.copy(vaultHealth = VaultHealthState.Healthy, profile = null) }
        } else {
            mutableState.update { it.copy(profile = null) }
        }
    }

    override suspend fun performExtraAction(action: com.pulsetv.app.coordinator.ExtraControlAction) {
        extraActions.add(action)
    }
}
