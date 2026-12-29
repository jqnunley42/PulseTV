package com.pulsetv.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID

/** Repository managing non-sensitive UI settings, shortcut pinning, and custom TV app shortcuts. */
class PreferencesRepository(
    private val store: KeyValueStore
) {
    private val shortcutMutex = Mutex()
    private val shortcutsSerializer = ListSerializer(AppShortcut.serializer())
    private val stringListSerializer = ListSerializer(String.serializer())
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private val corePrefsFlow: Flow<CorePreferenceValues> =
        combine(
            store.flow(StorageKeys.THEME_MODE),
            store.flow(StorageKeys.HARDWARE_VOLUME_INTERCEPT),
            store.flow(StorageKeys.DEFAULT_TOUCHPAD_MODE),
            store.flow(StorageKeys.WIDGET_OPACITY_PERCENT)
        ) { themeRaw, hwVolRaw, touchpadRaw, opacityRaw ->
            CorePreferenceValues(
                themeMode = parseThemeMode(themeRaw),
                hardwareVolumeIntercept = hwVolRaw?.toBooleanStrictOrNull() ?: true,
                defaultTouchpadMode = touchpadRaw?.toBooleanStrictOrNull() ?: false,
                widgetOpacityPercent = parseOpacity(opacityRaw)
            )
        }

    private val advancedPrefsFlow: Flow<AdvancedPreferenceFlags> =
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

    private val polishPrefsFlow: Flow<PolishPreferenceFlags> =
        combine(
            store.flow(StorageKeys.KEEP_SCREEN_ON),
            store.flow(StorageKeys.HAPTIC_FEEDBACK_ENABLED),
            store.flow(StorageKeys.FOLD_REMOTE_ON_RIGHT),
            store.flow(StorageKeys.AUTO_OPEN_KEYBOARD_ON_TV_INPUT)
        ) { keepScreenOn, haptics, foldRight, autoKeyboard ->
            PolishPreferenceFlags(
                keepScreenOn = keepScreenOn?.toBooleanStrictOrNull() ?: false,
                hapticFeedbackEnabled = haptics?.toBooleanStrictOrNull() ?: true,
                foldRemoteOnRight = foldRight?.toBooleanStrictOrNull() ?: false,
                autoOpenKeyboardOnTvInput = autoKeyboard?.toBooleanStrictOrNull() ?: false
            )
        }

    /** Observable user preferences with safe defaults and clamped bounds. */
    val preferences: Flow<UserPreferences> =
        combine(corePrefsFlow, advancedPrefsFlow, polishPrefsFlow) { core, advanced, polish ->
            UserPreferences(
                themeMode = core.themeMode,
                hardwareVolumeIntercept = core.hardwareVolumeIntercept,
                defaultTouchpadMode = core.defaultTouchpadMode,
                widgetOpacityPercent = core.widgetOpacityPercent,
                allowVpnCustomRoute = advanced.allowVpnCustomRoute,
                enableImeSync = advanced.enableImeSync,
                enableAdbControls = advanced.enableAdbControls,
                adbWarningAccepted = advanced.adbWarningAccepted,
                keepScreenOn = polish.keepScreenOn,
                hapticFeedbackEnabled = polish.hapticFeedbackEnabled,
                foldRemoteOnRight = polish.foldRemoteOnRight,
                autoOpenKeyboardOnTvInput = polish.autoOpenKeyboardOnTvInput
            )
        }

    /** Observable list of user-created custom shortcuts. */
    val customShortcuts: Flow<List<AppShortcut>> =
        store.flow(StorageKeys.CUSTOM_APP_SHORTCUTS).map(::decodeShortcuts)

    /** Observable ordered list of pinned shortcut IDs promoted to the front of Quick Apps & Widget. */
    val pinnedShortcutIds: Flow<List<String>> =
        store.flow(StorageKeys.PINNED_SHORTCUT_IDS).map(::decodePinnedIds)

    /** Observable combined catalog of built-in and custom app shortcuts, ordered with pinned apps first. */
    val appShortcuts: Flow<List<AppShortcut>> =
        combine(customShortcuts, pinnedShortcutIds) { custom, pinned ->
            orderShortcutsWithPins(DefaultAppShortcuts.all + custom, pinned)
        }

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

    suspend fun setKeepScreenOn(enabled: Boolean) {
        store.put(StorageKeys.KEEP_SCREEN_ON, enabled.toString())
    }

    suspend fun setHapticFeedbackEnabled(enabled: Boolean) {
        store.put(StorageKeys.HAPTIC_FEEDBACK_ENABLED, enabled.toString())
    }

    suspend fun setFoldRemoteOnRight(enabled: Boolean) {
        store.put(StorageKeys.FOLD_REMOTE_ON_RIGHT, enabled.toString())
    }

    suspend fun setAutoOpenKeyboardOnTvInput(enabled: Boolean) {
        store.put(StorageKeys.AUTO_OPEN_KEYBOARD_ON_TV_INPUT, enabled.toString())
    }

    /** Promotes [shortcutId] to the very front of Quick Apps and the Home Screen Widget. */
    suspend fun pinShortcutToTop(shortcutId: String) {
        val cleanId = shortcutId.trim()
        if (cleanId.isEmpty()) return
        shortcutMutex.withLock {
            val current = decodePinnedIds(store.get(StorageKeys.PINNED_SHORTCUT_IDS))
            val updated = (listOf(cleanId) + current.filterNot { it == cleanId }).take(MAX_PINNED_SHORTCUTS)
            store.put(StorageKeys.PINNED_SHORTCUT_IDS, json.encodeToString(stringListSerializer, updated))
        }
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
            val pinned = decodePinnedIds(store.get(StorageKeys.PINNED_SHORTCUT_IDS))
            if (pinned.contains(id)) {
                store.put(
                    StorageKeys.PINNED_SHORTCUT_IDS,
                    json.encodeToString(stringListSerializer, pinned.filterNot { it == id })
                )
            }
            true
        }

    /** Restores user preferences, validated custom shortcuts, and pinned shortcut IDs from a portable backup. */
    suspend fun restoreFromBackup(
        restoredPreferences: UserPreferences,
        restoredCustomShortcuts: List<AppShortcut>,
        restoredPinnedIds: List<String>
    ) {
        setThemeMode(restoredPreferences.themeMode)
        setHardwareVolumeIntercept(restoredPreferences.hardwareVolumeIntercept)
        setDefaultTouchpadMode(restoredPreferences.defaultTouchpadMode)
        setWidgetOpacityPercent(restoredPreferences.widgetOpacityPercent)
        setAllowVpnCustomRoute(restoredPreferences.allowVpnCustomRoute)
        setEnableImeSync(restoredPreferences.enableImeSync)
        setEnableAdbControls(restoredPreferences.enableAdbControls && restoredPreferences.adbWarningAccepted)
        setAdbWarningAccepted(restoredPreferences.adbWarningAccepted)
        setKeepScreenOn(restoredPreferences.keepScreenOn)
        setHapticFeedbackEnabled(restoredPreferences.hapticFeedbackEnabled)
        setFoldRemoteOnRight(restoredPreferences.foldRemoteOnRight)
        setAutoOpenKeyboardOnTvInput(restoredPreferences.autoOpenKeyboardOnTvInput)
        shortcutMutex.withLock {
            val sanitizedCustom =
                restoredCustomShortcuts
                    .filter { it.label.isNotBlank() && DefaultAppShortcuts.isValidAppLinkUri(it.uri) }
                    .map { it.copy(isBuiltIn = false) }
                    .distinctBy { it.id }
            saveShortcutsLocked(sanitizedCustom)
            val cleanPins =
                restoredPinnedIds
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .take(MAX_PINNED_SHORTCUTS)
            store.put(StorageKeys.PINNED_SHORTCUT_IDS, json.encodeToString(stringListSerializer, cleanPins))
        }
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

    private fun decodePinnedIds(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString(stringListSerializer, raw).distinct()
        } catch (ignored: SerializationException) {
            emptyList()
        }
    }

    private fun orderShortcutsWithPins(
        all: List<AppShortcut>,
        pinnedIds: List<String>
    ): List<AppShortcut> {
        if (pinnedIds.isEmpty()) return all
        val byId = all.associateBy { it.id }
        val pinned = pinnedIds.mapNotNull { byId[it] }
        val pinnedSet = pinned.mapTo(HashSet()) { it.id }
        return pinned + all.filterNot { pinnedSet.contains(it.id) }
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

    private data class CorePreferenceValues(
        val themeMode: ThemeMode,
        val hardwareVolumeIntercept: Boolean,
        val defaultTouchpadMode: Boolean,
        val widgetOpacityPercent: Int
    )

    private data class AdvancedPreferenceFlags(
        val allowVpnCustomRoute: Boolean,
        val enableImeSync: Boolean,
        val enableAdbControls: Boolean,
        val adbWarningAccepted: Boolean
    )

    private data class PolishPreferenceFlags(
        val keepScreenOn: Boolean,
        val hapticFeedbackEnabled: Boolean,
        val foldRemoteOnRight: Boolean,
        val autoOpenKeyboardOnTvInput: Boolean
    )

    companion object {
        private const val MAX_PINNED_SHORTCUTS: Int = 8
    }
}
