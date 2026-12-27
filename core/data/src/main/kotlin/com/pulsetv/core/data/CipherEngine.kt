package com.pulsetv.core.data

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters

/** Authenticated encryption abstraction backed by Tink AEAD. */
interface CipherEngine {
    /** Encrypts [plaintext] bound to optional [associatedData]. */
    fun encrypt(
        plaintext: ByteArray,
        associatedData: ByteArray = ByteArray(0)
    ): ByteArray

    /** Decrypts [ciphertext] and verifies its authentication tag against [associatedData]. */
    fun decrypt(
        ciphertext: ByteArray,
        associatedData: ByteArray = ByteArray(0)
    ): ByteArray
}

/** [CipherEngine] implementation delegating to a Tink [Aead] primitive. */
class TinkAeadCipherEngine(
    private val aead: Aead
) : CipherEngine {
    override fun encrypt(
        plaintext: ByteArray,
        associatedData: ByteArray
    ): ByteArray = aead.encrypt(plaintext, associatedData)

    override fun decrypt(
        ciphertext: ByteArray,
        associatedData: ByteArray
    ): ByteArray = aead.decrypt(ciphertext, associatedData)

    companion object {
        /**
         * Creates an in-memory AES-256-GCM Tink engine for pure JVM unit tests
         * without requiring Android Keystore.
         */
        fun createInMemoryForTesting(): TinkAeadCipherEngine {
            AeadConfig.register()
            val handle = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
            val aead = handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
            return TinkAeadCipherEngine(aead)
        }
    }
}
