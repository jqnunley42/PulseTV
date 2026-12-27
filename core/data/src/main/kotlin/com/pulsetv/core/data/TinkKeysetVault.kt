package com.pulsetv.core.data

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore

/** Health status of the Android Keystore-backed Tink encryption vault. */
sealed interface VaultHealthState {
    /** Keyset initialized and ready for encrypt/decrypt operations. */
    data object Healthy : VaultHealthState

    /** Keystore or keyset failure detected; user acknowledgement is required to reset. */
    data class CorruptedResetRequired(
        val reason: String
    ) : VaultHealthState
}

/**
 * Manages the Tink AES-256-GCM keyset protected by an Android Keystore master key.
 *
 * Security failures during initialization or decryption transition [healthState] to
 * [VaultHealthState.CorruptedResetRequired] instead of crash-looping.
 */
class TinkKeysetVault(
    context: Context,
    private val clearEncryptedPayloadKeys: suspend () -> Unit = {}
) {
    private val appContext: Context = context.applicationContext
    private val lock = Any()
    private val resetMutex = Mutex()

    @Volatile
    private var cipherEngine: CipherEngine? = null

    private val _healthState = MutableStateFlow<VaultHealthState>(VaultHealthState.Healthy)

    /** Observable health state of the encryption vault. */
    val healthState: StateFlow<VaultHealthState> = _healthState.asStateFlow()

    init {
        initialize()
    }

    /** Returns the active [CipherEngine], or `null` if the vault requires reset. */
    fun currentCipher(): CipherEngine? = cipherEngine

    /** Marks the vault corrupted after an unrecoverable decryption error. */
    fun reportCorruption(
        cause: Throwable,
        contextDetail: String = "decrypt_failed"
    ) {
        synchronized(lock) {
            cipherEngine = null
            _healthState.value =
                VaultHealthState.CorruptedResetRequired(
                    reason = "$contextDetail (${cause.javaClass.simpleName})"
                )
        }
    }

    /**
     * Removes the corrupted keyset prefs, deletes the Android Keystore master key if present,
     * clears encrypted payload keys via the injected callback, and initializes a fresh keyset.
     */
    suspend fun acknowledgeAndResetCorruptedVault() {
        resetMutex.withLock {
            synchronized(lock) {
                cipherEngine = null
                appContext.deleteSharedPreferences(KEYSET_PREFS_NAME)
                deleteMasterKeyQuietly()
            }
            clearEncryptedPayloadKeys()
            initialize()
        }
    }

    private fun initialize() {
        synchronized(lock) {
            try {
                AeadConfig.register()
                val keysetHandle =
                    AndroidKeysetManager
                        .Builder()
                        .withSharedPref(appContext, KEYSET_NAME, KEYSET_PREFS_NAME)
                        .withKeyTemplate(KeyTemplates.get(KEY_TEMPLATE_NAME))
                        .withMasterKeyUri(MASTER_KEY_URI)
                        .build()
                        .keysetHandle
                val aead = keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
                cipherEngine = TinkAeadCipherEngine(aead)
                _healthState.value = VaultHealthState.Healthy
            } catch (ex: GeneralSecurityException) {
                cipherEngine = null
                _healthState.value =
                    VaultHealthState.CorruptedResetRequired(
                        reason = "vault_init_security_error (${ex.javaClass.simpleName})"
                    )
            } catch (ex: IOException) {
                cipherEngine = null
                _healthState.value =
                    VaultHealthState.CorruptedResetRequired(
                        reason = "vault_init_io_error (${ex.javaClass.simpleName})"
                    )
            }
        }
    }

    private fun deleteMasterKeyQuietly() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MASTER_KEY_ALIAS)
            }
        } catch (ignored: GeneralSecurityException) {
            // Reset proceeds even if the Keystore entry was already invalidated or absent.
        } catch (ignored: IOException) {
            // Reset proceeds so a fresh Keystore-backed keyset can be provisioned.
        }
    }

    companion object {
        /** SharedPreferences key name for the encrypted Tink keyset. */
        const val KEYSET_NAME: String = "pulsetv_tink_keyset"

        /** SharedPreferences file storing the Tink keyset ciphertext. */
        const val KEYSET_PREFS_NAME: String = "pulsetv_keyset_prefs"

        /** Android Keystore alias for the master wrapping key. */
        const val MASTER_KEY_ALIAS: String = "pulsetv_master_key"

        /** Tink URI referencing the Android Keystore master key. */
        const val MASTER_KEY_URI: String = "android-keystore://$MASTER_KEY_ALIAS"

        private const val KEY_TEMPLATE_NAME: String = "AES256_GCM"
        private const val ANDROID_KEYSTORE: String = "AndroidKeyStore"
    }
}
