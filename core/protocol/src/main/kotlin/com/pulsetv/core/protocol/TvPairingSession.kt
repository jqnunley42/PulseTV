package com.pulsetv.core.protocol

import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import com.pulsetv.core.protocol.proto.pairing.PairingProto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket

/** Default TCP port for Android TV Remote Pairing v2. */
const val DEFAULT_PAIRING_PORT: Int = 6467

private const val PAIRING_PROTOCOL_VERSION = 2
private const val PAIRING_SERVICE_NAME = "atvremote"
private const val PAIRING_PIN_HEX_LENGTH = 6
private const val PAIRING_PIN_BYTES_LENGTH = 3
private const val PAIRING_HEX_RADIX = 16
private const val DEFAULT_PAIRING_CONNECT_TIMEOUT_MS = 5_000
private const val DEFAULT_PAIRING_HANDSHAKE_TIMEOUT_MS = 10_000
private const val SHA256_DIGEST_ALGORITHM = "SHA-256"
private val PAIRING_PIN_REGEX = Regex("^[0-9A-Fa-f]{6}$")

/** Encodes a non-negative [BigInteger] as big-endian unsigned bytes with any leading sign byte stripped. */
fun BigInteger.toUnsignedBigEndianBytes(): ByteArray {
    require(signum() >= 0) { "Expected a non-negative BigInteger" }
    val raw = toByteArray()
    return if (raw.size > 1 && raw[0] == 0.toByte()) {
        raw.copyOfRange(1, raw.size)
    } else {
        raw
    }
}

/** Result of locally validating a 6-character hex pairing PIN before transmitting any secret to the TV. */
sealed interface PinVerificationResult {
    /** PIN matches the locally computed SHA-256 challenge prefix; [challengeHash] may be transmitted as `Secret`. */
    data class Valid(
        val challengeHash: ByteArray
    ) : PinVerificationResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Valid) return false
            return MessageDigest.isEqual(challengeHash, other.challengeHash)
        }

        override fun hashCode(): Int = challengeHash.contentHashCode()

        override fun toString(): String = "Valid(challengeHash=<redacted>)"
    }

    /** PIN does not match the required 6 hexadecimal character format. */
    data class InvalidFormat(
        val message: String
    ) : PinVerificationResult

    /** PIN checksum byte (`pinBytes[0]`) does not match `SHA-256(...)[0]`. */
    data class InvalidChecksum(
        val message: String
    ) : PinVerificationResult
}

/** Cryptographic challenge computation and local checksum verification for Android TV Pairing v2. */
object PairingCrypto {
    /** Computes `SHA-256(clientMod || clientExp || serverMod || serverExp || pinSuffixBytes)`. */
    fun computeChallengeHash(
        clientCert: X509Certificate,
        serverCert: X509Certificate,
        pinSuffixBytes: ByteArray
    ): ByteArray {
        require(pinSuffixBytes.size == 2) {
            "pinSuffixBytes must be exactly 2 bytes, got ${pinSuffixBytes.size}"
        }
        val clientKey =
            clientCert.publicKey as? RSAPublicKey
                ?: throw IllegalArgumentException("Client certificate must contain an RSA public key")
        val serverKey =
            serverCert.publicKey as? RSAPublicKey
                ?: throw IllegalArgumentException("Server certificate must contain an RSA public key")

        val digest = MessageDigest.getInstance(SHA256_DIGEST_ALGORITHM)
        digest.update(clientKey.modulus.toUnsignedBigEndianBytes())
        digest.update(clientKey.publicExponent.toUnsignedBigEndianBytes())
        digest.update(serverKey.modulus.toUnsignedBigEndianBytes())
        digest.update(serverKey.publicExponent.toUnsignedBigEndianBytes())
        digest.update(pinSuffixBytes)
        return digest.digest()
    }

    /** Validates [hexPin] format and verifies its leading checksum byte locally against both certificates. */
    fun verifyPinLocally(
        clientCert: X509Certificate,
        serverCert: X509Certificate,
        hexPin: String
    ): PinVerificationResult {
        if (!PAIRING_PIN_REGEX.matches(hexPin)) {
            return PinVerificationResult.InvalidFormat("Pairing PIN must be exactly 6 hexadecimal characters")
        }
        val pinBytes =
            ByteArray(PAIRING_PIN_BYTES_LENGTH) { index ->
                val start = index * 2
                hexPin.substring(start, start + 2).toInt(PAIRING_HEX_RADIX).toByte()
            }
        val hash = computeChallengeHash(clientCert, serverCert, pinBytes.copyOfRange(1, PAIRING_PIN_BYTES_LENGTH))
        return if (MessageDigest.isEqual(byteArrayOf(hash[0]), byteArrayOf(pinBytes[0]))) {
            PinVerificationResult.Valid(hash)
        } else {
            PinVerificationResult.InvalidChecksum("Pairing PIN checksum did not match; please verify the code on TV")
        }
    }
}

