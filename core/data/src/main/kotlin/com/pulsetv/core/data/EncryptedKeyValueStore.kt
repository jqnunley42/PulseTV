package com.pulsetv.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.util.Base64

/** String key-value persistence contract decoupled from Android DataStore for JVM testing. */
interface KeyValueStore {
    /** Emits the current and subsequent values stored for [key]. */
    fun flow(key: String): Flow<String?>

    /** Reads the latest value stored for [key], or `null` if absent. */
    suspend fun get(key: String): String?

    /** Stores [value] under [key]. */
    suspend fun put(
        key: String,
        value: String
    )

    /** Removes [key] if present. */
    suspend fun remove(key: String)

    /** Removes every key in [keys] atomically where supported. */
    suspend fun clearKeys(keys: Set<String>)
}

/** [KeyValueStore] adapter backed by Jetpack Preferences [DataStore]. */
class PreferencesDataStoreAdapter(
    private val dataStore: DataStore<Preferences>
) : KeyValueStore {
    override fun flow(key: String): Flow<String?> {
        val prefKey = stringPreferencesKey(key)
        return dataStore.data.map { prefs -> prefs[prefKey] }.distinctUntilChanged()
    }

    override suspend fun get(key: String): String? = flow(key).first()

    override suspend fun put(
        key: String,
        value: String
    ) {
        val prefKey = stringPreferencesKey(key)
        dataStore.edit { prefs -> prefs[prefKey] = value }
    }

    override suspend fun remove(key: String) {
        val prefKey = stringPreferencesKey(key)
        dataStore.edit { prefs -> prefs.remove(prefKey) }
    }

    override suspend fun clearKeys(keys: Set<String>) {
        if (keys.isEmpty()) return
        dataStore.edit { prefs ->
            keys.forEach { key -> prefs.remove(stringPreferencesKey(key)) }
        }
    }
}

/** Pure JVM in-memory [KeyValueStore] implementation for unit tests. */
class InMemoryKeyValueStore : KeyValueStore {
    private val state = MutableStateFlow<Map<String, String>>(emptyMap())

    override fun flow(key: String): Flow<String?> = state.map { map -> map[key] }.distinctUntilChanged()

    override suspend fun get(key: String): String? = state.value[key]

    override suspend fun put(
        key: String,
        value: String
    ) {
        state.update { current -> current + (key to value) }
    }

    override suspend fun remove(key: String) {
        state.update { current -> current - key }
    }

    override suspend fun clearKeys(keys: Set<String>) {
        if (keys.isEmpty()) return
        state.update { current -> current - keys }
    }
}

/** Central registry of DataStore preference and encrypted payload keys. */
object StorageKeys {
    const val ENCRYPTED_TV_PROFILE: String = "enc_tv_profile_v1"
    const val ENCRYPTED_TV_PROFILES: String = "enc_tv_profiles_v2"
    const val ACTIVE_TV_PROFILE_ID: String = "pref_active_tv_profile_id"
    const val ENCRYPTED_CLIENT_IDENTITY: String = "enc_client_identity_v1"
    const val ENCRYPTED_ADB_IDENTITY: String = "enc_adb_identity_v1"

    const val THEME_MODE: String = "pref_theme_mode"
    const val HARDWARE_VOLUME_INTERCEPT: String = "pref_hw_volume_intercept"
    const val DEFAULT_TOUCHPAD_MODE: String = "pref_default_touchpad_mode"
    const val WIDGET_OPACITY_PERCENT: String = "pref_widget_opacity_percent"
    const val ALLOW_VPN_CUSTOM_ROUTE: String = "pref_allow_vpn_custom_route"
    const val ENABLE_IME_SYNC: String = "pref_enable_ime_sync"
    const val ENABLE_ADB_CONTROLS: String = "pref_enable_adb_controls"
    const val ADB_WARNING_ACCEPTED: String = "pref_adb_warning_accepted"
    const val KEEP_SCREEN_ON: String = "pref_keep_screen_on"
    const val HAPTIC_FEEDBACK_ENABLED: String = "pref_haptic_feedback_enabled"
    const val FOLD_REMOTE_ON_RIGHT: String = "pref_fold_remote_on_right"
    const val AUTO_OPEN_KEYBOARD_ON_TV_INPUT: String = "pref_auto_open_keyboard_tv_input"
    const val CUSTOM_APP_SHORTCUTS: String = "pref_custom_app_shortcuts"
    const val PINNED_SHORTCUT_IDS: String = "pref_pinned_shortcut_ids"

    val ENCRYPTED_KEYS: Set<String> =
        setOf(
            ENCRYPTED_TV_PROFILE,
            ENCRYPTED_TV_PROFILES,
            ACTIVE_TV_PROFILE_ID,
            ENCRYPTED_CLIENT_IDENTITY,
            ENCRYPTED_ADB_IDENTITY
        )
}

internal object EncryptedPayloadCodec {
    val json: Json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun <T> encrypt(
        value: T,
        serializer: KSerializer<T>,
        associatedData: ByteArray,
        cipherProvider: () -> CipherEngine?
    ): String {
        val cipher = cipherProvider() ?: error("Encryption vault is unavailable")
        val plaintext = json.encodeToString(serializer, value).toByteArray(Charsets.UTF_8)
        val ciphertext = cipher.encrypt(plaintext, associatedData)
        return Base64.getEncoder().encodeToString(ciphertext)
    }

    fun <T> decryptOrNull(
        encodedCiphertext: String?,
        serializer: KSerializer<T>,
        associatedData: ByteArray,
        cipherProvider: () -> CipherEngine?,
        onDecryptFailure: (Throwable) -> Unit
    ): T? {
        if (encodedCiphertext.isNullOrBlank()) return null
        val cipher = cipherProvider() ?: return null
        return try {
            val ciphertext = Base64.getDecoder().decode(encodedCiphertext)
            val plaintext = cipher.decrypt(ciphertext, associatedData)
            json.decodeFromString(serializer, plaintext.toString(Charsets.UTF_8))
        } catch (ex: GeneralSecurityException) {
            onDecryptFailure(ex)
            null
        } catch (ex: IllegalArgumentException) {
            onDecryptFailure(ex)
            null
        } catch (ex: SerializationException) {
            onDecryptFailure(ex)
            null
        }
    }
}
