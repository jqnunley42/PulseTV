package com.pulsetv.core.protocol

import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

private const val SHA256_BYTES = 32
private const val HEX_CHARS_PER_BYTE = 2
private const val HEX_RADIX = 16
private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{64}$")

/** SHA-256 certificate pin (and optional SPKI SHA-256 pin) captured during explicit user-verified TV pairing. */
data class ServerCertificatePin(
    val certSha256: ByteArray,
    val spkiSha256: ByteArray? = null
) {
    init {
        require(certSha256.size == SHA256_BYTES) {
            "certSha256 must be $SHA256_BYTES bytes, got ${certSha256.size}"
        }
        if (spkiSha256 != null) {
            require(spkiSha256.size == SHA256_BYTES) {
                "spkiSha256 must be $SHA256_BYTES bytes, got ${spkiSha256.size}"
            }
        }
    }

    /** Lowercase hexadecimal representation of [certSha256]. */
    val certSha256Hex: String
        get() = certSha256.toLowerHex()

    /** Lowercase hexadecimal representation of [spkiSha256], if present. */
    val spkiSha256Hex: String?
        get() = spkiSha256?.toLowerHex()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ServerCertificatePin) return false
        val certMatches = MessageDigest.isEqual(certSha256, other.certSha256)
        val spkiMatches =
            when {
                spkiSha256 == null && other.spkiSha256 == null -> true
                spkiSha256 != null && other.spkiSha256 != null -> MessageDigest.isEqual(spkiSha256, other.spkiSha256)
                else -> false
            }
        return certMatches && spkiMatches
    }

    override fun hashCode(): Int {
        var result = certSha256.contentHashCode()
        result = 31 * result + (spkiSha256?.contentHashCode() ?: 0)
        return result
    }

    override fun toString(): String = "ServerCertificatePin(certSha256Hex=$certSha256Hex, spkiSha256Hex=$spkiSha256Hex)"

    companion object {
        /** Computes a [ServerCertificatePin] from an [X509Certificate]'s DER bytes and SPKI bytes. */
        fun fromCertificate(cert: X509Certificate): ServerCertificatePin =
            ServerCertificatePin(
                certSha256 = sha256(cert.encoded),
                spkiSha256 = sha256(cert.publicKey.encoded)
            )

        /** Parses a [ServerCertificatePin] from 64-character hex strings (optional colons allowed). */
        fun fromHex(
            certSha256Hex: String,
            spkiSha256Hex: String? = null
        ): ServerCertificatePin =
            ServerCertificatePin(
                certSha256 = decodeSha256Hex(certSha256Hex, "certSha256Hex"),
                spkiSha256 = spkiSha256Hex?.let { decodeSha256Hex(it, "spkiSha256Hex") }
            )

        private fun decodeSha256Hex(
            input: String,
            fieldName: String
        ): ByteArray {
            val normalized = input.replace(":", "")
            require(HEX_64_REGEX.matches(normalized)) { "$fieldName must be a 64-character hex SHA-256 digest" }
            return ByteArray(SHA256_BYTES) { index ->
                val start = index * HEX_CHARS_PER_BYTE
                normalized.substring(start, start + HEX_CHARS_PER_BYTE).toInt(HEX_RADIX).toByte()
            }
        }
    }
}

/** Raised when a TV presents a certificate on port 6466 that does not match the pinned TOFU identity. */
class CertificatePinMismatchException(
    val expectedCertHex: String,
    val actualCertHex: String,
    message: String
) : CertificateException(message)

/**
 * Trust manager strictly scoped to explicit user-initiated Pairing v2 sessions (port 6467).
 *
 * Captures the peer leaf certificate so the user can authenticate it via the 6-hex-char pairing PIN
 * before persisting its SHA-256 pin for all subsequent port 6466 connections.
 */
