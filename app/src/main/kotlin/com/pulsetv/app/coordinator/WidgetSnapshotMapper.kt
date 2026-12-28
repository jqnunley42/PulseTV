package com.pulsetv.app.coordinator

import com.pulsetv.core.data.VaultHealthState
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.protocol.RemoteSessionState
import com.pulsetv.core.protocol.TvVolumeState

private const val MAX_WIDGET_SHORTCUTS: Int = 4

/** Maps reactive [CoordinatorState] snapshots into serializable [WidgetSnapshot] payloads. */
internal object WidgetSnapshotMapper {
    fun map(
        state: CoordinatorState,
        forceWifiNeeded: Boolean = false
    ): WidgetSnapshot {
        val wifiNeeded = forceWifiNeeded || isWifiBlocked(state)
        val label = if (forceWifiNeeded) "Wi-Fi needed" else resolveConnectionLabel(state, wifiNeeded)
        val volume = state.telemetry.volume
        return WidgetSnapshot(
            tvName = state.profile?.displayName ?: "PulseTV",
            connectionLabel = label,
            isConnected = state.sessionState == RemoteSessionState.Ready && !wifiNeeded,
            needsWifi = wifiNeeded,
            volumeLabel = formatVolumeLabel(volume, forceWifiNeeded),
            isMuted = volume?.isMuted ?: false,
            opacityPercent = state.preferences.widgetOpacityPercent,
            shortcuts = state.appShortcuts.take(MAX_WIDGET_SHORTCUTS)
        )
    }

    fun isWifiBlocked(state: CoordinatorState): Boolean =
        state.networkRoute is NetworkRouteState.CellularOnly &&
            !state.preferences.allowVpnCustomRoute

    private fun resolveConnectionLabel(
        state: CoordinatorState,
        wifiNeeded: Boolean
    ): String {
        val blockedLabel = resolveBlockedLabel(state, wifiNeeded)
        if (blockedLabel != null) return blockedLabel
        return resolveSessionLabel(state.sessionState, state.isSmartWaking)
    }

    private fun resolveBlockedLabel(
        state: CoordinatorState,
        wifiNeeded: Boolean
    ): String? =
        when {
            state.vaultHealth is VaultHealthState.CorruptedResetRequired -> "Keystore reset"
            state.profile == null -> "Not paired"
            wifiNeeded -> "Wi-Fi needed"
            state.networkRoute is NetworkRouteState.LocalNetworkRestricted -> "Permission needed"
            else -> null
        }

    private fun resolveSessionLabel(
        sessionState: RemoteSessionState,
        isSmartWaking: Boolean
    ): String =
        when {
            isSmartWaking -> "Waking TV"
            sessionState == RemoteSessionState.Ready -> "Connected"
            sessionState is RemoteSessionState.PinMismatch -> "Cert changed"
            isConnectingState(sessionState) -> "Connecting"
            else -> "Standby"
        }

    private fun isConnectingState(sessionState: RemoteSessionState): Boolean =
        sessionState is RemoteSessionState.Connecting ||
            sessionState is RemoteSessionState.Handshaking ||
            sessionState is RemoteSessionState.Reconnecting

    private fun formatVolumeLabel(
        volume: TvVolumeState?,
        rawLevelOnly: Boolean
    ): String? =
        when {
            volume == null -> null
            !rawLevelOnly && volume.isMuted -> "Muted"
            volume.max <= 0 && volume.level == 0 -> null
            else -> "Vol ${volume.level}"
        }
}
