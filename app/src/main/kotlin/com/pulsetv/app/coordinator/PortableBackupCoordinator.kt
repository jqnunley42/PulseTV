package com.pulsetv.app.coordinator

import com.pulsetv.core.data.PairedTvProfile
import com.pulsetv.core.data.PortableBackupCodec
import com.pulsetv.core.data.PortableBackupPayload
import com.pulsetv.core.data.PulseTvDataContainer
import com.pulsetv.core.data.StoredClientIdentity
import com.pulsetv.core.data.VaultHealthState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException
import java.util.Base64

/**
 * Coordinates exporting and restoring passphrase-encrypted `.pulsetv` portable backups across
 * [PulseTvDataContainer], [ClientIdentityProvider], and the active Remote v2 / ADB sessions.
 */
internal class PortableBackupCoordinator(
    private val dataContainer: PulseTvDataContainer,
    private val identityProvider: ClientIdentityProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    suspend fun exportArchive(passphrase: CharArray): Result<ByteArray> =
        withContext(ioDispatcher) {
            try {
                if (dataContainer.vault.healthState.value !is VaultHealthState.Healthy) {
                    passphrase.fill('\u0000')
                    return@withContext Result.failure(
                        IllegalStateException("Reset corrupted keystore before exporting a backup.")
                    )
                }
                val clientIdentity = ensureStoredClientIdentity()
                val profiles = dataContainer.tvProfileRepository.getProfiles()
                if (clientIdentity == null && profiles.isEmpty()) {
                    passphrase.fill('\u0000')
                    return@withContext Result.failure(
                        IllegalStateException("Pair at least one TV before exporting a backup.")
                    )
                }
                val payload =
                    PortableBackupPayload(
                        exportedAtEpochMs = clockMs(),
                        clientIdentity = clientIdentity,
                        adbIdentity = dataContainer.identityVaultRepository.getAdbIdentity(),
                        profiles = profiles,
                        activeProfileId = dataContainer.tvProfileRepository.getProfile()?.id,
                        preferences = dataContainer.preferencesRepository.preferences.first(),
                        customShortcuts = dataContainer.preferencesRepository.customShortcuts.first(),
                        pinnedShortcutIds = dataContainer.preferencesRepository.pinnedShortcutIds.first()
                    )
                Result.success(PortableBackupCodec.encrypt(payload, passphrase))
            } catch (ex: CancellationException) {
                passphrase.fill('\u0000')
                throw ex
            } catch (ex: IllegalArgumentException) {
                Result.failure(ex)
            } catch (ex: GeneralSecurityException) {
                Result.failure(IllegalStateException("Failed to encrypt backup archive.", ex))
            }
        }

    suspend fun importArchive(
        archiveBytes: ByteArray,
        passphrase: CharArray,
        onBeforeApply: suspend () -> Unit,
        onRestored: suspend (PairedTvProfile?) -> Unit
    ): Result<Int> =
        withContext(ioDispatcher) {
            try {
                val payload = PortableBackupCodec.decrypt(archiveBytes, passphrase)
                onBeforeApply()
                if (dataContainer.vault.healthState.value !is VaultHealthState.Healthy) {
                    dataContainer.vault.acknowledgeAndResetCorruptedVault()
                }
                identityProvider.clearCache()
                payload.clientIdentity?.let { identity ->
                    dataContainer.identityVaultRepository.saveClientIdentity(identity)
                }
                payload.adbIdentity?.let { adbIdentity ->
                    dataContainer.identityVaultRepository.saveAdbIdentity(adbIdentity)
                }
                dataContainer.preferencesRepository.restoreFromBackup(
                    restoredPreferences = payload.preferences,
                    restoredCustomShortcuts = payload.customShortcuts,
                    restoredPinnedIds = payload.pinnedShortcutIds
                )
                val restoredActive =
                    dataContainer.tvProfileRepository.replaceAllProfiles(
                        profiles = payload.profiles,
                        activeProfileId = payload.activeProfileId
                    )
                identityProvider.getOrCreate()
                onRestored(restoredActive)
                Result.success(payload.profiles.size)
            } catch (ex: CancellationException) {
                passphrase.fill('\u0000')
                throw ex
            } catch (ex: javax.crypto.AEADBadTagException) {
                Result.failure(IllegalArgumentException("Incorrect passphrase or corrupted backup file.", ex))
            } catch (ex: IllegalArgumentException) {
                Result.failure(ex)
            } catch (ex: GeneralSecurityException) {
                Result.failure(IllegalStateException("Could not restore backup into secure keystore.", ex))
            }
        }

    private suspend fun ensureStoredClientIdentity(): StoredClientIdentity? {
        dataContainer.identityVaultRepository.getClientIdentity()?.let { return it }
        val generated = identityProvider.getOrCreate() ?: return null
        val encoder = Base64.getEncoder()
        return StoredClientIdentity(
            certificateDerBase64 = encoder.encodeToString(generated.certificateDer),
            privateKeyPkcs8Base64 = encoder.encodeToString(generated.privateKeyPkcs8),
            sha256FingerprintHex = generated.sha256FingerprintHex
        )
    }
}
