package com.openlist.android.data.storage

import android.content.Context
import com.openlist.android.core.model.AppSettings
import com.openlist.android.core.model.AuthMode
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.FavoriteItem
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.model.WatchHistoryItem
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class AppState(
    val credentialStore: CredentialStore,
    val preferencesStore: PreferencesStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val _servers = MutableStateFlow<List<ServerConfig>>(emptyList())
    val servers: StateFlow<List<ServerConfig>> = _servers.asStateFlow()

    private val _activeServer = MutableStateFlow<ServerConfig?>(null)
    val activeServer: StateFlow<ServerConfig?> = _activeServer.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _history = MutableStateFlow<List<WatchHistoryItem>>(emptyList())
    val history: StateFlow<List<WatchHistoryItem>> = _history.asStateFlow()

    private val _favorites = MutableStateFlow<List<FavoriteItem>>(emptyList())
    val favorites: StateFlow<List<FavoriteItem>> = _favorites.asStateFlow()

    private val _cryptProfiles = MutableStateFlow<List<CryptProfile>>(emptyList())
    val cryptProfiles: StateFlow<List<CryptProfile>> = _cryptProfiles.asStateFlow()

    private val _navResetNonce = MutableStateFlow(0)
    val navResetNonce: StateFlow<Int> = _navResetNonce.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    // Session-only folder password cache keyed by "$serverId|$normalizedPath".
    private val folderPasswords = ConcurrentHashMap<String, String>()

    // O(1) lookup indices kept synchronized with _history and _favorites.
    private val historyLock = Any()
    private val historyById = ConcurrentHashMap<String, WatchHistoryItem>()
    private val favoriteIds = ConcurrentHashMap.newKeySet<String>()

    private val historyDirty = AtomicBoolean(false)
    private var historyPersistJob: Job? = null
    private var settingsPersistJob: Job? = null

    private val reauthMutexes = ConcurrentHashMap<String, Mutex>()

    suspend fun load() {
        credentialStore.preload()
        val data = preferencesStore.loadAll()

        _servers.value = data.servers
        _activeServer.value = data.servers.firstOrNull { it.id == data.activeServerId }
            ?: data.servers.firstOrNull()
        _settings.value = data.settings

        val cappedHistory = data.history.take(MAX_HISTORY_ITEMS)
        synchronized(historyLock) {
            historyById.clear()
            for (item in cappedHistory) {
                historyById[item.id] = item
            }
            _history.value = cappedHistory
            historyDirty.set(false)
        }

        favoriteIds.clear()
        for (fav in data.favorites) {
            favoriteIds.add(fav.id)
        }
        _favorites.value = data.favorites
        _cryptProfiles.value = data.cryptProfiles
        _isLoaded.value = true
    }

    // -------------------------------------------------------------------------
    // Folder Password Cache (Session-Only with Ancestor Inheritance)
    // -------------------------------------------------------------------------

    fun setFolderPassword(serverId: String, path: String, password: String) {
        val key = folderPasswordKey(serverId, PathUtils.normalizePath(path))
        if (password.isEmpty()) {
            folderPasswords.remove(key)
        } else {
            folderPasswords[key] = password
        }
    }

    fun folderPassword(serverId: String, path: String): String {
        var current = PathUtils.normalizePath(path)
        while (true) {
            val hit = folderPasswords[folderPasswordKey(serverId, current)]
            if (!hit.isNullOrEmpty()) return hit
            if (current == "/") return ""
            current = PathUtils.parentPath(current)
        }
    }

    fun clearFolderPasswords(serverId: String? = null) {
        if (serverId == null) {
            folderPasswords.clear()
            return
        }
        val prefix = "$serverId|"
        val iterator = folderPasswords.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().startsWith(prefix)) {
                iterator.remove()
            }
        }
    }

    private fun folderPasswordKey(serverId: String, normalizedPath: String): String =
        "$serverId|$normalizedPath"

    // -------------------------------------------------------------------------
    // OpenListApi Construction & Re-authentication
    // -------------------------------------------------------------------------

    fun tokenFor(serverId: String): String =
        credentialStore.getCached(CredentialStore.tokenKey(serverId)).orEmpty()

    fun passwordFor(serverId: String): String =
        credentialStore.getCached(CredentialStore.passwordKey(serverId)).orEmpty()

    fun api(forServer: ServerConfig): OpenListApi {
        val token = when (forServer.authMode) {
            AuthMode.GUEST -> ""
            AuthMode.PASSWORD, AuthMode.TOKEN -> tokenFor(forServer.id)
        }
        return OpenListApi(
            baseUrl = forServer.normalizedBaseUrl ?: forServer.baseUrlString,
            token = token,
        )
    }

    fun api(): OpenListApi? = _activeServer.value?.let { api(it) }

    suspend fun reauthenticateIfNeeded(server: ServerConfig): Boolean {
        if (server.authMode != AuthMode.PASSWORD || server.username.isBlank()) {
            return false
        }
        val mutex = reauthMutexes.computeIfAbsent(server.id) { Mutex() }
        return mutex.withLock {
            val storedPassword = credentialStore.get(CredentialStore.passwordKey(server.id))
            if (storedPassword.isNullOrEmpty()) {
                return@withLock false
            }
            val baseUrl = server.normalizedBaseUrl ?: server.baseUrlString
            val authClient = OpenListApi(baseUrl = baseUrl, token = "")
            try {
                val newToken = authClient.loginHash(
                    username = server.username,
                    password = storedPassword,
                )
                if (newToken.isBlank()) {
                    false
                } else {
                    credentialStore.set(CredentialStore.tokenKey(server.id), newToken)
                    AppLogger.i("Auth", "Re-authenticated server ${server.displayName}")
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("Auth", "Re-authentication failed for ${server.displayName}: ${e.message}")
                false
            }
        }
    }

    // -------------------------------------------------------------------------
    // Server Management
    // -------------------------------------------------------------------------

    suspend fun addOrUpdateServer(
        server: ServerConfig,
        token: String? = null,
        password: String? = null,
        selectAsActive: Boolean = true,
    ) {
        if (token != null) {
            if (token.isBlank()) {
                credentialStore.remove(CredentialStore.tokenKey(server.id))
            } else {
                credentialStore.set(CredentialStore.tokenKey(server.id), token.trim())
            }
        }
        if (password != null) {
            if (password.isEmpty()) {
                credentialStore.remove(CredentialStore.passwordKey(server.id))
            } else {
                credentialStore.set(CredentialStore.passwordKey(server.id), password)
            }
        }

        val updatedList = _servers.value.toMutableList()
        val existingIdx = updatedList.indexOfFirst { it.id == server.id }
        if (existingIdx >= 0) {
            updatedList[existingIdx] = server
        } else {
            updatedList.add(server)
        }
        _servers.value = updatedList

        val previousActiveId = _activeServer.value?.id
        val nextActive = when {
            selectAsActive -> server
            previousActiveId == null -> server
            previousActiveId == server.id -> server
            else -> _activeServer.value
        }
        _activeServer.value = nextActive

        if (previousActiveId != nextActive?.id) {
            _navResetNonce.update { it + 1 }
        }

        preferencesStore.saveServers(updatedList)
        preferencesStore.saveActiveServerId(nextActive?.id)
    }

    suspend fun deleteServer(serverId: String) {
        val updatedServers = _servers.value.filterNot { it.id == serverId }
        _servers.value = updatedServers

        clearFolderPasswords(serverId)
        val keysToRemove = mutableListOf(
            CredentialStore.tokenKey(serverId),
            CredentialStore.passwordKey(serverId),
        )

        val removedProfiles = _cryptProfiles.value.filter { it.serverId == serverId }
        for (profile in removedProfiles) {
            keysToRemove.add(CredentialStore.cryptPasswordKey(profile.id))
            keysToRemove.add(CredentialStore.cryptSaltKey(profile.id))
        }
        credentialStore.removeAll(keysToRemove)

        val remainingProfiles = _cryptProfiles.value.filterNot { it.serverId == serverId }
        if (removedProfiles.isNotEmpty()) {
            _cryptProfiles.value = remainingProfiles
            preferencesStore.saveCryptProfiles(remainingProfiles)
        }

        val wasActive = _activeServer.value?.id == serverId
        if (wasActive) {
            _activeServer.value = updatedServers.firstOrNull()
            _navResetNonce.update { it + 1 }
        }

        preferencesStore.saveServers(updatedServers)
        preferencesStore.saveActiveServerId(_activeServer.value?.id)
    }

    suspend fun selectServer(serverId: String) {
        val target = _servers.value.firstOrNull { it.id == serverId } ?: return
        if (_activeServer.value?.id == target.id) return
        _activeServer.value = target
        _navResetNonce.update { it + 1 }
        preferencesStore.saveActiveServerId(target.id)
    }

    fun bumpNavResetNonce() {
        _navResetNonce.update { it + 1 }
    }

    // -------------------------------------------------------------------------
    // AppSettings
    // -------------------------------------------------------------------------

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val updated = _settings.updateAndGet(transform)
        settingsPersistJob?.cancel()
        settingsPersistJob = scope.launch {
            preferencesStore.saveSettings(updated)
        }
    }

    // -------------------------------------------------------------------------
    // Watch History (O(1) Lookup, 100-Item Cap, Tick Filter, 1.2s Debounce)
    // -------------------------------------------------------------------------

    fun historyItem(serverId: String, path: String): WatchHistoryItem? {
        val id = WatchHistoryItem.makeId(serverId, PathUtils.normalizePath(path))
        return historyById[id]
    }

    fun recordHistory(
        server: ServerConfig,
        path: String,
        name: String,
        size: Long = 0L,
        isVideo: Boolean = false,
        thumb: String = "",
        sign: String = "",
        positionSeconds: Double = 0.0,
        durationSeconds: Double = 0.0,
        forceImmediatePersist: Boolean = false,
    ) {
        val normalizedPath = PathUtils.normalizePath(path)
        val id = WatchHistoryItem.makeId(server.id, normalizedPath)
        val safePos = if (positionSeconds.isFinite() && positionSeconds >= 0.0) positionSeconds else 0.0
        val safeDur = if (durationSeconds.isFinite() && durationSeconds >= 0.0) durationSeconds else 0.0

        val updatedSnapshot: List<WatchHistoryItem>
        synchronized(historyLock) {
            val existing = historyById[id]
            if (existing != null && !forceImmediatePersist && isVideo) {
                val deltaPos = abs(safePos - existing.positionSeconds)
                val deltaDur = abs(safeDur - existing.durationSeconds)
                val effectiveDur = maxOf(safeDur, existing.durationSeconds, 0.0)
                val posThreshold = maxOf(2.0, effectiveDur * 0.015)
                if (deltaPos < posThreshold && deltaDur < 1.0) {
                    return
                }
            }

            val entry = WatchHistoryItem(
                id = id,
                serverId = server.id,
                serverName = server.displayName,
                path = normalizedPath,
                name = name,
                size = size,
                isVideo = isVideo,
                thumb = thumb.ifEmpty { existing?.thumb.orEmpty() },
                sign = sign.ifEmpty { existing?.sign.orEmpty() },
                positionSeconds = safePos,
                durationSeconds = safeDur,
                lastOpenedAtMs = System.currentTimeMillis(),
            )

            val current = _history.value
            val next = ArrayList<WatchHistoryItem>(minOf(current.size + 1, MAX_HISTORY_ITEMS))
            next.add(entry)
            for (item in current) {
                if (item.id != id && next.size < MAX_HISTORY_ITEMS) {
                    next.add(item)
                }
            }

            historyById.clear()
            for (item in next) {
                historyById[item.id] = item
            }

            _history.value = next
            historyDirty.set(true)
            updatedSnapshot = next

            historyPersistJob?.cancel()
            historyPersistJob = scope.launch {
                if (!forceImmediatePersist) {
                    delay(HISTORY_DEBOUNCE_MS)
                }
                if (historyDirty.compareAndSet(true, false)) {
                    preferencesStore.saveHistory(updatedSnapshot)
                }
            }
        }
    }

    suspend fun flushHistoryNow() {
        val snapshotToSave: List<WatchHistoryItem>? = synchronized(historyLock) {
            historyPersistJob?.cancel()
            historyPersistJob = null
            if (historyDirty.compareAndSet(true, false)) {
                _history.value
            } else {
                null
            }
        }
        if (snapshotToSave != null) {
            preferencesStore.saveHistory(snapshotToSave)
        }
    }

    suspend fun removeHistoryItem(id: String) {
        val next = synchronized(historyLock) {
            historyPersistJob?.cancel()
            historyPersistJob = null
            historyById.remove(id)
            val filtered = _history.value.filterNot { it.id == id }
            _history.value = filtered
            historyDirty.set(false)
            filtered
        }
        preferencesStore.saveHistory(next)
    }

    suspend fun clearHistory() {
        synchronized(historyLock) {
            historyPersistJob?.cancel()
            historyPersistJob = null
            historyById.clear()
            _history.value = emptyList()
            historyDirty.set(false)
        }
        preferencesStore.saveHistory(emptyList())
    }

    // -------------------------------------------------------------------------
    // Favorites
    // -------------------------------------------------------------------------

    fun isFavorite(serverId: String, isFolder: Boolean, path: String): Boolean {
        val id = FavoriteItem.makeId(serverId, isFolder, PathUtils.normalizePath(path))
        return favoriteIds.contains(id)
    }

    suspend fun toggleFavorite(
        server: ServerConfig,
        path: String,
        obj: OpenListObject,
    ): Boolean {
        val normalizedPath = PathUtils.normalizePath(path)
        val item = FavoriteItem(
            id = FavoriteItem.makeId(server.id, obj.isFolder, normalizedPath),
            serverId = server.id,
            serverName = server.displayName,
            path = normalizedPath,
            name = obj.name,
            size = obj.size,
            isFolder = obj.isFolder,
            isVideo = obj.isVideo,
            isImage = obj.isImage,
            thumb = obj.thumb,
            sign = obj.sign,
            addedAtMs = System.currentTimeMillis(),
        )
        return toggleFavorite(item)
    }

    suspend fun toggleFavorite(item: FavoriteItem): Boolean {
        val exists = favoriteIds.contains(item.id)
        val updated: List<FavoriteItem>
        val nowFavorite: Boolean
        if (exists) {
            favoriteIds.remove(item.id)
            updated = _favorites.value.filterNot { it.id == item.id }
            nowFavorite = false
        } else {
            favoriteIds.add(item.id)
            updated = listOf(item) + _favorites.value.filterNot { it.id == item.id }
            nowFavorite = true
        }
        _favorites.value = updated
        preferencesStore.saveFavorites(updated)
        return nowFavorite
    }

    suspend fun removeFavorite(id: String) {
        favoriteIds.remove(id)
        val updated = _favorites.value.filterNot { it.id == id }
        _favorites.value = updated
        preferencesStore.saveFavorites(updated)
    }

    suspend fun clearFavorites() {
        favoriteIds.clear()
        _favorites.value = emptyList()
        preferencesStore.saveFavorites(emptyList())
    }

    // -------------------------------------------------------------------------
    // Crypt Profiles & Longest-Prefix Context Resolution
    // -------------------------------------------------------------------------

    suspend fun addOrUpdateCryptProfile(
        profile: CryptProfile,
        password: String? = null,
        salt: String? = null,
    ) {
        if (password != null) {
            if (password.isEmpty()) {
                credentialStore.remove(CredentialStore.cryptPasswordKey(profile.id))
            } else {
                credentialStore.set(CredentialStore.cryptPasswordKey(profile.id), password)
            }
        }
        if (salt != null) {
            if (salt.isEmpty()) {
                credentialStore.remove(CredentialStore.cryptSaltKey(profile.id))
            } else {
                credentialStore.set(CredentialStore.cryptSaltKey(profile.id), salt)
            }
        }

        val updated = _cryptProfiles.value.toMutableList()
        val idx = updated.indexOfFirst { it.id == profile.id }
        if (idx >= 0) {
            updated[idx] = profile
        } else {
            updated.add(profile)
        }
        _cryptProfiles.value = updated
        preferencesStore.saveCryptProfiles(updated)
    }

    suspend fun deleteCryptProfile(profileId: String) {
        val updated = _cryptProfiles.value.filterNot { it.id == profileId }
        _cryptProfiles.value = updated
        credentialStore.removeAll(
            listOf(
                CredentialStore.cryptPasswordKey(profileId),
                CredentialStore.cryptSaltKey(profileId),
            ),
        )
        preferencesStore.saveCryptProfiles(updated)
    }

    suspend fun toggleCryptProfile(profileId: String, enabled: Boolean? = null) {
        val updated = _cryptProfiles.value.map { profile ->
            if (profile.id == profileId) {
                profile.copy(isEnabled = enabled ?: !profile.isEnabled)
            } else {
                profile
            }
        }
        _cryptProfiles.value = updated
        preferencesStore.saveCryptProfiles(updated)
    }

    fun cryptPassword(profileId: String): String =
        credentialStore.getCached(CredentialStore.cryptPasswordKey(profileId)).orEmpty()

    fun cryptSalt(profileId: String): String =
        credentialStore.getCached(CredentialStore.cryptSaltKey(profileId)).orEmpty()

    /**
     * Resolves the active [CryptDirectContext] for [path] on [server] using exact segment-boundary
     * longest-prefix matching across both `mountPath` and `remotePath`, preferring `mountPath` on tie.
     */
    fun cryptContext(server: ServerConfig, path: String): CryptDirectContext? {
        val normalizedTarget = PathUtils.normalizePath(path)

        var bestProfile: CryptProfile? = null
        var bestPassword: String = ""
        var bestPrefixLen: Int = -1
        var bestIsMountMatch: Boolean = false

        for (profile in _cryptProfiles.value) {
            if (!profile.isEnabled || profile.serverId != server.id) continue
            val password = cryptPassword(profile.id)
            if (password.isEmpty()) continue

            if (profile.relativePath(normalizedTarget) != null) {
                val mountLen = profile.normalizedMountPath().length
                if (mountLen > bestPrefixLen || (mountLen == bestPrefixLen && !bestIsMountMatch)) {
                    bestProfile = profile
                    bestPassword = password
                    bestPrefixLen = mountLen
                    bestIsMountMatch = true
                }
            }

            if (profile.remoteRelativePath(normalizedTarget) != null) {
                val remoteLen = profile.normalizedRemotePath().length
                if (remoteLen > bestPrefixLen) {
                    bestProfile = profile
                    bestPassword = password
                    bestPrefixLen = remoteLen
                    bestIsMountMatch = false
                }
            }
        }

        val matched = bestProfile ?: return null
        return CryptDirectContext(
            server = server,
            adminToken = tokenFor(server.id),
            profile = matched,
            password = bestPassword,
            salt = cryptSalt(matched.id),
        )
    }

    fun allEnabledCryptProfilesWithSecrets(serverId: String): List<Triple<CryptProfile, String, String>> {
        val result = ArrayList<Triple<CryptProfile, String, String>>()
        for (profile in _cryptProfiles.value) {
            if (!profile.isEnabled || profile.serverId != serverId) continue
            val password = cryptPassword(profile.id)
            if (password.isEmpty()) continue
            val salt = cryptSalt(profile.id)
            result.add(Triple(profile, password, salt))
        }
        return result
    }

    companion object {
        const val MAX_HISTORY_ITEMS: Int = 100
        const val HISTORY_DEBOUNCE_MS: Long = 1_200L

        fun create(
            context: Context,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ): AppState = AppState(
            credentialStore = AndroidSecureCredentialStore(context),
            preferencesStore = AndroidPreferencesStore(context),
            scope = scope,
        )
    }
}
