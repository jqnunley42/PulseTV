package com.pulsetv.app.ui

import com.pulsetv.app.coordinator.AdbUiState
import com.pulsetv.app.coordinator.DiscoveryUiState
import com.pulsetv.app.coordinator.FoldSecondaryTab
import com.pulsetv.app.coordinator.PairingUiState
import com.pulsetv.app.coordinator.RemoteTab
import com.pulsetv.app.update.UpdateCheckUiState
import com.pulsetv.core.data.AppShortcut
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.data.UserPreferences
import com.pulsetv.core.data.VaultHealthState
import com.pulsetv.core.network.NetworkRouteState
import com.pulsetv.core.protocol.RemoteSessionState
import com.pulsetv.core.protocol.TvKeyCodes
import com.pulsetv.core.protocol.TvTelemetryState

/** Android KEYCODE_SPACE value (not declared in `TvKeyCodes`). */
const val KEYCODE_SPACE: Int = 62

/** Descriptor for a remote control button rendered inside the searchable Advanced Mode deck. */
data class KeyButtonSpec(
    val label: String,
    val keyCode: Int,
    val category: String,
    val searchTerms: String = label
)

/** Immutable UI state rendered by [com.pulsetv.app.ui.screens.PulseTvApp]. */
data class RemoteUiState(
    val profile: PairedTvProfile? = null,
    val profiles: List<PairedTvProfile> = emptyList(),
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
    val isSmartWaking: Boolean = false,
    val sleepTimerRemainingSec: Int? = null,
    val activeTab: RemoteTab = RemoteTab.BASIC,
    val foldSecondaryTab: FoldSecondaryTab = FoldSecondaryTab.QUICK_APPS,
    val touchpadMode: Boolean = false,
    val advancedSearchQuery: String = "",
    val showKeyboardSheet: Boolean = false,
    val showSettingsSheet: Boolean = false,
    val showPairingSheet: Boolean = false,
    val showAdbWarningDialog: Boolean = false,
    val rawKeycodeInput: String = "",
    val rawKeycodeError: String? = null,
    val shortcutEditorError: String? = null,
    val updateCheckState: UpdateCheckUiState = UpdateCheckUiState.Idle
) {
    /** `true` when device is cellular-only and user has not opted into VPN/custom routing. */
    val showCellularBanner: Boolean
        get() = networkRoute is NetworkRouteState.CellularOnly && !preferences.allowVpnCustomRoute

    /** `true` when OS denied local network permission. */
    val showLocalNetworkBanner: Boolean
        get() = networkRoute is NetworkRouteState.LocalNetworkRestricted

    /** `true` when the TV presented a different TLS certificate than the pinned TOFU identity. */
    val showPinMismatchBanner: Boolean
        get() = sessionState is RemoteSessionState.PinMismatch

    /** `true` when the Tink/Keystore vault needs user-acknowledged reset. */
    val showVaultCorruptedBanner: Boolean
        get() = vaultHealth is VaultHealthState.CorruptedResetRequired

    /** `true` when the opt-in ADB Power Panel may be rendered and queried. */
    val isAdbPanelEnabled: Boolean
        get() = preferences.enableAdbControls && preferences.adbWarningAccepted

    /** Human-readable connection label shown in the slim top status header. */
    val statusLabel: String
        get() =
            when {
                showVaultCorruptedBanner -> "Keystore reset required"
                profile == null -> "Not paired"
                showPinMismatchBanner -> "Certificate mismatch"
                showLocalNetworkBanner -> "Permission needed"
                showCellularBanner -> "On cellular"
                isSmartWaking -> "Waking TV…"
                sessionState == RemoteSessionState.Ready -> "Connected"
                sessionState is RemoteSessionState.Connecting -> "Connecting…"
                sessionState is RemoteSessionState.Handshaking -> "Securing…"
                sessionState is RemoteSessionState.Reconnecting -> "Reconnecting…"
                sessionState is RemoteSessionState.StandbyOffline -> "Standby · tap to wake"
                sessionState is RemoteSessionState.Failed -> "Connection failed"
                else -> "Standby"
            }

    /** Human-readable active TV app label derived from IME/ADB foreground package telemetry. */
    val activeAppLabel: String?
        get() {
            val pkg = telemetry.foregroundPackage ?: adbState.foregroundPackage ?: return null
            return TvAppNameFormatter.format(pkg)
        }

    /** Human-readable live TV volume badge (`Vol 18` or `Muted`), hiding bogus `0/0` eARC readings. */
    val volumeBadge: String?
        get() {
            val vol = telemetry.volume ?: return null
            return when {
                vol.isMuted -> "Muted"
                vol.max <= 0 && vol.level == 0 -> null
                else -> "Vol ${vol.level}"
            }
        }

    /** Formatted sleep timer badge (e.g. `28m` or `45s`), or `null` when inactive. */
    val sleepTimerBadge: String?
        get() {
            val sec = sleepTimerRemainingSec ?: return null
            if (sec <= 0) return null
            val mins = (sec + 59) / 60
            return if (sec >= 60) "${mins}m" else "${sec}s"
        }
}

