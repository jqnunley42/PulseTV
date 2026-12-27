package com.pulsetv.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.Inet4Address

@OptIn(ExperimentalCoroutinesApi::class)
class SmartWakeCoordinatorTest {
    private class FakeWolSender(
        private val result: Result<Unit> = Result.success(Unit)
    ) : WakeOnLanSender() {
        val calls = mutableListOf<Pair<String, Inet4Address?>>()

        override suspend fun sendMagicPacket(
            macAddress: String,
            subnetBroadcast: Inet4Address?,
            ports: List<Int>
        ): Result<Unit> {
            calls.add(macAddress to subnetBroadcast)
            return result
        }
    }

    @Test
    fun returnsPortReadyImmediatelyWhenFirstProbeSucceeds() =
        runTest {
            val wol = FakeWolSender()
            var probeCount = 0
            val coordinator =
                SmartWakeCoordinator(wol) { _, _, _ ->
                    probeCount++
                    true
                }

            val result =
                coordinator.wakeAndWaitForPort(
                    host = "192.168.1.42",
                    macAddress = "AA:BB:CC:DD:EE:FF",
                    subnetBroadcast = null,
                    delayFn = { delay(it) }
                )

            assertEquals(SmartWakeResult.PortReady, result)
            assertEquals(1, wol.calls.size)
            assertEquals(1, probeCount)
            assertEquals(0L, currentTime)
        }

    @Test
    fun returnsPortReadyAfterThirdPoll() =
        runTest {
            val wol = FakeWolSender()
            var probeCount = 0
            val coordinator =
                SmartWakeCoordinator(wol) { _, _, _ ->
                    probeCount++
                    if (probeCount == 2) throw IOException("Connection refused")
                    probeCount >= 3
                }

            val result =
                coordinator.wakeAndWaitForPort(
                    host = "192.168.1.42",
                    macAddress = "AA:BB:CC:DD:EE:FF",
                    subnetBroadcast = null,
                    pollIntervalMs = 500L,
                    maxWaitMs = 10_000L,
                    delayFn = { delay(it) }
                )

            assertEquals(SmartWakeResult.PortReady, result)
            assertEquals(3, probeCount)
            assertEquals(1_000L, currentTime)
        }

    @Test
    fun timesOutAfterMaxWaitMs() =
        runTest {
            val wol = FakeWolSender()
            var probeCount = 0
            val coordinator =
                SmartWakeCoordinator(wol) { _, _, _ ->
                    probeCount++
                    false
                }

            val result =
                coordinator.wakeAndWaitForPort(
                    host = "192.168.1.42",
                    macAddress = null,
                    subnetBroadcast = null,
                    pollIntervalMs = 500L,
                    maxWaitMs = 10_000L,
                    delayFn = { delay(it) }
                )

            assertEquals(SmartWakeResult.TimedOut, result)
            assertTrue(wol.calls.isEmpty())
            assertEquals(21, probeCount)
            assertEquals(10_000L, currentTime)
        }

    @Test
    fun invalidMacStopsWithoutPolling() =
        runTest {
            val wol = FakeWolSender(Result.failure(IllegalArgumentException("Invalid MAC address format")))
            var probed = false
            val coordinator =
                SmartWakeCoordinator(wol) { _, _, _ ->
                    probed = true
                    true
                }

            val result =
                coordinator.wakeAndWaitForPort(
                    host = "192.168.1.42",
                    macAddress = "bad",
                    subnetBroadcast = null,
                    delayFn = { delay(it) }
                )

            assertTrue(result is SmartWakeResult.InvalidMac)
            assertTrue(!probed)
        }

    @Test
    fun permissionDeniedPropagatesFromWolAndTcpProbe() =
        runTest {
            val deniedWol = FakeWolSender(Result.failure(SecurityException("denied-wol")))
            val wolCoordinator = SmartWakeCoordinator(deniedWol) { _, _, _ -> true }
            val wolResult =
                wolCoordinator.wakeAndWaitForPort(
                    host = "192.168.1.42",
                    macAddress = "AA:BB:CC:DD:EE:FF",
                    subnetBroadcast = null,
                    delayFn = { delay(it) }
                )
            assertEquals(SmartWakeResult.LocalNetworkDenied("denied-wol"), wolResult)

            val okWol = FakeWolSender()
            val probeCoordinator =
                SmartWakeCoordinator(okWol) { _, _, _ ->
                    throw SecurityException("denied-tcp")
                }
            val probeResult =
                probeCoordinator.wakeAndWaitForPort(
                    host = "192.168.1.42",
                    macAddress = null,
                    subnetBroadcast = null,
                    delayFn = { delay(it) }
                )
            assertEquals(SmartWakeResult.LocalNetworkDenied("denied-tcp"), probeResult)
        }
}
