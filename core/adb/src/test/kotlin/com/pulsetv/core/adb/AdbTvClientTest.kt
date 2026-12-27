package com.pulsetv.core.adb

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher

class AdbTvClientTest {
    private val identity: AdbIdentity = AdbIdentityGenerator.generate()

    @Test
    fun encodesAndroidPublicKeyAsExact524ByteStructAndProtectsToString() {
        val publicKey = identity.toPublicKey()
        val encoded = encodeAndroidPublicKey(publicKey, "pulsetv@android")
        val text = encoded.toString(Charsets.UTF_8)
        assertTrue(text.endsWith(" pulsetv@android\u0000"))
        val structBytes = Base64.getDecoder().decode(text.substringBefore(' '))
        assertEquals(524, structBytes.size)
        val roundTripped = FakeAdbServer.decodeAndroidPublicKey(encoded)
        assertEquals(publicKey.modulus, roundTripped.modulus)
        assertEquals(publicKey.publicExponent, roundTripped.publicExponent)

        val identityText = identity.toString()
        val hexPrefix = identity.privateKeyPkcs8.take(4).joinToString("") { "%02x".format(it) }
        assertFalse(identityText.contains(hexPrefix))
        assertTrue(identityText.contains("privateKeyBytes="))
    }

    @Test
    fun signsRaw20ByteTokenWithSha1DigestInfoPrefixWithoutDoubleHashing() {
        val token = ByteArray(20) { index -> (index * 7 + 3).toByte() }
        val signature = signToken(identity.toPrivateKey(), token)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, identity.toPublicKey())
        val recovered = cipher.doFinal(signature)
        val expectedPrefix =
            byteArrayOf(
                0x30,
                0x21,
                0x30,
                0x09,
                0x06,
                0x05,
                0x2B,
                0x0E,
                0x03,
                0x02,
                0x1A,
                0x05,
                0x00,
                0x04,
                0x14
            )
        assertEquals(expectedPrefix.size + token.size, recovered.size)
        assertArrayEquals(expectedPrefix, recovered.copyOfRange(0, expectedPrefix.size))
        assertArrayEquals(token, recovered.copyOfRange(expectedPrefix.size, recovered.size))