class PairingCaptureTrustManager : X509TrustManager {
    private val capturedCert = AtomicReference<X509Certificate?>(null)

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?
    ): Unit = throw CertificateException("Client certificate validation is not supported")

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?
    ) {
        if (chain.isNullOrEmpty()) {
            throw CertificateException("Server presented an empty certificate chain")
        }
        capturedCert.set(chain[0])
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    /** Returns the captured peer leaf certificate, or `null` if no TLS handshake has completed. */
    fun capturedCertificate(): X509Certificate? = capturedCert.get()

    /** Returns the SHA-256 pin derived from the captured peer leaf certificate, or `null` if absent. */
    fun capturedPin(): ServerCertificatePin? = capturedCert.get()?.let(ServerCertificatePin::fromCertificate)
}

/** Constant-time Trust-On-First-Use (TOFU) pin verifier enforced on every Remote v2 port 6466 connection. */
class TofuPinnedTrustManager(
    private val expectedPin: ServerCertificatePin
) : X509TrustManager {
    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?
    ): Unit = throw CertificateException("Client certificate validation is not supported")

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?
    ) {
        if (chain.isNullOrEmpty()) {
            throw CertificateException("Server presented an empty certificate chain")
        }
        val actualPin = ServerCertificatePin.fromCertificate(chain[0])
        val certMatches = MessageDigest.isEqual(actualPin.certSha256, expectedPin.certSha256)
        val expectedSpki = expectedPin.spkiSha256
        val actualSpki = actualPin.spkiSha256
        val spkiMatches =
            expectedSpki == null || (actualSpki != null && MessageDigest.isEqual(actualSpki, expectedSpki))
        if (!certMatches || !spkiMatches) {
            throw CertificatePinMismatchException(
                expectedCertHex = expectedPin.certSha256Hex,
                actualCertHex = actualPin.certSha256Hex,
                message = "TV server certificate pin mismatch"
            )
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** Creates hardened mTLS [SSLContext] instances and establishes [SSLSocket] connections with clean teardown. */
object TvTlsContextFactory {
    val ALLOWED_TLS_PROTOCOLS: Set<String> = setOf("TLSv1.3", "TLSv1.2")

    private val DISALLOWED_CIPHER_MARKERS: List<String> =
        listOf("NULL", "EXPORT", "anon", "RC4", "DES", "3DES", "MD5")

    private val secureRandom = SecureRandom()

    /**
     * Builds an mTLS [SSLContext] presenting [clientIdentity] via [ClientIdentityKeyManager]
     * (bypassing Android `BCPKCS12KeyStore` password bugs and `CertificateRequest` issuer filtering)
     * and validating peers with [trustManager].
     */
    fun createSslContext(
        clientIdentity: ClientIdentity,
        trustManager: X509TrustManager
    ): SSLContext {
        val keyManager =
            ClientIdentityKeyManager(
                certificate = clientIdentity.x509Certificate,
                privateKey = clientIdentity.privateKey
            )
        val sslContext = createPreferredSslContext()
        sslContext.init(arrayOf(keyManager), arrayOf(trustManager), secureRandom)
        return sslContext
    }

    /**
     * Opens a TCP socket via [socketFactory], upgrades it to TLS via [sslContext], enforces modern
     * protocols and non-broken cipher suites, completes the TLS handshake, and closes sockets cleanly on any error.
     */
    fun connectSslSocket(
        socketFactory: SocketFactory,
        host: String,
        port: Int,
        sslContext: SSLContext,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): SSLSocket {
        require(host.isNotBlank()) { "host must not be blank" }
        require(port in 1..65_535) { "port must be in 1..65535" }
        require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive" }
        require(readTimeoutMs > 0) { "readTimeoutMs must be positive" }

        var rawSocket: Socket? = null
        var sslSocket: SSLSocket? = null
        var succeeded = false
        try {
            rawSocket = socketFactory.createSocket()
            rawSocket.tcpNoDelay = true
            rawSocket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            rawSocket.soTimeout = readTimeoutMs

            sslSocket = sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
            configureSocketSecurity(sslSocket)
            sslSocket.soTimeout = readTimeoutMs
            sslSocket.startHandshake()
            succeeded = true
            return sslSocket
        } finally {
            if (!succeeded) {
                sslSocket.closeQuietly()
                rawSocket.closeQuietly()
            }
        }
    }

    private fun createPreferredSslContext(): SSLContext =
        try {
            SSLContext.getInstance("TLS")
        } catch (ignored: NoSuchAlgorithmException) {
            try {
                SSLContext.getInstance("TLSv1.3")
            } catch (ignoredFallback: NoSuchAlgorithmException) {
                SSLContext.getInstance("TLSv1.2")
            }
        }

    private fun configureSocketSecurity(socket: SSLSocket) {
        val enabledProtocols = socket.supportedProtocols.filter { it in ALLOWED_TLS_PROTOCOLS }
        if (enabledProtocols.isEmpty()) {
            throw IOException("No supported modern TLS protocol available (requires TLSv1.3 or TLSv1.2)")
        }
        socket.enabledProtocols = enabledProtocols.toTypedArray()

        val baseCiphers = socket.enabledCipherSuites.ifEmpty { socket.supportedCipherSuites }
        val filteredCiphers =
            baseCiphers
                .filter { suite ->
                    DISALLOWED_CIPHER_MARKERS.none { marker -> suite.contains(marker, ignoreCase = true) }
                }.sortedByDescending { suite ->
                    suite.contains("GCM", ignoreCase = true) || suite.contains("CHACHA20", ignoreCase = true)
                }
        if (filteredCiphers.isEmpty()) {
            throw IOException("No acceptable modern TLS cipher suite available")
        }
        socket.enabledCipherSuites = filteredCiphers.toTypedArray()
    }

    /**
     * Always presents the app's self-signed RSA client certificate during mTLS regardless of any
     * unrelated CA issuer DNs advertised by an Android TV's `CertificateRequest` message.
     */
    private class ClientIdentityKeyManager(
        private val certificate: X509Certificate,
        private val privateKey: PrivateKey
    ) : X509ExtendedKeyManager() {
        override fun getClientAliases(
            keyType: String?,
            issuers: Array<out Principal>?
        ): Array<String>? = if (matchesRsa(keyType)) arrayOf(CLIENT_ALIAS) else null

        override fun chooseClientAlias(
            keyType: Array<out String>?,
            issuers: Array<out Principal>?,
            socket: Socket?
        ): String? =
            if (keyType.isNullOrEmpty() || keyType.any(::matchesRsa)) {
                CLIENT_ALIAS
            } else {
                null
            }

        override fun chooseEngineClientAlias(
            keyType: Array<out String>?,
            issuers: Array<out Principal>?,
            engine: SSLEngine?
        ): String? =
            if (keyType.isNullOrEmpty() || keyType.any(::matchesRsa)) {
                CLIENT_ALIAS
            } else {
                null
            }

        override fun getServerAliases(
            keyType: String?,
            issuers: Array<out Principal>?
        ): Array<String>? = null

        override fun chooseServerAlias(
            keyType: String?,
            issuers: Array<out Principal>?,
            socket: Socket?
        ): String? = null

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == CLIENT_ALIAS) arrayOf(certificate) else null

        override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == CLIENT_ALIAS) privateKey else null

        private fun matchesRsa(keyType: String?): Boolean = keyType == null || keyType.equals("RSA", ignoreCase = true)

        companion object {
            private const val CLIENT_ALIAS = "pulsetv-client"
        }
    }
}

@Suppress("TooGenericExceptionCaught")
internal fun Closeable?.closeQuietly() {
    if (this == null) return
    try {
        close()
    } catch (ignored: IOException) {
        // Best-effort close during teardown.
    } catch (ignored: RuntimeException) {
        // Guard against Android Conscrypt teardown faults (e.g. NetworkOnMainThreadException).
    }
}
