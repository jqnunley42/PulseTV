package com.pulsetv.core.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferencesRepositoryTest {
    @Test
    fun defaultPreferencesMatchExpectedValues() =
        runTest {
            val store = InMemoryKeyValueStore()
            val repo = PreferencesRepository(store)

            val prefs = repo.preferences.first()
            assertEquals(ThemeMode.SYSTEM_DYNAMIC, prefs.themeMode)
            assertTrue(prefs.hardwareVolumeIntercept)
            assertFalse(prefs.defaultTouchpadMode)
            assertEquals(92, prefs.widgetOpacityPercent)
            assertFalse(prefs.allowVpnCustomRoute)
            assertTrue(prefs.enableImeSync)
            assertFalse(prefs.enableAdbControls)
            assertFalse(prefs.adbWarningAccepted)
        }

    @Test
    fun settersRoundTripAndOpacityClampsBounds() =
        runTest {
            val store = InMemoryKeyValueStore()
            val repo = PreferencesRepository(store)

            repo.setThemeMode(ThemeMode.AMOLED_BLACK)
            repo.setHardwareVolumeIntercept(false)
            repo.setDefaultTouchpadMode(true)
            repo.setWidgetOpacityPercent(10)
            repo.setAllowVpnCustomRoute(true)
            repo.setEnableImeSync(false)
            repo.setEnableAdbControls(true)
            repo.setAdbWarningAccepted(true)

            val clampedLow = repo.preferences.first()
            assertEquals(ThemeMode.AMOLED_BLACK, clampedLow.themeMode)
            assertFalse(clampedLow.hardwareVolumeIntercept)
            assertTrue(clampedLow.defaultTouchpadMode)
            assertEquals(30, clampedLow.widgetOpacityPercent)
            assertTrue(clampedLow.allowVpnCustomRoute)
            assertFalse(clampedLow.enableImeSync)
            assertTrue(clampedLow.enableAdbControls)
            assertTrue(clampedLow.adbWarningAccepted)

            repo.setWidgetOpacityPercent(250)
            assertEquals(100, repo.preferences.first().widgetOpacityPercent)

            store.put(StorageKeys.THEME_MODE, "UNKNOWN_LEGACY_MODE")
            store.put(StorageKeys.WIDGET_OPACITY_PERCENT, "5")
            val recovered = repo.preferences.first()
            assertEquals(ThemeMode.SYSTEM_DYNAMIC, recovered.themeMode)
            assertEquals(30, recovered.widgetOpacityPercent)
        }

    @Test
    fun appLinkUriValidationAcceptsValidLinksAndRejectsUnsafeInputs() {
        assertTrue(DefaultAppShortcuts.isValidAppLinkUri("https://www.youtube.com/tv"))
        assertTrue(DefaultAppShortcuts.isValidAppLinkUri("plex://"))
        assertTrue(DefaultAppShortcuts.isValidAppLinkUri("jellyfin://"))
        assertTrue(DefaultAppShortcuts.isValidAppLinkUri("com.android.tv.settings"))

        assertFalse(DefaultAppShortcuts.isValidAppLinkUri(""))
        assertFalse(DefaultAppShortcuts.isValidAppLinkUri("   "))
        assertFalse(DefaultAppShortcuts.isValidAppLinkUri("https://example.com/has space"))
        assertFalse(DefaultAppShortcuts.isValidAppLinkUri("https://example.com/\nctrl"))
        assertFalse(DefaultAppShortcuts.isValidAppLinkUri("not-a-uri"))
        assertFalse(DefaultAppShortcuts.isValidAppLinkUri("https://" + "a".repeat(520)))
    }

    @Test
    fun customShortcutsSupportCrudValidationAndCorruptRecovery() =
        runTest {
            val store = InMemoryKeyValueStore()
            val repo = PreferencesRepository(store)

            assertEquals(9, DefaultAppShortcuts.all.size)
            assertEquals(DefaultAppShortcuts.all, repo.appShortcuts.first())

            val added = repo.addCustomShortcut("  Twitch  ", "twitch://home")
            assertEquals("Twitch", added.label)
            assertFalse(added.isBuiltIn)
            assertEquals(10, repo.appShortcuts.first().size)

            assertTrue(repo.updateCustomShortcut(added.id, "Twitch TV", "tv.twitch.android.app"))
            val updated = repo.customShortcuts.first().single()
            assertEquals("Twitch TV", updated.label)
            assertEquals("tv.twitch.android.app", updated.uri)

            assertFalse(repo.updateCustomShortcut("missing-id", "Nope", "plex://"))
            assertFalse(repo.removeCustomShortcut("missing-id"))

            var invalidUriRejected = false
            try {
                repo.addCustomShortcut("Bad", "bad uri\n")
            } catch (_: IllegalArgumentException) {
                invalidUriRejected = true
            }
            assertTrue(invalidUriRejected)

            assertTrue(repo.removeCustomShortcut(added.id))
            assertTrue(repo.customShortcuts.first().isEmpty())
            assertEquals(9, repo.appShortcuts.first().size)

            store.put(StorageKeys.CUSTOM_APP_SHORTCUTS, "{corrupt json")
            assertTrue(repo.customShortcuts.first().isEmpty())
        }

    @Test
    fun polishPreferencesAndPinShortcutToTopPersistCleanly() =
        runTest {
            val store = InMemoryKeyValueStore()
            val repo = PreferencesRepository(store)

            val defaults = repo.preferences.first()
            assertFalse(defaults.keepScreenOn)
            assertTrue(defaults.hapticFeedbackEnabled)
            assertFalse(defaults.foldRemoteOnRight)
            assertFalse(defaults.autoOpenKeyboardOnTvInput)

            repo.setKeepScreenOn(true)
            repo.setHapticFeedbackEnabled(false)
            repo.setFoldRemoteOnRight(true)
            repo.setAutoOpenKeyboardOnTvInput(true)

            val updated = repo.preferences.first()
            assertTrue(updated.keepScreenOn)
            assertFalse(updated.hapticFeedbackEnabled)
            assertTrue(updated.foldRemoteOnRight)
            assertTrue(updated.autoOpenKeyboardOnTvInput)

            repo.pinShortcutToTop("plex")
            repo.pinShortcutToTop("jellyfin")
            val ordered = repo.appShortcuts.first()
            assertEquals("jellyfin", ordered[0].id)
            assertEquals("plex", ordered[1].id)
        }
}
