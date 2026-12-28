package com.pulsetv.app

import androidx.lifecycle.ViewModelStore
import com.pulsetv.app.coordinator.AdbAction
import com.pulsetv.app.coordinator.ClientIdentityProvider
import com.pulsetv.app.coordinator.CoordinatorState
import com.pulsetv.app.coordinator.ExtraControlAction
import com.pulsetv.app.coordinator.PairingAction
import com.pulsetv.app.coordinator.PreferenceAction
import com.pulsetv.app.coordinator.RemoteCoordinatorPort
import com.pulsetv.app.coordinator.ShortcutAction
import com.pulsetv.app.coordinator.TvUiEvent
import com.pulsetv.app.coordinator.WidgetSnapshotMapper
import com.pulsetv.app.ui.RemoteViewModel
import com.pulsetv.app.ui.UiChromeAction
import com.pulsetv.core.data.IdentityVaultRepository
import com.pulsetv.core.data.InMemoryKeyValueStore
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.data.StorageKeys
import com.pulsetv.core.data.TinkAeadCipherEngine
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuditRegressionTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun clientIdentityProviderGeneratesSingleIdentityUnderConcurrency() =
        runTest(testDispatcher) {
            val store = InMemoryKeyValueStore()
            val cipher = TinkAeadCipherEngine.createInMemoryForTesting()
            val repo = IdentityVaultRepository(store, { cipher }, {})
            val fingerprints = mutableListOf<String?>()
            val provider =
                ClientIdentityProvider(
                    repository = repo,
                    vaultHealthProvider = { VaultHealthState.Healthy },
                    onFingerprintChanged = { fp -> fingerprints.add(fp) }
                )

            val results =
                (1..4)
                    .map { async(Dispatchers.Default) { provider.getOrCreate() } }
                    .awaitAll()

            val first = results.first()
            assertNotNull(first)
            results.forEach { candidate ->
                assertEquals(first?.sha256FingerprintHex, candidate?.sha256FingerprintHex)
            }
            assertNotNull(store.get(StorageKeys.ENCRYPTED_CLIENT_IDENTITY))
            assertEquals(1, fingerprints.filterNotNull().size)
        }

    @Test
    fun widgetSnapshotMapperCoversBlockedAndConnectedStates() {
        val profile =
            PairedTvProfile(
                displayName = "Living Room TCL",
                cachedIp = "192.168.1.50",
                pinnedCertSha256Hex = "a".repeat(64)
            )
        val corrupted =
            WidgetSnapshotMapper.map(
                CoordinatorState(
                    profile = profile,
                    vaultHealth = VaultHealthState.CorruptedResetRequired("corrupt")
                )
            )
        assertEquals("Keystore reset", corrupted.connectionLabel)
        assertFalse(corrupted.isConnected)

        val cellularBlocked =
            WidgetSnapshotMapper.map(
                CoordinatorState(
                    profile = profile,
                    networkRoute = NetworkRouteState.CellularOnly,
                    preferences = UserPreferences(allowVpnCustomRoute = false)
                )
            )
        assertTrue(cellularBlocked.needsWifi)
        assertEquals("Wi-Fi needed", cellularBlocked.connectionLabel)

        val pinMismatch =
            WidgetSnapshotMapper.map(
                CoordinatorState(
                    profile = profile,
                    sessionState = RemoteSessionState.PinMismatch("a".repeat(64), "b".repeat(64))
                )
            )
        assertEquals("Cert changed", pinMismatch.connectionLabel)
        assertFalse(pinMismatch.isConnected)

        val connectedMuted =
            WidgetSnapshotMapper.map(
                CoordinatorState(
                    profile = profile,
                    sessionState = RemoteSessionState.Ready,
                    telemetry = TvTelemetryState(volume = TvVolumeState(level = 20, max = 100, isMuted = true))
                )
            )
        assertTrue(connectedMuted.isConnected)
        assertTrue(connectedMuted.isMuted)
        assertEquals("Muted", connectedMuted.volumeLabel)

        val connectedEarc =
            WidgetSnapshotMapper.map(
                CoordinatorState(
                    profile = profile,
                    sessionState = RemoteSessionState.Ready,
                    telemetry = TvTelemetryState(volume = TvVolumeState(level = 0, max = 0, isMuted = false))
                )
            )
        assertTrue(connectedEarc.isConnected)
        assertEquals(null, connectedEarc.volumeLabel)
    }

    @Test
    fun rawKeycodeLongPressReleasesEndLongWhenViewModelCleared() =
        runTest(testDispatcher) {
            val port = RecordingCoordinatorPort()
            val vm = RemoteViewModel(port)
            val store = ViewModelStore()
            store.put("remote", vm)

            vm.onChromeAction(UiChromeAction.UpdateRawKeycode(TvKeyCodes.VOLUME_UP.toString()))
            vm.sendRawKeycode(longPress = true)
            advanceTimeBy(100L)
            runCurrent()
            assertEquals(listOf(TvKeyCodes.VOLUME_UP to KeyDirection.START_LONG), port.sentKeys)

            store.clear()
            runCurrent()
            assertEquals(
                listOf(
                    TvKeyCodes.VOLUME_UP to KeyDirection.START_LONG,
                    TvKeyCodes.VOLUME_UP to KeyDirection.END_LONG
                ),
                port.sentKeys
            )
        }
}

private class RecordingCoordinatorPort : RemoteCoordinatorPort {
    override val state: StateFlow<CoordinatorState> = MutableStateFlow(CoordinatorState()).asStateFlow()
    override val events: SharedFlow<TvUiEvent> = MutableSharedFlow<TvUiEvent>().asSharedFlow()
    val sentKeys = mutableListOf<Pair<Int, KeyDirection>>()

    override fun setUiActive(active: Boolean) = Unit

    override suspend fun sendKey(
        keyCode: Int,
        direction: KeyDirection
    ): Boolean {
        sentKeys.add(keyCode to direction)
        return true
    }

    override suspend fun triggerSmartPower(): Boolean = false

    override suspend fun launchAppLink(uri: String): Boolean = false

    override suspend fun sendText(text: String): Boolean = false

    override suspend fun sendWolPacket(): Boolean = false

    override fun startDiscovery(explicitSubnetScan: Boolean) = Unit

    override suspend fun dispatchPairing(action: PairingAction) = Unit

    override suspend fun performAdbAction(action: AdbAction) = Unit

    override suspend fun updatePreference(action: PreferenceAction) = Unit

    override suspend fun manageShortcut(action: ShortcutAction): Result<Unit> = Result.success(Unit)

    override suspend fun updateProfileNetwork(
        staticIp: String?,
        macAddress: String?
    ) = Unit

    override suspend fun resetVaultOrPairing(resetCorruptedVault: Boolean) = Unit

    override suspend fun performExtraAction(action: ExtraControlAction) = Unit
}
