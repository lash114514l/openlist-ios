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
import kotlinx.coroutines.CoroutineExceptionHandler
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
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + defaultExceptionHandler),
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

    // Synchronization locks for read-modify-write state mutations.
    private val stateLock = Any()
    private val historyLock = Any()
    private val historyById = ConcurrentHashMap<String, WatchHistoryItem>()
    private val favoriteIds = ConcurrentHashMap.newKeySet<String>()

    private val historyDirty = AtomicBoolean(false)
    private var historyPersistJob: Job? = null
    private var settingsPersistJob: Job? = null

    private val reauthMutexes = ConcurrentHashMap<String, Mutex>()

    suspend fun load(onBeforeLoaded: ((AppSettings) -> Unit)? = null) {
        try {
            try {
                credentialStore.preload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("AppState", "Credential preload failed; continuing with empty cache: ${e.message}")
            }

            val data = try {
                preferencesStore.loadAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("AppState", "Preferences load failed; falling back to defaults: ${e.message}")
                PersistedAppData()
            }

            val deduplicatedHistory = LinkedHashMap<String, WatchHistoryItem>()
            for (rawItem in data.history) {
                val normalizedPath = PathUtils.normalizePath(rawItem.path)
                val canonicalId = WatchHistoryItem.makeId(rawItem.serverId, normalizedPath)
                if (canonicalId !in deduplicatedHistory && deduplicatedHistory.size < MAX_HISTORY_ITEMS) {
                    deduplicatedHistory[canonicalId] = if (rawItem.id == canonicalId && rawItem.path == normalizedPath) {
                        rawItem
                    } else {
                        rawItem.copy(id = canonicalId, path = normalizedPath)
                    }
                }
            }
            val cappedHistory = deduplicatedHistory.values.toList()

            val deduplicatedFavorites = LinkedHashMap<String, FavoriteItem>()
            for (rawFav in data.favorites) {
                val normalizedPath = PathUtils.normalizePath(rawFav.path)
                val canonicalId = FavoriteItem.makeId(rawFav.serverId, rawFav.isFolder, normalizedPath)
                if (canonicalId !in deduplicatedFavorites) {
                    deduplicatedFavorites[canonicalId] = if (rawFav.id == canonicalId && rawFav.path == normalizedPath) {
                        rawFav
                    } else {
                        rawFav.copy(id = canonicalId, path = normalizedPath)
                    }
                }
            }
            val uniqueFavorites = deduplicatedFavorites.values.toList()

            val sanitizedSettings = data.settings.sanitized()
            synchronized(stateLock) {
                _servers.value = data.servers
                _activeServer.value = data.servers.firstOrNull { it.id == data.activeServerId }
                    ?: data.servers.firstOrNull()
                _settings.value = sanitizedSettings
                favoriteIds.clear()
                for (fav in uniqueFavorites) {
                    favoriteIds.add(fav.id)
                }
                _favorites.value = uniqueFavorites
                _cryptProfiles.value = data.cryptProfiles
            }

            synchronized(historyLock) {
                historyById.clear()
                for (item in cappedHistory) {
                    historyById[item.id] = item
                }
                _history.value = cappedHistory
                historyDirty.set(false)
            }
            runCatching { onBeforeLoaded?.invoke(sanitizedSettings) }
            _isLoaded.value = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("AppState", "Unexpected error hydrating AppState: ${e.message}")
            runCatching { onBeforeLoaded?.invoke(_settings.value) }
            _isLoaded.value = true
        }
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
        val tokenBeforeLock = tokenFor(server.id)
        val mutex = reauthMutexes.computeIfAbsent(server.id) { Mutex() }
        return mutex.withLock {
            // Another concurrent caller may have already refreshed the token while we waited.
            val latestToken = tokenFor(server.id)
            if (latestToken.isNotEmpty() && latestToken != tokenBeforeLock) {
                return@withLock true
            }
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
        when (server.authMode) {
            AuthMode.GUEST -> {
                credentialStore.removeAll(
                    listOf(
                        CredentialStore.tokenKey(server.id),
                        CredentialStore.passwordKey(server.id),
                    ),
                )
            }
            AuthMode.TOKEN -> {
                if (token != null) {
                    if (token.isBlank()) {
                        credentialStore.remove(CredentialStore.tokenKey(server.id))
                    } else {
                        credentialStore.set(CredentialStore.tokenKey(server.id), token.trim())
                    }
                }
                // Clear any stale password from a prior PASSWORD auth mode.
                credentialStore.remove(CredentialStore.passwordKey(server.id))
            }
            AuthMode.PASSWORD -> {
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
            }
        }

        val (updatedList, nextActive, switched) = synchronized(stateLock) {
            val list = _servers.value.toMutableList()
            val existingIdx = list.indexOfFirst { it.id == server.id }
            if (existingIdx >= 0) {
                list[existingIdx] = server
            } else {
                list.add(server)
            }
            _servers.value = list

            val previousActiveId = _activeServer.value?.id
            val resolvedActive = when {
                selectAsActive -> server
                previousActiveId == null -> server
                previousActiveId == server.id -> server
                else -> _activeServer.value
            }
            _activeServer.value = resolvedActive
            Triple(list.toList(), resolvedActive, previousActiveId != resolvedActive?.id)
        }

        if (switched) {
            _navResetNonce.update { it + 1 }
        }

        preferencesStore.saveServers(updatedList)
        preferencesStore.saveActiveServerId(nextActive?.id)
    }

    suspend fun deleteServer(serverId: String) {
        clearFolderPasswords(serverId)
        reauthMutexes.remove(serverId)

        val keysToRemove = mutableListOf(
            CredentialStore.tokenKey(serverId),
            CredentialStore.passwordKey(serverId),
        )

        var updatedServers: List<ServerConfig>
        var nextActiveId: String?
        var wasActive: Boolean
        var removedProfilesCount: Int
        var remainingProfiles: List<CryptProfile>
        var favoritesChanged: Boolean
        var remainingFavorites: List<FavoriteItem>

        synchronized(stateLock) {
            updatedServers = _servers.value.filterNot { it.id == serverId }
            _servers.value = updatedServers

            val removedProfiles = _cryptProfiles.value.filter { it.serverId == serverId }
            removedProfilesCount = removedProfiles.size
            for (profile in removedProfiles) {
                keysToRemove.add(CredentialStore.cryptPasswordKey(profile.id))
                keysToRemove.add(CredentialStore.cryptSaltKey(profile.id))
            }
            remainingProfiles = _cryptProfiles.value.filterNot { it.serverId == serverId }
            if (removedProfilesCount > 0) {
                _cryptProfiles.value = remainingProfiles
            }

            val currentFavs = _favorites.value
            remainingFavorites = currentFavs.filterNot { it.serverId == serverId }
            favoritesChanged = remainingFavorites.size != currentFavs.size
            if (favoritesChanged) {
                favoriteIds.clear()
                for (fav in remainingFavorites) {
                    favoriteIds.add(fav.id)
                }
                _favorites.value = remainingFavorites
            }

            wasActive = _activeServer.value?.id == serverId
            if (wasActive) {
                _activeServer.value = updatedServers.firstOrNull()
            }
            nextActiveId = _activeServer.value?.id
        }

        var historyChanged = false
        val remainingHistory = synchronized(historyLock) {
            val currentHistory = _history.value
            val filtered = currentHistory.filterNot { it.serverId == serverId }
            historyChanged = filtered.size != currentHistory.size
            if (historyChanged) {
                historyPersistJob?.cancel()
                historyPersistJob = null
                historyById.clear()
                for (item in filtered) {
                    historyById[item.id] = item
                }
                _history.value = filtered
                historyDirty.set(false)
            }
            filtered
        }

        credentialStore.removeAll(keysToRemove)

        if (wasActive) {
            _navResetNonce.update { it + 1 }
        }
        if (removedProfilesCount > 0) {
            preferencesStore.saveCryptProfiles(remainingProfiles)
        }
        if (favoritesChanged) {
            preferencesStore.saveFavorites(remainingFavorites)
        }
        if (historyChanged) {
            preferencesStore.saveHistory(remainingHistory)
        }

        preferencesStore.saveServers(updatedServers)
        preferencesStore.saveActiveServerId(nextActiveId)
    }

    suspend fun selectServer(serverId: String) {
        val target = synchronized(stateLock) {
            val found = _servers.value.firstOrNull { it.id == serverId } ?: return
            if (_activeServer.value?.id == found.id) return
            _activeServer.value = found
            found
        }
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
        val updated = _settings.updateAndGet { current -> transform(current).sanitized() }
        synchronized(stateLock) {
            settingsPersistJob?.cancel()
            settingsPersistJob = scope.launch(defaultExceptionHandler) {
                preferencesStore.saveSettings(updated)
            }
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
        resetPosition: Boolean = false,
    ) {
        val normalizedPath = PathUtils.normalizePath(path)
        val id = WatchHistoryItem.makeId(server.id, normalizedPath)
        val safePos = if (positionSeconds.isFinite() && positionSeconds >= 0.0) positionSeconds else 0.0
        val safeDur = if (durationSeconds.isFinite() && durationSeconds >= 0.0) durationSeconds else 0.0

        synchronized(historyLock) {
            val current = _history.value
            val existing = historyById[id]

            // Preserve previously recorded playback progress when opening without a known playback
            // timeline (both position and duration are 0, e.g., external-player launch or initial open)
            // unless resetPosition or forceImmediatePersist is requested (e.g., "Play from start").
            val effectivePos = if (
                !resetPosition &&
                !forceImmediatePersist &&
                safePos <= 0.0 &&
                safeDur <= 0.0 &&
                existing != null &&
                existing.positionSeconds > 0.0
            ) {
                existing.positionSeconds
            } else {
                safePos
            }
            val effectiveDur = if (safeDur <= 0.0 && existing != null && existing.durationSeconds > 0.0) {
                existing.durationSeconds
            } else {
                safeDur
            }

            // Only suppress high-frequency playback ticks when this entry is already at the head
            // of history; re-opening an older item must still promote it to index 0.
            val isAlreadyHead = current.firstOrNull()?.id == id
            if (existing != null && isAlreadyHead && !forceImmediatePersist && isVideo) {
                val deltaPos = abs(effectivePos - existing.positionSeconds)
                val deltaDur = abs(effectiveDur - existing.durationSeconds)
                val refDur = maxOf(effectiveDur, existing.durationSeconds, 0.0)
                val posThreshold = maxOf(2.0, refDur * 0.015)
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
                size = if (size > 0L) size else (existing?.size ?: 0L),
                isVideo = isVideo,
                thumb = thumb.ifEmpty { existing?.thumb.orEmpty() },
                sign = sign.ifEmpty { existing?.sign.orEmpty() },
                positionSeconds = effectivePos,
                durationSeconds = effectiveDur,
                lastOpenedAtMs = System.currentTimeMillis(),
            )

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

            historyPersistJob?.cancel()
            historyPersistJob = scope.launch(defaultExceptionHandler) {
                if (!forceImmediatePersist) {
                    delay(HISTORY_DEBOUNCE_MS)
                }
                val toSave = synchronized(historyLock) {
                    if (historyDirty.compareAndSet(true, false)) _history.value else null
                }
                if (toSave != null) {
                    preferencesStore.saveHistory(toSave)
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
        val normalizedPath = PathUtils.normalizePath(item.path)
        val canonicalId = FavoriteItem.makeId(item.serverId, item.isFolder, normalizedPath)
        val normalizedItem = if (item.id == canonicalId && item.path == normalizedPath) {
            item
        } else {
            item.copy(id = canonicalId, path = normalizedPath)
        }
        val (updated, nowFavorite) = synchronized(stateLock) {
            val exists = favoriteIds.contains(canonicalId)
            if (exists) {
                favoriteIds.remove(canonicalId)
                val next = _favorites.value.filterNot { it.id == canonicalId }
                _favorites.value = next
                next to false
            } else {
                favoriteIds.add(canonicalId)
                val next = listOf(normalizedItem) + _favorites.value.filterNot { it.id == canonicalId }
                _favorites.value = next
                next to true
            }
        }
        preferencesStore.saveFavorites(updated)
        return nowFavorite
    }

    suspend fun removeFavorite(id: String) {
        val updated = synchronized(stateLock) {
            favoriteIds.remove(id)
            val next = _favorites.value.filterNot { it.id == id }
            _favorites.value = next
            next
        }
        preferencesStore.saveFavorites(updated)
    }

    suspend fun clearFavorites() {
        synchronized(stateLock) {
            favoriteIds.clear()
            _favorites.value = emptyList()
        }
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

        val updated = synchronized(stateLock) {
            val list = _cryptProfiles.value.toMutableList()
            val idx = list.indexOfFirst { it.id == profile.id }
            if (idx >= 0) {
                list[idx] = profile
            } else {
                list.add(profile)
            }
            val snapshot = list.toList()
            _cryptProfiles.value = snapshot
            snapshot
        }
        preferencesStore.saveCryptProfiles(updated)
    }

    suspend fun deleteCryptProfile(profileId: String) {
        val updated = synchronized(stateLock) {
            val next = _cryptProfiles.value.filterNot { it.id == profileId }
            _cryptProfiles.value = next
            next
        }
        credentialStore.removeAll(
            listOf(
                CredentialStore.cryptPasswordKey(profileId),
                CredentialStore.cryptSaltKey(profileId),
            ),
        )
        preferencesStore.saveCryptProfiles(updated)
    }

    suspend fun toggleCryptProfile(profileId: String, enabled: Boolean? = null) {
        val updated = synchronized(stateLock) {
            val next = _cryptProfiles.value.map { profile ->
                if (profile.id == profileId) {
                    profile.copy(isEnabled = enabled ?: !profile.isEnabled)
                } else {
                    profile
                }
            }
            _cryptProfiles.value = next
            next
        }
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
        val adminToken = if (server.authMode == AuthMode.GUEST) "" else tokenFor(server.id)
        return CryptDirectContext(
            server = server,
            adminToken = adminToken,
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

        private val defaultExceptionHandler = CoroutineExceptionHandler { _, throwable ->
            if (throwable !is CancellationException) {
                AppLogger.e("AppState", "Uncaught coroutine exception: ${throwable.message ?: throwable::class.java.simpleName}")
            }
        }

        fun create(
            context: Context,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + defaultExceptionHandler),
        ): AppState = AppState(
            credentialStore = AndroidSecureCredentialStore(context),
            preferencesStore = AndroidPreferencesStore(context),
            scope = scope,
        )
    }
}