/** Formats common Android TV package names into friendly app titles for header & status cards. */
object TvAppNameFormatter {
    private val knownPackages: Map<String, String> =
        mapOf(
            "com.google.android.youtube.tv" to "YouTube",
            "com.google.android.youtube.tvkids" to "YouTube Kids",
            "com.netflix.ninja" to "Netflix",
            "com.amazon.amazonvideo.livingroom" to "Prime Video",
            "com.disney.disneyplus" to "Disney+",
            "com.plexapp.android" to "Plex",
            "org.jellyfin.androidtv" to "Jellyfin",
            "org.xbmc.kodi" to "Kodi",
            "com.stremio.one" to "Stremio",
            "com.hbo.hbonow" to "Max",
            "com.wbd.stream" to "Max",
            "com.apple.atve.androidtv.appletv" to "Apple TV",
            "com.hulu.livingroomplus" to "Hulu",
            "com.spotify.tv.android" to "Spotify",
            "com.google.android.apps.tv.launcherx" to "Google TV",
            "com.google.android.tvlauncher" to "Google TV",
            "com.android.tv.settings" to "Settings"
        )

    fun format(packageName: String): String {
        val clean = packageName.trim()
        if (clean.isEmpty()) return ""
        knownPackages[clean]?.let { return it }
        val last = clean.substringAfterLast('.').replace('_', ' ').trim()
        return last.replaceFirstChar { ch -> ch.uppercaseChar() }
    }
}

/** Static catalog of all Advanced Mode controls grouped into categorized sections. */
object AdvancedControlCatalog {
    val systemControls: List<KeyButtonSpec> =
        listOf(
            KeyButtonSpec("Settings", TvKeyCodes.SETTINGS, "TCL / System", "settings preferences"),
            KeyButtonSpec("TCL Gear", TvKeyCodes.NOTIFICATION_TCL_GEAR, "TCL / System", "tcl gear quick menu picture"),
            KeyButtonSpec("Menu", TvKeyCodes.MENU, "TCL / System", "menu options"),
            KeyButtonSpec("Info", TvKeyCodes.INFO, "TCL / System", "info details banner"),
            KeyButtonSpec("Guide", TvKeyCodes.GUIDE, "TCL / System", "guide epg tv"),
            KeyButtonSpec("Captions", TvKeyCodes.CAPTIONS, "TCL / System", "captions subtitles cc"),
            KeyButtonSpec("Audio Track", TvKeyCodes.MEDIA_AUDIO_TRACK, "TCL / System", "audio track language sound"),
            KeyButtonSpec("Audio Desc", TvKeyCodes.TV_AUDIO_DESCRIPTION, "TCL / System", "audio description"),
            KeyButtonSpec("Zoom / Aspect", TvKeyCodes.TV_ZOOM_MODE, "TCL / System", "zoom aspect picture ratio"),
            KeyButtonSpec("App Switcher", TvKeyCodes.APP_SWITCH, "TCL / System", "recents app switcher"),
            KeyButtonSpec("All Apps", TvKeyCodes.ALL_APPS, "TCL / System", "all apps drawer"),
            KeyButtonSpec("Search", TvKeyCodes.SEARCH, "TCL / System", "search find"),
            KeyButtonSpec("Assistant", TvKeyCodes.VOICE_ASSIST, "TCL / System", "google assistant voice")
        )

    val directInputs: List<KeyButtonSpec> =
        listOf(
            KeyButtonSpec("HDMI 1", TvKeyCodes.TV_INPUT_HDMI_1, "Inputs", "hdmi 1 input"),
            KeyButtonSpec("HDMI 2", TvKeyCodes.TV_INPUT_HDMI_2, "Inputs", "hdmi 2 input"),
            KeyButtonSpec("HDMI 3", TvKeyCodes.TV_INPUT_HDMI_3, "Inputs", "hdmi 3 input"),
            KeyButtonSpec("HDMI 4", TvKeyCodes.TV_INPUT_HDMI_4, "Inputs", "hdmi 4 input"),
            KeyButtonSpec("TV / Tuner", TvKeyCodes.TV, "Inputs", "tv tuner live antenna"),
            KeyButtonSpec("Input Picker", TvKeyCodes.TV_INPUT, "Inputs", "input source picker")
        )

