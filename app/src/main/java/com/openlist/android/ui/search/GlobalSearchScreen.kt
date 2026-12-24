package com.openlist.android.ui.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.BrowserFilter
import com.openlist.android.core.model.ExternalPlayerApp
import com.openlist.android.core.model.FavoriteItem
import com.openlist.android.core.model.OfflineFileRecord
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.SearchPageResponse
import com.openlist.android.core.model.SearchResultNode
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.service.AppContainer
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.service.ExternalPlayerLauncher
import com.openlist.android.ui.browser.FileFormatIconBadge
import com.openlist.android.ui.browser.FileThumbnailCard
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalPadSidebarState
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.PadFloatingToolbar
import com.openlist.android.ui.theme.PadSidebarToggleButton
import com.openlist.android.ui.theme.ReadableContentContainer
import com.openlist.android.ui.theme.SpecularCard
import com.openlist.android.ui.theme.liquidGlass
import com.openlist.android.ui.theme.rememberGlassRimBrush
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val SEARCH_DEBOUNCE_MS = 320L
private const val SEARCH_PAGE_SIZE = 60

private fun searchFilterIcon(filter: BrowserFilter): ImageVector = when (filter) {
    BrowserFilter.ALL -> Icons.Rounded.Apps
    BrowserFilter.VIDEO -> Icons.Rounded.Movie
    BrowserFilter.IMAGE -> Icons.Rounded.Image
    BrowserFilter.AUDIO -> Icons.Rounded.MusicNote
    BrowserFilter.DOCUMENT -> Icons.Rounded.Description
    BrowserFilter.ARCHIVE -> Icons.Rounded.FolderZip
    BrowserFilter.FOLDER -> Icons.Rounded.Folder
}

