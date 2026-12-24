package com.openlist.android.data.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.openlist.android.core.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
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

    /**
     * Scrubs decrypted credentials held in RAM without modifying persisted encrypted storage.
     * Invoked during AppLock transitions (AND-CORE-02).
     */
    fun clearMemoryCache() {}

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
    corruptionHandler = ReplaceFileCorruptionHandler { e ->
        AppLogger.w("SecureStore", "Corrupted credential DataStore recovered with empty store: ${e.message}")
        emptyPreferences()
    },
)

/**
 * Hardware-backed AndroidKeyStore (AES-256-GCM) credential store persisted in DataStore Preferences.
 *
 * Each entry is encoded as Base64(`[12B IV || ciphertext || 16B GCM tag]`).
 * An in-memory cache ensures UI/scroll paths never block on Keystore IPC; transient Keystore
 * errors are deliberately not cached so subsequent reads recover cleanly, while permanently
 * invalidated keys or backup-restored unreadable ciphertexts self-heal without crashing.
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

    override fun clearMemoryCache() {
        cache.clear()
    }

    override suspend fun preload() = withContext(Dispatchers.IO) {
        val prefs = try {
            dataStore.data.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w("SecureStore", "Failed to read secure credential store: ${e.message}")
            return@withContext
        }
        val entries = prefs.asMap()
        val corruptedKeys = ArrayList<String>()
        var keyInvalidated = false

        for ((prefKey, rawVal) in entries) {
            val encoded = rawVal as? String ?: continue
            val keyName = prefKey.name
            when (val result = decryptWithOutcome(encoded)) {
                is DecryptOutcome.Success -> cache[keyName] = OptionalValue.Present(result.plaintext)
                is DecryptOutcome.Corrupted -> {
                    cache[keyName] = OptionalValue.Absent
                    corruptedKeys.add(keyName)
                    AppLogger.w("SecureStore", "Corrupted/unreadable credential entry pruned for key=$keyName")
                }
                is DecryptOutcome.KeyInvalidated -> {
                    cache[keyName] = OptionalValue.Absent
                    keyInvalidated = true
                    AppLogger.w("SecureStore", "Master key invalidated while preloading key=$keyName: ${result.reason}")
                }
                is DecryptOutcome.TransientError -> {
                    // Intentionally do NOT cache transient Keystore errors.
                    AppLogger.w("SecureStore", "Transient Keystore error preloading key=$keyName: ${result.reason}")
                }
            }
        }

        if (keyInvalidated) {
            resetAfterKeyInvalidation()
        } else if (corruptedKeys.isNotEmpty()) {
            pruneKeysSafely(corruptedKeys)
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
            } catch (e: CancellationException) {
                throw e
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
                    cache[key] = OptionalValue.Absent
                    pruneKeysSafely(listOf(key))
                    AppLogger.w("SecureStore", "Corrupted ciphertext pruned for key=$key")
                    null
                }
                is DecryptOutcome.KeyInvalidated -> {
                    cache[key] = OptionalValue.Absent
                    resetAfterKeyInvalidation()
                    AppLogger.w("SecureStore", "Master key invalidated reading key=$key: ${outcome.reason}")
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
        val encoded = try {
            encryptWithRecovery(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("SecureStore", "Failed to encrypt credential key=$key: ${e.message}")
            throw IOException("Failed to encrypt credential key=$key", e)
        }
        val prefKey = stringPreferencesKey(key)
        try {
            dataStore.edit { prefs ->
                prefs[prefKey] = encoded
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("SecureStore", "Failed to persist credential key=$key: ${e.message}")
            throw IOException("Failed to persist credential key=$key", e)
        }
        cache[key] = OptionalValue.Present(value)
    }

    override suspend fun remove(key: String): Unit = withContext(Dispatchers.IO) {
        cache[key] = OptionalValue.Absent
        val prefKey = stringPreferencesKey(key)
        try {
            dataStore.edit { prefs ->
                prefs.remove(prefKey)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w("SecureStore", "Failed to remove credential key=$key: ${e.message}")
        }
        Unit
    }

    override suspend fun removeAll(keys: Collection<String>): Unit = withContext(Dispatchers.IO) {
        if (keys.isEmpty()) return@withContext
        for (key in keys) {
            cache[key] = OptionalValue.Absent
        }
        try {
            dataStore.edit { prefs ->
                for (key in keys) {
                    prefs.remove(stringPreferencesKey(key))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w("SecureStore", "Failed to remove credential batch: ${e.message}")
        }
        Unit
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        cache.clear()
        try {
            dataStore.edit { prefs ->
                prefs.clear()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w("SecureStore", "Failed to clear credential store: ${e.message}")
        }
        Unit
    }

    private sealed interface DecryptOutcome {
        data class Success(val plaintext: String) : DecryptOutcome
        data object Corrupted : DecryptOutcome
        data class KeyInvalidated(val reason: String) : DecryptOutcome
        data class TransientError(val reason: String) : DecryptOutcome
    }

    private suspend fun resetAfterKeyInvalidation() {
        try {
            getOrCreateSecretKey(forceRegenerate = true)
        } catch (e: Exception) {
            AppLogger.e("SecureStore", "Failed to regenerate master key: ${e.message}")
        }
        try {
            dataStore.edit { prefs ->
                prefs.clear()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w("SecureStore", "Failed to clear invalidated credential store: ${e.message}")
        }
        cache.clear()
    }

    private suspend fun pruneKeysSafely(keys: Collection<String>) {
        if (keys.isEmpty()) return
        try {
            dataStore.edit { prefs ->
                for (key in keys) {
                    prefs.remove(stringPreferencesKey(key))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w("SecureStore", "Failed to prune corrupted keys: ${e.message}")
        }
    }

    private suspend fun encryptWithRecovery(plaintext: String): String {
        return try {
            encrypt(plaintext, forceRegenerateKey = false)
        } catch (e: Exception) {
            if (!isPermanentKeyFailure(e)) throw e
            AppLogger.w("SecureStore", "Regenerating invalidated master key during encrypt: ${e.message}")
            resetAfterKeyInvalidation()
            encrypt(plaintext, forceRegenerateKey = true)
        }
    }

    private fun encrypt(plaintext: String, forceRegenerateKey: Boolean): String {
        val secretKey = getOrCreateSecretKey(forceRegenerate = forceRegenerateKey)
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
            val secretKey = getOrCreateSecretKey(forceRegenerate = false)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plaintextBytes = cipher.doFinal(ciphertextWithTag)
            DecryptOutcome.Success(String(plaintextBytes, Charsets.UTF_8))
        } catch (_: AEADBadTagException) {
            DecryptOutcome.Corrupted
        } catch (_: BadPaddingException) {
            DecryptOutcome.Corrupted
        } catch (_: IllegalBlockSizeException) {
            DecryptOutcome.Corrupted
        } catch (e: Exception) {
            if (isPermanentKeyFailure(e)) {
                DecryptOutcome.KeyInvalidated(e.message ?: e::class.java.simpleName)
            } else {
                DecryptOutcome.TransientError(e.message ?: e::class.java.simpleName)
            }
        }
    }

    private fun isPermanentKeyFailure(error: Throwable): Boolean =
        error is KeyPermanentlyInvalidatedException ||
            error is UnrecoverableKeyException ||
            error is InvalidKeyException

    private fun getOrCreateSecretKey(forceRegenerate: Boolean = false): SecretKey {
        synchronized(keyLock) {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (forceRegenerate) {
                runCatching { keyStore.deleteEntry(CredentialStore.KEY_ALIAS) }
            } else {
                val hasAlias = try {
                    keyStore.containsAlias(CredentialStore.KEY_ALIAS)
                } catch (e: KeyStoreException) {
                    AppLogger.w(
                        "SecureStore",
                        "Transient KeyStoreException checking master key alias (preserving existing entry): ${e.message}",
                    )
                    throw e
                }
                if (hasAlias) {
                    val existing = try {
                        keyStore.getKey(CredentialStore.KEY_ALIAS, null) as? SecretKey
                    } catch (e: KeyPermanentlyInvalidatedException) {
                        AppLogger.w("SecureStore", "Master key permanently invalidated: ${e.message}")
                        throw e
                    } catch (e: UnrecoverableKeyException) {
                        AppLogger.w("SecureStore", "Master key unrecoverable: ${e.message}")
                        throw e
                    } catch (e: KeyStoreException) {
                        // AND-CORE-04: Never delete the master key on transient Keymaster/TEE/Direct Boot errors.
                        AppLogger.w(
                            "SecureStore",
                            "Transient KeyStoreException reading master key (preserving existing entry): ${e.message}",
                        )
                        throw e
                    }
                    if (existing != null) return existing
                    throw UnrecoverableKeyException(
                        "KeyStore alias ${CredentialStore.KEY_ALIAS} resolved to null SecretKey",
                    )
                }
            }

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
