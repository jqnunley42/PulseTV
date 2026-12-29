package com.pulsetv.core.protocol

/** Key press direction matching Android TV Remote v2 `RemoteDirection`. */
enum class KeyDirection {
    SHORT,
    START_LONG,
    END_LONG
}

/** Device metadata reported by the TV in `RemoteConfigure`. */
data class TvDeviceInfo(
    val model: String = "",
    val vendor: String = "",
    val appVersion: String = ""
)

/** Current TV volume state reported in `RemoteSetVolumeLevel`. */
data class TvVolumeState(
    val level: Int = 0,
    val max: Int = 100,
    val isMuted: Boolean = false
)

/** Sanitized protocol diagnostic entry (never contains keys, PINs, URLs, or IME text). */
data class ProtocolLogEntry(
    val timestampMs: Long,
    val tag: String,
    val message: String
)

/** Immutable snapshot of live Remote v2 telemetry and bounded sanitized logs. */
data class TvTelemetryState(
    val isAwake: Boolean? = null,
    val volume: TvVolumeState? = null,
    val foregroundPackage: String? = null,
    val deviceInfo: TvDeviceInfo? = null,
    val imeCounter: Int = 0,
    val imeFieldCounter: Int = 0,
    val imeShowNonce: Long = 0L,
    val lastInboundMs: Long = 0L,
    val estimatedRttMs: Long? = null,
    val logs: List<ProtocolLogEntry> = emptyList()
)

/** Categorized non-pin failure causes for a Remote v2 session. */
enum class ProtocolFailureReason {
    TIMEOUT,
    IO_ERROR,
    PROTOCOL_ERROR,
    TLS_ERROR,
    LOCAL_NETWORK_DENIED,
    INVALID_STATE
}

/** Connection state machine for [TvRemoteSession]. */
sealed interface RemoteSessionState {
    /** No active socket or supervisory loop is running. */
    data object Disconnected : RemoteSessionState

    /** Opening TCP + TLS transport to port 6466. */
    data object Connecting : RemoteSessionState

    /** TLS succeeded; awaiting `RemoteConfigure` and `RemoteSetActive` handshake. */
    data object Handshaking : RemoteSessionState

    /** Control session is ready for key, app-link, and IME commands. */
    data object Ready : RemoteSessionState

    /** Waiting before the next exponential-backoff reconnection attempt. */
    data class Reconnecting(
        val attempt: Int,
        val nextDelayMs: Long
    ) : RemoteSessionState

    /**
     * Auto-reconnect paused after [attempts] consecutive offline failures to preserve battery and
     * allow 1 Hz LTPO display idle; wakes immediately on any user control tap or Wi-Fi change.
     */
    data class StandbyOffline(
        val attempts: Int
    ) : RemoteSessionState

    /** Server certificate failed TOFU pin verification; auto-reconnect is permanently halted. */
    data class PinMismatch(
        val expectedCertHex: String,
        val actualCertHex: String
    ) : RemoteSessionState

    /** Session terminated due to a fatal or non-retrying error. */
    data class Failed(
        val reason: ProtocolFailureReason,
        val message: String
    ) : RemoteSessionState
}

/** Bitmask feature flags exchanged in `RemoteConfigure` and `RemoteSetActive`. */
object RemoteFeatureFlags {
    const val PING: Int = 1
    const val KEY: Int = 2
    const val IME: Int = 4
    const val VOICE: Int = 8
    const val UNKNOWN_1: Int = 16
    const val POWER: Int = 32
    const val VOLUME: Int = 64
    const val APP_LINK: Int = 512
}

/** Common AOSP and TCL vendor-aligned key codes for [TvRemoteSession.sendKey]. */
object TvKeyCodes {
    const val MIN_KEY_CODE: Int = 0
    const val MAX_KEY_CODE: Int = 999