/** Result of negotiating the initial Pairing v2 handshake up to PIN entry. */
sealed interface PairingStartResult {
    /** TV accepted configuration and is displaying a 6-hex-character PIN. */
    data class AwaitingPin(
        val serverName: String
    ) : PairingStartResult

    /** Pairing negotiation failed before PIN submission. */
    data class Failed(
        val reason: String,
        val cause: Throwable? = null
    ) : PairingStartResult
}

/** Final or retryable result of submitting a user-entered 6-hex-character PIN. */
sealed interface PairingResult {
    /** TV verified the secret; persist [serverPin] for all subsequent port 6466 connections. */
    data class Paired(
        val serverName: String,
        val serverPin: ServerCertificatePin
    ) : PairingResult

    /** PIN format is invalid; session remains open for retry. */
    data class InvalidPinFormat(
        val message: String
    ) : PairingResult

    /** PIN checksum failed locally without transmitting a `Secret`; session remains open for retry. */
    data class InvalidPinChecksum(
        val message: String
    ) : PairingResult

    /** TV returned a non-OK status code during secret exchange. */
    data class RejectedByTv(
        val statusCode: Int
    ) : PairingResult

    /** Pairing failed due to an I/O, TLS, protocol, or lifecycle error. */
    data class Failed(
        val reason: String,
        val cause: Throwable? = null
    ) : PairingResult
}

/**
 * Stateful Android TV Remote Pairing v2 client over port 6467.
 *
 * Uses [PairingCaptureTrustManager] strictly during explicit user-initiated pairing, verifies the
 * 6-hex-character PIN checksum locally before transmitting `Secret`, and never logs PINs or secrets.
 */
