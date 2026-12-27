package com.pulsetv.core.network

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkModuleTest {
    @Test
    fun moduleNameMatchesNetwork() {
        assertEquals("network", NetworkModule.NAME)
    }
}