        assertThrows(IllegalArgumentException::class.java) {
            signToken(identity.toPrivateKey(), ByteArray(19))
        }
    }

    @Test
    fun trustedHandshakeExecutesAllSixAllowlistedOperationsEndToEnd() =
        runBlocking {
            FakeAdbServer(
                initialTrustedKeys = listOf(identity.toPublicKey()),
                fragmentBytesOneByOne = true
            ).use { server ->
                AdbTvClient(host = "127.0.0.1", port = server.port, identity = identity).use { client ->
                    val connected = client.connect()
                    assertTrue("Expected Connected, got $connected", connected is AdbConnectResult.Connected)
                    assertEquals(1, server.signatureVerifiedCount.get())
                    assertEquals(0, server.publicKeyOfferedCount.get())

                    val packages = client.listThirdPartyPackages()
                    assertEquals(listOf("com.google.android.youtube.tv", "com.netflix.ninja"), packages)

                    assertEquals("com.netflix.ninja", client.getForegroundPackage())
                    client.launchPackage("com.netflix.ninja")
                    client.forceStopPackage("com.netflix.ninja")
                    client.sendKeyEvent(26)
                    client.reboot()

                    assertTrue(server.rebootRequested.get())
                    assertEquals(
                        listOf(
                            "shell:pm list packages -3",
                            "shell:dumpsys window",
                            "shell:monkey -p com.netflix.ninja -c android.intent.category.LAUNCHER 1",
                            "shell:am force-stop com.netflix.ninja",
                            "shell:input keyevent 26",
                            "reboot:"
                        ),
                        server.recordedServices.toList()
                    )
                }
            }
        }

    @Test
    fun untrustedKeySendsPublicKeyAndConnectsOnceAccepted() =
        runBlocking {
            FakeAdbServer(autoAcceptOfferedPublicKey = true).use { server ->
                AdbTvClient(host = "127.0.0.1", port = server.port, identity = identity).use { client ->
                    val result = client.connect()
                    assertTrue("Expected Connected, got $result", result is AdbConnectResult.Connected)
                    assertEquals(0, server.signatureVerifiedCount.get())
                    assertEquals(1, server.publicKeyOfferedCount.get())
                    assertEquals(1, server.receivedPublicKeys.size)
                    val decoded = FakeAdbServer.decodeAndroidPublicKey(server.receivedPublicKeys.first())
                    assertEquals(identity.toPublicKey().modulus, decoded.modulus)
                }
            }
        }

    @Test
    fun untrustedKeyTimeoutReturnsAuthorizationRequired() =
        runBlocking {
            FakeAdbServer(autoAcceptOfferedPublicKey = false).use { server ->
                AdbTvClient(
                    host = "127.0.0.1",
                    port = server.port,
                    identity = identity,
                    readTimeoutMs = 300
                ).use { client ->
                    val result = client.connect()
                    assertEquals(AdbConnectResult.AuthorizationRequired, result)
                    assertEquals(1, server.publicKeyOfferedCount.get())
                }
            }
        }

    @Test
    fun rejectsInjectionsWithoutSendingAnythingOverWire() =
        runBlocking {
            FakeAdbServer(initialTrustedKeys = listOf(identity.toPublicKey())).use { server ->
                AdbTvClient(host = "127.0.0.1", port = server.port, identity = identity).use { client ->
                    assertTrue(client.connect() is AdbConnectResult.Connected)
                    assertThrowsSuspend<IllegalArgumentException> {
                        client.launchPackage("com.a.b; rm -rf /")
                    }
                    assertThrowsSuspend<IllegalArgumentException> {
                        client.forceStopPackage("com.a.b$(id)")
                    }
                    assertThrowsSuspend<IllegalArgumentException> {
                        client.sendKeyEvent(1000)
                    }
                    assertTrue(server.recordedServices.isEmpty())
                }
            }
        }

    @Test
    fun rejectsCorruptedMagicBadChecksumOversizedPacketAndOversizedStream() =
        runBlocking {
            val handshakeFaults =
                listOf(
                    FakeAdbFaultMode.CORRUPTED_MAGIC,
                    FakeAdbFaultMode.BAD_CHECKSUM,
                    FakeAdbFaultMode.OVERSIZED_PAYLOAD
                )
            for (fault in handshakeFaults) {
                FakeAdbServer(
                    initialTrustedKeys = listOf(identity.toPublicKey()),
                    faultMode = fault
                ).use { server ->
                    AdbTvClient(host = "127.0.0.1", port = server.port, identity = identity).use { client ->
                        val result = client.connect()
                        assertTrue("Expected Failed for $fault, got $result", result is AdbConnectResult.Failed)
                    }
                }
            }

            FakeAdbServer(
                initialTrustedKeys = listOf(identity.toPublicKey()),
                faultMode = FakeAdbFaultMode.OVERSIZED_STREAM_RESPONSE
            ).use { server ->
                AdbTvClient(host = "127.0.0.1", port = server.port, identity = identity).use { client ->
                    assertTrue(client.connect() is AdbConnectResult.Connected)
                    assertThrowsSuspend<AdbProtocolException> {
                        client.listThirdPartyPackages()
                    }
                }
            }
        }

    @Test
    fun throwsIllegalStateWhenDisconnectedAndExposesNoArbitraryShellMethod() =
        runBlocking {
            AdbTvClient(host = "127.0.0.1", port = DEFAULT_ADB_PORT, identity = identity).use { client ->
                assertThrowsSuspend<IllegalStateException> {
                    client.sendKeyEvent(26)
                }
            }
            val forbiddenNames = setOf("shell", "exec", "execute", "executeShell", "runCommand", "runShell")
            val methodNames =
                AdbTvClient::class.java.declaredMethods
                    .map { it.name }
                    .toSet()
            val intersection = methodNames.intersect(forbiddenNames)
            assertTrue("Unexpected arbitrary shell methods found: $intersection", intersection.isEmpty())
        }

    @Test
    fun rejectsUnboundedZeroByteStreamPacketFlood() =
        runBlocking {
            val serverSocket = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            val floodThread =
                Thread {
                    serverSocket.use { listener ->
                        listener.accept().use { clientSocket ->
                            val inp = clientSocket.getInputStream()
                            val out = clientSocket.getOutputStream()
                            readPacket(inp) // CNXN
                            writePacket(
                                out,
                                CMD_CNXN,
                                PROTOCOL_VERSION,
                                MAX_ADB_PAYLOAD_BYTES,
                                "device::flood\u0000".toByteArray()
                            )
                            val open = readPacket(inp) // OPEN
                            repeat(4_100) {
                                try {
                                    writePacket(out, CMD_OKAY, 99, open.arg0)
                                } catch (_: java.io.IOException) {
                                    return@use
                                }
                            }
                        }
                    }
                }.apply { start() }
            try {
                AdbTvClient(host = "127.0.0.1", port = serverSocket.localPort, identity = identity).use { client ->
                    assertTrue(client.connect() is AdbConnectResult.Connected)
                    assertThrowsSuspend<AdbProtocolException> {
                        client.listThirdPartyPackages()
                    }
                }
            } finally {
                runCatching { serverSocket.close() }
                floodThread.join(2_000L)
            }
        }

    @Test
    fun closeAbortsInFlightConnectImmediately() =
        runBlocking {
            val accepted = java.util.concurrent.CountDownLatch(1)
            val serverSocket = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            val stallThread =
                Thread {
                    serverSocket.use { listener ->
                        listener.accept().use { clientSocket ->
                            accepted.countDown()
                            try {
                                Thread.sleep(5_000L)
                            } catch (_: InterruptedException) {
                                // Expected on teardown.
                            }
                            runCatching { clientSocket.close() }
                        }
                    }
                }.apply { start() }
            try {
                val client =
                    AdbTvClient(
                        host = "127.0.0.1",
                        port = serverSocket.localPort,
                        identity = identity,
                        readTimeoutMs = 5_000
                    )
                val startMs = System.currentTimeMillis()
                val closer =
                    Thread {
                        accepted.await(2, java.util.concurrent.TimeUnit.SECONDS)
                        Thread.sleep(50L)
                        client.close()
                    }.apply { start() }
                val result = client.connect()
                closer.join(2_000L)
                val elapsedMs = System.currentTimeMillis() - startMs
                assertTrue("Expected Failed on close(), got $result", result is AdbConnectResult.Failed)
                assertTrue("Expected fast abort (<2000ms), took ${elapsedMs}ms", elapsedMs < 2_000L)
            } finally {
                stallThread.interrupt()
                runCatching { serverSocket.close() }
                stallThread.join(2_000L)
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend inline fun <reified T : Throwable> assertThrowsSuspend(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.java.simpleName} to be thrown")
        } catch (expected: Throwable) {
            if (expected !is T) {
                throw expected
            }
        }
    }
}
