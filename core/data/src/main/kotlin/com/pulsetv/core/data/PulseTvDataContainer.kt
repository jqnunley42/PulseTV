package com.pulsetv.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore

private const val DATA_STORE_NAME: String = "pulsetv_prefs"

private val Context.pulseTvPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = DATA_STORE_NAME
)

/** Dependency container wiring DataStore, [TinkKeysetVault], and all `:core:data` repositories. */
class PulseTvDataContainer internal constructor(
    val keyValueStore: KeyValueStore,
    val vault: TinkKeysetVault,
    val tvProfileRepository: TvProfileRepository,
    val identityVaultRepository: IdentityVaultRepository,
    val preferencesRepository: PreferencesRepository
) {
    companion object {
        /** Creates a [PulseTvDataContainer] bound to `context.applicationContext`. */
        fun create(context: Context): PulseTvDataContainer {
            val appContext = context.applicationContext
            val store = PreferencesDataStoreAdapter(appContext.pulseTvPreferencesDataStore)
            val vault =
                TinkKeysetVault(
                    context = appContext,
                    clearEncryptedPayloadKeys = { store.clearKeys(StorageKeys.ENCRYPTED_KEYS) }
                )
            val onDecryptFailure: (Throwable) -> Unit = { cause ->
                vault.reportCorruption(cause)
            }
            val tvProfileRepository =
                TvProfileRepository(
                    store = store,
                    cipherProvider = vault::currentCipher,
                    onDecryptFailure = onDecryptFailure
                )
            val identityVaultRepository =
                IdentityVaultRepository(
                    store = store,
                    cipherProvider = vault::currentCipher,
                    onDecryptFailure = onDecryptFailure
                )
            val preferencesRepository = PreferencesRepository(store)
            return PulseTvDataContainer(
                keyValueStore = store,
                vault = vault,
                tvProfileRepository = tvProfileRepository,
                identityVaultRepository = identityVaultRepository,
                preferencesRepository = preferencesRepository
            )
        }
    }
}
