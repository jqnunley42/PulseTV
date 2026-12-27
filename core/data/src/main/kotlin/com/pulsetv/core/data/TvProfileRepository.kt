package com.pulsetv.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Encrypted repository for the paired Android TV profile and pinned certificate metadata. */
class TvProfileRepository(
    private val store: KeyValueStore,
    private val cipherProvider: () -> CipherEngine?,
    private val onDecryptFailure: (Throwable) -> Unit
) {
    private val writeMutex = Mutex()

    /** Observable paired TV profile, emitting `null` when unpaired or decryption fails. */
    val profile: Flow<PairedTvProfile?> =
        store.flow(StorageKeys.ENCRYPTED_TV_PROFILE).map { encoded ->
            EncryptedPayloadCodec.decryptOrNull(
                encodedCiphertext = encoded,
                serializer = PairedTvProfile.serializer(),
                associatedData = ASSOCIATED_DATA,
                cipherProvider = cipherProvider,
                onDecryptFailure = onDecryptFailure
            )
        }

    /** Reads and decrypts the current paired TV profile once. */
    suspend fun getProfile(): PairedTvProfile? {
        val encoded = store.get(StorageKeys.ENCRYPTED_TV_PROFILE)
        return EncryptedPayloadCodec.decryptOrNull(
            encodedCiphertext = encoded,
            serializer = PairedTvProfile.serializer(),
            associatedData = ASSOCIATED_DATA,
            cipherProvider = cipherProvider,
            onDecryptFailure = onDecryptFailure
        )
    }

    /** Encrypts and persists [profile]. Throws [IllegalStateException] if the vault is unavailable. */
    suspend fun saveProfile(profile: PairedTvProfile) {
        writeMutex.withLock {
            saveProfileLocked(profile)
        }
    }

    /** Updates the cached IP address on the existing paired profile, if present. */
    suspend fun updateCachedIp(ip: String) {
        val normalized = ip.trim()
        require(normalized.isNotEmpty()) { "IP address must not be blank" }
        updateExisting { current -> current.copy(cachedIp = normalized) }
    }

    /** Sets or clears the user-configured static IP override on the existing paired profile. */
    suspend fun updateStaticIp(staticIp: String?) {
        val normalized = staticIp?.trim()?.takeIf { it.isNotEmpty() }
        updateExisting { current -> current.copy(staticIpOverride = normalized) }
    }

    /** Sets or clears the Wake-on-LAN MAC address on the existing paired profile. */
    suspend fun updateMacAddress(mac: String?) {
        val normalized = mac?.trim()?.takeIf { it.isNotEmpty() }
        updateExisting { current -> current.copy(macAddress = normalized) }
    }

    /** Removes the persisted paired TV profile. */
    suspend fun clearProfile() {
        writeMutex.withLock {
            store.remove(StorageKeys.ENCRYPTED_TV_PROFILE)
        }
    }

    private suspend fun updateExisting(transform: (PairedTvProfile) -> PairedTvProfile) {
        writeMutex.withLock {
            val existing = getProfile() ?: return
            saveProfileLocked(transform(existing))
        }
    }

    private suspend fun saveProfileLocked(profile: PairedTvProfile) {
        val encoded =
            EncryptedPayloadCodec.encrypt(
                value = profile,
                serializer = PairedTvProfile.serializer(),
                associatedData = ASSOCIATED_DATA,
                cipherProvider = cipherProvider
            )
        store.put(StorageKeys.ENCRYPTED_TV_PROFILE, encoded)
    }

    companion object {
        private val ASSOCIATED_DATA: ByteArray = "pulsetv:tv_profile:v1".toByteArray(Charsets.UTF_8)
    }
}
