package com.pulsetv.core.network

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import javax.net.SocketFactory

class SubnetScannerTest {
    @Test
    fun enumerates253PeerHostsExcludingSelf() {
        val self = InetAddress.getByName("192.168.1.42") as Inet4Address
        val hosts = enumerateSubnetHosts(self)

        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertFalse(hosts.contains("192.168.1.42"))
        assertFalse(hosts.contains("192.168.1.0"))
        assertFalse(hosts.contains("192.168.1.255"))

        val networkAddr = InetAddress.getByName("10.0.5.0") as Inet4Address
        assertEquals(254, enumerateSubnetHosts(networkAddr).size)
    }

    @Test
    fun explicitScanFindsLocalEphemeralServerAndRejectsAdbPort() =
        runTest {
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
                val port = server.localPort
                val result =
                    scanHosts(
                        hosts = listOf("127.0.0.1"),
                        port = port,
                        socketFactory = SocketFactory.getDefault(),
                        maxConcurrency = 4,
                        connectTimeoutMs = 500
                    )
                assertTrue(result is DiscoveryResult.Found)
                val device = (result as DiscoveryResult.Found).devices.single()
                assertEquals("127.0.0.1", device.host)
                assertEquals(port, device.port)
                assertEquals(DiscoverySource.SUBNET_SCAN, device.source)
            }

            // Verify port 5555 is strictly rejected.
            var rejected = false
            try {
                scanHosts(
                    hosts = listOf("127.0.0.1"),
                    port = ADB_DEFAULT_PORT,
                    socketFactory = SocketFactory.getDefault()
                )
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue(rejected)
        }

    @Test
    fun scanReturnsLocalNetworkDeniedWhenSocketFactoryThrowsSecurityException() =
        runTest {
            val denyingFactory =
                object : SocketFactory() {
                    override fun createSocket(): Socket = throw SecurityException("local network blocked")

                    override fun createSocket(
                        host: String?,
                        port: Int
                    ): Socket = throw SecurityException("local network blocked")

                    override fun createSocket(
                        host: String?,
                        port: Int,
                        localHost: InetAddress?,
                        localPort: Int
                    ): Socket = throw SecurityException("local network blocked")

                    override fun createSocket(
                        host: InetAddress?,
                        port: Int
                    ): Socket = throw SecurityException("local network blocked")

                    override fun createSocket(
                        address: InetAddress?,
                        port: Int,
                        localAddress: InetAddress?,
                        localPort: Int
                    ): Socket = throw SecurityException("local network blocked")
                }

            val result =
                scanHosts(
                    hosts = listOf("127.0.0.1"),
                    port = REMOTE_CONTROL_PORT,
                    socketFactory = denyingFactory
                )
            assertEquals(DiscoveryResult.LocalNetworkDenied("local network blocked"), result)

            val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val emptyResult =
                scanHosts(
                    hosts = listOf("127.0.0.1"),
                    port = closedPort,
                    socketFactory = SocketFactory.getDefault(),
                    connectTimeoutMs = 200
                )
            assertEquals(DiscoveryResult.Empty, emptyResult)
        }
}
