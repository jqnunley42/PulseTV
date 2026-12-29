package com.pulsetv.app

import com.pulsetv.app.coordinator.DhcpDriftRecoveryHelper
import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.network.DiscoveredTv
import com.pulsetv.core.network.DiscoverySource
import com.pulsetv.core.protocol.ClientIdentityGenerator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DhcpDriftRecoveryHelperTest {
    private val clientIdentity = ClientIdentityGenerator.generate(commonName = "PulseTV-DhcpTest")
    private val baseProfile =
        PairedTvProfile(
            id = "tcl-1",
            displayName = "Living Room TCL",
            cachedIp = "192.168.1.42",
            pinnedCertSha256Hex = "a".repeat(64)
        )

    @Test
    fun acceptsOnlyCryptographicallyPinnedCandidateAndRespectsStaticOverride() =
        runTest {
            var nowMs = 100_000L
            val helper =
                DhcpDriftRecoveryHelper(
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    clockMs = { nowMs },
                    discoverCandidates = {
                        listOf(
                            DiscoveredTv("Rogue Bedroom TV", "192.168.1.50", 6466, DiscoverySource.MDNS),
                            DiscoveredTv("Living Room TCL", "192.168.1.99", 6466, DiscoverySource.MDNS)
                        )
                    },
                    verifyPinnedHost = { host, _, _ -> host == "192.168.1.99" }
                )

            val verifiedIp = helper.findVerifiedDriftedIp(baseProfile, clientIdentity)
            assertEquals("192.168.1.99", verifiedIp)

            // Cooldown prevents redundant mDNS scan burst within 45s
            nowMs += 5_000L
            assertNull(helper.findVerifiedDriftedIp(baseProfile, clientIdentity))

            // Static IP override disables automatic DHCP drift replacement
            nowMs += 60_000L
            val staticProfile = baseProfile.copy(staticIpOverride = "192.168.1.42")
            assertNull(helper.findVerifiedDriftedIp(staticProfile, clientIdentity))
        }

    @Test
    fun returnsNullWhenAllDiscoveredMdnsHostsFailTofuCertificatePin() =
        runTest {
            val helper =
                DhcpDriftRecoveryHelper(
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    clockMs = { 200_000L },
                    discoverCandidates = {
                        listOf(DiscoveredTv("Spoofed TV", "192.168.1.66", 6466, DiscoverySource.MDNS))
                    },
                    verifyPinnedHost = { _, _, _ -> false }
                )

            assertNull(helper.findVerifiedDriftedIp(baseProfile, clientIdentity))
        }
}
