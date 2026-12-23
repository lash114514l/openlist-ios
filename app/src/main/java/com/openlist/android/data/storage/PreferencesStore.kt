package com.openlist.android.data.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.openlist.android.core.model.AppSettings
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.FavoriteItem
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.model.WatchHistoryItem
import com.openlist.android.core.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray

data class PersistedAppData(
    val servers: List<ServerConfig> = emptyList(),
    val activeServerId: String? = null,
    val history: List<WatchHistoryItem> = emptyList(),
    val favorites: List<FavoriteItem> = emptyList(),
    val cryptProfiles: List<CryptProfile> = emptyList(),
    val settings: AppSettings = AppSettings(),
)

interface PreferencesStore {
    suspend fun loadAll(): PersistedAppData
    suspend fun saveServers(servers: List<ServerConfig>)
    suspend fun saveActiveServerId(activeServerId: String?)
    suspend fun saveHistory(history: List<WatchHistoryItem>)
    suspend fun saveFavorites(favorites: List<FavoriteItem>)
    suspend fun saveCryptProfiles(profiles: List<CryptProfile>)
    suspend fun saveSettings(settings: AppSettings)
    suspend fun saveAll(data: PersistedAppData)

    companion object {
        const val DATASTORE_NAME: String = "openlist_prefs"

        operator fun invoke(context: Context): PreferencesStore = AndroidPreferencesStore(context)
    }
}

class InMemoryPreferencesStore(
    initial: PersistedAppData = PersistedAppData(),
) : PreferencesStore {
    private val lock = Any()
    private var state: PersistedAppData = initial

    override suspend fun loadAll(): PersistedAppData = synchronized(lock) { state }

    override suspend fun saveServers(servers: List<ServerConfig>) {
        synchronized(lock) { state = state.copy(servers = servers) }
    }

    override suspend fun saveActiveServerId(activeServerId: String?) {
        synchronized(lock) { state = state.copy(activeServerId = activeServerId) }
    }

    override suspend fun saveHistory(history: List<WatchHistoryItem>) {
        synchronized(lock) { state = state.copy(history = history) }
    }

    override suspend fun saveFavorites(favorites: List<FavoriteItem>) {
        synchronized(lock) { state = state.copy(favorites = favorites) }
    }

    override suspend fun saveCryptProfiles(profiles: List<CryptProfile>) {
        synchronized(lock) { state = state.copy(cryptProfiles = profiles) }
    }

    override suspend fun saveSettings(settings: AppSettings) {
        synchronized(lock) { state = state.copy(settings = settings) }
    }

    override suspend fun saveAll(data: PersistedAppData) {
        synchronized(lock) { state = data }
    }
}

private val Context.openListPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = PreferencesStore.DATASTORE_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler { e ->
        AppLogger.w("PrefsStore", "Corrupted preferences DataStore recovered with defaults: ${e.message}")
        emptyPreferences()
    },
)

