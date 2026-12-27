package com.pulsetv.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID

/** Repository managing non-sensitive UI settings and custom TV app shortcuts. */
class PreferencesRepository(
    private val store: KeyValueStore
) {
    private val shortcutMutex = Mutex()
    private val shortcutsSerializer = ListSerializer(AppShortcut.serializer())
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    /** Observable user preferences with safe defaults and clamped bounds. */
    val preferences: Flow<UserPreferences> =
        combine(
            store.flow(StorageKeys.THEME_MODE),
            store.flow(StorageKeys.HARDWARE_VOLUME_INTERCEPT),
            store.flow(StorageKeys.DEFAULT_TOUCHPAD_MODE),
            store.flow(StorageKeys.WIDGET_OPACITY_PERCENT),
            combine(
                store.flow(StorageKeys.ALLOW_VPN_CUSTOM_ROUTE),
                store.flow(StorageKeys.ENABLE_IME_SYNC),
                store.flow(StorageKeys.ENABLE_ADB_CONTROLS),
                store.flow(StorageKeys.ADB_WARNING_ACCEPTED)
            ) { allowVpn, enableIme, enableAdb, adbWarningAccepted ->
                AdvancedPreferenceFlags(
                    allowVpnCustomRoute = allowVpn?.toBooleanStrictOrNull() ?: false,
                    enableImeSync = enableIme?.toBooleanStrictOrNull() ?: true,
                    enableAdbControls = enableAdb?.toBooleanStrictOrNull() ?: false,
                    adbWarningAccepted = adbWarningAccepted?.toBooleanStrictOrNull() ?: false
                )
            }
        ) { themeRaw, hwVolRaw, touchpadRaw, opacityRaw, advanced ->
            UserPreferences(
                themeMode = parseThemeMode(themeRaw),
                hardwareVolumeIntercept = hwVolRaw?.toBooleanStrictOrNull() ?: true,
                defaultTouchpadMode = touchpadRaw?.toBooleanStrictOrNull() ?: false,
                widgetOpacityPercent = parseOpacity(opacityRaw),
                allowVpnCustomRoute = advanced.allowVpnCustomRoute,
                enableImeSync = advanced.enableImeSync,
                enableAdbControls = advanced.enableAdbControls,
                adbWarningAccepted = advanced.adbWarningAccepted
            )
        }

    /** Observable list of user-created custom shortcuts. */
    val customShortcuts: Flow<List<AppShortcut>> =
        store.flow(StorageKeys.CUSTOM_APP_SHORTCUTS).map(::decodeShortcuts)

    /** Observable combined catalog of built-in and custom app shortcuts. */
    val appShortcuts: Flow<List<AppShortcut>> =
        customShortcuts.map { custom -> DefaultAppShortcuts.all + custom }

    suspend fun setThemeMode(mode: ThemeMode) {
        store.put(StorageKeys.THEME_MODE, mode.name)
    }

    suspend fun setHardwareVolumeIntercept(enabled: Boolean) {
        store.put(StorageKeys.HARDWARE_VOLUME_INTERCEPT, enabled.toString())
    }

    suspend fun setDefaultTouchpadMode(enabled: Boolean) {
        store.put(StorageKeys.DEFAULT_TOUCHPAD_MODE, enabled.toString())
    }

    suspend fun setWidgetOpacityPercent(percent: Int) {
        val clamped =
            percent.coerceIn(
                UserPreferences.MIN_WIDGET_OPACITY_PERCENT,
                UserPreferences.MAX_WIDGET_OPACITY_PERCENT
            )
        store.put(StorageKeys.WIDGET_OPACITY_PERCENT, clamped.toString())
    }

    suspend fun setAllowVpnCustomRoute(enabled: Boolean) {
        store.put(StorageKeys.ALLOW_VPN_CUSTOM_ROUTE, enabled.toString())
    }

    suspend fun setEnableImeSync(enabled: Boolean) {
        store.put(StorageKeys.ENABLE_IME_SYNC, enabled.toString())
    }

    suspend fun setEnableAdbControls(enabled: Boolean) {
        store.put(StorageKeys.ENABLE_ADB_CONTROLS, enabled.toString())
    }

    suspend fun setAdbWarningAccepted(accepted: Boolean) {
        store.put(StorageKeys.ADB_WARNING_ACCEPTED, accepted.toString())
    }

    /** Validates and appends a new custom TV app shortcut. */
    suspend fun addCustomShortcut(
        label: String,
        uri: String
    ): AppShortcut {
        val cleanLabel = label.trim()
        val cleanUri = uri.trim()
        require(cleanLabel.isNotEmpty()) { "Shortcut label must not be blank" }
        require(DefaultAppShortcuts.isValidAppLinkUri(cleanUri)) {
            "Shortcut URI must be a valid deep-link URI or Android package name"
        }
        val shortcut =
            AppShortcut(
                id = UUID.randomUUID().toString(),
                label = cleanLabel,
                uri = cleanUri,
                isBuiltIn = false
            )
        shortcutMutex.withLock {
            val current = decodeShortcuts(store.get(StorageKeys.CUSTOM_APP_SHORTCUTS))
            saveShortcutsLocked(current + shortcut)
        }
        return shortcut
    }

    /** Updates an existing custom shortcut by [id]. Returns `false` if not found. */
    suspend fun updateCustomShortcut(
        id: String,
        label: String,
        uri: String
    ): Boolean {
        val cleanLabel = label.trim()
        val cleanUri = uri.trim()
        require(cleanLabel.isNotEmpty()) { "Shortcut label must not be blank" }
        require(DefaultAppShortcuts.isValidAppLinkUri(cleanUri)) {
            "Shortcut URI must be a valid deep-link URI or Android package name"
        }
        return shortcutMutex.withLock {
            val current = decodeShortcuts(store.get(StorageKeys.CUSTOM_APP_SHORTCUTS))
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return@withLock false
            val updated = current.toMutableList()
            updated[index] = current[index].copy(label = cleanLabel, uri = cleanUri)
            saveShortcutsLocked(updated)
            true
        }
    }

    /** Removes a custom shortcut by [id]. Returns `false` if not found. */
    suspend fun removeCustomShortcut(id: String): Boolean =
        shortcutMutex.withLock {
            val current = decodeShortcuts(store.get(StorageKeys.CUSTOM_APP_SHORTCUTS))
            val filtered = current.filterNot { it.id == id }
            if (filtered.size == current.size) return@withLock false
            saveShortcutsLocked(filtered)
            true
        }

    private suspend fun saveShortcutsLocked(shortcuts: List<AppShortcut>) {
        val encoded = json.encodeToString(shortcutsSerializer, shortcuts)
        store.put(StorageKeys.CUSTOM_APP_SHORTCUTS, encoded)
    }

    private fun decodeShortcuts(raw: String?): List<AppShortcut> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            json
                .decodeFromString(shortcutsSerializer, raw)
                .filter { !it.isBuiltIn && DefaultAppShortcuts.isValidAppLinkUri(it.uri) }
        } catch (ignored: SerializationException) {
            emptyList()
        }
    }

    private fun parseThemeMode(raw: String?): ThemeMode =
        raw?.let { candidate ->
            ThemeMode.entries.firstOrNull { it.name == candidate }
        } ?: ThemeMode.SYSTEM_DYNAMIC

    private fun parseOpacity(raw: String?): Int {
        val parsed = raw?.toIntOrNull() ?: UserPreferences.DEFAULT_WIDGET_OPACITY_PERCENT
        return parsed.coerceIn(
            UserPreferences.MIN_WIDGET_OPACITY_PERCENT,
            UserPreferences.MAX_WIDGET_OPACITY_PERCENT
        )
    }

    private data class AdvancedPreferenceFlags(
        val allowVpnCustomRoute: Boolean,
        val enableImeSync: Boolean,
        val enableAdbControls: Boolean,
        val adbWarningAccepted: Boolean
    )
}
