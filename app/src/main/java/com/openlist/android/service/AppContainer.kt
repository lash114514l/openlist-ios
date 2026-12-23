package com.openlist.android.service

import android.content.Context
import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.EncryptedVaultIndex
import com.openlist.android.core.ucdp.CryptLocalProxyServer
import com.openlist.android.core.ucdp.ResourceGuardrailMonitor
import com.openlist.android.data.network.OpenListApi
import com.openlist.android.data.storage.AppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Application-scoped dependency container assembling state, cryptography, UCDP streaming,
 * caching, offline download management, audio playback, and app lock security services.
 */
class AppContainer(
    context: Context,
    onPrivacyFlagChanged: (Boolean) -> Unit = {},
) {
    val applicationContext: Context = context.applicationContext

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val appState: AppState = AppState.create(
        context = applicationContext,
        scope = appScope,
    )

    val guardrailMonitor: ResourceGuardrailMonitor = ResourceGuardrailMonitor(
        context = applicationContext,
        diskProbeDir = applicationContext.cacheDir,
    )

    val blockStore: CiphertextBlockStore = CiphertextBlockStore(
        ephemeralDir = File(applicationContext.cacheDir, "openlist_crypt_blocks_ephemeral"),
        pinnedDir = File(applicationContext.filesDir, "openlist_crypt_blocks_pinned"),
        userCapBytesProvider = {
            appState.settings.value.ciphertextCacheCapMb.toLong().coerceAtLeast(32L) * 1024L * 1024L
        },
        availableDiskBytesProvider = {
            guardrailMonitor.currentPolicy().availableOpportunisticBytes
        },
        recommendedCapBytesProvider = {
            guardrailMonitor.currentPolicy().recommendedEphemeralCacheCapBytes
        },
    )

    val vaultIndex: EncryptedVaultIndex = EncryptedVaultIndex(
        storageDir = File(applicationContext.filesDir, "openlist_vault_index"),
        enabledProvider = { appState.settings.value.enableEncryptedVaultIndex },
    )

    val cryptProxyServer: CryptLocalProxyServer = CryptLocalProxyServer(
        blockStore = blockStore,
        guardrailMonitor = guardrailMonitor,
        httpClient = OpenListApi.defaultClient,
    )

    val diskImageCache: DiskImageCache = DiskImageCache(
        cacheDir = File(applicationContext.cacheDir, "openlist_thumb_cache"),
    )

    val previewFileCache: PreviewFileCache = PreviewFileCache(
        cacheDir = File(applicationContext.cacheDir, "openlist_preview_cache"),
    )

    val thumbnailLoader: ThumbnailLoader = ThumbnailLoader(
        diskCache = diskImageCache,
        proxyServer = cryptProxyServer,
        guardrailMonitor = guardrailMonitor,
    )

    val offlineManager: OfflineManager = OfflineManager(
        context = applicationContext,
        rootDir = File(applicationContext.filesDir, "openlist_offline"),
        blockStore = blockStore,
        appState = appState,
        scope = appScope,
    )

    val audioPlayerManager: AudioPlayerManager = AudioPlayerManager(
        context = applicationContext,
        appState = appState,
        scope = appScope,
    )

    @Volatile
    private var privacyFlagListener: ((Boolean) -> Unit)? = onPrivacyFlagChanged

    val appLockManager: AppLockManager = AppLockManager(
        onLockMemoryScrub = {
            vaultIndex.lockMemoryCache()
            appState.clearFolderPasswords()
        },
        onPrivacyFlagChanged = { secure ->
            privacyFlagListener?.invoke(secure)
        },
    )

    private val initMutex = Mutex()
    private val initialized = AtomicBoolean(false)

    val isInitialized: Boolean
        get() = initialized.get()

    /**
     * Attaches or replaces the activity-level `FLAG_SECURE` callback and immediately delivers the
     * current effective secure-window requirement when non-null.
     */
    fun setPrivacyFlagListener(listener: ((Boolean) -> Unit)?) {
        privacyFlagListener = listener
        if (listener != null) {
            val settings = appState.settings.value
            val requiresSecure = appLockManager.isLocked.value ||
                appLockManager.isPrivacyShieldActive.value ||
                (settings.protectSwitcherSnapshotInCrypt && appLockManager.isViewingEncryptedContent)
            listener(requiresSecure)
        }
    }

    /**
     * Cold-start asynchronous hydration of persisted servers, credentials, settings, app lock
     * initial state, resource guardrails, and offline download records. Idempotent.
     */
    suspend fun initialize() {
        if (initialized.get()) return
        initMutex.withLock {
            if (initialized.get()) return@withLock
            appState.load()
            appLockManager.syncInitialEnabled(appState.settings.value.appLockEnabled)
            guardrailMonitor.refreshNow()
            offlineManager.load()
            audioPlayerManager.refreshNowPlayingPrivacy()
            initialized.set(true)
        }
    }

    fun onAppPaused() {
        appLockManager.onAppPaused(appState.settings.value)
    }

    fun onAppBackgrounded() {
        appLockManager.onAppBackgrounded(appState.settings.value)
        appScope.launch {
            runCatching { appState.flushHistoryNow() }
        }
    }

    fun onAppResumed() {
        guardrailMonitor.refreshNow()
        appLockManager.onAppResumed(appState.settings.value)
        audioPlayerManager.refreshNowPlayingPrivacy()
    }

    fun shutdown() {
        runCatching { cryptProxyServer.stop() }
        runCatching { audioPlayerManager.release() }
        runCatching { thumbnailLoader.close() }
        runCatching { vaultIndex.lockMemoryCache() }
        appScope.cancel()
    }
}
