package com.pulsetv.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer

/** Encrypted repository for paired Android TV profiles and pinned certificate metadata. */
class TvProfileRepository(
    private val store: KeyValueStore,
    private val cipherProvider: () -> CipherEngine?,
    private val onDecryptFailure: (Throwable) -> Unit
) {
    private val writeMutex = Mutex()
    private val listSerializer = ListSerializer(PairedTvProfile.serializer())

    /** Observable active paired TV profile, emitting `null` when unpaired or decryption fails. */
    val profile: Flow<PairedTvProfile?> =
        store.flow(StorageKeys.ENCRYPTED_TV_PROFILE).map { encoded ->
            decryptActiveProfile(encoded)
        }

    /** Observable list of all saved paired TV profiles (migrating legacy single profile automatically). */
    val profiles: Flow<List<PairedTvProfile>> =
        combine(
            store.flow(StorageKeys.ENCRYPTED_TV_PROFILES),
            profile
        ) { encodedList, active ->
            val saved = decryptProfilesList(encodedList)
            when {
                saved.isNotEmpty() -> saved
                active != null -> listOf(active)
                else -> emptyList()
            }
        }

    /** Reads and decrypts the current active paired TV profile once. */
    suspend fun getProfile(): PairedTvProfile? = decryptActiveProfile(store.get(StorageKeys.ENCRYPTED_TV_PROFILE))

    /** Reads and decrypts all saved paired TV profiles once. */
    suspend fun getProfiles(): List<PairedTvProfile> {
        val saved = decryptProfilesList(store.get(StorageKeys.ENCRYPTED_TV_PROFILES))
        if (saved.isNotEmpty()) return saved
        return listOfNotNull(getProfile())
    }

    /** Encrypts and persists [profile] as active, upserting it in the saved multi-TV list. */
    suspend fun saveProfile(profile: PairedTvProfile) {
        writeMutex.withLock {
            val currentList = readProfilesListLocked()
            val updatedList = upsertProfile(currentList, profile)
            saveActiveProfileLocked(profile)
            saveProfilesListLocked(updatedList)
        }
    }

    /** Switches the active TV to the saved profile matching [profileId], or returns `null` if absent. */
    suspend fun selectProfile(profileId: String): PairedTvProfile? =
        writeMutex.withLock {
            val currentList = readProfilesListLocked()
            val target = currentList.firstOrNull { it.id == profileId } ?: return@withLock null
            saveActiveProfileLocked(target)
            target
        }

    /** Removes a saved TV by [profileId], promoting the next saved TV if the active one was removed. */
    suspend fun removeProfile(profileId: String): Boolean =
        writeMutex.withLock {
            val currentList = readProfilesListLocked()
            val remaining = currentList.filterNot { it.id == profileId }
            if (remaining.size == currentList.size) return@withLock false
            val active = getProfile()
            if (remaining.isEmpty()) {
                store.remove(StorageKeys.ENCRYPTED_TV_PROFILE)
                store.remove(StorageKeys.ENCRYPTED_TV_PROFILES)
            } else {
                saveProfilesListLocked(remaining)
                if (active == null || active.id == profileId) {
                    saveActiveProfileLocked(remaining.first())
                }
            }
            true
        }

    /** Updates the cached IP address on the existing active paired profile, if present. */
    suspend fun updateCachedIp(ip: String) {
        val normalized = ip.trim()
        require(normalized.isNotEmpty()) { "IP address must not be blank" }
        updateExisting { current -> current.copy(cachedIp = normalized) }
    }

    /** Sets or clears the user-configured static IP override on the active paired profile. */
    suspend fun updateStaticIp(staticIp: String?) {
        val normalized = staticIp?.trim()?.takeIf { it.isNotEmpty() }
        updateExisting { current -> current.copy(staticIpOverride = normalized) }
    }

    /** Sets or clears the Wake-on-LAN MAC address on the active paired profile. */
    suspend fun updateMacAddress(mac: String?) {
        val normalized = mac?.trim()?.takeIf { it.isNotEmpty() }
        updateExisting { current -> current.copy(macAddress = normalized) }
    }

    /** Updates the friendly display name on the active paired profile. */
    suspend fun updateDisplayName(displayName: String) {
        val normalized = displayName.trim()
        require(normalized.isNotEmpty()) { "Display name must not be blank" }
        updateExisting { current -> current.copy(displayName = normalized) }
    }

    /** Replaces all persisted paired TV profiles atomically from a verified portable backup. */
    suspend fun replaceAllProfiles(
        profiles: List<PairedTvProfile>,
        activeProfileId: String?
    ): PairedTvProfile? =
        writeMutex.withLock {
            val distinct = profiles.distinctBy { it.id }
            if (distinct.isEmpty()) {
                store.remove(StorageKeys.ENCRYPTED_TV_PROFILE)
                store.remove(StorageKeys.ENCRYPTED_TV_PROFILES)
                null
            } else {
                val active = distinct.firstOrNull { it.id == activeProfileId } ?: distinct.first()
                saveActiveProfileLocked(active)
                saveProfilesListLocked(distinct)
                active
            }
        }

    /** Removes all persisted paired TV profiles. */
    suspend fun clearProfile() {
        writeMutex.withLock {
            store.remove(StorageKeys.ENCRYPTED_TV_PROFILE)
            store.remove(StorageKeys.ENCRYPTED_TV_PROFILES)
        }
    }

    private suspend fun updateExisting(transform: (PairedTvProfile) -> PairedTvProfile) {
        writeMutex.withLock {
            val existing = getProfile() ?: return
            val updated = transform(existing)
            val updatedList = upsertProfile(readProfilesListLocked(), updated)
            saveActiveProfileLocked(updated)
            saveProfilesListLocked(updatedList)
        }
    }

    private suspend fun readProfilesListLocked(): List<PairedTvProfile> {
        val saved = decryptProfilesList(store.get(StorageKeys.ENCRYPTED_TV_PROFILES))
        if (saved.isNotEmpty()) return saved
        return listOfNotNull(getProfile())
    }

    private fun upsertProfile(
        existing: List<PairedTvProfile>,
        incoming: PairedTvProfile
    ): List<PairedTvProfile> {
        val index =
            existing.indexOfFirst { item ->
                item.id == incoming.id ||
                    (
                        item.pinnedCertSha256Hex.isNotEmpty() &&
                            item.pinnedCertSha256Hex == incoming.pinnedCertSha256Hex
                    )
            }
        return if (index >= 0) {
            existing.toMutableList().apply { set(index, incoming) }
        } else {
            existing + incoming
        }
    }

    private fun decryptActiveProfile(encoded: String?): PairedTvProfile? =
        EncryptedPayloadCodec.decryptOrNull(
            encodedCiphertext = encoded,
            serializer = PairedTvProfile.serializer(),
            associatedData = ASSOCIATED_DATA,
            cipherProvider = cipherProvider,
            onDecryptFailure = onDecryptFailure
        )

    private fun decryptProfilesList(encoded: String?): List<PairedTvProfile> =
        EncryptedPayloadCodec.decryptOrNull(
            encodedCiphertext = encoded,
            serializer = listSerializer,
            associatedData = PROFILES_LIST_ASSOCIATED_DATA,
            cipherProvider = cipherProvider,
            onDecryptFailure = onDecryptFailure
        ) ?: emptyList()

    private suspend fun saveActiveProfileLocked(profile: PairedTvProfile) {
        val encoded =
            EncryptedPayloadCodec.encrypt(
                value = profile,
                serializer = PairedTvProfile.serializer(),
                associatedData = ASSOCIATED_DATA,
                cipherProvider = cipherProvider
            )
        store.put(StorageKeys.ENCRYPTED_TV_PROFILE, encoded)
    }

    private suspend fun saveProfilesListLocked(profiles: List<PairedTvProfile>) {
        val encoded =
            EncryptedPayloadCodec.encrypt(
                value = profiles,
                serializer = listSerializer,
                associatedData = PROFILES_LIST_ASSOCIATED_DATA,
                cipherProvider = cipherProvider
            )
        store.put(StorageKeys.ENCRYPTED_TV_PROFILES, encoded)
    }

    companion object {
        private val ASSOCIATED_DATA: ByteArray = "pulsetv:tv_profile:v1".toByteArray(Charsets.UTF_8)
        private val PROFILES_LIST_ASSOCIATED_DATA: ByteArray = "pulsetv:tv_profiles_list:v2".toByteArray(Charsets.UTF_8)
    }
}