    const val HOME: Int = 3
    const val BACK: Int = 4
    const val KEY_0: Int = 7
    const val KEY_1: Int = 8
    const val KEY_2: Int = 9
    const val KEY_3: Int = 10
    const val KEY_4: Int = 11
    const val KEY_5: Int = 12
    const val KEY_6: Int = 13
    const val KEY_7: Int = 14
    const val KEY_8: Int = 15
    const val KEY_9: Int = 16
    const val DPAD_UP: Int = 19
    const val DPAD_DOWN: Int = 20
    const val DPAD_LEFT: Int = 21
    const val DPAD_RIGHT: Int = 22
    const val DPAD_CENTER: Int = 23
    const val VOLUME_UP: Int = 24
    const val VOLUME_DOWN: Int = 25
    const val POWER: Int = 26
    const val ENTER: Int = 66
    const val DEL: Int = 67
    const val MENU: Int = 82
    const val NOTIFICATION_TCL_GEAR: Int = 83
    const val SEARCH: Int = 84
    const val MEDIA_PLAY_PAUSE: Int = 85
    const val MEDIA_STOP: Int = 86
    const val MEDIA_NEXT: Int = 87
    const val MEDIA_PREVIOUS: Int = 88
    const val MEDIA_REWIND: Int = 89
    const val MEDIA_FAST_FORWARD: Int = 90
    const val MUTE: Int = 91
    const val MEDIA_PLAY: Int = 126
    const val MEDIA_PAUSE: Int = 127
    const val MEDIA_RECORD: Int = 130
    const val VOLUME_MUTE: Int = 164
    const val INFO: Int = 165
    const val CHANNEL_UP: Int = 166
    const val CHANNEL_DOWN: Int = 167
    const val TV: Int = 170
    const val GUIDE: Int = 172
    const val CAPTIONS: Int = 175
    const val SETTINGS: Int = 176
    const val TV_POWER: Int = 177
    const val TV_INPUT: Int = 178
    const val PROG_RED: Int = 183
    const val PROG_GREEN: Int = 184
    const val PROG_YELLOW: Int = 185
    const val PROG_BLUE: Int = 186
    const val APP_SWITCH: Int = 187
    const val MEDIA_AUDIO_TRACK: Int = 222
    const val SLEEP: Int = 223
    const val WAKEUP: Int = 224
    const val LAST_CHANNEL: Int = 229
    const val VOICE_ASSIST: Int = 231
    const val TV_INPUT_HDMI_1: Int = 243
    const val TV_INPUT_HDMI_2: Int = 244
    const val TV_INPUT_HDMI_3: Int = 245
    const val TV_INPUT_HDMI_4: Int = 246
    const val TV_AUDIO_DESCRIPTION: Int = 252
    const val TV_ZOOM_MODE: Int = 255
    const val MEDIA_SKIP_FORWARD: Int = 272
    const val MEDIA_SKIP_BACKWARD: Int = 273
    const val ALL_APPS: Int = 284
}

/** Default TCP port for Android TV Remote Protocol v2 control sessions. */
const val DEFAULT_REMOTE_PORT: Int = 6466

/** Default cap on consecutive offline reconnect attempts before entering [RemoteSessionState.StandbyOffline]. */
const val DEFAULT_MAX_RECONNECT_ATTEMPTS: Int = 8

/** Configuration for [TvRemoteSession]. */
data class RemoteSessionConfig(
    val host: String,
    val port: Int = DEFAULT_REMOTE_PORT,
    val clientIdentity: ClientIdentity,
    val expectedServerPin: ServerCertificatePin,
    val enableIme: Boolean = true,
    val connectTimeoutMs: Int = 4_000,
    val socketReadTimeoutMs: Int = 15_000,
    val watchdogTimeoutMs: Long = 16_000L,
    val watchdogPollIntervalMs: Long = 2_000L,
    val maxReconnectAttempts: Int = DEFAULT_MAX_RECONNECT_ATTEMPTS,
    val packageName: String = "com.pulsetv.app",
    val appVersion: String = "1.1.0",
    val deviceModel: String = "PulseTV",
    val deviceVendor: String = "Google",
    val autoReconnect: Boolean = true
) {
    init {
        require(host.isNotBlank()) { "host must not be blank" }
        require(port in 1..65_535) { "port must be in 1..65535" }
        require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive" }
        require(socketReadTimeoutMs > 0) { "socketReadTimeoutMs must be positive" }
        require(watchdogTimeoutMs > 0L) { "watchdogTimeoutMs must be positive" }
        require(watchdogPollIntervalMs > 0L) { "watchdogPollIntervalMs must be positive" }
        require(maxReconnectAttempts >= 0) { "maxReconnectAttempts must be non-negative" }
    }
}
