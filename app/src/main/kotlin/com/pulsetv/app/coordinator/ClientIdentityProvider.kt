package com.pulsetv.app.coordinator

import com.pulsetv.core.data.IdentityVaultRepository
import com.pulsetv.core.data.StoredClientIdentity
import com.pulsetv.core.data.VaultHealthState
import com.pulsetv.core.protocol.ClientIdentity
import com.pulsetv.core.protocol.ClientIdentityGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/** Loads, lazily generates, caches, and clears the RSA-2048 mTLS client identity. */
internal class ClientIdentityProvider(
    private val repository: IdentityVaultRepository,
    private val vaultHealthProvider: () -> VaultHealthState,
    private val onFingerprintChanged: (String?) -> Unit
) {
    private val mutex = Mutex()
    private val cacheEpoch = AtomicLong(0L)

    @Volatile
    private var cached: ClientIdentity? = null

    suspend fun getOrCreate(): ClientIdentity? {
        cached?.let { return it }
        return mutex.withLock {
            cached?.let { return@withLock it }
            if (vaultHealthProvider() !is VaultHealthState.Healthy) return@withLock null
            val epoch = cacheEpoch.get()
            val stored = repository.getClientIdentity()
            val identity = if (stored != null) decode(stored) else generateAndSave()
            if (identity != null && cacheEpoch.get() == epoch) {
                cached = identity
                onFingerprintChanged(identity.sha256FingerprintHex)
            }
            identity
        }
    }

    fun clearCache() {
        cacheEpoch.incrementAndGet()
        cached = null
        onFingerprintChanged(null)
    }

    private suspend fun generateAndSave(): ClientIdentity? =
        try {
            val generated = ClientIdentityGenerator.generate()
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
        } catch (ignored: GeneralSecurityException) {
            null
        } catch (ignored: IllegalStateException) {
            null
        } catch (ignored: IllegalArgumentException) {
            null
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
