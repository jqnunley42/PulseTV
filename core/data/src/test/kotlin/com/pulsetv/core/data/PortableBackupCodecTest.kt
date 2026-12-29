package com.pulsetv.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.AEADBadTagException

class PortableBackupCodecTest {
    @Test
    fun roundTripsClientIdentityMultiTvProfilesAndZeroesPassphrase() {
        val identity = generateValidStoredClientIdentity()
        val payload =
            PortableBackupPayload(
                exportedAtEpochMs = 1_766_900_000_000L,
                clientIdentity = identity,
                adbIdentity = StoredAdbIdentity("cHJpdmF0ZQ==", "cHVibGlj"),
                profiles =
                    listOf(
                        PairedTvProfile(
                            id = "living-room",
                            displayName = "TCL 55QM751G",
                            cachedIp = "192.168.1.42",
                            macAddress = "AA:BB:CC:DD:EE:FF",
                            pinnedCertSha256Hex = "a".repeat(64),
                            pinnedSpkiSha256Hex = "b".repeat(64)
                        ),
                        PairedTvProfile(
                            id = "bedroom",
                            displayName = "Bedroom Google TV",
                            cachedIp = "192.168.1.88",
                            pinnedCertSha256Hex = "c".repeat(64)
                        )
                    ),
                activeProfileId = "bedroom",
                preferences =
                    UserPreferences(
                        themeMode = ThemeMode.AMOLED_BLACK,
                        foldRemoteOnRight = true,
                        widgetOpacityPercent = 85
                    ),
                customShortcuts =
                    listOf(
                        AppShortcut(id = "custom-1", label = "SmartTube", uri = "com.teamsmart.videomanager.tv")
                    ),
                pinnedShortcutIds = listOf("custom-1", "plex")
            )

        val encryptPass = "correct-horse-battery".toCharArray()
        val encrypted = PortableBackupCodec.encrypt(payload, encryptPass)
        assertTrue("encrypt must zero passphrase char array", encryptPass.all { it == '\u0000' })

        val decryptPass = "correct-horse-battery".toCharArray()
        val restored = PortableBackupCodec.decrypt(encrypted, decryptPass)
        assertTrue("decrypt must zero passphrase char array", decryptPass.all { it == '\u0000' })
        assertEquals(payload, restored)
    }

