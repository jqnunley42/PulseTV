package com.pulsetv.core.adb

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

private const val RSA_ALGORITHM = "RSA"
private const val RSA_SIGN_TRANSFORMATION = "RSA/ECB/PKCS1Padding"
private const val RSA_KEY_BITS = 2048
private const val MODULUS_BYTES = RSA_KEY_BITS / 8
private const val MODULUS_WORDS = MODULUS_BYTES / 4
private const val UINT32_BITS = 32
private const val ANDROID_RSA_STRUCT_BYTES = 4 + 4 + MODULUS_BYTES + MODULUS_BYTES + 4
private const val SHA1_TOKEN_BYTES = 20
private const val DEFAULT_PUBLIC_KEY_COMMENT = "pulsetv@android"

// RFC 8017 Section 9.2 ASN.1 DER DigestInfo prefix for SHA-1 (15 bytes).
private val SHA1_DIGEST_INFO_PREFIX =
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

/**
 * Persisted RSA-2048 ADB client identity encoded in standard PKCS#8 and X.509 DER formats.
 *
 * [toString] intentionally omits key bytes to prevent secret exposure in logs or stack traces.
 */
data class AdbIdentity(
    val privateKeyPkcs8: ByteArray,
    val publicKeyX509: ByteArray
) {
    /** Decodes [privateKeyPkcs8] into a JCA RSA [PrivateKey]. */
    fun toPrivateKey(): PrivateKey =
        KeyFactory.getInstance(RSA_ALGORITHM).generatePrivate(PKCS8EncodedKeySpec(privateKeyPkcs8))

    /** Decodes [publicKeyX509] into a JCA [RSAPublicKey]. */
    fun toPublicKey(): RSAPublicKey {
        val key = KeyFactory.getInstance(RSA_ALGORITHM).generatePublic(X509EncodedKeySpec(publicKeyX509))
        return key as? RSAPublicKey ?: error("Stored ADB public key is not an RSA public key")
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdbIdentity) return false
        return MessageDigest.isEqual(privateKeyPkcs8, other.privateKeyPkcs8) &&
            publicKeyX509.contentEquals(other.publicKeyX509)
    }

    override fun hashCode(): Int = 31 * privateKeyPkcs8.contentHashCode() + publicKeyX509.contentHashCode()

    override fun toString(): String =
        "AdbIdentity(privateKeyBytes=${privateKeyPkcs8.size}, publicKeyBytes=${publicKeyX509.size})"
}

/** Generates fresh RSA-2048 [AdbIdentity] key pairs using standard JCA providers. */
object AdbIdentityGenerator {
    /** Generates a new RSA-2048 key pair for ADB authentication. */
    fun generate(): AdbIdentity {
        val generator = KeyPairGenerator.getInstance(RSA_ALGORITHM)
        generator.initialize(RSA_KEY_BITS)
        val pair = generator.generateKeyPair()
        return AdbIdentity(
            privateKeyPkcs8 = pair.private.encoded,
            publicKeyX509 = pair.public.encoded
        )
    }
}

/**
 * Encodes a 2048-bit [RSAPublicKey] into Android's 524-byte little-endian `RSAPublicKey` binary struct,
 * Base64-encodes it, and appends `" <comment>\u0000"` as UTF-8 bytes for `AUTH_TYPE_RSAPUBLICKEY`.
 *
 * @throws IllegalArgumentException if [publicKey] is not a valid odd 2048-bit RSA key or [comment] has control chars.
 */
fun encodeAndroidPublicKey(
    publicKey: RSAPublicKey,
    comment: String = DEFAULT_PUBLIC_KEY_COMMENT
): ByteArray {
    require(!comment.contains('\u0000') && !comment.contains('\n') && !comment.contains('\r')) {
        "ADB public key comment must not contain NUL or newline characters"
    }
    val modulus = publicKey.modulus
    require(modulus.signum() > 0 && modulus.bitLength() == RSA_KEY_BITS && modulus.testBit(0)) {
        "ADB RSA public key must have an odd $RSA_KEY_BITS-bit modulus"
    }
    val exponent = publicKey.publicExponent
    require(exponent.signum() > 0 && exponent.bitLength() <= UINT32_BITS) {
        "ADB RSA public exponent must fit in an unsigned 32-bit integer"
    }
    val r32 = BigInteger.ONE.shiftLeft(UINT32_BITS)
    val n0inv =
        modulus
            .mod(r32)
            .modInverse(r32)
            .negate()
            .mod(r32)
    val rr = BigInteger.ONE.shiftLeft(RSA_KEY_BITS * 2).mod(modulus)
    val structBytes =
        ByteBuffer
            .allocate(ANDROID_RSA_STRUCT_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(MODULUS_WORDS)
            .putInt(n0inv.toInt())
            .put(modulus.toFixedLittleEndianBytes(MODULUS_BYTES))
            .put(rr.toFixedLittleEndianBytes(MODULUS_BYTES))
            .putInt(exponent.toInt())
            .array()
    val encodedBase64 = Base64.getEncoder().encodeToString(structBytes)
    return "$encodedBase64 $comment\u0000".toByteArray(Charsets.UTF_8)
}

/**
 * Signs a raw 20-byte ADB challenge [token] using RSASSA-PKCS1-v1_5 with the SHA-1 `DigestInfo` prefix via
 * `RSA/ECB/PKCS1Padding` so the token is not double-hashed (matching Android `adbd`).
 *
 * @throws IllegalArgumentException if [token] is not exactly 20 bytes long.
 */
fun signToken(
    privateKey: PrivateKey,
    token: ByteArray
): ByteArray {
    require(token.size == SHA1_TOKEN_BYTES) {
        "ADB AUTH token must be exactly $SHA1_TOKEN_BYTES bytes"
    }
    val digestInfo = ByteArray(SHA1_DIGEST_INFO_PREFIX.size + token.size)
    SHA1_DIGEST_INFO_PREFIX.copyInto(digestInfo, destinationOffset = 0)
    token.copyInto(digestInfo, destinationOffset = SHA1_DIGEST_INFO_PREFIX.size)
    val cipher = Cipher.getInstance(RSA_SIGN_TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, privateKey)
    return cipher.doFinal(digestInfo)
}

private fun BigInteger.toFixedLittleEndianBytes(size: Int): ByteArray {
    require(signum() >= 0) { "Expected non-negative BigInteger" }
    val bigEndian = toByteArray()
    val fitsExact = bigEndian.size <= size || (bigEndian.size == size + 1 && bigEndian[0] == 0.toByte())
    require(fitsExact) { "Value exceeds $size bytes" }
    val littleEndian = ByteArray(size)
    var srcIndex = bigEndian.size - 1
    var dstIndex = 0
    while (srcIndex >= 0 && dstIndex < size) {
        littleEndian[dstIndex] = bigEndian[srcIndex]
        srcIndex--
        dstIndex++
    }
    return littleEndian
}
