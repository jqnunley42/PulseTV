package com.pulsetv.core.adb

import org.junit.Assert.assertEquals
import org.junit.Test

class AdbModuleTest {
    @Test
    fun moduleNameMatchesAdb() {
        assertEquals("adb", AdbModule.NAME)
    }
}
