package com.pulsetv.app

import com.pulsetv.core.adb.AdbModule
import com.pulsetv.core.data.DataModule
import com.pulsetv.core.network.NetworkModule
import com.pulsetv.core.protocol.ProtocolModule
import org.junit.Assert.assertEquals
import org.junit.Test

class PulseTvAppTest {
    @Test
    fun coreModulesAreWiredIntoApp() {
        assertEquals("protocol", ProtocolModule.NAME)
        assertEquals("adb", AdbModule.NAME)
        assertEquals("data", DataModule.NAME)
        assertEquals("network", NetworkModule.NAME)
    }
}
