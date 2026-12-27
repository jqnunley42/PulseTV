package com.pulsetv.core.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AdbValidatorTest {
    @Test
    fun acceptsValidPackageNames() {
        assertEquals("com.netflix.ninja", requireValidPackageName("com.netflix.ninja"))
        assertEquals("com.google.android.youtube.tv", requireValidPackageName("com.google.android.youtube.tv"))
        assertEquals("tv.app_1.module2", requireValidPackageName("tv.app_1.module2"))
        val maxLengthPkg = "com." + "a".repeat(MAX_PACKAGE_NAME_LENGTH - 4)
        assertEquals(MAX_PACKAGE_NAME_LENGTH, maxLengthPkg.length)
        assertEquals(maxLengthPkg, requireValidPackageName(maxLengthPkg))
    }

    @Test
    fun rejectsShellInjectionAndMalformedPackageNames() {
        val rejected =
            listOf(
                "",
                "com.a.b; rm -rf /",
                "com.a.b$(id)",
                "com.a.b`id`",
                "com.a.b && reboot",
                "com.a.b || id",
                "com.a.b | cat /etc/passwd",
                "com.a.b\nfoo",
                "com.a.b\n",
                "com.a.b\r\nfoo",
                "com/a/b",
                "com.a.b\"x",
                "com.a.b'x",
                "com.a.b foo",
                " com.a.b",
                "com.a.b ",
                "singleword",
                ".com.a",
                "com.a.",
                "com..a",
                "com.a-b.c",
                "com." + "a".repeat(MAX_PACKAGE_NAME_LENGTH - 3)
            )
        for (candidate in rejected) {
            assertThrows("Expected rejection for <$candidate>", IllegalArgumentException::class.java) {
                requireValidPackageName(candidate)
            }
        }
    }

    @Test
    fun enforcesKeyCodeBoundaries() {
        assertEquals(0, requireValidKeyCode(0))
        assertEquals(26, requireValidKeyCode(26))
        assertEquals(999, requireValidKeyCode(999))
        for (invalid in listOf(Int.MIN_VALUE, -1, 1000, Int.MAX_VALUE)) {
            assertThrows("Expected rejection for keycode $invalid", IllegalArgumentException::class.java) {
                requireValidKeyCode(invalid)
            }
        }
    }

    @Test
    fun parsesPmListPackagesWithFilteringDeduplicationAndSorting() {
        val raw =
            """
            warning: banner line
            package:com.netflix.ninja
            package:com.android.tv.settings
            package:com.netflix.ninja
            package:com.evil;id
            package:singleword
            package:com.plexapp.android
            """.trimIndent().replace("\n", "\r\n")
        assertEquals(
            listOf("com.android.tv.settings", "com.netflix.ninja", "com.plexapp.android"),
            parsePmListPackages(raw)
        )
    }

    @Test
    fun parsesForegroundPackageFromCurrentFocusOrFocusedApp() {
        val currentFocusOutput =
            """
            mFocusedApp=ActivityRecord{12345 u0 com.google.android.tvlauncher/.MainActivity t1}
            mCurrentFocus=Window{98765 u0 com.netflix.ninja/com.netflix.ninja.MainActivity}
            """.trimIndent()
        assertEquals("com.netflix.ninja", parseForegroundPackage(currentFocusOutput))

        val fallbackOutput =
            """
            mCurrentFocus=null
            mFocusedApp=AppWindowToken{token=Token{abc ActivityRecord{11 u0 com.google.android.youtube.tv/.Main t3}}}
            """.trimIndent()
        assertEquals("com.google.android.youtube.tv", parseForegroundPackage(fallbackOutput))

        val statusBarFallback =
            """
            mCurrentFocus=Window{123 u0 StatusBar}
            mFocusedApp=ActivityRecord{11 u0 com.plexapp.android/com.plexapp.plex.SplashActivity t8}
            """.trimIndent()
        assertEquals("com.plexapp.android", parseForegroundPackage(statusBarFallback))
    }

    @Test
    fun returnsNullForInvalidOrMissingForegroundPackage() {
        val injectedOutput =
            """
            mCurrentFocus=Window{123 u0 com.evil;reboot/com.evil.Main}
            mFocusedApp=ActivityRecord{11 u0 badpkg/Main t1}
            """.trimIndent()
        assertNull(parseForegroundPackage(injectedOutput))
        assertNull(parseForegroundPackage("no focus lines here"))
    }
}
