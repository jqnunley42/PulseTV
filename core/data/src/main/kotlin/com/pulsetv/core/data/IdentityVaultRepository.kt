package com.pulsetv.core.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Encrypted repository storing client mTLS and optional ADB RSA private key material. */
class IdentityVaultRepository(
    private val store: KeyValueStore,
    private val cipherProvider: () -> CipherEngine?,
    private val onDecryptFailure: (Throwable) -> Unit
) {
    private val writeMutex = Mutex()

    /** Reads and decrypts the client mTLS identity, or `null` if absent or undecryptable. */
    suspend fun getClientIdentity(): StoredClientIdentity? {
        val encoded = store.get(StorageKeys.ENCRYPTED_CLIENT_IDENTITY)
        return EncryptedPayloadCodec.decryptOrNull(
            encodedCiphertext = encoded,
            serializer = StoredClientIdentity.serializer(),
            associatedData = CLIENT_IDENTITY_AAD,
            cipherProvider = cipherProvider,
            onDecryptFailure = onDecryptFailure
        )
    }

    /** Encrypts and persists the client mTLS [identity]. */
    suspend fun saveClientIdentity(identity: StoredClientIdentity) {
        writeMutex.withLock {
            val encoded =
                EncryptedPayloadCodec.encrypt(
                    value = identity,
                    serializer = StoredClientIdentity.serializer(),
                    associatedData = CLIENT_IDENTITY_AAD,
                    cipherProvider = cipherProvider
                )
            store.put(StorageKeys.ENCRYPTED_CLIENT_IDENTITY, encoded)
        }
    }

    /** Reads and decrypts the optional ADB identity, or `null` if absent or undecryptable. */
    suspend fun getAdbIdentity(): StoredAdbIdentity? {
        val encoded = store.get(StorageKeys.ENCRYPTED_ADB_IDENTITY)
        return EncryptedPayloadCodec.decryptOrNull(
            encodedCiphertext = encoded,
            serializer = StoredAdbIdentity.serializer(),
            associatedData = ADB_IDENTITY_AAD,
            cipherProvider = cipherProvider,
            onDecryptFailure = onDecryptFailure
        )
    }

    /** Encrypts and persists the optional ADB [identity]. */
    suspend fun saveAdbIdentity(identity: StoredAdbIdentity) {
        writeMutex.withLock {
            val encoded =
                EncryptedPayloadCodec.encrypt(
                    value = identity,
                    serializer = StoredAdbIdentity.serializer(),
                    associatedData = ADB_IDENTITY_AAD,
                    cipherProvider = cipherProvider
                )
            store.put(StorageKeys.ENCRYPTED_ADB_IDENTITY, encoded)
        }
    }

    /** Deletes both stored client mTLS and ADB identities. */
    suspend fun clearAllIdentities() {
        writeMutex.withLock {
            store.clearKeys(
                setOf(
                    StorageKeys.ENCRYPTED_CLIENT_IDENTITY,
                    StorageKeys.ENCRYPTED_ADB_IDENTITY
                )
            )
        }
    }

    companion object {
        private val CLIENT_IDENTITY_AAD: ByteArray = "pulsetv:client_identity:v1".toByteArray(Charsets.UTF_8)
        private val ADB_IDENTITY_AAD: ByteArray = "pulsetv:adb_identity:v1".toByteArray(Charsets.UTF_8)
    }
}
