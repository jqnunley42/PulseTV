package com.pulsetv.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtocolModuleTest {
    @Test
    fun moduleNameMatchesProtocol() {
        assertEquals("protocol", ProtocolModule.NAME)
    }
}
