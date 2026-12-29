package com.pulsetv.core.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Versioned cleartext payload inside an encrypted `.pulsetv` portable backup archive.
 *
 * Holds the RSA-2048 X.509 client identity trusted by paired Android TVs, pinned TOFU server
 * certificates for every saved TV, optional ADB RSA keypair, app shortcuts, and user settings.
 */
@Serializable
data class PortableBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val clientIdentity: StoredClientIdentity? = null,
    val adbIdentity: StoredAdbIdentity? = null,
    val profiles: List<PairedTvProfile> = emptyList(),
    val activeProfileId: String? = null,
    val preferences: UserPreferences = UserPreferences(),
    val customShortcuts: List<AppShortcut> = emptyList(),
    val pinnedShortcutIds: List<String> = emptyList()
) {
    override fun toString(): String =
        "PortableBackupPayload(schemaVersion=$schemaVersion, " +
            "hasClientIdentity=${clientIdentity != null}, " +
            "hasAdbIdentity=${adbIdentity != null}, " +
            "profileCount=${profiles.size})"

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

/**
 * Passphrase-authenticated portable backup codec (`PULSETV1` binary envelope).
 *
 * Wire layout:
 * - `8` bytes magic header: `PULSETV1` (authenticated as AES-GCM AAD together with salt & IV)
 * - `16` bytes CSPRNG PBKDF2 salt
 * - `12` bytes CSPRNG AES-GCM IV
 * - `N` bytes AES-256-GCM ciphertext + 128-bit authentication tag
 *
 * Key derivation uses `PBKDF2WithHmacSHA256` with `210,000` iterations (OWASP recommendation).
 */
object PortableBackupCodec {
    const val MIN_PASSPHRASE_LENGTH: Int = 8
    const val MAX_BACKUP_BYTES: Int = 512 * 1024

    private const val PBKDF2_ALGORITHM: String = "PBKDF2WithHmacSHA256"
    private const val CIPHER_TRANSFORMATION: String = "AES/GCM/NoPadding"
    private const val KEY_ALGORITHM: String = "AES"
    private const val PBKDF2_ITERATIONS: Int = 210_000
    private const val KEY_LENGTH_BITS: Int = 256
    private const val GCM_TAG_BITS: Int = 128
    private const val SALT_BYTES: Int = 16
    private const val IV_BYTES: Int = 12
    private const val SHA256_HEX_CHARS: Int = 64

    private val MAGIC_HEADER: ByteArray = "PULSETV1".toByteArray(Charsets.US_ASCII)
    private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{$SHA256_HEX_CHARS}$")

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    /**
     * Validates and encrypts [payload] with [passphrase] into a self-contained `.pulsetv` byte array.
     * Zeroes [passphrase] in a `finally` block so sensitive characters do not linger on heap.
     */
    fun encrypt(
        payload: PortableBackupPayload,
        passphrase: CharArray,
        secureRandom: SecureRandom = SecureRandom()
    ): ByteArray {
        try {
            requireValidPassphrase(passphrase)
            validatePayload(payload)
            val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
            val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
            val header = buildHeader(salt, iv)
            val keyBytes = deriveAesKeyBytes(passphrase, salt)
            return try {
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(
                    Cipher.ENCRYPT_MODE,
                    SecretKeySpec(keyBytes, KEY_ALGORITHM),
                    GCMParameterSpec(GCM_TAG_BITS, iv)
                )
                cipher.updateAAD(header)
                val plaintext = json.encodeToString(PortableBackupPayload.serializer(), payload).encodeToByteArray()
                val ciphertext = cipher.doFinal(plaintext)
                ByteBuffer
                    .allocate(header.size + ciphertext.size)
                    .put(header)
                    .put(ciphertext)
                    .array()
            } finally {
                keyBytes.fill(0)
            }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    /**
     * Authenticates, decrypts, and validates a `.pulsetv` [archive] using [passphrase].
     * Zeroes [passphrase] in a `finally` block.
     *
     * @throws IllegalArgumentException if the archive header, size, passphrase length, or payload schema is invalid.
     * @throws AEADBadTagException if the passphrase is wrong or the archive bytes were tampered with.
     */
    fun decrypt(
        archive: ByteArray,
        passphrase: CharArray
    ): PortableBackupPayload {
        try {
            requireValidPassphrase(passphrase)
            val headerSize = MAGIC_HEADER.size + SALT_BYTES + IV_BYTES
            val minSize = headerSize + (GCM_TAG_BITS / Byte.SIZE_BITS)
            require(archive.size in minSize..MAX_BACKUP_BYTES) {
                "Invalid PulseTV backup file size"
            }
            for (index in MAGIC_HEADER.indices) {
                require(archive[index] == MAGIC_HEADER[index]) {
                    "Not a valid PulseTV backup file"
                }
            }
            val header = archive.copyOfRange(0, headerSize)
            val saltStart = MAGIC_HEADER.size
            val ivStart = saltStart + SALT_BYTES
            val salt = archive.copyOfRange(saltStart, ivStart)
            val iv = archive.copyOfRange(ivStart, headerSize)
            val ciphertext = archive.copyOfRange(headerSize, archive.size)
            val keyBytes = deriveAesKeyBytes(passphrase, salt)
            val plaintext =
                try {
                    val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(keyBytes, KEY_ALGORITHM),
                        GCMParameterSpec(GCM_TAG_BITS, iv)
                    )
                    cipher.updateAAD(header)
                    cipher.doFinal(ciphertext)
                } finally {
                    keyBytes.fill(0)
                }
            val decoded =
                try {
                    json.decodeFromString(PortableBackupPayload.serializer(), plaintext.decodeToString())
                } catch (ex: SerializationException) {
                    throw IllegalArgumentException("Corrupted backup payload JSON", ex)
                } finally {
                    plaintext.fill(0)
                }
            validatePayload(decoded)
            return decoded
        } finally {
            passphrase.fill('\u0000')
        }
    }

    private fun requireValidPassphrase(passphrase: CharArray) {
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH && passphrase.any { !it.isWhitespace() }) {
            "Backup passphrase must be at least $MIN_PASSPHRASE_LENGTH characters"
        }
    }

    private fun buildHeader(
        salt: ByteArray,
        iv: ByteArray
    ): ByteArray =
        ByteBuffer
            .allocate(MAGIC_HEADER.size + SALT_BYTES + IV_BYTES)
            .put(MAGIC_HEADER)
            .put(salt)
            .put(iv)
            .array()

    private fun deriveAesKeyBytes(
        passphrase: CharArray,
        salt: ByteArray
    ): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun validatePayload(payload: PortableBackupPayload) {
        require(payload.schemaVersion == PortableBackupPayload.CURRENT_SCHEMA_VERSION) {
            "Unsupported backup schema version: ${payload.schemaVersion}"
        }
        payload.clientIdentity?.let(::validateClientIdentity)
        payload.profiles.forEach(::validateProfile)
    }

    private fun validateClientIdentity(identity: StoredClientIdentity) {
        require(HEX_64_REGEX.matches(identity.sha256FingerprintHex)) {
            "Invalid client certificate fingerprint in backup"
        }
        try {
            val decoder = Base64.getDecoder()
            val certBytes = decoder.decode(identity.certificateDerBase64)
            val keyBytes = decoder.decode(identity.privateKeyPkcs8Base64)
            CertificateFactory.getInstance("X.509").generateCertificate(certBytes.inputStream())
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        } catch (ex: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid base64 client identity in backup", ex)
        } catch (ex: GeneralSecurityException) {
            throw IllegalArgumentException("Malformed RSA/X.509 client identity in backup", ex)
        }
    }

    private fun validateProfile(profile: PairedTvProfile) {
        require(profile.id.isNotBlank() && profile.displayName.isNotBlank() && profile.cachedIp.isNotBlank()) {
            "Backup contains an incomplete TV profile"
        }
        require(HEX_64_REGEX.matches(profile.pinnedCertSha256Hex)) {
            "Backup TV profile has invalid pinned certificate SHA-256"
        }
        val spki = profile.pinnedSpkiSha256Hex
        require(spki == null || HEX_64_REGEX.matches(spki)) {
            "Backup TV profile has invalid pinned SPKI SHA-256"
        }
    }
}