class TvPairingSession(
    private val host: String,
    private val port: Int = DEFAULT_PAIRING_PORT,
    private val clientName: String = "PulseTV",
    private val clientIdentity: ClientIdentity,
    private val socketFactory: SocketFactory = SocketFactory.getDefault(),
    private val connectTimeoutMs: Int = DEFAULT_PAIRING_CONNECT_TIMEOUT_MS,
    private val handshakeTimeoutMs: Int = DEFAULT_PAIRING_HANDSHAKE_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : Closeable {
    private val sessionMutex = Mutex()
    private var activePairing: ActivePairing? = null

    /** Opens TLS to the TV pairing port and negotiates hexadecimal 6-symbol input pairing. */
    suspend fun startPairing(): PairingStartResult =
        sessionMutex.withLock {
            withContext(ioDispatcher) {
                closeInternal()
                performStartPairing()
            }
        }

    /**
     * Validates [hexPin] locally and, only if valid, sends `Secret` and awaits `SecretAck`.
     *
     * Format or checksum typos return retryable errors without transmitting any packet or closing
     * the underlying pairing socket.
     */
    suspend fun submitPin(hexPin: String): PairingResult =
        sessionMutex.withLock {
            withContext(ioDispatcher) {
                performSubmitPin(hexPin)
            }
        }

    override fun close() {
        closeInternal()
    }

    // Boundary guard converts unexpected crypto/provider faults into PairingStartResult.Failed instead of crashing.
    @Suppress("TooGenericExceptionCaught")
    private fun performStartPairing(): PairingStartResult =
        try {
            val captureTrustManager = PairingCaptureTrustManager()
            val sslContext = TvTlsContextFactory.createSslContext(clientIdentity, captureTrustManager)
            val sslSocket =
                TvTlsContextFactory.connectSslSocket(
                    socketFactory = socketFactory,
                    host = host,
                    port = port,
                    sslContext = sslContext,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = handshakeTimeoutMs
                )
            val pending = attachAndNegotiate(sslSocket, captureTrustManager)
            activePairing = pending
            PairingStartResult.AwaitingPin(pending.serverName)
        } catch (ex: CancellationException) {
            closeInternal()
            throw ex
        } catch (ex: SecurityException) {
            closeInternal()
            PairingStartResult.Failed("Local network permission denied", ex)
        } catch (ex: GeneralSecurityException) {
            closeInternal()
            PairingStartResult.Failed("TLS setup failed during pairing", ex)
        } catch (ex: IOException) {
            closeInternal()
            PairingStartResult.Failed("Pairing handshake failed: ${ex.message ?: ex.javaClass.simpleName}", ex)
        } catch (ex: RuntimeException) {
            closeInternal()
            PairingStartResult.Failed("Pairing failed unexpectedly (${ex.javaClass.simpleName})", ex)
        }

    private fun attachAndNegotiate(
        sslSocket: SSLSocket,
        captureTrustManager: PairingCaptureTrustManager
    ): ActivePairing {
        val pendingHolder = ActivePairing(socket = sslSocket, serverName = host)
        activePairing = pendingHolder
        val capturedCert =
            checkNotNull(captureTrustManager.capturedCertificate()) {
                "TV pairing handshake did not present a certificate"
            }
        val capturedPin =
            checkNotNull(captureTrustManager.capturedPin()) {
                "Failed to derive server certificate pin"
            }
        val inp = sslSocket.inputStream
        val out = sslSocket.outputStream
        val serverName = sendPairingRequestAndReadAck(inp, out)
        val hexEncodingBuilder = PairingProto.Options.Encoding.newBuilder()
        hexEncodingBuilder.type = PairingProto.Options.Encoding.EncodingType.HEXADECIMAL
        hexEncodingBuilder.symbolLength = PAIRING_PIN_HEX_LENGTH
        val hexEncoding = hexEncodingBuilder.build()
        negotiateHexOptions(inp, out, hexEncoding)
        confirmConfiguration(inp, out, hexEncoding)
        return ActivePairing(
            socket = sslSocket,
            input = inp,
            output = out,
            serverCert = capturedCert,
            serverPin = capturedPin,
            serverName = serverName
        )
    }

    private fun sendPairingRequestAndReadAck(
        inp: InputStream,
        out: OutputStream
    ): String {
        val requestBuilder = PairingProto.PairingRequest.newBuilder()
        requestBuilder.serviceName = PAIRING_SERVICE_NAME
        requestBuilder.clientName = this@TvPairingSession.clientName
        val message = baseOuterBuilder().setPairingRequest(requestBuilder.build()).build()
        writeOuterMessage(out, message)
        val requestAck = readExpectedOkMessage(inp, "PairingRequestAck")
        if (!requestAck.hasPairingRequestAck()) {
            throw ProtocolFrameException("Expected PairingRequestAck from TV")
        }
        val ackName = requestAck.pairingRequestAck.serverName
        return if (ackName.isNullOrBlank()) host else ackName
    }

    private fun negotiateHexOptions(
        inp: InputStream,
        out: OutputStream,
        hexEncoding: PairingProto.Options.Encoding
    ) {
        val optionsBuilder = PairingProto.Options.newBuilder()
        optionsBuilder.addInputEncodings(hexEncoding)
        optionsBuilder.preferredRole = PairingProto.Options.RoleType.ROLE_TYPE_INPUT
        writeOuterMessage(out, baseOuterBuilder().setOptions(optionsBuilder.build()).build())

        val serverOptionsMsg = readExpectedOkMessage(inp, "Options")
        if (!serverOptionsMsg.hasOptions() || !supportsHex6Encoding(serverOptionsMsg.options)) {
            throw ProtocolFrameException("TV does not support 6-character hexadecimal pairing")
        }
    }

    private fun confirmConfiguration(
        inp: InputStream,
        out: OutputStream,
        hexEncoding: PairingProto.Options.Encoding
    ) {
        val configBuilder = PairingProto.Configuration.newBuilder()
        configBuilder.encoding = hexEncoding
        configBuilder.clientRole = PairingProto.Options.RoleType.ROLE_TYPE_INPUT
        writeOuterMessage(out, baseOuterBuilder().setConfiguration(configBuilder.build()).build())

        val configAck = readExpectedOkMessage(inp, "ConfigurationAck")
        if (!configAck.hasConfigurationAck()) {
            throw ProtocolFrameException("Expected ConfigurationAck from TV")
        }
    }

    // Boundary guard converts unexpected crypto/provider faults into PairingResult.Failed instead of crashing.
    @Suppress("TooGenericExceptionCaught")
    private fun performSubmitPin(hexPin: String): PairingResult {
        val pending = activePairing
        if (pending == null || !pending.isReadyForPin()) {
            return PairingResult.Failed("Pairing session is not awaiting a PIN")
        }
        return try {
            val capturedCert = checkNotNull(pending.serverCert)
            val verification =
                PairingCrypto.verifyPinLocally(clientIdentity.x509Certificate, capturedCert, hexPin)
            when (verification) {
                is PinVerificationResult.InvalidFormat -> PairingResult.InvalidPinFormat(verification.message)
                is PinVerificationResult.InvalidChecksum -> PairingResult.InvalidPinChecksum(verification.message)
                is PinVerificationResult.Valid -> exchangeSecret(pending, verification.challengeHash)
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: GeneralSecurityException) {
            PairingResult.Failed("Certificate verification failed during PIN check", ex)
        } catch (ex: RuntimeException) {
            PairingResult.Failed("PIN verification failed unexpectedly (${ex.javaClass.simpleName})", ex)
        }
    }

    private fun exchangeSecret(
        pending: ActivePairing,
        challengeHash: ByteArray
    ): PairingResult =
        try {
            val inp = checkNotNull(pending.input)
            val out = checkNotNull(pending.output)
            val capturedPin = checkNotNull(pending.serverPin)
            val secretBuilder = PairingProto.Secret.newBuilder()
            secretBuilder.secret = ByteString.copyFrom(challengeHash)
            val secret = secretBuilder.build()
            writeOuterMessage(out, baseOuterBuilder().setSecret(secret).build())
            val response = readOuterMessage(inp)
            if (response.status != PairingProto.OuterMessage.Status.STATUS_OK) {
                PairingResult.RejectedByTv(response.status.number)
            } else if (!response.hasSecretAck()) {
                PairingResult.Failed("Expected SecretAck from TV")
            } else {
                // Real Android TV Remote v2 returns STATUS_OK with either a server-perspective digest
                // or empty SecretAck; it does not echo the client's challengeHash back verbatim.
                PairingResult.Paired(pending.serverName, capturedPin)
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: IOException) {
            PairingResult.Failed("Secret exchange failed: ${ex.message ?: ex.javaClass.simpleName}", ex)
        } finally {
            closeInternal()
        }

    private fun baseOuterBuilder(): PairingProto.OuterMessage.Builder {
        val builder = PairingProto.OuterMessage.newBuilder()
        builder.protocolVersion = PAIRING_PROTOCOL_VERSION
        builder.status = PairingProto.OuterMessage.Status.STATUS_OK
        return builder
    }

    private fun writeOuterMessage(
        output: OutputStream,
        message: PairingProto.OuterMessage
    ) {
        VarintFrameCodec.writeFrame(output, message.toByteArray())
    }

    private fun readOuterMessage(input: InputStream): PairingProto.OuterMessage {
        val frame = VarintFrameCodec.readFrame(input)
        return try {
            PairingProto.OuterMessage.parseFrom(frame)
        } catch (ex: InvalidProtocolBufferException) {
            throw ProtocolFrameException("Failed to decode Pairing v2 protobuf message", ex)
        }
    }

    private fun readExpectedOkMessage(
        input: InputStream,
        expectedName: String
    ): PairingProto.OuterMessage {
        val message = readOuterMessage(input)
        if (message.status != PairingProto.OuterMessage.Status.STATUS_OK) {
            throw ProtocolFrameException("TV rejected $expectedName with status ${message.status.number}")
        }
        return message
    }

    private fun supportsHex6Encoding(options: PairingProto.Options): Boolean {
        val allEncodings = options.outputEncodingsList + options.inputEncodingsList
        if (allEncodings.isEmpty()) {
            return true
        }
        return allEncodings.any { encoding ->
            encoding.type == PairingProto.Options.Encoding.EncodingType.HEXADECIMAL &&
                encoding.symbolLength == PAIRING_PIN_HEX_LENGTH
        }
    }

    private fun closeInternal() {
        val previous = activePairing
        activePairing = null
        previous?.socket.closeQuietly()
    }

    private class ActivePairing(
        val socket: SSLSocket,
        val input: InputStream? = null,
        val output: OutputStream? = null,
        val serverCert: X509Certificate? = null,
        val serverPin: ServerCertificatePin? = null,
        val serverName: String
    ) {
        fun isReadyForPin(): Boolean = input != null && output != null && serverCert != null && serverPin != null
    }
}
