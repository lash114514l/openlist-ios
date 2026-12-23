package com.openlist.android.data.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.openlist.android.core.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface CredentialStore {
    suspend fun preload() {}

    /**
     * Lock-free in-memory lookup suitable for UI / 120Hz scrolling hot paths.
     * Returns `null` if the key is absent or not yet cached.
     */
    fun getCached(key: String): String?

    suspend fun get(key: String): String?

    suspend fun set(key: String, value: String)

    suspend fun remove(key: String)

    suspend fun removeAll(keys: Collection<String>) {
        for (key in keys) {
            remove(key)
        }
    }

    suspend fun clear()

    companion object {
        const val KEY_ALIAS: String = "openlist_master_aes_gcm_v1"
        const val DATASTORE_NAME: String = "openlist_secure_creds"

        fun tokenKey(serverId: String): String = "server.$serverId.token"
        fun passwordKey(serverId: String): String = "server.$serverId.password"
        fun cryptPasswordKey(profileId: String): String = "crypt.$profileId.password"
        fun cryptSaltKey(profileId: String): String = "crypt.$profileId.salt"
    }
}

class InMemoryCredentialStore(
    initial: Map<String, String> = emptyMap(),
) : CredentialStore {
    private val map = ConcurrentHashMap<String, String>(initial)

    override fun getCached(key: String): String? = map[key]

    override suspend fun get(key: String): String? = map[key]

    override suspend fun set(key: String, value: String) {
        map[key] = value
    }

    override suspend fun remove(key: String) {
        map.remove(key)
    }

    override suspend fun removeAll(keys: Collection<String>) {
        for (key in keys) {
            map.remove(key)
        }
    }

    override suspend fun clear() {
        map.clear()
    }
}

private val Context.secureCredsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = CredentialStore.DATASTORE_NAME,
)

/**
 * Hardware-backed AndroidKeyStore (AES-256-GCM) credential store persisted in DataStore Preferences.
 *
 * Each entry is encoded as Base64(`[12B IV || ciphertext || 16B GCM tag]`).
 * An in-memory cache ensures UI/scroll paths never block on Keystore IPC; transient Keystore
 * errors are deliberately not cached so subsequent reads recover cleanly.
 */
