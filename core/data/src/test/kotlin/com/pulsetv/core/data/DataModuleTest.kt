package com.pulsetv.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DataModuleTest {
    @Test
    fun moduleNameMatchesData() {
        assertEquals("data", DataModule.NAME)
    }
}
