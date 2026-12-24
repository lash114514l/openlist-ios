package com.openlist.android.service

import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.video.VideoFrameDecoder
import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.EncryptedVaultIndex
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.AuthMode
import com.openlist.android.core.ucdp.CryptLocalProxyServer
import com.openlist.android.core.ucdp.ResourceGuardrailMonitor
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApi
import com.openlist.android.data.storage.AppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Application-scoped dependency container assembling state, cryptography, UCDP streaming,
 * caching, offline download management, audio playback, shared Coil 3 [ImageLoader],
 * and app lock security services.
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
        cryptTempDir = File(applicationContext.cacheDir, PreviewFileCache.CRYPT_TEMP_DIR_NAME),
        shareExportDir = File(applicationContext.cacheDir, PreviewFileCache.SHARE_EXPORT_DIR_NAME),
    )

    val thumbnailLoader: ThumbnailLoader = ThumbnailLoader(
        diskCache = diskImageCache,
        proxyServer = cryptProxyServer,
        guardrailMonitor = guardrailMonitor,
        folderPasswordProvider = { serverId, path -> appState.folderPassword(serverId, path) },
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

    private val imageLoaderCreated = AtomicBoolean(false)
    private val credentialsScrubbed = AtomicBoolean(false)

    val imageLoader: ImageLoader by lazy {
        imageLoaderCreated.set(true)
        val coilClient = buildCoilOkHttpClient()
        ImageLoader.Builder(applicationContext)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { coilClient }))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
                add(VideoFrameDecoder.Factory())
            }
            .build()
    }

    @Volatile
    private var privacyFlagListener: ((Boolean) -> Unit)? = onPrivacyFlagChanged

    val appLockManager: AppLockManager = AppLockManager(
        onLockMemoryScrub = {
            vaultIndex.lockMemoryCache()
            appState.clearFolderPasswords()
            cryptProxyServer.scrubForAppLock()
            RcloneCryptEngine.clearCache()
            diskImageCache.clearMemoryCache()
            previewFileCache.purgeCryptTempFiles()
            appState.credentialStore.clearMemoryCache()
            credentialsScrubbed.set(true)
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
     * initial state, resource guardrails, shared Coil [ImageLoader], and offline download records.
     * Idempotent.
     */
    suspend fun initialize() {
        if (initialized.get()) return
        initMutex.withLock {
            if (initialized.get()) return@withLock
            if (Build.FINGERPRINT != null) {
                runCatching { SingletonImageLoader.setSafe { imageLoader } }
            }
            appState.load(
                onBeforeLoaded = { loadedSettings ->
                    appLockManager.syncInitialEnabled(loadedSettings.appLockEnabled)
                },
            )
            startUnlockCredentialRehydrator()
            guardrailMonitor.refreshNow()
            offlineManager.load()
            audioPlayerManager.refreshNowPlayingPrivacy()
            initialized.set(true)
        }
    }

    private fun startUnlockCredentialRehydrator() {
        appScope.launch {
            appLockManager.isLocked.collect { locked ->
                if (!locked && credentialsScrubbed.compareAndSet(true, false)) {
                    runCatching { appState.credentialStore.preload() }
                }
            }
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
        runCatching { cryptProxyServer.ensureListeningIfHasSessions() }
        appLockManager.onAppResumed(appState.settings.value)
        if (!appLockManager.isLocked.value && credentialsScrubbed.compareAndSet(true, false)) {
            appScope.launch {
                runCatching { appState.credentialStore.preload() }
            }
        }
        audioPlayerManager.refreshNowPlayingPrivacy()
    }

    fun shutdown() {
        runCatching { cryptProxyServer.stop() }
        runCatching { audioPlayerManager.release() }
        runCatching { thumbnailLoader.close() }
        runCatching { guardrailMonitor.close() }
        runCatching { vaultIndex.lockMemoryCache() }
        runCatching { RcloneCryptEngine.clearCache() }
        runCatching { diskImageCache.clearMemoryCache() }
        runCatching { previewFileCache.purgeCryptTempFiles() }
        runCatching { appState.credentialStore.clearMemoryCache() }
        if (imageLoaderCreated.get()) {
            runCatching { imageLoader.shutdown() }
        }
        appScope.cancel()
    }

    private data class CoilOriginTag(
        val scheme: String,
        val host: String,
        val port: Int,
    )

    private fun buildCoilOkHttpClient(): OkHttpClient =
        OpenListApi.defaultClient.newBuilder()
            .addInterceptor { chain ->
                val original = chain.request()
                val urlStr = original.url.toString()
                if (original.header("Authorization") != null) {
                    val tagged = original.newBuilder()
                        .tag(
                            CoilOriginTag::class.java,
                            CoilOriginTag(original.url.scheme, original.url.host, original.url.port),
                        )
                        .build()
                    return@addInterceptor chain.proceed(tagged)
                }

                val token = resolveSameOriginServerToken(urlStr)
                if (token.isNullOrEmpty()) {
                    chain.proceed(original)
                } else {
                    val authed = original.newBuilder()
                        .header("Authorization", token)
                        .tag(
                            CoilOriginTag::class.java,
                            CoilOriginTag(original.url.scheme, original.url.host, original.url.port),
                        )
                        .build()
                    chain.proceed(authed)
                }
            }
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val origin = request.tag(CoilOriginTag::class.java)
                if (origin != null && request.header("Authorization") != null) {
                    val sameOrigin = request.url.scheme.equals(origin.scheme, ignoreCase = true) &&
                        request.url.host.equals(origin.host, ignoreCase = true) &&
                        request.url.port == origin.port
                    if (!sameOrigin) {
                        return@addNetworkInterceptor chain.proceed(
                            request.newBuilder().removeHeader("Authorization").build(),
                        )
                    }
                }
                chain.proceed(request)
            }
            .build()

    private fun resolveSameOriginServerToken(url: String): String? {
        for (server in appState.servers.value) {
            if (server.authMode == AuthMode.GUEST) continue
            val base = server.normalizedBaseUrl ?: server.baseUrlString
            if (base.isBlank()) continue
            if (PathUtils.isSameOrigin(url, base)) {
                val token = appState.tokenFor(server.id)
                if (token.isNotEmpty()) {
                    return token
                }
            }
        }
        return null
    }
}
