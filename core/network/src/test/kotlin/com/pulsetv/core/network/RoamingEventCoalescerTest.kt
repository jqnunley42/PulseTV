package com.pulsetv.core.network

import app.cash.turbine.test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress

@OptIn(ExperimentalCoroutinesApi::class)
class RoamingEventCoalescerTest {
    @Test
    fun rapidRoamingBurstEmitsOnlyLatestEventAfterDebounceWindow() =
        runTest {
            val coalescer = RoamingEventCoalescer(debounceMs = 250L)

            coalescer.events.test {
                coalescer.submit(RoamingEvent("home_2g_lost", NetworkRouteState.Offline, 100L))
                advanceTimeBy(100L)
                coalescer.submit(RoamingEvent("home_5g_available", NetworkRouteState.CellularOnly, 200L))
                advanceTimeBy(100L)
                coalescer.submit(RoamingEvent("home_5g_link_changed", NetworkRouteState.Offline, 300L))
                runCurrent()

                expectNoEvents()

                advanceTimeBy(249L)
                runCurrent()
                expectNoEvents()

                advanceTimeBy(1L)
                runCurrent()
                val emitted = awaitItem()
                assertEquals("home_5g_link_changed", emitted.reason)
                assertEquals(300L, emitted.timestampMs)

                // Second burst spaced well after the first emits its own single event.
                advanceTimeBy(500L)
                coalescer.submit(RoamingEvent("vpn_up", NetworkRouteState.CellularOnly, 900L))
                advanceTimeBy(250L)
                runCurrent()
                assertEquals("vpn_up", awaitItem().reason)

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun computeSubnetBroadcastHandlesStandardPrefixesAndRejectsNarrowOnes() {
        val ip = InetAddress.getByName("192.168.10.42") as Inet4Address
        assertEquals("192.168.10.255", computeSubnetBroadcast(ip, 24)?.hostAddress)
        assertEquals("192.168.255.255", computeSubnetBroadcast(ip, 16)?.hostAddress)
        assertEquals("192.168.10.127", computeSubnetBroadcast(ip, 25)?.hostAddress)
        assertNull(computeSubnetBroadcast(ip, 31))
        assertNull(computeSubnetBroadcast(ip, 32))
        assertNull(computeSubnetBroadcast(ip, 0))
    }

    @Test
    fun localNetworkPermissionClassifierDetectsDirectAndWrappedSecurityExceptions() {
        assertTrue(isLocalNetworkPermissionError(SecurityException("denied")))
        assertTrue(isLocalNetworkPermissionError(IOException("wrapper", SecurityException("inner"))))
        assertFalse(isLocalNetworkPermissionError(IOException("connection refused")))
    }
}
