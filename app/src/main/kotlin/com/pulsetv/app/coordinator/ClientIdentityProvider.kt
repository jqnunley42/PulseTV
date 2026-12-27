package com.pulsetv.app.coordinator

import com.pulsetv.core.data.IdentityVaultRepository
import com.pulsetv.core.data.StoredClientIdentity
import com.pulsetv.core.data.VaultHealthState
import com.pulsetv.core.protocol.ClientIdentity
import com.pulsetv.core.protocol.ClientIdentityGenerator
import kotlinx.coroutines.CancellationException
import java.util.Base64

/** Loads, lazily generates, caches, and clears the RSA-2048 mTLS client identity. */
internal class ClientIdentityProvider(
    private val repository: IdentityVaultRepository,
    private val vaultHealthProvider: () -> VaultHealthState,
    private val onFingerprintChanged: (String?) -> Unit
) {
    private var cached: ClientIdentity? = null

    suspend fun getOrCreate(): ClientIdentity? {
        cached?.let { return it }
        if (vaultHealthProvider() !is VaultHealthState.Healthy) return null
        val stored = repository.getClientIdentity()
        val identity = if (stored != null) decode(stored) else generateAndSave()
        if (identity != null) {
            cached = identity
            onFingerprintChanged(identity.sha256FingerprintHex)
        }
        return identity
    }

    fun clearCache() {
        cached = null
        onFingerprintChanged(null)
    }

    private suspend fun generateAndSave(): ClientIdentity? {
        val generated = ClientIdentityGenerator.generate()
        return try {
            val encoder = Base64.getEncoder()
            repository.saveClientIdentity(
                StoredClientIdentity(
                    certificateDerBase64 = encoder.encodeToString(generated.certificateDer),
                    privateKeyPkcs8Base64 = encoder.encodeToString(generated.privateKeyPkcs8),
                    sha256FingerprintHex = generated.sha256FingerprintHex
                )
            )
            generated
        } catch (ex: CancellationException) {
            throw ex
        } catch (ignored: IllegalStateException) {
            null
        }
    }

    private fun decode(stored: StoredClientIdentity): ClientIdentity? =
        try {
            val decoder = Base64.getDecoder()
            ClientIdentity(
                certificateDer = decoder.decode(stored.certificateDerBase64),
                privateKeyPkcs8 = decoder.decode(stored.privateKeyPkcs8Base64)
            )
        } catch (ignored: IllegalArgumentException) {
            null
        }
}