class AndroidSecureCredentialStore(
    context: Context,
) : CredentialStore {
    private sealed interface OptionalValue {
        data class Present(val value: String) : OptionalValue
        data object Absent : OptionalValue
    }

    private val dataStore: DataStore<Preferences> = context.applicationContext.secureCredsDataStore
    private val cache = ConcurrentHashMap<String, OptionalValue>()
    private val keyLock = Any()

    override suspend fun preload() = withContext(Dispatchers.IO) {
        val prefs = try {
            dataStore.data.first()
        } catch (e: Exception) {
            AppLogger.w("SecureStore", "Failed to read secure credential store: ${e.message}")
            return@withContext
        }
        val entries = prefs.asMap()
        for ((prefKey, rawVal) in entries) {
            val encoded = rawVal as? String ?: continue
            val keyName = prefKey.name
            when (val result = decryptWithOutcome(encoded)) {
                is DecryptOutcome.Success -> cache[keyName] = OptionalValue.Present(result.plaintext)
                is DecryptOutcome.Corrupted -> {
                    AppLogger.w("SecureStore", "Corrupted credential entry skipped for key=$keyName")
                }
                is DecryptOutcome.TransientError -> {
                    // Intentionally do NOT cache transient Keystore errors.
                    AppLogger.w("SecureStore", "Transient Keystore error preloading key=$keyName: ${result.reason}")
                }
            }
        }
    }

    override fun getCached(key: String): String? = when (val cached = cache[key]) {
        is OptionalValue.Present -> cached.value
        is OptionalValue.Absent, null -> null
    }

    override suspend fun get(key: String): String? {
        cache[key]?.let { cached ->
            return when (cached) {
                is OptionalValue.Present -> cached.value
                is OptionalValue.Absent -> null
            }
        }

        return withContext(Dispatchers.IO) {
            val encoded = try {
                dataStore.data.first()[stringPreferencesKey(key)]
            } catch (e: Exception) {
                AppLogger.w("SecureStore", "Failed to read key=$key: ${e.message}")
                return@withContext null
            }

            if (encoded == null) {
                cache[key] = OptionalValue.Absent
                return@withContext null
            }

            when (val outcome = decryptWithOutcome(encoded)) {
                is DecryptOutcome.Success -> {
                    cache[key] = OptionalValue.Present(outcome.plaintext)
                    outcome.plaintext
                }
                is DecryptOutcome.Corrupted -> {
                    AppLogger.w("SecureStore", "Corrupted ciphertext for key=$key")
                    null
                }
                is DecryptOutcome.TransientError -> {
                    // Do NOT cache transient Keystore failures.
                    AppLogger.w("SecureStore", "Transient Keystore error reading key=$key: ${outcome.reason}")
                    null
                }
            }
        }
    }

    override suspend fun set(key: String, value: String) = withContext(Dispatchers.IO) {
        val encoded = encrypt(value)
        val prefKey = stringPreferencesKey(key)
        dataStore.edit { prefs ->
            prefs[prefKey] = encoded
        }
        cache[key] = OptionalValue.Present(value)
    }

    override suspend fun remove(key: String) = withContext(Dispatchers.IO) {
        val prefKey = stringPreferencesKey(key)
        dataStore.edit { prefs ->
            prefs.remove(prefKey)
        }
        cache[key] = OptionalValue.Absent
    }

    override suspend fun removeAll(keys: Collection<String>) = withContext(Dispatchers.IO) {
        if (keys.isEmpty()) return@withContext
        dataStore.edit { prefs ->
            for (key in keys) {
                prefs.remove(stringPreferencesKey(key))
            }
        }
        for (key in keys) {
            cache[key] = OptionalValue.Absent
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs.clear()
        }
        cache.clear()
    }

    private sealed interface DecryptOutcome {
        data class Success(val plaintext: String) : DecryptOutcome
        data object Corrupted : DecryptOutcome
        data class TransientError(val reason: String) : DecryptOutcome
    }

    private fun encrypt(plaintext: String): String {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        require(iv.size == IV_SIZE_BYTES) {
            "Unexpected GCM IV length: ${iv.size}"
        }
        val ciphertextWithTag = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertextWithTag.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertextWithTag, 0, combined, iv.size, ciphertextWithTag.size)
        return Base64.getEncoder().encodeToString(combined)
    }

    private fun decryptWithOutcome(encoded: String): DecryptOutcome {
        val raw = try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return DecryptOutcome.Corrupted
        }
        if (raw.size < IV_SIZE_BYTES + GCM_TAG_SIZE_BYTES) {
            return DecryptOutcome.Corrupted
        }

        val iv = raw.copyOfRange(0, IV_SIZE_BYTES)
        val ciphertextWithTag = raw.copyOfRange(IV_SIZE_BYTES, raw.size)

        return try {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plaintextBytes = cipher.doFinal(ciphertextWithTag)
            DecryptOutcome.Success(String(plaintextBytes, Charsets.UTF_8))
        } catch (_: AEADBadTagException) {
            DecryptOutcome.Corrupted
        } catch (e: Exception) {
            DecryptOutcome.TransientError(e.message ?: e::class.java.simpleName)
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        synchronized(keyLock) {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(CredentialStore.KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE,
            )
            val spec = KeyGenParameterSpec.Builder(
                CredentialStore.KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            keyGenerator.init(spec)
            return keyGenerator.generateKey()
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE: String = "AndroidKeyStore"
        private const val TRANSFORMATION: String = "AES/GCM/NoPadding"
        private const val IV_SIZE_BYTES: Int = 12
        private const val GCM_TAG_SIZE_BYTES: Int = 16
        private const val GCM_TAG_BITS: Int = 128
    }
}