private fun matchesSearchMediaFilter(node: SearchResultNode, filter: BrowserFilter): Boolean {
    if (filter == BrowserFilter.ALL) return true
    val obj = node.toObject()
    return when (filter) {
        BrowserFilter.ALL -> true
        BrowserFilter.VIDEO -> obj.isVideo
        BrowserFilter.IMAGE -> obj.isImage
        BrowserFilter.AUDIO -> obj.isAudio
        BrowserFilter.DOCUMENT -> obj.isDocumentLike
        BrowserFilter.ARCHIVE -> obj.isArchive
        BrowserFilter.FOLDER -> obj.isFolder
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun GlobalSearchScreen(
    container: AppContainer,
    server: ServerConfig,
    initialScopePath: String? = null,
    showBackButton: Boolean = false,
    onBack: (() -> Unit)? = null,
    bottomContentPadding: Dp = 96.dp,
    onNavigateToFolder: (String) -> Unit,
    onOpenVideo: (path: String, obj: OpenListObject, playlist: List<Pair<String, OpenListObject>>, localFile: File?) -> Unit,
    onOpenImages: (images: List<Pair<String, OpenListObject>>, initialIndex: Int, localFile: File?) -> Unit,
    onOpenFilePreview: (path: String, obj: OpenListObject, localFile: File?) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by container.appState.settings.collectAsState()
    val cryptProfiles by container.appState.cryptProfiles.collectAsState()
    val favorites by container.appState.favorites.collectAsState()
    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeDownloads by container.offlineManager.activeTasks.collectAsState()

    val rootPath = remember(server.rootPath) { PathUtils.normalizePath(server.rootPath) }
    val normalizedInitialScope = remember(initialScopePath, rootPath) {
        initialScopePath?.takeIf { it.isNotBlank() }?.let { PathUtils.normalizePath(it) }
    }
    val hasSubtreeOption = normalizedInitialScope != null && normalizedInitialScope != rootPath && normalizedInitialScope != "/"

    var query by remember { mutableStateOf("") }
    // 0 = 全部, 1 = 文件夹, 2 = 文件 (matches OpenList /api/fs/search scope)
    var serverScope by remember { mutableIntStateOf(0) }
    var mediaFilter by remember { mutableStateOf(BrowserFilter.ALL) }
    var restrictToSubtree by remember(normalizedInitialScope) { mutableStateOf(hasSubtreeOption) }

    var remoteResults by remember(server.id) { mutableStateOf<List<SearchResultNode>>(emptyList()) }
    var vaultResults by remember(server.id) { mutableStateOf<List<SearchResultNode>>(emptyList()) }
    var remoteTotal by remember(server.id) { mutableLongStateOf(0L) }
    var currentPage by remember(server.id) { mutableIntStateOf(1) }
    var searchGeneration by remember(server.id) { mutableIntStateOf(0) }
    var loadMoreJob by remember(server.id) { mutableStateOf<Job?>(null) }

    var isSearching by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var remoteError by remember { mutableStateOf<String?>(null) }

    var actionTarget by remember { mutableStateOf<SearchResultNode?>(null) }

    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val effectiveBottomPadding = bottomContentPadding + navBarBottom + 14.dp

    val activeSearchParent = remember(restrictToSubtree, normalizedInitialScope, rootPath) {
        if (restrictToSubtree && normalizedInitialScope != null) normalizedInitialScope else rootPath
    }

    // Fail-closed Crypt scope check: never send plaintext keywords or Crypt paths to remote /api/fs/search.
    val isActiveScopeCrypt = remember(cryptProfiles, server.id, activeSearchParent) {
        container.appState.cryptContext(server, activeSearchParent) != null ||
            cryptProfiles.any { profile ->
                profile.isEnabled &&
                    profile.serverId == server.id &&
                    (profile.relativePath(activeSearchParent) != null ||
                        profile.remoteRelativePath(activeSearchParent) != null)
            }
    }
    val hasEnabledCryptProfiles = remember(cryptProfiles, server.id) {
        cryptProfiles.any { it.isEnabled && it.serverId == server.id }
    }

    val offlinePathSet = remember(offlineRecords, server.id) {
        offlineRecords.filter { it.serverId == server.id }.map { it.path }.toSet()
    }
    val activeDownloadIdSet = remember(activeDownloads) {
        activeDownloads.map { it.id }.toSet()
    }
    val favoriteKeySet = remember(favorites, server.id) {
        favorites.filter { it.serverId == server.id }.map { it.id }.toSet()
    }

    // Reconcile media filter & server scope so users never get stuck in contradictory filters
    fun selectMediaFilter(filter: BrowserFilter) {
        mediaFilter = filter
        if (filter == BrowserFilter.FOLDER && serverScope == 2) {
            serverScope = 0
        } else if (filter != BrowserFilter.ALL && filter != BrowserFilter.FOLDER && serverScope == 1) {
            serverScope = 0
        }
    }

    fun selectServerScope(newScope: Int) {
        serverScope = newScope
        if (newScope == 1 && mediaFilter != BrowserFilter.ALL && mediaFilter != BrowserFilter.FOLDER) {
            mediaFilter = BrowserFilter.ALL
        } else if (newScope == 2 && mediaFilter == BrowserFilter.FOLDER) {
            mediaFilter = BrowserFilter.ALL
        }
    }

    // 320ms debounced concurrent search (cancels stale requests cleanly without re-fetching on client mediaFilter taps)
    LaunchedEffect(
        server.id,
        query,
        serverScope,
        activeSearchParent,
        isActiveScopeCrypt,
        settings.enableEncryptedVaultIndex,
    ) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        isLoadingMore = false
        val gen = ++searchGeneration

        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            remoteResults = emptyList()
            vaultResults = emptyList()
            remoteTotal = 0L
            currentPage = 1
            remoteError = null
            isSearching = false
            return@LaunchedEffect
        }

        delay(SEARCH_DEBOUNCE_MS)
        isSearching = true
        remoteError = null
        currentPage = 1

        try {
            coroutineScope {
                val skipRemoteForCrypt = isActiveScopeCrypt ||
                    container.appState.cryptContext(server, activeSearchParent) != null
                val remoteDeferred: kotlinx.coroutines.Deferred<Result<SearchPageResponse>>? = if (skipRemoteForCrypt) {
                    null
                } else {
                    async(Dispatchers.IO) {
                        suspend fun fetchPage1(): SearchPageResponse {
                            val api = container.appState.api(server)
                            val pwd = container.appState.folderPassword(server.id, activeSearchParent)
                            return api.search(
                                parent = activeSearchParent,
                                keywords = trimmed,
                                scope = serverScope,
                                page = 1,
                                perPage = SEARCH_PAGE_SIZE,
                                password = pwd,
                            )
                        }
                        try {
                            val page = try {
                                fetchPage1()
                            } catch (e: OpenListApiError.Unauthorized) {
                                if (container.appState.reauthenticateIfNeeded(server)) {
                                    fetchPage1()
                                } else {
                                    throw e
                                }
                            }
                            Result.success(page)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                    }
                }
                val vaultDeferred = async(Dispatchers.IO) {
                    if (!settings.enableEncryptedVaultIndex) {
                        emptyList()
                    } else {
                        val profilesWithSecrets = container.appState.allEnabledCryptProfilesWithSecrets(server.id)
                        if (profilesWithSecrets.isEmpty()) {
                            emptyList()
                        } else {
                            val rawVault = container.vaultIndex.search(
                                serverId = server.id,
                                profilesWithSecrets = profilesWithSecrets,
                                query = trimmed,
                                subtreePrefix = if (activeSearchParent == "/") null else activeSearchParent,
                                filter = BrowserFilter.ALL,
                                limit = 200,
                            )
                            rawVault.filter { node ->
                                when (serverScope) {
                                    1 -> node.isDir
                                    2 -> !node.isDir
                                    else -> true
                                }
                            }
                        }
                    }
                }

                val remoteOutcome = remoteDeferred?.await()
                val vaultHits = vaultDeferred.await()

                if (gen != searchGeneration) return@coroutineScope

                vaultResults = vaultHits
                if (remoteOutcome == null) {
                    remoteResults = emptyList()
                    remoteTotal = 0L
                    remoteError = null
                } else {
                    remoteOutcome.onSuccess { pageResp ->
                        remoteResults = pageResp.safeContent
                        remoteTotal = pageResp.total
                    }.onFailure { err ->
                        remoteResults = emptyList()
                        remoteTotal = 0L
                        val rawMsg = err.message.orEmpty()
                        remoteError = if (
                            rawMsg.contains("index", ignoreCase = true) ||
                            rawMsg.contains("500") ||
                            rawMsg.contains("not enabled", ignoreCase = true)
                        ) {
                            "服务端搜索索引未开启或尚未构建"
                        } else {
                            rawMsg.takeIf { it.isNotBlank() } ?: "服务端搜索不可用"
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            if (gen == searchGeneration) {
                isSearching = false
            }
        }
    }

    // Merge vault results first (deduplicated by id) + remote results filtered by client media chips
    val mergedResults = remember(vaultResults, remoteResults, mediaFilter) {
        val seen = HashSet<String>()
        val list = ArrayList<SearchResultNode>(vaultResults.size + remoteResults.size)
        for (node in vaultResults) {
            if (matchesSearchMediaFilter(node, mediaFilter) && seen.add(node.id)) {
                list.add(node)
            }
        }
        for (node in remoteResults) {
            if (matchesSearchMediaFilter(node, mediaFilter) && seen.add(node.id)) {
                list.add(node)
            }
        }
        list
    }

    val hasMoreRemote = !isActiveScopeCrypt &&
        remoteResults.size < remoteTotal &&
        remoteResults.isNotEmpty() &&
        remoteError == null

    fun loadMoreRemote() {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || isLoadingMore || !hasMoreRemote) return
        val nextPage = currentPage + 1
        val capturedGen = searchGeneration
        val capturedScope = serverScope
        val capturedParent = activeSearchParent
        if (isActiveScopeCrypt || container.appState.cryptContext(server, capturedParent) != null) return
        loadMoreJob?.cancel()
        loadMoreJob = scope.launch {
            isLoadingMore = true
            try {
                suspend fun fetchNext(): SearchPageResponse {
                    val api = container.appState.api(server)
                    val pwd = container.appState.folderPassword(server.id, capturedParent)
                    return api.search(
                        parent = capturedParent,
                        keywords = trimmed,
                        scope = capturedScope,
                        page = nextPage,
                        perPage = SEARCH_PAGE_SIZE,
                        password = pwd,
                    )
                }
                val resp = try {
                    fetchNext()
                } catch (e: OpenListApiError.Unauthorized) {
                    if (container.appState.reauthenticateIfNeeded(server)) fetchNext() else throw e
                }
                if (capturedGen != searchGeneration) return@launch
                val existingIds = remoteResults.map { it.id }.toHashSet()
                val appended = resp.safeContent.filter { existingIds.add(it.id) }
                remoteResults = remoteResults + appended
                remoteTotal = resp.total
                currentPage = nextPage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (capturedGen == searchGeneration) {
                    snackbarHostState.showSnackbar("加载更多失败：${e.message ?: "未知错误"}")
                }
            } finally {
                if (capturedGen == searchGeneration) {
                    isLoadingMore = false
                }
            }
        }
    }

    fun copyDirectLink(node: SearchResultNode) {
        if (node.isDir) return
        scope.launch {
            if (container.appState.cryptContext(server, node.fullPath) != null) {
                snackbarHostState.showSnackbar("加密文件不支持外部直链复制")
                return@launch
            }
            val api = container.appState.api(server)
            val pwd = container.appState.folderPassword(server.id, node.parent)
            val url = runCatching {
                val info = api.getFile(node.fullPath, password = pwd)
                val raw = info.rawUrl.trim()
                if (raw.isNotEmpty()) {
                    PathUtils.resolveMediaUrl(raw, server.baseUrlString)
                } else {
                    PathUtils.directFileUrl(server.baseUrlString, node.fullPath, info.sign)
                }
            }.getOrNull() ?: PathUtils.directFileUrl(server.baseUrlString, node.fullPath, "")
            val sanitized = url.takeIf { it.isNotBlank() }?.let { PathUtils.sanitizedShareUrl(it) }
            if (!sanitized.isNullOrBlank()) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("OpenList直链", sanitized))
                snackbarHostState.showSnackbar("已复制文件直链")
            } else {
                snackbarHostState.showSnackbar("无法获取文件直链")
            }
        }
    }

    fun openNode(node: SearchResultNode) {
        val path = node.fullPath
        if (node.isDir) {
            onNavigateToFolder(path)
            return
        }
        val obj = node.toObject()
        val localFile = container.offlineManager.localFileFast(server.id, path)
        when {
            obj.isVideo -> {
                val preferred = settings.preferredPlayer
                val isCrypt = container.appState.cryptContext(server, path) != null
                if (localFile == null &&
                    !isCrypt &&
                    preferred != ExternalPlayerApp.SYSTEM &&
                    ExternalPlayerLauncher.isInstalled(context, preferred)
                ) {
                    scope.launch {
                        val api = container.appState.api(server)
                        val pwd = container.appState.folderPassword(server.id, node.parent)
                        val url = runCatching {
                            val info = api.getFile(path, password = pwd)
                            val raw = info.rawUrl.trim()
                            if (raw.isNotEmpty()) {
                                PathUtils.resolveMediaUrl(raw, server.baseUrlString)
                            } else {
                                PathUtils.resolveMediaUrl(
                                    PathUtils.directFileUrl(server.baseUrlString, path, info.sign),
                                    server.baseUrlString,
                                )
                            }
                        }.getOrElse {
                            PathUtils.resolveMediaUrl(
                                PathUtils.directFileUrl(server.baseUrlString, path, ""),
                                server.baseUrlString,
                            )
                        }
                        val launched = if (!url.isNullOrBlank()) {
                            ExternalPlayerLauncher.launch(context, preferred, url, obj.name).isSuccess
                        } else {
                            false
                        }
                        if (!launched) {
                            onOpenVideo(path, obj, listOf(path to obj), null)
                        }
                    }
                } else {
                    onOpenVideo(path, obj, listOf(path to obj), localFile)
                }
            }
            obj.isImage -> onOpenImages(listOf(path to obj), 0, localFile)
            obj.isAudio -> {
                scope.launch {
                    val api = container.appState.api(server)
                    val pwd = container.appState.folderPassword(server.id, node.parent)
                    val track = withContext(Dispatchers.IO) {
                        if (localFile != null && localFile.exists()) {
                            AudioTrackItem(
                                id = "${server.id}|$path",
                                serverId = server.id,
                                serverName = server.displayName,
                                path = path,
                                title = obj.name,
                                url = Uri.fromFile(localFile).toString(),
                                headers = emptyMap(),
                                isEncrypted = false,
                            )
                        } else {
                            val cryptCtx = container.appState.cryptContext(server, path)
                            if (cryptCtx != null) {
                                container.cryptProxyServer.registerSession(
                                    context = cryptCtx,
                                    virtualOrRemotePath = path,
                                    fileName = obj.name,
                                )?.let { reg ->
                                    AudioTrackItem(
                                        id = "${server.id}|$path",
                                        serverId = server.id,
                                        serverName = server.displayName,
                                        path = path,
                                        title = obj.name,
                                        url = reg.proxyUrl,
                                        headers = emptyMap(),
                                        isEncrypted = true,
                                    )
                                }
                            } else {
                                val resolvedUrl = runCatching {
                                    val info = api.getFile(path, password = pwd)
                                    val raw = info.rawUrl.trim()
                                    if (raw.isNotEmpty()) {
                                        PathUtils.resolveMediaUrl(raw, server.baseUrlString)
                                    } else {
                                        PathUtils.directFileUrl(server.baseUrlString, path, info.sign)
                                    }
                                }.getOrNull() ?: PathUtils.directFileUrl(server.baseUrlString, path, obj.sign)
                                resolvedUrl?.takeIf { it.isNotBlank() }?.let { url ->
                                    AudioTrackItem(
                                        id = "${server.id}|$path",
                                        serverId = server.id,
                                        serverName = server.displayName,
                                        path = path,
                                        title = obj.name,
                                        url = url,
                                        headers = api.authHeadersForUrl(url),
                                        isEncrypted = false,
                                    )
                                }
                            }
                        }
                    }
                    if (track != null) {
                        container.audioPlayerManager.playQueue(listOf(track), 0)
                    } else {
                        snackbarHostState.showSnackbar("无法播放该音频文件")
                    }
                }
            }
            else -> onOpenFilePreview(path, obj, localFile)
        }
    }

    val density = LocalDensity.current
    var headerHeightDp by remember { mutableStateOf(196.dp) }

    val searchControls: @Composable () -> Unit = {
        if (layoutInfo.isTabletOrWide) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GlobalSearchGlassCapsuleBar(
                    query = query,
                    onQueryChange = { query = it },
                    isSearching = isSearching,
                    modifier = Modifier.weight(1f),
                )
                IosSegmentedControl(
                    items = listOf("全部", "文件夹", "文件"),
                    selectedIndex = serverScope,
                    onSelect = { selectServerScope(it) },
                    modifier = Modifier.widthIn(max = 260.dp),
                )
            }
        } else {
            GlobalSearchGlassCapsuleBar(
                query = query,
                onQueryChange = { query = it },
                isSearching = isSearching,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
            IosSegmentedControl(
                items = listOf("全部", "文件夹", "文件"),
                selectedIndex = serverScope,
                onSelect = { selectServerScope(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp),
            )
        }

        // Subtree scope floating Liquid Glass pill when opened from a specific directory
        if (hasSubtreeOption && normalizedInitialScope != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 14.dp,
                        vertical = 4.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassPill(
                    tint = if (restrictToSubtree) colors.accent else null,
                    chromaticAberration = restrictToSubtree,
                    onClick = { restrictToSubtree = !restrictToSubtree },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = if (restrictToSubtree) colors.accent else colors.secondaryLabel,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = if (restrictToSubtree) {
                            "当前目录：${PathUtils.lastPathComponent(normalizedInitialScope)}"
                        } else {
                            "范围：全站搜索"
                        },
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (restrictToSubtree) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (restrictToSubtree) colors.accent else colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Floating Liquid Glass category filter pills
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(
                horizontal = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 14.dp,
                vertical = 6.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(BrowserFilter.entries) { filter ->
                val selected = mediaFilter == filter
                GlassPill(
                    tint = if (selected) colors.accent else null,
                    chromaticAberration = selected,
                    onClick = { selectMediaFilter(filter) },
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = searchFilterIcon(filter),
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (selected) colors.accent else colors.label,
                    )
                }
            }
        }

        if (isActiveScopeCrypt) {
            Box(
                modifier = Modifier.padding(
                    horizontal = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 14.dp,
                    vertical = 3.dp,
                ),
            ) {
                GlassPill(
                    tint = colors.accent,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "加密盘隐私保护：当前目录仅检索本地加密索引，不会向服务器发送明文搜索词。",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else if (hasEnabledCryptProfiles) {
            Box(
                modifier = Modifier.padding(
                    horizontal = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 14.dp,
                    vertical = 3.dp,
                ),
            ) {
                GlassPill(
                    tint = colors.warning,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = colors.warning,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "隐私提示：全局搜索仅向服务器查询非加密目录；加密盘内容仅在本地索引中检索，不上传加密路径。",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warning,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (!isActiveScopeCrypt && remoteError != null && query.isNotBlank()) {
            Box(
                modifier = Modifier.padding(
                    horizontal = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 14.dp,
                    vertical = 3.dp,
                ),
            ) {
                GlassPill(
                    tint = colors.warning,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = "服务端搜索提示：$remoteError（已同时检索本地加密索引）",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warning,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            AmbientGlassBackground()

            // Results list scrolling underneath floating Liquid Glass header
            when {
                query.trim().isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                top = headerHeightDp,
                                bottom = effectiveBottomPadding,
                                start = 24.dp,
                                end = 24.dp,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val emptyQueryContent: @Composable () -> Unit = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 26.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(colors.accent.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "输入关键词开始搜索",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.label,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "同时检索 OpenList 全站索引与本地 Rclone Crypt 加密目录索引",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.secondaryLabel,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        if (layoutInfo.isTabletOrWide) {
                            SpecularCard(
                                modifier = Modifier
                                    .widthIn(max = 420.dp)
                                    .fillMaxWidth(),
                                cornerRadius = 20.dp,
                            ) {
                                emptyQueryContent()
                            }
                        } else {
                            GlassCard(
                                modifier = Modifier
                                    .widthIn(max = 420.dp)
                                    .fillMaxWidth(),
                                cornerRadius = 22.dp,
                            ) {
                                emptyQueryContent()
                            }
                        }
                    }
                }
                mergedResults.isEmpty() && !isSearching -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                top = headerHeightDp,
                                bottom = effectiveBottomPadding,
                                start = 24.dp,
                                end = 24.dp,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val noResultsContent: @Composable () -> Unit = {
                            Column(
                                modifier = Modifier.padding(horizontal = 26.dp, vertical = 22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "未找到匹配的文件或文件夹",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.secondaryLabel,
                                )
                                if (hasMoreRemote) {
                                    TextButton(onClick = { loadMoreRemote() }) {
                                        Text("加载更多结果以继续筛选", color = colors.accent)
                                    }
                                } else if (mediaFilter != BrowserFilter.ALL) {
                                    TextButton(onClick = { mediaFilter = BrowserFilter.ALL }) {
                                        Text("显示全部类型", color = colors.accent)
                                    }
                                }
                            }
                        }
                        if (layoutInfo.isTabletOrWide) {
                            SpecularCard(cornerRadius = 20.dp) {
                                noResultsContent()
                            }
                        } else {
                            GlassCard(cornerRadius = 20.dp) {
                                noResultsContent()
                            }
                        }
                    }
                }
                else -> {
                    val vaultCount = remember(mergedResults) { mergedResults.count { it.isFromVaultIndex } }

                    if (layoutInfo.isTabletOrWide) {
                        ReadableContentContainer(
                            maxWidth = 920.dp,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = layoutInfo.contentHorizontalPadding,
                                    end = layoutInfo.contentHorizontalPadding,
                                    top = headerHeightDp + 6.dp,
                                    bottom = effectiveBottomPadding,
                                ),
                            ) {
                                item(key = "search_count") {
                                    SearchResultCountBanner(
                                        totalResults = mergedResults.size,
                                        vaultCount = vaultCount,
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                }

                                if (mergedResults.size <= 150) {
                                    item(key = "pad_grouped_results_card") {
                                        SpecularCard(
                                            cornerRadius = 20.dp,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            mergedResults.forEachIndexed { idx, node ->
                                                val isOffline = node.fullPath in offlinePathSet
                                                val isFav = FavoriteItem.makeId(server.id, node.isDir, node.fullPath) in favoriteKeySet
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .combinedClickable(
                                                            onClick = { openNode(node) },
                                                            onLongClick = { actionTarget = node },
                                                        ),
                                                ) {
                                                    SearchResultRowContent(
                                                        container = container,
                                                        server = server,
                                                        node = node,
                                                        isFavorite = isFav,
                                                        isOffline = isOffline,
                                                    )
                                                }
                                                if (idx < mergedResults.lastIndex) {
                                                    IosHairlineDivider(startIndent = 70.dp)
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    itemsIndexed(items = mergedResults, key = { _, it -> it.id }) { idx, node ->
                                        val isOffline = node.fullPath in offlinePathSet
                                        val isFav = FavoriteItem.makeId(server.id, node.isDir, node.fullPath) in favoriteKeySet
                                        SearchResultGroupedRow(
                                            container = container,
                                            server = server,
                                            node = node,
                                            isFavorite = isFav,
                                            isOffline = isOffline,
                                            isFirst = idx == 0,
                                            isLast = idx == mergedResults.lastIndex,
                                            onClick = { openNode(node) },
                                            onLongClick = { actionTarget = node },
                                        )
                                    }
                                }

                                if (hasMoreRemote) {
                                    item(key = "load_more") {
                                        SearchLoadMoreFooter(
                                            isLoadingMore = isLoadingMore,
                                            shownCount = remoteResults.size,
                                            totalCount = remoteTotal,
                                            onLoadMore = { loadMoreRemote() },
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 14.dp,
                                end = 14.dp,
                                top = headerHeightDp + 6.dp,
                                bottom = effectiveBottomPadding,
                            ),
                        ) {
                            item(key = "search_count") {
                                SearchResultCountBanner(
                                    totalResults = mergedResults.size,
                                    vaultCount = vaultCount,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                            }

                            itemsIndexed(items = mergedResults, key = { _, it -> it.id }) { idx, node ->
                                val isOffline = node.fullPath in offlinePathSet
                                val isFav = FavoriteItem.makeId(server.id, node.isDir, node.fullPath) in favoriteKeySet
                                SearchResultGroupedRow(
                                    container = container,
                                    server = server,
                                    node = node,
                                    isFavorite = isFav,
                                    isOffline = isOffline,
                                    isFirst = idx == 0,
                                    isLast = idx == mergedResults.lastIndex,
                                    onClick = { openNode(node) },
                                    onLongClick = { actionTarget = node },
                                )
                            }

                            if (hasMoreRemote) {
                                item(key = "load_more") {
                                    SearchLoadMoreFooter(
                                        isLoadingMore = isLoadingMore,
                                        shownCount = remoteResults.size,
                                        totalCount = remoteTotal,
                                        onLoadMore = { loadMoreRemote() },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        overlay = {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { size ->
                        headerHeightDp = with(density) { size.height.toDp() }
                    },
            ) {
                if (layoutInfo.isTabletOrWide) {
                    val sidebarState = LocalPadSidebarState.current
                    val searchSubtitle = when {
                        query.trim().isNotEmpty() && isSearching -> "正在检索 ${server.displayName}…"
                        query.trim().isNotEmpty() -> "共 ${mergedResults.size} 条匹配结果 · ${server.displayName}"
                        hasSubtreeOption && restrictToSubtree && normalizedInitialScope != null ->
                            "当前目录：${PathUtils.lastPathComponent(normalizedInitialScope)} · ${server.displayName}"
                        else -> "全站与加密索引 · ${server.displayName}"
                    }
                    PadFloatingToolbar(
                        title = "搜索",
                        subtitle = searchSubtitle,
                        horizontalPadding = layoutInfo.contentHorizontalPadding,
                        leading = if (showBackButton && onBack != null) {
                            {
                                if (sidebarState.hasPersistentSidebar && !sidebarState.isSidebarExpanded) {
                                    PadSidebarToggleButton()
                                }
                                GlassCircle(
                                    size = 36.dp,
                                    clear = true,
                                    onClick = onBack,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowBackIosNew,
                                        contentDescription = "返回",
                                        tint = colors.accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        trailing = {
                            GlassPill(
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = server.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.secondaryLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                    )

                    ReadableContentContainer(maxWidth = 920.dp) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            searchControls()
                        }
                    }
                } else {
                    GlassTopBar(
                        title = "搜索",
                        centerTitle = showBackButton && onBack != null,
                        leading = if (showBackButton && onBack != null) {
                            {
                                GlassCircle(
                                    size = 38.dp,
                                    onClick = onBack,
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "返回",
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        trailing = {
                            GlassPill(
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = server.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.secondaryLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                    )

                    searchControls()
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = effectiveBottomPadding),
            )
        },
    )

    // Long-press action sheet for search result
    actionTarget?.let { node ->
        val obj = node.toObject()
        val isFav = FavoriteItem.makeId(server.id, node.isDir, node.fullPath) in favoriteKeySet
        val isOffline = node.fullPath in offlinePathSet
        val offlineId = OfflineFileRecord.makeId(server.id, node.fullPath)
        val isDownloading = offlineId in activeDownloadIdSet
        val isCrypt = container.appState.cryptContext(server, node.fullPath) != null

        ModalBottomSheet(
            onDismissRequest = { actionTarget = null },
            containerColor = colors.glassCapsuleSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 28.dp),
            ) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
                IosHairlineDivider(startIndent = 16.dp)

                SearchActionRow(
                    icon = Icons.Rounded.PlayArrow,
                    tint = colors.accent,
                    label = if (node.isDir) "进入目录" else "打开",
                    onClick = {
                        actionTarget = null
                        openNode(node)
                    },
                )
                SearchActionRow(
                    icon = Icons.Rounded.FolderOpen,
                    tint = colors.teal,
                    label = "定位所在目录",
                    onClick = {
                        actionTarget = null
                        onNavigateToFolder(node.parent)
                    },
                )
                if (!node.isDir && !isCrypt) {
                    SearchActionRow(
                        icon = Icons.Rounded.ContentCopy,
                        tint = colors.accent,
                        label = "复制直链",
                        onClick = {
                            actionTarget = null
                            copyDirectLink(node)
                        },
                    )
                }
                if (!node.isDir) {
                    SearchActionRow(
                        icon = if (isOffline) Icons.Rounded.CloudDone else Icons.Rounded.Download,
                        tint = if (isOffline) colors.success else colors.accent,
                        label = when {
                            isOffline -> "已离线下载"
                            isDownloading -> "正在离线下载..."
                            else -> "下载到本地离线"
                        },
                        enabled = !isOffline && !isDownloading,
                        onClick = {
                            actionTarget = null
                            val cryptCtx = container.appState.cryptContext(server, node.fullPath)
                            if (cryptCtx != null) {
                                container.offlineManager.enqueueCryptDirect(cryptCtx, node.fullPath, obj)
                            } else {
                                val pwd = container.appState.folderPassword(server.id, node.parent)
                                container.offlineManager.enqueue(server, node.fullPath, obj, folderPassword = pwd)
                            }
                            scope.launch {
                                snackbarHostState.showSnackbar("已加入离线下载：${node.name}")
                            }
                        },
                    )
                }
                SearchActionRow(
                    icon = if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    tint = colors.warning,
                    label = if (isFav) "取消收藏" else "加入收藏",
                    onClick = {
                        actionTarget = null
                        scope.launch {
                            val nowFav = container.appState.toggleFavorite(server, node.fullPath, obj)
                            snackbarHostState.showSnackbar(if (nowFav) "已收藏" else "已取消收藏")
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun GlobalSearchGlassCapsuleBar(
    query: String,
    onQueryChange: (String) -> Unit,
    isSearching: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = modifier
            .liquidGlass(
                shape = CircleShape,
                elevated = true,
                chromaticAberration = true,
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.label, fontSize = 15.sp),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                if (query.isEmpty()) {
                    Text(
                        text = "搜索全站文件与加密索引...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.tertiaryLabel,
                    )
                }
                inner()
            },
        )
        if (isSearching) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = colors.accent,
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        if (query.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(colors.secondaryLabel.copy(alpha = 0.22f))
                    .clickable { onQueryChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "清除",
                    tint = colors.label,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

@Composable
private fun SearchResultCountBanner(
    totalResults: Int,
    vaultCount: Int,
) {
    val colors = LocalOpenListColors.current
    val summary = if (vaultCount > 0) {
        "共 $totalResults 条结果（含 $vaultCount 条加密索引）"
    } else {
        "共 $totalResults 条结果"
    }
    Text(
        text = summary,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
        color = colors.secondaryLabel,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchResultGroupedRow(
    container: AppContainer,
    server: ServerConfig,
    node: SearchResultNode,
    isFavorite: Boolean,
    isOffline: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val cornerRadius = if (layoutInfo.isTabletOrWide) 20.dp else 18.dp
    val shape = RoundedCornerShape(
        topStart = if (isFirst) cornerRadius else 0.dp,
        topEnd = if (isFirst) cornerRadius else 0.dp,
        bottomStart = if (isLast) cornerRadius else 0.dp,
        bottomEnd = if (isLast) cornerRadius else 0.dp,
    )
    val rimBrush = rememberGlassRimBrush(colors)
    val rowSurfaceColor = if (layoutInfo.isTabletOrWide) {
        if (colors.isDark) Color(0xB31C1E26) else Color.White.copy(alpha = 0.78f)
    } else {
        colors.glassSurface
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(rowSurfaceColor)
            .then(
                if (layoutInfo.isTabletOrWide) {
                    Modifier
                } else {
                    Modifier.border(0.6.dp, rimBrush, shape)
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        SearchResultRowContent(
            container = container,
            server = server,
            node = node,
            isFavorite = isFavorite,
            isOffline = isOffline,
        )
        if (!isLast) {
            IosHairlineDivider(startIndent = if (layoutInfo.isTabletOrWide) 70.dp else 74.dp)
        }
    }
}

@Composable
private fun SearchResultRowContent(
    container: AppContainer,
    server: ServerConfig,
    node: SearchResultNode,
    isFavorite: Boolean,
    isOffline: Boolean,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val obj = remember(node) { node.toObject() }
    val badgeSize = if (layoutInfo.isTabletOrWide) 38.dp else 48.dp
    val badgeCorner = if (layoutInfo.isTabletOrWide) 10.dp else 11.dp
    val rowHorizPad = if (layoutInfo.isTabletOrWide) 16.dp else 12.dp
    val rowSpacing = if (layoutInfo.isTabletOrWide) 16.dp else 12.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = rowHorizPad, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(rowSpacing),
    ) {
        if (node.isDir) {
            FileFormatIconBadge(obj = obj, size = badgeSize)
        } else {
            FileThumbnailCard(
                container = container,
                server = server,
                path = node.fullPath,
                obj = obj,
                cornerRadius = badgeCorner,
                showBadges = false,
                isCompactTile = true,
                modifier = Modifier.size(badgeSize),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 15.sp,
                    ),
                    color = colors.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (node.isFromVaultIndex) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.success.copy(alpha = 0.16f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = colors.success,
                            modifier = Modifier.size(10.dp),
                        )
                        Text(
                            text = "加密索引",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = colors.success,
                        )
                    }
                }
            }
            Text(
                text = node.parent,
                style = MaterialTheme.typography.labelSmall,
                color = colors.secondaryLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!node.isDir && node.size > 0L) {
                Text(
                    text = Formatters.formatBytes(node.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.tertiaryLabel,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isFavorite) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = "已收藏",
                    tint = colors.warning,
                    modifier = Modifier.size(16.dp),
                )
            }
            if (isOffline) {
                Icon(
                    imageVector = Icons.Rounded.CloudDone,
                    contentDescription = "已离线",
                    tint = colors.success,
                    modifier = Modifier.size(16.dp),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.tertiaryLabel,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SearchLoadMoreFooter(
    isLoadingMore: Boolean,
    shownCount: Int,
    totalCount: Long,
    onLoadMore: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (isLoadingMore) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = colors.accent,
            )
        } else {
            TextButton(onClick = onLoadMore) {
                Text(
                    text = "加载更多（已显示 $shownCount/$totalCount）",
                    color = colors.accent,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun SearchActionRow(
    icon: ImageVector,
    tint: Color,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) tint else colors.tertiaryLabel,
            modifier = Modifier.size(21.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) colors.label else colors.tertiaryLabel,
        )
    }
}
