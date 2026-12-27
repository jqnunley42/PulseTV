package com.pulsetv.app.coordinator

import com.pulsetv.core.data.AppShortcut
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.data.ThemeMode
import com.pulsetv.core.data.UserPreferences
import com.pulsetv.core.data.VaultHealthState
import com.pulsetv.core.network.DiscoveredTv
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.protocol.KeyDirection
import com.pulsetv.core.protocol.RemoteSessionState
import com.pulsetv.core.protocol.TvTelemetryState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Top-level navigation tabs in Compact mode. */
enum class RemoteTab {
    BASIC,
    ADVANCED
}

/** Right-pane deck selector when unfolded (`Medium` / `Expanded` width classes). */
enum class FoldSecondaryTab {
    QUICK_APPS,
    ADVANCED
}

/** State of mDNS or explicit `/24` subnet TV discovery. */
sealed interface DiscoveryUiState {
    data object Idle : DiscoveryUiState

    data class Scanning(
        val isSubnetScan: Boolean
    ) : DiscoveryUiState

    data class Results(
        val devices: List<DiscoveredTv>,
        val isSubnetScan: Boolean
    ) : DiscoveryUiState

    data class Error(
        val message: String,
        val isLocalNetworkDenied: Boolean = false
    ) : DiscoveryUiState
}

/** State machine for the interactive Pairing v2 modal sheet. */
sealed interface PairingUiState {
    data object Idle : PairingUiState

    data class Connecting(
        val host: String,
        val displayName: String
    ) : PairingUiState

    data class AwaitingPin(
        val host: String,
        val serverName: String,
        val pinError: String? = null,
        val isSubmitting: Boolean = false
    ) : PairingUiState

    data class Paired(
        val displayName: String,
        val host: String
    ) : PairingUiState

    data class Failed(
        val message: String,
        val host: String? = null
    ) : PairingUiState
}

/** Connection state of the strictly opt-in ADB-over-TCP client. */
sealed interface AdbConnectionState {
    data object Idle : AdbConnectionState

    data object Connecting : AdbConnectionState

    data class Connected(
        val banner: String
    ) : AdbConnectionState

    data object AuthorizationRequired : AdbConnectionState

    data class Failed(
        val message: String
    ) : AdbConnectionState
}

/** Snapshot of optional ADB Power Panel data. */
data class AdbUiState(
    val connectionState: AdbConnectionState = AdbConnectionState.Idle,
    val isBusy: Boolean = false,
    val foregroundPackage: String? = null,
    val installedPackages: List<String> = emptyList(),
    val statusMessage: String? = null
)

/** One-shot user-visible notifications emitted by coordinator or ViewModel. */
sealed interface TvUiEvent {
    data class Message(
        val text: String
    ) : TvUiEvent
}

/** Allowlisted actions executed by the opt-in ADB Power Panel. */
sealed interface AdbAction {
    data object RefreshStatus : AdbAction

    data class LaunchPackage(
        val packageName: String
    ) : AdbAction

    data class ForceStopPackage(
        val packageName: String
    ) : AdbAction

    data class SendKey(
        val keyCode: Int
    ) : AdbAction

    data object RebootTv : AdbAction
}

/** CRUD operations on custom quick-launch app shortcuts. */
sealed interface ShortcutAction {
    data class Add(
        val label: String,
        val uri: String
    ) : ShortcutAction

    data class Update(
        val id: String,
        val label: String,
        val uri: String
    ) : ShortcutAction

    data class Delete(
        val id: String
    ) : ShortcutAction
}

/** Typed updates for non-sensitive user preferences. */
sealed interface PreferenceAction {
    data class SetThemeMode(
        val mode: ThemeMode
    ) : PreferenceAction

    data class SetHardwareVolumeIntercept(
        val enabled: Boolean
    ) : PreferenceAction

    data class SetDefaultTouchpadMode(
        val enabled: Boolean
    ) : PreferenceAction

    data class SetWidgetOpacity(
        val percent: Int
    ) : PreferenceAction

    data class SetAllowVpnCustomRoute(
        val enabled: Boolean
    ) : PreferenceAction

    data class SetEnableImeSync(
        val enabled: Boolean
    ) : PreferenceAction

    data class SetEnableAdbControls(
        val enabled: Boolean
    ) : PreferenceAction

    data class AcceptAdbWarningAndEnable(
        val accepted: Boolean
    ) : PreferenceAction
}

/** Combined reactive snapshot published by [TvRemoteCoordinator]. */
data class CoordinatorState(
    val profile: PairedTvProfile? = null,
    val sessionState: RemoteSessionState = RemoteSessionState.Disconnected,
    val telemetry: TvTelemetryState = TvTelemetryState(),
    val networkRoute: NetworkRouteState = NetworkRouteState.Offline,
    val vaultHealth: VaultHealthState = VaultHealthState.Healthy,
    val preferences: UserPreferences = UserPreferences(),
    val appShortcuts: List<AppShortcut> = emptyList(),
    val discoveryState: DiscoveryUiState = DiscoveryUiState.Idle,
    val pairingState: PairingUiState = PairingUiState.Idle,
    val adbState: AdbUiState = AdbUiState(),
    val clientCertFingerprintHex: String? = null,
    val isSmartWaking: Boolean = false
)

/** Actions dispatched to the interactive Pairing v2 state machine. */
sealed interface PairingAction {
    data class Start(
        val host: String,
        val displayName: String,
        val macAddress: String? = null
    ) : PairingAction

    data class SubmitPin(
        val pin: String
    ) : PairingAction

    data object Cancel : PairingAction
}

/**
 * Port interface consumed by `RemoteViewModel` so all ViewModel logic is unit-testable on the JVM
 * without Android Context or real sockets.
 */
interface RemoteCoordinatorPort {
    val state: StateFlow<CoordinatorState>
    val events: SharedFlow<TvUiEvent>

    fun setUiActive(active: Boolean)

    suspend fun sendKey(
        keyCode: Int,
        direction: KeyDirection = KeyDirection.SHORT
    ): Boolean

    suspend fun triggerSmartPower(): Boolean

    suspend fun launchAppLink(uri: String): Boolean

    suspend fun sendText(text: String): Boolean

    suspend fun sendWolPacket(): Boolean

    fun startDiscovery(explicitSubnetScan: Boolean = false)

    suspend fun dispatchPairing(action: PairingAction)

    suspend fun performAdbAction(action: AdbAction)

    suspend fun updatePreference(action: PreferenceAction)

    suspend fun manageShortcut(action: ShortcutAction): Result<Unit>

    suspend fun updateProfileNetwork(
        staticIp: String?,
        macAddress: String?
    )

    suspend fun resetVaultOrPairing(resetCorruptedVault: Boolean)
}