class AndroidPreferencesStore(
    context: Context,
) : PreferencesStore {
    private val dataStore: DataStore<Preferences> = context.applicationContext.openListPrefsDataStore

    override suspend fun loadAll(): PersistedAppData = withContext(Dispatchers.IO) {
        val prefs = try {
            dataStore.data.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w("PrefsStore", "Failed to read DataStore preferences: ${e.message}")
            return@withContext PersistedAppData()
        }

        PersistedAppData(
            servers = decodeListOrRecover(
                raw = prefs[KEY_SERVERS],
                itemSerializer = ServerConfig.serializer(),
                label = "servers",
            ),
            activeServerId = prefs[KEY_ACTIVE_SERVER_ID]?.takeIf { it.isNotBlank() },
            history = decodeListOrRecover(
                raw = prefs[KEY_HISTORY],
                itemSerializer = WatchHistoryItem.serializer(),
                label = "history",
            ),
            favorites = decodeListOrRecover(
                raw = prefs[KEY_FAVORITES],
                itemSerializer = FavoriteItem.serializer(),
                label = "favorites",
            ),
            cryptProfiles = decodeListOrRecover(
                raw = prefs[KEY_CRYPT_PROFILES],
                itemSerializer = CryptProfile.serializer(),
                label = "cryptProfiles",
            ),
            settings = decodeOrDefault(
                raw = prefs[KEY_SETTINGS],
                serializer = AppSettings.serializer(),
                default = AppSettings(),
                label = "settings",
            ).sanitized(),
        )
    }

    override suspend fun saveServers(servers: List<ServerConfig>) {
        writeJson(KEY_SERVERS, ListSerializer(ServerConfig.serializer()), servers)
    }

    override suspend fun saveActiveServerId(activeServerId: String?) {
        withContext(Dispatchers.IO) {
            try {
                dataStore.edit { prefs ->
                    if (activeServerId.isNullOrBlank()) {
                        prefs.remove(KEY_ACTIVE_SERVER_ID)
                    } else {
                        prefs[KEY_ACTIVE_SERVER_ID] = activeServerId
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("PrefsStore", "Failed to save activeServerId: ${e.message}")
            }
        }
    }

    override suspend fun saveHistory(history: List<WatchHistoryItem>) {
        writeJson(KEY_HISTORY, ListSerializer(WatchHistoryItem.serializer()), history)
    }

    override suspend fun saveFavorites(favorites: List<FavoriteItem>) {
        writeJson(KEY_FAVORITES, ListSerializer(FavoriteItem.serializer()), favorites)
    }

    override suspend fun saveCryptProfiles(profiles: List<CryptProfile>) {
        writeJson(KEY_CRYPT_PROFILES, ListSerializer(CryptProfile.serializer()), profiles)
    }

    override suspend fun saveSettings(settings: AppSettings) {
        writeJson(KEY_SETTINGS, AppSettings.serializer(), settings.sanitized())
    }

    override suspend fun saveAll(data: PersistedAppData) {
        withContext(Dispatchers.IO) {
            try {
                dataStore.edit { prefs ->
                    prefs[KEY_SERVERS] = json.encodeToString(ListSerializer(ServerConfig.serializer()), data.servers)
                    if (data.activeServerId.isNullOrBlank()) {
                        prefs.remove(KEY_ACTIVE_SERVER_ID)
                    } else {
                        prefs[KEY_ACTIVE_SERVER_ID] = data.activeServerId
                    }
                    prefs[KEY_HISTORY] = json.encodeToString(ListSerializer(WatchHistoryItem.serializer()), data.history)
                    prefs[KEY_FAVORITES] = json.encodeToString(ListSerializer(FavoriteItem.serializer()), data.favorites)
                    prefs[KEY_CRYPT_PROFILES] = json.encodeToString(ListSerializer(CryptProfile.serializer()), data.cryptProfiles)
                    prefs[KEY_SETTINGS] = json.encodeToString(AppSettings.serializer(), data.settings.sanitized())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("PrefsStore", "Failed to save preferences bundle: ${e.message}")
            }
        }
    }

    private suspend fun <T> writeJson(
        key: Preferences.Key<String>,
        serializer: KSerializer<T>,
        value: T,
    ) = withContext(Dispatchers.IO) {
        try {
            val encoded = json.encodeToString(serializer, value)
            dataStore.edit { prefs ->
                prefs[key] = encoded
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w("PrefsStore", "Failed to persist ${key.name}: ${e.message}")
        }
    }

    private fun <T> decodeListOrRecover(
        raw: String?,
        itemSerializer: KSerializer<T>,
        label: String,
    ): List<T> {
        if (raw.isNullOrBlank()) return emptyList()
        val fastPath = runCatching {
            json.decodeFromString(ListSerializer(itemSerializer), raw)
        }
        if (fastPath.isSuccess) {
            return fastPath.getOrDefault(emptyList())
        }
        AppLogger.w("PrefsStore", "Whole-list decode failed for $label; attempting element-wise recovery: ${fastPath.exceptionOrNull()?.message}")
        val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
            ?: return emptyList()
        val recovered = ArrayList<T>(array.size)
        var dropped = 0
        for (element in array) {
            val item = runCatching { json.decodeFromJsonElement(itemSerializer, element) }.getOrNull()
            if (item != null) {
                recovered.add(item)
            } else {
                dropped++
            }
        }
        if (dropped > 0) {
            AppLogger.w("PrefsStore", "Recovered ${recovered.size} $label entries ($dropped corrupted entries dropped)")
        }
        return recovered
    }

    private fun <T> decodeOrDefault(
        raw: String?,
        serializer: KSerializer<T>,
        default: T,
        label: String,
    ): T {
        if (raw.isNullOrBlank()) return default
        return runCatching {
            json.decodeFromString(serializer, raw)
        }.onFailure { e ->
            AppLogger.w("PrefsStore", "Failed to decode $label JSON: ${e.message}")
        }.getOrDefault(default)
    }

    companion object {
        private val KEY_SERVERS = stringPreferencesKey("servers_json")
        private val KEY_ACTIVE_SERVER_ID = stringPreferencesKey("active_server_id")
        private val KEY_HISTORY = stringPreferencesKey("history_json")
        private val KEY_FAVORITES = stringPreferencesKey("favorites_json")
        private val KEY_CRYPT_PROFILES = stringPreferencesKey("crypt_profiles_json")
        private val KEY_SETTINGS = stringPreferencesKey("settings_json")

        @OptIn(ExperimentalSerializationApi::class)
        private val json: Json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
            isLenient = true
            explicitNulls = false
        }
    }
}