    val mediaTransport: List<KeyButtonSpec> =
        listOf(
            KeyButtonSpec("Skip -10s", TvKeyCodes.MEDIA_SKIP_BACKWARD, "Media", "skip back 10s replay"),
            KeyButtonSpec("Skip +10s", TvKeyCodes.MEDIA_SKIP_FORWARD, "Media", "skip forward 10s"),
            KeyButtonSpec("Rewind", TvKeyCodes.MEDIA_REWIND, "Media", "rewind back"),
            KeyButtonSpec("Fast Forward", TvKeyCodes.MEDIA_FAST_FORWARD, "Media", "fast forward ff"),
            KeyButtonSpec("Previous", TvKeyCodes.MEDIA_PREVIOUS, "Media", "previous track skip"),
            KeyButtonSpec("Next", TvKeyCodes.MEDIA_NEXT, "Media", "next track skip"),
            KeyButtonSpec("Stop", TvKeyCodes.MEDIA_STOP, "Media", "stop"),
            KeyButtonSpec("Play", TvKeyCodes.MEDIA_PLAY, "Media", "play"),
            KeyButtonSpec("Pause", TvKeyCodes.MEDIA_PAUSE, "Media", "pause"),
            KeyButtonSpec("Record", TvKeyCodes.MEDIA_RECORD, "Media", "record dvr")
        )

    val numberPad: List<KeyButtonSpec> =
        listOf(
            KeyButtonSpec("1", TvKeyCodes.KEY_1, "Numbers", "number 1 digit"),
            KeyButtonSpec("2", TvKeyCodes.KEY_2, "Numbers", "number 2 digit"),
            KeyButtonSpec("3", TvKeyCodes.KEY_3, "Numbers", "number 3 digit"),
            KeyButtonSpec("4", TvKeyCodes.KEY_4, "Numbers", "number 4 digit"),
            KeyButtonSpec("5", TvKeyCodes.KEY_5, "Numbers", "number 5 digit"),
            KeyButtonSpec("6", TvKeyCodes.KEY_6, "Numbers", "number 6 digit"),
            KeyButtonSpec("7", TvKeyCodes.KEY_7, "Numbers", "number 7 digit"),
            KeyButtonSpec("8", TvKeyCodes.KEY_8, "Numbers", "number 8 digit"),
            KeyButtonSpec("9", TvKeyCodes.KEY_9, "Numbers", "number 9 digit"),
            KeyButtonSpec("0", TvKeyCodes.KEY_0, "Numbers", "number 0 digit")
        )

    val channelKeys: List<KeyButtonSpec> =
        listOf(
            KeyButtonSpec("Ch +", TvKeyCodes.CHANNEL_UP, "Channels", "channel up ch+"),
            KeyButtonSpec("Ch -", TvKeyCodes.CHANNEL_DOWN, "Channels", "channel down ch-"),
            KeyButtonSpec("Last Ch", TvKeyCodes.LAST_CHANNEL, "Channels", "last previous channel")
        )

    val colorKeys: List<KeyButtonSpec> =
        listOf(
            KeyButtonSpec("Red", TvKeyCodes.PROG_RED, "Color Keys", "red color button"),
            KeyButtonSpec("Green", TvKeyCodes.PROG_GREEN, "Color Keys", "green color button"),
            KeyButtonSpec("Yellow", TvKeyCodes.PROG_YELLOW, "Color Keys", "yellow color button"),
            KeyButtonSpec("Blue", TvKeyCodes.PROG_BLUE, "Color Keys", "blue color button")
        )

    val powerControls: List<KeyButtonSpec> =
        listOf(
            KeyButtonSpec("Wake", TvKeyCodes.WAKEUP, "Power", "wake on wakeup"),
            KeyButtonSpec("Sleep", TvKeyCodes.SLEEP, "Power", "sleep standby off"),
            KeyButtonSpec("Toggle Power", TvKeyCodes.POWER, "Power", "power toggle on off")
        )

    /** Returns `true` when [query] matches the item label, category, or search keywords. */
    fun matchesQuery(
        query: String,
        label: String,
        category: String,
        extraTerms: String = ""
    ): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return true
        val haystack = "$label $category $extraTerms".lowercase()
        return trimmed.lowercase().split(' ').all { token -> haystack.contains(token) }
    }

    /** Filters a list of [KeyButtonSpec] items using the current search query. */
    fun filterButtons(
        items: List<KeyButtonSpec>,
        query: String
    ): List<KeyButtonSpec> = items.filter { spec -> matchesQuery(query, spec.label, spec.category, spec.searchTerms) }
}
