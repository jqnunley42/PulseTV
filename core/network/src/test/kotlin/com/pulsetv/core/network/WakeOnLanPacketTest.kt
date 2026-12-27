package com.pulsetv.core.network

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeOnLanPacketTest {
    @Test
    fun parsesColonAndDashFormatsIntoExact102ByteMagicPacket() {
        val expectedMac =
            byteArrayOf(
                0xAA.toByte(),
                0xBB.toByte(),
                0xCC.toByte(),
                0xDD.toByte(),
                0xEE.toByte(),
                0xFF.toByte()
            )
        val colonMac = WakeOnLanPacket.parseMacAddress("AA:BB:CC:DD:EE:FF")
        val dashMac = WakeOnLanPacket.parseMacAddress("  aa-bb-cc-dd-ee-ff  ")

        assertArrayEquals(expectedMac, colonMac)
        assertArrayEquals(expectedMac, dashMac)

        val packet = WakeOnLanPacket.buildMagicPacket(colonMac)
        assertEquals(WakeOnLanPacket.MAGIC_PACKET_SIZE, packet.size)
        assertEquals(102, packet.size)
        for (i in 0 until 6) {
            assertEquals(0xFF.toByte(), packet[i])
        }
        for (repeat in 0 until 16) {
            val start = 6 + repeat * 6
            assertArrayEquals(expectedMac, packet.copyOfRange(start, start + 6))
        }
    }

    @Test
    fun rejectsMalformedMacAddressesAndWrongByteLengths() {
        val invalidInputs =
            listOf(
                "",
                "AA:BB:CC:DD:EE",
                "AA:BB:CC:DD:EE:FF:00",
                "AA:BB-CC:DD:EE:FF",
                "GG:BB:CC:DD:EE:FF",
                "AABBCCDDEEFF"
            )
        invalidInputs.forEach { bad ->
            assertThrows(IllegalArgumentException::class.java) {
                WakeOnLanPacket.parseMacAddress(bad)
            }
        }

        assertThrows(IllegalArgumentException::class.java) {
            WakeOnLanPacket.buildMagicPacket(byteArrayOf(1, 2, 3))
        }
    }

    @Test
    fun wakeOnLanSenderReturnsFailureForInvalidMac() =
        runTest {
            val sender = WakeOnLanSender()
            val result = sender.sendMagicPacket("invalid-mac")
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        }
}
