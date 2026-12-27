package com.pulsetv.core.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.interfaces.RSAPublicKey

class PairingAndTlsTest {
    private val clientIdentity = ClientIdentityGenerator.generate(commonName = "PulseTV-Test")
    private val serverIdentity = ClientIdentityGenerator.generate(commonName = "FakeTV-Test")

    @Test
    fun generatesValidRsa2048IdentityAndRedactsToString() {
        val publicKey = clientIdentity.x509Certificate.publicKey as RSAPublicKey
        assertEquals(2048, publicKey.modulus.bitLength())
        assertEquals(64, clientIdentity.sha256FingerprintHex.length)
        assertTrue(clientIdentity.sha256FingerprintHex.all { it in '0'..'9' || it in 'a'..'f' })
        assertTrue(clientIdentity.toString().contains("<redacted>"))
        assertFalse(clientIdentity.toString().contains(clientIdentity.privateKeyPkcs8.toLowerHex().take(16)))
        assertEquals(
            clientIdentity,
            ClientIdentity(clientIdentity.certificateDer.copyOf(), clientIdentity.privateKeyPkcs8.copyOf())
        )
    }

    @Test
    fun stripsLeadingSignByteFromUnsignedBigIntegerEncoding() {
        assertArrayEquals(byteArrayOf(0), BigInteger.ZERO.toUnsignedBigEndianBytes())
        assertArrayEquals(byteArrayOf(0x7F), BigInteger.valueOf(127).toUnsignedBigEndianBytes())
        assertArrayEquals(byteArrayOf(0x80.toByte()), BigInteger.valueOf(128).toUnsignedBigEndianBytes())
        assertArrayEquals(byteArrayOf(0x01, 0x00, 0x01), BigInteger.valueOf(65_537).toUnsignedBigEndianBytes())

        val modulus = (clientIdentity.x509Certificate.publicKey as RSAPublicKey).modulus
        assertEquals(257, modulus.toByteArray().size)
        assertEquals(0.toByte(), modulus.toByteArray()[0])
        assertEquals(256, modulus.toUnsignedBigEndianBytes().size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeBigInteger() {
        BigInteger.valueOf(-1).toUnsignedBigEndianBytes()
    }

    @Test
    fun parsesAndComparesServerCertificatePins() {
        val expected = ServerCertificatePin.fromCertificate(serverIdentity.x509Certificate)
        val upperHex = expected.certSha256Hex.uppercase()
        val colonHex = upperHex.chunked(2).joinToString(":")
        val parsed = ServerCertificatePin.fromHex(colonHex, expected.spkiSha256Hex)
        assertEquals(expected, parsed)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedPinHex() {
        ServerCertificatePin.fromHex("not-a-valid-sha256")
    }

    @Test
    fun pairsEndToEndAndCapturesExactServerPin() =
        runBlocking {
            FakeAndroidTvServer(serverIdentity = serverIdentity).use { server ->
                val port = server.startPairingServer()
                TvPairingSession(
                    host = "127.0.0.1",
                    port = port,
                    clientName = "PulseTV Unit",
                    clientIdentity = clientIdentity
                ).use { session ->
                    val startResult = session.startPairing()
                    assertEquals(PairingStartResult.AwaitingPin("Living Room TV"), startResult)

                    val pin = checkNotNull(server.expectedPinHex.get())
                    val result = session.submitPin(pin)
                    val paired = result as PairingResult.Paired
                    assertEquals("Living Room TV", paired.serverName)
                    assertEquals(
                        ServerCertificatePin.fromCertificate(serverIdentity.x509Certificate),
                        paired.serverPin
                    )
                    assertEquals(1, server.receivedSecrets.size)
                }
            }
        }

    @Test
    fun rejectsInvalidPinTypoLocallyWithoutSendingSecretThenAllowsRetry() =
        runBlocking {
            FakeAndroidTvServer(serverIdentity = serverIdentity, fragmentOneByteAtATime = true).use { server ->
                val port = server.startPairingServer()
                TvPairingSession(
                    host = "127.0.0.1",
                    port = port,
                    clientIdentity = clientIdentity
                ).use { session ->
                    assertTrue(session.startPairing() is PairingStartResult.AwaitingPin)

                    val realPin = checkNotNull(server.expectedPinHex.get())
                    val wrongFirstByte = ((realPin.substring(0, 2).toInt(16) xor 0xFF)).toString(16).padStart(2, '0')
                    val typoPin = wrongFirstByte + realPin.substring(2)

                    assertTrue(session.submitPin("12345") is PairingResult.InvalidPinFormat)
                    assertTrue(session.submitPin("ZZZZZZ") is PairingResult.InvalidPinFormat)
                    assertTrue(session.submitPin(typoPin) is PairingResult.InvalidPinChecksum)
                    assertTrue(server.receivedSecrets.isEmpty())

                    val retryResult = session.submitPin(realPin)
                    assertTrue(retryResult is PairingResult.Paired)
                    assertEquals(1, server.receivedSecrets.size)
                }
            }
        }

    @Test
    fun returnsRejectedByTvWhenServerReturnsBadSecretStatus() =
        runBlocking {
            FakeAndroidTvServer(serverIdentity = serverIdentity, forceBadSecretStatus = true).use { server ->
                val port = server.startPairingServer()
                TvPairingSession(
                    host = "127.0.0.1",
                    port = port,
                    clientIdentity = clientIdentity
                ).use { session ->
                    assertTrue(session.startPairing() is PairingStartResult.AwaitingPin)
                    val realPin = checkNotNull(server.expectedPinHex.get())
                    val result = session.submitPin(realPin)
                    assertEquals(PairingResult.RejectedByTv(402), result)
                }
            }
        }

    @Test
    fun generatesCertWithoutBouncyCastleProviderAndCompletesMtlsWithUnrelatedIssuer() =
        runBlocking {
            assertEquals(null, java.security.Security.getProvider("BC"))
            val cert = clientIdentity.x509Certificate
            assertTrue(cert.basicConstraints >= 0)
            assertTrue(cert.keyUsage.any { it })
            assertTrue(cert.extendedKeyUsage.contains("1.3.6.1.5.5.7.3.2"))
            assertTrue(cert.subjectAlternativeNames != null && cert.subjectAlternativeNames.isNotEmpty())
            FakeAndroidTvServer(
                serverIdentity = serverIdentity,
                advertiseUnrelatedIssuer = true
            ).use { server ->
                val port = server.startPairingServer()
                TvPairingSession(
                    host = "127.0.0.1",
                    port = port,
                    clientIdentity = clientIdentity
                ).use { session ->
                    assertTrue(session.startPairing() is PairingStartResult.AwaitingPin)
                    val pin = checkNotNull(server.expectedPinHex.get())
                    assertTrue(session.submitPin(pin) is PairingResult.Paired)
                }
            }
        }

    @Test
    fun pairsWhenTvSendsServerPerspectiveSecretAck() =
        runBlocking {
            FakeAndroidTvServer(
                serverIdentity = serverIdentity,
                secretAckMode = FakeAndroidTvServer.SecretAckMode.SERVER_PERSPECTIVE
            ).use { server ->
                val port = server.startPairingServer()
                TvPairingSession(
                    host = "127.0.0.1",
                    port = port,
                    clientIdentity = clientIdentity
                ).use { session ->
                    assertTrue(session.startPairing() is PairingStartResult.AwaitingPin)
                    val pin = checkNotNull(server.expectedPinHex.get())
                    assertTrue(session.submitPin(pin) is PairingResult.Paired)
                }
            }
        }

    @Test
    fun pairsWhenTvSendsEmptyProto3SecretAck() =
        runBlocking {
            FakeAndroidTvServer(
                serverIdentity = serverIdentity,
                secretAckMode = FakeAndroidTvServer.SecretAckMode.EMPTY
            ).use { server ->
                val port = server.startPairingServer()
                TvPairingSession(
                    host = "127.0.0.1",
                    port = port,
                    clientIdentity = clientIdentity
                ).use { session ->
                    assertTrue(session.startPairing() is PairingStartResult.AwaitingPin)
                    val pin = checkNotNull(server.expectedPinHex.get())
                    assertTrue(session.submitPin(pin) is PairingResult.Paired)
                }
            }
        }
}
