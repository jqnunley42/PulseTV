package com.pulsetv.core.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import java.util.Base64

class TinkAndVaultRepositoriesTest {
    @Test
    fun tinkAes256GcmRoundTripAndTamperRejection() {
        val engine = TinkAeadCipherEngine.createInMemoryForTesting()
        val plaintext = "pulsetv-secret-payload".toByteArray(Charsets.UTF_8)
        val aad = "pulsetv:test:v1".toByteArray(Charsets.UTF_8)

        val ciphertext = engine.encrypt(plaintext, aad)
        assertArrayEquals(plaintext, engine.decrypt(ciphertext, aad))

        val tampered = ciphertext.copyOf()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0xFF).toByte()
        assertThrows(GeneralSecurityException::class.java) {
            engine.decrypt(tampered, aad)
        }

        assertThrows(GeneralSecurityException::class.java) {
            engine.decrypt(ciphertext, "pulsetv:wrong-aad:v1".toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun tvProfileRepositoryEncryptsAtRestAndUpdatesFields() =
        runTest {
            val store = InMemoryKeyValueStore()
            val engine = TinkAeadCipherEngine.createInMemoryForTesting()
            val failures = mutableListOf<Throwable>()
            val repo = TvProfileRepository(store, { engine }, failures::add)

            val profile =
                PairedTvProfile(
                    displayName = "Living Room TV",
                    cachedIp = "192.168.1.42",
                    macAddress = "AA:BB:CC:DD:EE:FF",
                    pinnedCertSha256Hex = "0123456789abcdef",
                    pinnedSpkiSha256Hex = "fedcba9876543210",
                    lastConnectedEpochMs = 1_700_000_000_000L
                )
            repo.saveProfile(profile)

            val rawStored = store.get(StorageKeys.ENCRYPTED_TV_PROFILE)
            assertNotNull(rawStored)
            assertFalse(rawStored!!.contains("Living Room TV"))
            assertFalse(rawStored.contains("192.168.1.42"))
            assertFalse(rawStored.contains("0123456789abcdef"))

            assertEquals(profile, repo.getProfile())
            assertEquals("192.168.1.42", repo.profile.first()?.preferredHost)

            repo.updateStaticIp("192.168.1.99")
            assertEquals("192.168.1.99", repo.getProfile()?.preferredHost)

            repo.updateCachedIp("192.168.1.55")
            repo.updateStaticIp("   ")
            assertEquals("192.168.1.55", repo.getProfile()?.preferredHost)

            repo.updateMacAddress(null)
            assertNull(repo.getProfile()?.macAddress)

            repo.clearProfile()
            assertNull(repo.getProfile())
            assertTrue(failures.isEmpty())
        }

    @Test
    fun tamperedProfileTriggersDecryptFailureWithoutCrashing() =
        runTest {
            val store = InMemoryKeyValueStore()
            val engine = TinkAeadCipherEngine.createInMemoryForTesting()
            val failures = mutableListOf<Throwable>()
            val repo = TvProfileRepository(store, { engine }, failures::add)

            repo.saveProfile(
                PairedTvProfile(
                    displayName = "Bedroom TV",
                    cachedIp = "10.0.0.15",
                    pinnedCertSha256Hex = "abcdef"
                )
            )
            val raw = Base64.getDecoder().decode(store.get(StorageKeys.ENCRYPTED_TV_PROFILE))
            raw[raw.lastIndex] = (raw.last().toInt() xor 0x01).toByte()
            store.put(StorageKeys.ENCRYPTED_TV_PROFILE, Base64.getEncoder().encodeToString(raw))

            assertNull(repo.getProfile())
            assertEquals(1, failures.size)
            assertTrue(failures.first() is GeneralSecurityException)

            assertNull(repo.profile.first())
            assertEquals(2, failures.size)
        }

    @Test
    fun identityVaultEncryptsRoundTripsEnforcesAadSeparationAndProtectsToString() =
        runTest {
            val store = InMemoryKeyValueStore()
            val engine = TinkAeadCipherEngine.createInMemoryForTesting()
            val failures = mutableListOf<Throwable>()
            val identityRepo = IdentityVaultRepository(store, { engine }, failures::add)
            val profileRepo = TvProfileRepository(store, { engine }, failures::add)

            val clientIdentity =
                StoredClientIdentity(
                    certificateDerBase64 = "CERT_BYTES_BASE64",
                    privateKeyPkcs8Base64 = "SUPER_SECRET_CLIENT_KEY",
                    sha256FingerprintHex = "deadbeef"
                )
            val adbIdentity =
                StoredAdbIdentity(
                    privateKeyPkcs8Base64 = "SUPER_SECRET_ADB_KEY",
                    publicKeyX509Base64 = "ADB_PUBLIC_KEY"
                )

            assertFalse(clientIdentity.toString().contains("SUPER_SECRET_CLIENT_KEY"))
            assertFalse(adbIdentity.toString().contains("SUPER_SECRET_ADB_KEY"))

            identityRepo.saveClientIdentity(clientIdentity)
            identityRepo.saveAdbIdentity(adbIdentity)

            val storedClientRaw = store.get(StorageKeys.ENCRYPTED_CLIENT_IDENTITY)!!
            assertFalse(storedClientRaw.contains("SUPER_SECRET_CLIENT_KEY"))
            assertEquals(clientIdentity, identityRepo.getClientIdentity())
            assertEquals(adbIdentity, identityRepo.getAdbIdentity())

            // Copying ciphertext across domains must fail AEAD verification due to distinct AAD.
            store.put(StorageKeys.ENCRYPTED_TV_PROFILE, storedClientRaw)
            assertNull(profileRepo.getProfile())
            assertEquals(1, failures.size)
            assertTrue(failures.first() is GeneralSecurityException)

            // Corrupted Base64 must also degrade cleanly instead of throwing.
            store.put(StorageKeys.ENCRYPTED_CLIENT_IDENTITY, "!!!not-base64!!!")
            assertNull(identityRepo.getClientIdentity())
            assertEquals(2, failures.size)

            identityRepo.clearAllIdentities()
            assertNull(identityRepo.getClientIdentity())
            assertNull(identityRepo.getAdbIdentity())
        }

    @Test
    fun saveFailsClosedWhenCipherUnavailable() =
        runTest {
            val store = InMemoryKeyValueStore()
            val profileRepo = TvProfileRepository(store, { null }, {})
            val identityRepo = IdentityVaultRepository(store, { null }, {})

            var profileFailed = false
            try {
                profileRepo.saveProfile(
                    PairedTvProfile(displayName = "TV", cachedIp = "192.168.1.2", pinnedCertSha256Hex = "abc")
                )
            } catch (_: IllegalStateException) {
                profileFailed = true
            }
            assertTrue(profileFailed)
            assertNull(store.get(StorageKeys.ENCRYPTED_TV_PROFILE))

            var identityFailed = false
            try {
                identityRepo.saveAdbIdentity(StoredAdbIdentity("priv", "pub"))
            } catch (_: IllegalStateException) {
                identityFailed = true
            }
            assertTrue(identityFailed)
            assertNull(store.get(StorageKeys.ENCRYPTED_ADB_IDENTITY))
        }

    @Test
    fun tvProfileRepositorySupportsMultipleTvsSwitchRenameAndRemoval() =
        runTest {
            val store = InMemoryKeyValueStore()
            val engine = TinkAeadCipherEngine.createInMemoryForTesting()
            val repo = TvProfileRepository(store, { engine }, {})

            val livingRoom =
                PairedTvProfile(
                    id = "tv-aaa",
                    displayName = "Living Room TCL",
                    cachedIp = "192.168.50.18",
                    pinnedCertSha256Hex = "a".repeat(64)
                )
            val bedroom =
                PairedTvProfile(
                    id = "tv-bbb",
                    displayName = "Bedroom TV",
                    cachedIp = "192.168.50.101",
                    pinnedCertSha256Hex = "b".repeat(64)
                )

            repo.saveProfile(livingRoom)
            repo.saveProfile(bedroom)

            assertEquals(2, repo.profiles.first().size)
            assertEquals("tv-bbb", repo.getProfile()?.id)

            val switched = repo.selectProfile("tv-aaa")
            assertEquals("Living Room TCL", switched?.displayName)
            assertEquals("tv-aaa", repo.profile.first()?.id)

            repo.updateDisplayName("Main QM7")
            assertEquals("Main QM7", repo.getProfile()?.displayName)
            assertEquals("Main QM7", repo.getProfiles().first { it.id == "tv-aaa" }.displayName)

            assertTrue(repo.removeProfile("tv-aaa"))
            assertEquals(1, repo.getProfiles().size)
            assertEquals("tv-bbb", repo.getProfile()?.id)

            assertTrue(repo.removeProfile("tv-bbb"))
            assertTrue(repo.getProfiles().isEmpty())
            assertNull(repo.getProfile())
        }

    @Test
    fun tvProfileRepositoryMigratesLegacySingleProfileToMultiTvList() =
        runTest {
            val store = InMemoryKeyValueStore()
            val engine = TinkAeadCipherEngine.createInMemoryForTesting()
            val repo = TvProfileRepository(store, { engine }, {})
            val legacy =
                PairedTvProfile(
                    displayName = "Legacy TV",
                    cachedIp = "192.168.1.50",
                    pinnedCertSha256Hex = "c".repeat(64)
                )
            repo.saveProfile(legacy)
            store.remove(StorageKeys.ENCRYPTED_TV_PROFILES)

            assertEquals(listOf(legacy), repo.profiles.first())
            assertEquals(listOf(legacy), repo.getProfiles())
        }
}
