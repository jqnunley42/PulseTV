package com.pulsetv.core.data

import kotlinx.serialization.Serializable

/** Supported Material 3 color theme modes. */
@Serializable
enum class ThemeMode {
    SYSTEM_DYNAMIC,
    LIGHT,
    DARK,
    AMOLED_BLACK
}

/** Serialized client mTLS certificate and PKCS#8 RSA private key. */
@Serializable
data class StoredClientIdentity(
    val certificateDerBase64: String,
    val privateKeyPkcs8Base64: String,
    val sha256FingerprintHex: String
) {
    override fun toString(): String =
        "StoredClientIdentity(sha256FingerprintHex=$sha256FingerprintHex, " +
            "hasCertificate=${certificateDerBase64.isNotEmpty()}, " +
            "hasPrivateKey=${privateKeyPkcs8Base64.isNotEmpty()})"
}

/** Serialized optional ADB RSA keypair. */
@Serializable
data class StoredAdbIdentity(
    val privateKeyPkcs8Base64: String,
    val publicKeyX509Base64: String
) {
    override fun toString(): String =
        "StoredAdbIdentity(hasPrivateKey=${privateKeyPkcs8Base64.isNotEmpty()}, " +
            "hasPublicKey=${publicKeyX509Base64.isNotEmpty()})"
}

/** Persisted metadata and certificate pin for a paired Android TV device. */
@Serializable
data class PairedTvProfile(
    val id: String = DEFAULT_PROFILE_ID,
    val displayName: String,
    val cachedIp: String,
    val staticIpOverride: String? = null,
    val macAddress: String? = null,
    val pinnedCertSha256Hex: String,
    val pinnedSpkiSha256Hex: String? = null,
    val lastConnectedEpochMs: Long = 0L
) {
    /** Returns the user-pinned static IP when configured, otherwise the last discovered IP. */
    val preferredHost: String
        get() = staticIpOverride?.takeIf { it.isNotBlank() } ?: cachedIp

    companion object {
        const val DEFAULT_PROFILE_ID: String = "default-tv"
    }
}

/** Quick-launch TV app shortcut backed by a deep-link URI or Android package name. */
@Serializable
data class AppShortcut(
    val id: String,
    val label: String,
    val uri: String,
    val isBuiltIn: Boolean = false
)

/** Built-in TV app shortcuts and URI validation rules. */
object DefaultAppShortcuts {
    /** Maximum permitted character length for a custom deep-link URI or package name. */
    const val MAX_URI_LENGTH: Int = 512

    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+$")
    private val DEEP_LINK_URI_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s\\u0000-\\u001F\\u007F]*$")

    /** Built-in shortcut catalog shipped with PulseTV. */
    val all: List<AppShortcut> =
        listOf(
            AppShortcut(id = "youtube", label = "YouTube", uri = "https://www.youtube.com/tv", isBuiltIn = true),
            AppShortcut(id = "netflix", label = "Netflix", uri = "https://www.netflix.com/title", isBuiltIn = true),
            AppShortcut(
                id = "prime-video",
                label = "Prime Video",
                uri = "https://app.primevideo.com",
                isBuiltIn = true
            ),
            AppShortcut(id = "disney-plus", label = "Disney+", uri = "https://www.disneyplus.com", isBuiltIn = true),
            AppShortcut(id = "plex", label = "Plex", uri = "plex://", isBuiltIn = true),
            AppShortcut(id = "jellyfin", label = "Jellyfin", uri = "jellyfin://", isBuiltIn = true),
            AppShortcut(id = "kodi", label = "Kodi", uri = "kodi://", isBuiltIn = true),
            AppShortcut(id = "stremio", label = "Stremio", uri = "stremio://", isBuiltIn = true),
            AppShortcut(id = "settings", label = "Settings", uri = "com.android.tv.settings", isBuiltIn = true)
        )

    /**
     * Validates a custom app-link URI or Android package name.
     *
     * Accepts either a `scheme://...` deep link or a dotted package identifier,
     * rejecting blanks, strings over [MAX_URI_LENGTH], control characters, and whitespace.
     */
    fun isValidAppLinkUri(uri: String): Boolean {
        if (uri.isBlank() || uri.length > MAX_URI_LENGTH) return false
        if (uri.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return false
        return DEEP_LINK_URI_REGEX.matches(uri) || PACKAGE_NAME_REGEX.matches(uri)
    }
}

/** Non-sensitive user preferences persisted in Preferences DataStore. */
@Serializable
data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM_DYNAMIC,
    val hardwareVolumeIntercept: Boolean = true,
    val defaultTouchpadMode: Boolean = false,
    val widgetOpacityPercent: Int = DEFAULT_WIDGET_OPACITY_PERCENT,
    val allowVpnCustomRoute: Boolean = false,
    val enableImeSync: Boolean = true,
    val enableAdbControls: Boolean = false,
    val adbWarningAccepted: Boolean = false,
    val keepScreenOn: Boolean = false,
    val hapticFeedbackEnabled: Boolean = true,
    val foldRemoteOnRight: Boolean = false,
    val autoOpenKeyboardOnTvInput: Boolean = false
) {
    companion object {
        const val MIN_WIDGET_OPACITY_PERCENT: Int = 30
        const val MAX_WIDGET_OPACITY_PERCENT: Int = 100
        const val DEFAULT_WIDGET_OPACITY_PERCENT: Int = 92
    }
}
