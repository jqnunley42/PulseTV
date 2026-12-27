package com.pulsetv.core.protocol

import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.SubjectKeyIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.operator.ContentSigner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Date

private const val RSA_KEY_SIZE_BITS = 2048
private const val SERIAL_RANDOM_BITS = 127
private const val CLOCK_SKEW_DAYS = 1L
private const val DEFAULT_VALIDITY_YEARS = 20
private const val SHA1_ALGORITHM = "SHA-1"
private const val SHA256_ALGORITHM = "SHA-256"
private const val SIGNATURE_ALGORITHM = "SHA256withRSA"
private const val HEX_MASK = 0xFF
private const val HEX_SHIFT = 4
private const val LOW_NIBBLE_MASK = 0x0F
private val HEX_DIGITS = "0123456789abcdef".toCharArray()

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance(SHA256_ALGORITHM).digest(bytes)

internal fun ByteArray.toLowerHex(): String {
    val chars = CharArray(size * 2)
    for (index in indices) {
        val value = this[index].toInt() and HEX_MASK
        chars[index * 2] = HEX_DIGITS[value ushr HEX_SHIFT]
        chars[index * 2 + 1] = HEX_DIGITS[value and LOW_NIBBLE_MASK]
    }
    return String(chars)
}

/**
 * Self-signed RSA-2048 client identity used for mutual TLS with Android TV Remote v2.
 *
 * [toString] omits private key material so callers cannot accidentally log sensitive bytes.
 */
data class ClientIdentity(
    val certificateDer: ByteArray,
    val privateKeyPkcs8: ByteArray
) {
    /** Decoded X.509 client certificate. */
    val x509Certificate: X509Certificate
        get() {
            val factory = CertificateFactory.getInstance("X.509")
            return factory.generateCertificate(ByteArrayInputStream(certificateDer)) as X509Certificate
        }

    /** Decoded RSA client private key. */
    val privateKey: PrivateKey
        get() = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privateKeyPkcs8))

    /** Lowercase SHA-256 fingerprint of the DER-encoded client certificate. */
    val sha256FingerprintHex: String
        get() = sha256(certificateDer).toLowerHex()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ClientIdentity) return false
        return certificateDer.contentEquals(other.certificateDer) &&
            MessageDigest.isEqual(privateKeyPkcs8, other.privateKeyPkcs8)
    }

    override fun hashCode(): Int {
        var result = certificateDer.contentHashCode()
        result = 31 * result + privateKeyPkcs8.contentHashCode()
        return result
    }

    override fun toString(): String =
        "ClientIdentity(sha256FingerprintHex=$sha256FingerprintHex, privateKey=<redacted>)"
}

/**
 * Generates self-signed RSA-2048 X.509 client identities using standard platform JCA primitives
 * and direct BouncyCastle ASN.1 builders with zero JCA provider reflection (R8-safe).
 */
object ClientIdentityGenerator {
    private val secureRandom = SecureRandom()

    /** Generates a new self-signed RSA-2048 [ClientIdentity] suitable for Android TV mTLS. */
    fun generate(
        commonName: String = "PulseTV",
        organization: String = "PulseTV",
        validityYears: Int = DEFAULT_VALIDITY_YEARS
    ): ClientIdentity {
        require(commonName.isNotBlank()) { "commonName must not be blank" }
        require(organization.isNotBlank()) { "organization must not be blank" }
        require(validityYears > 0) { "validityYears must be positive" }

        val keyPairGenerator = KeyPairGenerator.getInstance("RSA")
        keyPairGenerator.initialize(RSAKeyGenParameterSpec(RSA_KEY_SIZE_BITS, RSAKeyGenParameterSpec.F4), secureRandom)
        val keyPair = keyPairGenerator.generateKeyPair()

        val nameBuilder = X500NameBuilder(BCStyle.INSTANCE)
        nameBuilder.addRDN(BCStyle.CN, commonName)
        nameBuilder.addRDN(BCStyle.O, organization)
        val subject = nameBuilder.build()
        val serial = BigInteger(SERIAL_RANDOM_BITS, secureRandom).add(BigInteger.ONE)
        val notBefore = Date.from(Instant.now().minus(CLOCK_SKEW_DAYS, ChronoUnit.DAYS))
        val notAfter = Date.from(ZonedDateTime.now(ZoneOffset.UTC).plusYears(validityYears.toLong()).toInstant())

        val spki = SubjectPublicKeyInfo.getInstance(keyPair.public.encoded)
        val skiBytes = MessageDigest.getInstance(SHA1_ALGORITHM).digest(spki.publicKeyData.bytes)
        val certBuilder = X509v3CertificateBuilder(subject, serial, notBefore, notAfter, subject, spki)
        certBuilder.addExtension(Extension.basicConstraints, false, BasicConstraints(0))
        certBuilder.addExtension(
            Extension.keyUsage,
            true,
            KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment)
        )
        certBuilder.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_clientAuth))
        certBuilder.addExtension(
            Extension.subjectAlternativeName,
            false,
            GeneralNames(GeneralName(GeneralName.dNSName, commonName))
        )
        certBuilder.addExtension(Extension.subjectKeyIdentifier, false, SubjectKeyIdentifier(skiBytes))

        val certHolder = certBuilder.build(JcaSha256RsaContentSigner(keyPair.private))
        val certificateBytes = certHolder.encoded
        val certificate =
            CertificateFactory
                .getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certificateBytes)) as X509Certificate

        return ClientIdentity(
            certificateDer = certificate.encoded,
            privateKeyPkcs8 = keyPair.private.encoded
        )
    }

    private class JcaSha256RsaContentSigner(
        private val privateKey: PrivateKey
    ) : ContentSigner {
        private val buffer = ByteArrayOutputStream()
        private val algorithmId = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)

        override fun getAlgorithmIdentifier(): AlgorithmIdentifier = algorithmId

        override fun getOutputStream(): OutputStream = buffer

        override fun getSignature(): ByteArray {
            val signer = Signature.getInstance(SIGNATURE_ALGORITHM)
            signer.initSign(privateKey)
            signer.update(buffer.toByteArray())
            return signer.sign()
        }
    }
}