    @Test
    fun rejectsWrongPassphraseAndTamperedHeaderOrCiphertext() {
        val payload =
            PortableBackupPayload(
                exportedAtEpochMs = 1_766_900_000_000L,
                clientIdentity = generateValidStoredClientIdentity()
            )
        val encrypted = PortableBackupCodec.encrypt(payload, "strong-passphrase-1".toCharArray())

        try {
            PortableBackupCodec.decrypt(encrypted, "wrong-passphrase-99".toCharArray())
            fail("Expected AEADBadTagException for wrong passphrase")
        } catch (expected: AEADBadTagException) {
            // Expected
        }

        val tamperedCiphertext = encrypted.copyOf()
        tamperedCiphertext[tamperedCiphertext.lastIndex] =
            (tamperedCiphertext.last().toInt() xor 0x55).toByte()
        try {
            PortableBackupCodec.decrypt(tamperedCiphertext, "strong-passphrase-1".toCharArray())
            fail("Expected AEADBadTagException for tampered ciphertext")
        } catch (expected: AEADBadTagException) {
            // Expected
        }

        val tamperedSaltHeader = encrypted.copyOf()
        tamperedSaltHeader[10] = (tamperedSaltHeader[10].toInt() xor 0x01).toByte()
        try {
            PortableBackupCodec.decrypt(tamperedSaltHeader, "strong-passphrase-1".toCharArray())
            fail("Expected AEADBadTagException for tampered AAD header")
        } catch (expected: AEADBadTagException) {
            // Expected
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsShortPassphrase() {
        PortableBackupCodec.encrypt(
            payload = PortableBackupPayload(exportedAtEpochMs = 1L),
            passphrase = "short".toCharArray()
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidPinnedCertificateHash() {
        PortableBackupCodec.encrypt(
            payload =
                PortableBackupPayload(
                    exportedAtEpochMs = 1L,
                    profiles =
                        listOf(
                            PairedTvProfile(
                                id = "bad",
                                displayName = "Bad TV",
                                cachedIp = "192.168.1.10",
                                pinnedCertSha256Hex = "not-a-sha256"
                            )
                        )
                ),
            passphrase = "valid-passphrase-123".toCharArray()
        )
    }

    @Test
    fun restoresRepositoriesAtomicallyFromBackupPayload() =
        runTest {
            val store = MapKeyValueStore()
            val cipher = FakeXorCipher()
            val profileRepo = TvProfileRepository(store, { cipher }, {})
            val prefsRepo = PreferencesRepository(store)

            val profiles =
                listOf(
                    PairedTvProfile(
                        id = "tv-1",
                        displayName = "Living Room",
                        cachedIp = "192.168.1.20",
                        pinnedCertSha256Hex = "1".repeat(64)
                    ),
                    PairedTvProfile(
                        id = "tv-2",
                        displayName = "Office TCL",
                        cachedIp = "192.168.1.21",
                        pinnedCertSha256Hex = "2".repeat(64)
                    )
                )
            val active = profileRepo.replaceAllProfiles(profiles, activeProfileId = "tv-2")
            assertEquals("tv-2", active?.id)
            assertEquals(2, profileRepo.getProfiles().size)
            assertEquals("Office TCL", profileRepo.getProfile()?.displayName)

            prefsRepo.restoreFromBackup(
                restoredPreferences =
                    UserPreferences(
                        themeMode = ThemeMode.DARK,
                        enableAdbControls = true,
                        adbWarningAccepted = false
                    ),
                restoredCustomShortcuts =
                    listOf(
                        AppShortcut(id = "c1", label = "Moonlight", uri = "com.limelight"),
                        AppShortcut(id = "bad", label = "Bad", uri = "not a valid uri")
                    ),
                restoredPinnedIds = listOf("c1", "youtube")
            )

            val prefs = prefsRepo.preferences.first()
            assertEquals(ThemeMode.DARK, prefs.themeMode)
            // Security gate invariant: ADB stays disabled if adbWarningAccepted was false
            assertEquals(false, prefs.enableAdbControls)
            val shortcuts = prefsRepo.appShortcuts.first()
            assertEquals("c1", shortcuts[0].id)
            assertEquals("youtube", shortcuts[1].id)
        }

    private fun generateValidStoredClientIdentity(): StoredClientIdentity {
        val tempFile = File.createTempFile("pulsetv-backup-test-", ".p12")
        tempFile.delete()
        val password = "test-store-password".toCharArray()
        return try {
            val keytoolBin = File(System.getProperty("java.home"), "bin/keytool").absolutePath
            val process =
                ProcessBuilder(
                    keytoolBin,
                    "-genkeypair",
                    "-storetype",
                    "PKCS12",
                    "-keystore",
                    tempFile.absolutePath,
                    "-alias",
                    "client",
                    "-keyalg",
                    "RSA",
                    "-keysize",
                    "2048",
                    "-validity",
                    "30",
                    "-storepass",
                    String(password),
                    "-keypass",
                    String(password),
                    "-dname",
                    "CN=pulsetv-test"
                ).redirectErrorStream(true).start()
            assertEquals("keytool must exit 0", 0, process.waitFor())
            val ks = KeyStore.getInstance("PKCS12")
            tempFile.inputStream().use { ks.load(it, password) }
            val certDer = ks.getCertificate("client").encoded
            val privateKeyDer = ks.getKey("client", password).encoded
            val fpHex =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(certDer)
                    .joinToString("") { "%02x".format(it) }
            val encoder = Base64.getEncoder()
            StoredClientIdentity(
                certificateDerBase64 = encoder.encodeToString(certDer),
                privateKeyPkcs8Base64 = encoder.encodeToString(privateKeyDer),
                sha256FingerprintHex = fpHex
            )
        } finally {
            tempFile.delete()
        }
    }

    private class FakeXorCipher : CipherEngine {
        override fun encrypt(
            plaintext: ByteArray,
            associatedData: ByteArray
        ): ByteArray = plaintext.map { (it.toInt() xor 0x3C).toByte() }.toByteArray()

        override fun decrypt(
            ciphertext: ByteArray,
            associatedData: ByteArray
        ): ByteArray = encrypt(ciphertext, associatedData)
    }

    private class MapKeyValueStore : KeyValueStore {
        private val map = MutableStateFlow<Map<String, String>>(emptyMap())

        override fun flow(key: String): Flow<String?> = map.map { it[key] }

        override suspend fun get(key: String): String? = map.value[key]

        override suspend fun put(
            key: String,
            value: String
        ) {
            map.value = map.value + (key to value)
        }

        override suspend fun remove(key: String) {
            map.value = map.value - key
        }

        override suspend fun clearKeys(keys: Set<String>) {
            map.value = map.value - keys
        }
    }
}
