package com.openlist.android.ui.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.BrowserFilter
import com.openlist.android.core.model.BrowserLayoutMode
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.ExternalPlayerApp
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.model.SortField
import com.openlist.android.core.model.WatchHistoryItem
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.service.AppContainer
import com.openlist.android.service.AudioTrackItem
import com.openlist.android.service.ExternalPlayerLauncher
import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.FloatingGlassCapsule
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Longest-prefix matcher for raw encrypted remote directories configured in [CryptProfile.remotePath].
 * Shared with [DirectoryPickerDialog] inside `com.openlist.android.ui.browser`.
 */
internal fun findMatchingCryptRemoteProfile(
    profiles: List<CryptProfile>,
    serverId: String,
    path: String,
): CryptProfile? {
    val normalized = PathUtils.normalizePath(path)
    var best: CryptProfile? = null
    var bestLen = -1
    for (profile in profiles) {
        if (!profile.isEnabled || profile.serverId != serverId) continue
        if (profile.remoteRelativePath(normalized) != null) {
            val len = profile.normalizedRemotePath().length
            if (len > bestLen) {
                best = profile
                bestLen = len
            }
        }
    }
    return best
}

private data class BreadcrumbItem(
    val path: String,
    val label: String,
)

private data class SiblingCoverPairing(
    val videoToCoverPath: Map<String, String>,
    val pairedCoverWireNames: Set<String>,
)

private fun computeSiblingCoverPairing(
    currentPath: String,
    objects: List<OpenListObject>,
    enabled: Boolean,
): SiblingCoverPairing {
    if (!enabled || objects.isEmpty()) {
        return SiblingCoverPairing(emptyMap(), emptySet())
    }
    val priority = PathUtils.siblingCoverPriority
    val imagesByStem = HashMap<String, Pair<Int, OpenListObject>>()
    for (obj in objects) {
        if (obj.isFolder || !obj.isImage) continue
        val ext = obj.extension.lowercase(Locale.ROOT)
        val rank = priority.indexOf(ext)
        if (rank < 0) continue
        val stem = PathUtils.fileStem(obj.name).lowercase(Locale.ROOT)
        if (stem.isEmpty()) continue
        val existing = imagesByStem[stem]
        if (existing == null || rank < existing.first) {
            imagesByStem[stem] = rank to obj
        }
    }
    if (imagesByStem.isEmpty()) {
        return SiblingCoverPairing(emptyMap(), emptySet())
    }
    val videoToCover = HashMap<String, String>()
    val pairedWireNames = HashSet<String>()
    for (obj in objects) {
        if (obj.isFolder || !obj.isVideo) continue
        val stem = PathUtils.fileStem(obj.name).lowercase(Locale.ROOT)
        val matched = imagesByStem[stem]?.second ?: continue
        val coverPath = PathUtils.join(currentPath, matched.wireName)
        videoToCover[obj.id] = coverPath
        pairedWireNames.add(matched.wireName)
    }
    return SiblingCoverPairing(videoToCover, pairedWireNames)
}

private fun matchesBrowserFilter(obj: OpenListObject, filter: BrowserFilter): Boolean = when (filter) {
    BrowserFilter.ALL -> true
    BrowserFilter.VIDEO -> obj.isVideo
    BrowserFilter.IMAGE -> obj.isImage
    BrowserFilter.AUDIO -> obj.isAudio
    BrowserFilter.DOCUMENT -> obj.isDocumentLike
    BrowserFilter.ARCHIVE -> obj.isArchive
    BrowserFilter.FOLDER -> obj.isFolder
}

private fun sortObjects(
    items: List<OpenListObject>,
    field: SortField,
    ascending: Boolean,
): List<OpenListObject> {
    val comparator = Comparator<OpenListObject> { a, b ->
        if (a.isFolder != b.isFolder) {
            return@Comparator if (a.isFolder) -1 else 1
        }
        val primary = when (field) {
            SortField.NAME -> a.name.compareTo(b.name, ignoreCase = true)
            SortField.MODIFIED -> a.modifiedEpochMs.compareTo(b.modifiedEpochMs)
            SortField.SIZE -> a.size.compareTo(b.size)
        }
        val directed = if (ascending) primary else -primary
        if (directed != 0) directed else a.name.compareTo(b.name, ignoreCase = true)
    }
    return items.sortedWith(comparator)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BrowserScreen(
    container: AppContainer,
    server: ServerConfig,
    externalNavigatePath: String? = null,
    onConsumeExternalNavigate: () -> Unit = {},
    bottomContentPadding: Dp = 96.dp,
    onOpenVideo: (path: String, obj: OpenListObject, playlist: List<Pair<String, OpenListObject>>, localFile: File?) -> Unit,
    onOpenImages: (images: List<Pair<String, OpenListObject>>, initialIndex: Int, localFile: File?) -> Unit,
    onOpenFilePreview: (path: String, obj: OpenListObject, localFile: File?) -> Unit,
    onOpenSearch: (initialPath: String) -> Unit,
    onOpenMediaLibrary: () -> Unit,
    onOpenServerSetup: (ServerConfig?) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by container.appState.settings.collectAsState()
    val servers by container.appState.servers.collectAsState()
    val history by container.appState.history.collectAsState()
    val favorites by container.appState.favorites.collectAsState()
    val cryptProfiles by container.appState.cryptProfiles.collectAsState()
    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeDownloads by container.offlineManager.activeTasks.collectAsState()

    val rootPath = remember(server.rootPath) { PathUtils.normalizePath(server.rootPath) }
    var currentPath by remember(server.id, rootPath) { mutableStateOf(rootPath) }
    var rawObjects by remember(server.id) { mutableStateOf<List<OpenListObject>>(emptyList()) }
    var headerText by remember(server.id) { mutableStateOf("") }
    var readmeText by remember(server.id) { mutableStateOf("") }
    var canWrite by remember(server.id) { mutableStateOf(false) }

    var isLoading by remember { mutableStateOf(false) }
    var isRefreshing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var forceServerRefresh by remember { mutableStateOf(false) }
    var thumbRefreshNonce by remember { mutableIntStateOf(0) }

    // Inline filter & chips
    var showInlineFilter by remember { mutableStateOf(false) }
    var filterQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(BrowserFilter.ALL) }

    // Header & README collapsible states
    var headerExpanded by remember { mutableStateOf(true) }
    var readmeExpanded by remember { mutableStateOf(false) }

    // Menus & dialogs
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showServerSwitcherDialog by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    var passwordPromptPath by remember { mutableStateOf<String?>(null) }
    var passwordPromptMessage by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }

    var contextMenuTarget by remember { mutableStateOf<OpenListObject?>(null) }
    var showExternalPlayerSheet by remember { mutableStateOf<Pair<String, OpenListObject>?>(null) }
    var renameTarget by remember { mutableStateOf<OpenListObject?>(null) }
    var renameInput by remember { mutableStateOf("") }

    var deleteTargets by remember { mutableStateOf<List<OpenListObject>>(emptyList()) }
    var alsoDeleteSiblingCover by remember { mutableStateOf(true) }

    var moveTargets by remember { mutableStateOf<List<OpenListObject>>(emptyList()) }

    // Multi-select batch mode
    var isSelecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Upload progress banner
    var uploadStatusText by remember { mutableStateOf<String?>(null) }
    var uploadProgress by remember { mutableFloatStateOf(0f) }

    // External path navigation (from Favorites or Global Search)
    LaunchedEffect(externalNavigatePath) {
        val target = externalNavigatePath?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        currentPath = PathUtils.normalizePath(target)
        filterQuery = ""
        selectedFilter = BrowserFilter.ALL
        isSelecting = false
        selectedIds = emptySet()
        onConsumeExternalNavigate()
    }

    // Determine Crypt context & raw remote profile for currentPath
    val activeCryptContext = remember(cryptProfiles, server.id, currentPath) {
        container.appState.cryptContext(server, currentPath)
    }
    val activeRemoteCryptProfile = remember(cryptProfiles, server.id, currentPath) {
        findMatchingCryptRemoteProfile(cryptProfiles, server.id, currentPath)
    }
    val isCryptDir = activeCryptContext != null

    // Track encrypted content active token for AppLock / recents privacy shield
    val privacyToken = remember { "browser-${UUID.randomUUID()}" }
    DisposableEffect(server.id, currentPath, isCryptDir) {
        container.appLockManager.setEncryptedContentActive(isCryptDir, privacyToken)
        onDispose {
            container.appLockManager.setEncryptedContentActive(false, privacyToken)
        }
    }

    val canGoUp = currentPath != rootPath && currentPath != "/"

    fun navigateUp() {
        if (!canGoUp) return
        val parent = PathUtils.parentPath(currentPath)
        currentPath = if (rootPath != "/" && !parent.startsWith(rootPath)) rootPath else parent
        filterQuery = ""
        isSelecting = false
        selectedIds = emptySet()
    }

    BackHandler(enabled = isSelecting || canGoUp) {
        if (isSelecting) {
            isSelecting = false
            selectedIds = emptySet()
        } else {
            navigateUp()
        }
    }

    // Breadcrumbs with decrypted Crypt folder labels
    val breadcrumbs = remember(currentPath, rootPath, activeCryptContext, activeRemoteCryptProfile) {
        val engine = if (activeRemoteCryptProfile != null) {
            val pwd = container.appState.cryptPassword(activeRemoteCryptProfile.id)
            val salt = container.appState.cryptSalt(activeRemoteCryptProfile.id)
            if (pwd.isNotEmpty()) RcloneCryptEngine.engine(activeRemoteCryptProfile, pwd, salt) else null
        } else {
            null
        }

        val list = ArrayList<BreadcrumbItem>()
        list.add(BreadcrumbItem(rootPath, if (rootPath == "/") server.displayName else PathUtils.lastPathComponent(rootPath)))
        if (currentPath != rootPath) {
            val relative = if (rootPath == "/") {
                currentPath.removePrefix("/")
            } else if (currentPath.startsWith("$rootPath/")) {
                currentPath.removePrefix("$rootPath/")
            } else {
                currentPath.removePrefix("/")
            }
            var acc = if (rootPath == "/" || currentPath.startsWith("$rootPath/")) rootPath else "/"
            for (seg in relative.split('/').filter { it.isNotEmpty() }) {
                acc = PathUtils.join(acc, seg)
                val label = engine?.decryptedLastComponent(acc) ?: seg
                list.add(BreadcrumbItem(acc, label))
            }
        }
        list
    }

    val currentFolderTitle = breadcrumbs.lastOrNull()?.label ?: server.displayName

    // Directory fetch with 401 auto-reauth, PasswordRequired handling, Crypt name decryption, and VaultIndex update
    LaunchedEffect(server.id, currentPath, reloadNonce) {
        val doRefresh = forceServerRefresh
        forceServerRefresh = false
        if (rawObjects.isEmpty() || !doRefresh) {
            isLoading = true
        } else {
            isRefreshing = true
        }
        errorMessage = null

        suspend fun fetchOnce(): com.openlist.android.core.model.FsListResponse {
            val api = container.appState.api(server)
            val pwd = container.appState.folderPassword(server.id, currentPath)
            return api.listDirectory(path = currentPath, password = pwd, refresh = doRefresh)
        }

        try {
            val response = try {
                fetchOnce()
            } catch (e: OpenListApiError.Unauthorized) {
                val reauthed = container.appState.reauthenticateIfNeeded(server)
                if (reauthed) fetchOnce() else throw e
            }

            val remoteProfile = findMatchingCryptRemoteProfile(
                container.appState.cryptProfiles.value,
                server.id,
                currentPath,
            )
            val engine = remoteProfile?.let { p ->
                val pwd = container.appState.cryptPassword(p.id)
                val salt = container.appState.cryptSalt(p.id)
                if (pwd.isNotEmpty()) RcloneCryptEngine.engine(p, pwd, salt) else null
            }

            val mapped = if (engine != null) {
                response.safeContent.map { obj ->
                    val decrypted = engine.decryptedObjectName(obj.wireName, obj.isDir)
                    if (decrypted != obj.wireName) obj.withDecryptedName(decrypted) else obj
                }
            } else {
                response.safeContent
            }

            rawObjects = mapped
            headerText = response.header.trim()
            readmeText = response.readme.trim()
            canWrite = response.write

            // Index decrypted entries into EncryptedVaultIndex when browsing inside a Crypt profile
            val ctx = container.appState.cryptContext(server, currentPath)
            if (ctx != null && container.appState.settings.value.enableEncryptedVaultIndex) {
                withContext(Dispatchers.IO) {
                    container.vaultIndex.indexDirectory(
                        serverId = server.id,
                        profileId = ctx.profile.id,
                        password = ctx.password,
                        salt = ctx.salt,
                        directoryPath = currentPath,
                        objects = mapped,
                    )
                }
            }
        } catch (e: OpenListApiError.PasswordRequired) {
            passwordPromptPath = e.path.ifBlank { currentPath }
            passwordPromptMessage = e.message ?: "该目录需要访问密码"
            errorMessage = e.message ?: "需要访问密码"
        } catch (e: Exception) {
            errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "加载目录失败"
        } finally {
            isLoading = false
            isRefreshing = false
        }
    }

    // Sibling cover pairing & filtering/sorting
    val coverPairing = remember(currentPath, rawObjects, settings.pairSiblingVideoCovers) {
        computeSiblingCoverPairing(currentPath, rawObjects, settings.pairSiblingVideoCovers)
    }

    val filterCounts = remember(rawObjects, coverPairing, settings.pairSiblingVideoCovers) {
        val visibleBase = rawObjects.filter { obj ->
            !settings.pairSiblingVideoCovers || obj.wireName !in coverPairing.pairedCoverWireNames
        }
        BrowserFilter.entries.associateWith { filter ->
            val source = if (filter == BrowserFilter.IMAGE) rawObjects else visibleBase
            source.count { matchesBrowserFilter(it, filter) }
        }
    }

    val displayedObjects = remember(
        rawObjects,
        coverPairing,
        settings.pairSiblingVideoCovers,
        settings.sortField,
        settings.sortAscending,
        selectedFilter,
        filterQuery,
    ) {
        val trimmed = filterQuery.trim().lowercase(Locale.ROOT)
        val filtered = rawObjects.filter { obj ->
            if (selectedFilter != BrowserFilter.IMAGE &&
                settings.pairSiblingVideoCovers &&
                obj.wireName in coverPairing.pairedCoverWireNames
            ) {
                return@filter false
            }
            if (!matchesBrowserFilter(obj, selectedFilter)) return@filter false
            if (trimmed.isNotEmpty() && !obj.name.lowercase(Locale.ROOT).contains(trimmed)) {
                return@filter false
            }
            true
        }
        sortObjects(filtered, settings.sortField, settings.sortAscending)
    }

    val historyMap = remember(history, server.id) {
        history.filter { it.serverId == server.id }.associateBy { it.path }
    }
    val favoriteKeySet = remember(favorites, server.id) {
        favorites.filter { it.serverId == server.id }.map { it.id }.toSet()
    }
    val offlinePathSet = remember(offlineRecords, server.id) {
        offlineRecords.filter { it.serverId == server.id }.map { it.path }.toSet()
    }
    val activeDownloadIdSet = remember(activeDownloads) {
        activeDownloads.map { it.id }.toSet()
    }

    val isCurrentDirFavorite = remember(favoriteKeySet, server.id, currentPath) {
        com.openlist.android.core.model.FavoriteItem.makeId(server.id, true, currentPath) in favoriteKeySet
    }

    // Upload media picker
    val mediaUploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(10),
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val api = container.appState.api(server)
            var successCount = 0
            var failCount = 0
            for ((idx, uri) in uris.withIndex()) {
                val displayName = resolveUriDisplayName(context, uri)
                    ?: "upload_${System.currentTimeMillis()}_${idx + 1}.bin"
                uploadStatusText = "正在上传 (${idx + 1}/${uris.size})：$displayName"
                uploadProgress = 0f
                val remotePath = PathUtils.join(currentPath, displayName)
                val tempFile = File(context.cacheDir, "upload_${UUID.randomUUID()}_$displayName")
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(tempFile).use { output ->
                                input.copyTo(output)
                            }
                        } ?: error("无法读取所选媒体文件")
                    }
                    api.uploadFile(
                        remotePath = remotePath,
                        file = tempFile,
                        overwrite = true,
                        onProgress = { uploaded, total ->
                            if (total > 0L) {
                                uploadProgress = (uploaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            }
                        },
                    )
                    successCount++
                } catch (e: Exception) {
                    failCount++
                } finally {
                    withContext(Dispatchers.IO) { runCatching { tempFile.delete() } }
                }
            }
            uploadStatusText = null
            uploadProgress = 0f
            forceServerRefresh = true
            reloadNonce++
            val msg = if (failCount == 0) {
                "已上传 $successCount 个文件"
            } else {
                "上传完成：成功 $successCount 个，失败 $failCount 个"
            }
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Audio queue builder: [idx-20..idx+20]
    fun openAudioFile(tappedObj: OpenListObject) {
        val audioList = displayedObjects.filter { it.isAudio }
        val tappedIndex = audioList.indexOfFirst { it.id == tappedObj.id }
        if (tappedIndex < 0) return
        val start = maxOf(0, tappedIndex - 20)
        val endInclusive = minOf(audioList.lastIndex, tappedIndex + 20)
        val slice = audioList.subList(start, endInclusive + 1)
        val relativeStart = tappedIndex - start

        scope.launch {
            val api = container.appState.api(server)
            val tracks = withContext(Dispatchers.IO) {
                slice.mapNotNull { audioObj ->
                    val fullPath = PathUtils.join(currentPath, audioObj.wireName)
                    val localFile = container.offlineManager.localFileFast(server.id, fullPath)
                    if (localFile != null && localFile.exists()) {
                        AudioTrackItem(
                            id = "${server.id}|$fullPath",
                            serverId = server.id,
                            serverName = server.displayName,
                            path = fullPath,
                            title = audioObj.name,
                            url = Uri.fromFile(localFile).toString(),
                            headers = emptyMap(),
                            isEncrypted = false,
                        )
                    } else {
                        val cryptCtx = container.appState.cryptContext(server, fullPath)
                        if (cryptCtx != null) {
                            val registered = container.cryptProxyServer.registerSession(
                                context = cryptCtx,
                                virtualOrRemotePath = fullPath,
                                fileName = audioObj.name,
                            )
                            registered?.let { reg ->
                                AudioTrackItem(
                                    id = "${server.id}|$fullPath",
                                    serverId = server.id,
                                    serverName = server.displayName,
                                    path = fullPath,
                                    title = audioObj.name,
                                    url = reg.proxyUrl,
                                    headers = emptyMap(),
                                    isEncrypted = true,
                                )
                            }
                        } else {
                            val directUrl = PathUtils.directFileUrl(
                                serverBase = server.normalizedBaseUrl ?: server.baseUrlString,
                                path = fullPath,
                                sign = audioObj.sign,
                            )
                            if (directUrl.isNotBlank()) {
                                AudioTrackItem(
                                    id = "${server.id}|$fullPath",
                                    serverId = server.id,
                                    serverName = server.displayName,
                                    path = fullPath,
                                    title = audioObj.name,
                                    url = directUrl,
                                    headers = api.authHeadersForUrl(directUrl),
                                    isEncrypted = false,
                                )
                            } else {
                                null
                            }
                        }
                    }
                }
            }
            if (tracks.isNotEmpty()) {
                val safeIndex = relativeStart.coerceIn(0, tracks.lastIndex)
                container.audioPlayerManager.playQueue(tracks, safeIndex)
            } else {
                snackbarHostState.showSnackbar("无法构建音频播放地址")
            }
        }
    }

    fun openObject(obj: OpenListObject) {
        val fullPath = PathUtils.join(currentPath, obj.wireName)
        if (obj.isFolder) {
            currentPath = fullPath
            filterQuery = ""
            selectedFilter = BrowserFilter.ALL
            return
        }
        val localFile = container.offlineManager.localFileFast(server.id, fullPath)
        when {
            obj.isVideo -> {
                val playlist = displayedObjects
                    .filter { it.isVideo }
                    .map { PathUtils.join(currentPath, it.wireName) to it }
                onOpenVideo(fullPath, obj, playlist, localFile)
            }
            obj.isImage -> {
                val imageList = displayedObjects
                    .filter { it.isImage }
                    .map { PathUtils.join(currentPath, it.wireName) to it }
                val idx = imageList.indexOfFirst { it.first == fullPath }.coerceAtLeast(0)
                val finalList = if (imageList.isNotEmpty()) imageList else listOf(fullPath to obj)
                onOpenImages(finalList, idx, localFile)
            }
            obj.isAudio -> openAudioFile(obj)
            else -> onOpenFilePreview(fullPath, obj, localFile)
        }
    }

    fun enqueueOfflineDownload(obj: OpenListObject) {
        if (obj.isFolder) return
        val fullPath = PathUtils.join(currentPath, obj.wireName)
        val cryptCtx = container.appState.cryptContext(server, fullPath)
        if (cryptCtx != null) {
            container.offlineManager.enqueueCryptDirect(cryptCtx, fullPath, obj)
        } else {
            val pwd = container.appState.folderPassword(server.id, currentPath)
            container.offlineManager.enqueue(server, fullPath, obj, folderPassword = pwd)
        }
        scope.launch {
            snackbarHostState.showSnackbar("已加入离线下载：${obj.name}")
        }
    }

    fun copyDirectLinks(targets: List<OpenListObject>) {
        scope.launch {
            val api = container.appState.api(server)
            val pwd = container.appState.folderPassword(server.id, currentPath)
            val urls = ArrayList<String>()
            var skippedCrypt = 0
            for (obj in targets) {
                if (obj.isFolder) continue
                val fullPath = PathUtils.join(currentPath, obj.wireName)
                if (container.appState.cryptContext(server, fullPath) != null) {
                    skippedCrypt++
                    continue
                }
                val resolved = runCatching {
                    val info = api.getFile(fullPath, password = pwd)
                    val raw = info.rawUrl.trim()
                    if (raw.isNotEmpty()) {
                        PathUtils.resolveMediaUrl(raw, server.baseUrlString) ?: raw
                    } else {
                        PathUtils.directFileUrl(server.baseUrlString, fullPath, info.sign.ifEmpty { obj.sign })
                    }
                }.getOrNull() ?: PathUtils.directFileUrl(server.baseUrlString, fullPath, obj.sign)
                if (!resolved.isNullOrBlank()) {
                    urls.add(resolved)
                }
            }
            if (urls.isNotEmpty()) {
                copyTextToClipboard(context, "OpenList直链", urls.joinToString("\n"))
                val extra = if (skippedCrypt > 0) "（已跳过 $skippedCrypt 个加密文件）" else ""
                snackbarHostState.showSnackbar("已复制 ${urls.size} 条直链$extra")
            } else if (skippedCrypt > 0) {
                snackbarHostState.showSnackbar("加密文件不支持外部直链复制")
            } else {
                snackbarHostState.showSnackbar("未能获取可复制的文件直链")
            }
        }
    }

    fun launchExternalPlayer(path: String, obj: OpenListObject, app: ExternalPlayerApp) {
        scope.launch {
            if (container.appState.cryptContext(server, path) != null) {
                snackbarHostState.showSnackbar("加密文件仅支持内置播放器播放")
                return@launch
            }
            val api = container.appState.api(server)
            val pwd = container.appState.folderPassword(server.id, PathUtils.parentPath(path))
            val url = runCatching {
                val info = api.getFile(path, password = pwd)
                val raw = info.rawUrl.trim()
                if (raw.isNotEmpty()) {
                    PathUtils.resolveMediaUrl(raw, server.baseUrlString) ?: raw
                } else {
                    PathUtils.directFileUrl(server.baseUrlString, path, info.sign.ifEmpty { obj.sign })
                }
            }.getOrNull() ?: PathUtils.directFileUrl(server.baseUrlString, path, obj.sign)

            if (url.isNullOrBlank()) {
                snackbarHostState.showSnackbar("无法获取视频播放链接")
                return@launch
            }
            val result = ExternalPlayerLauncher.launch(context, app, url, obj.name)
            result.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "启动外部播放器失败")
            }
        }
    }

    // Pinch gesture accumulator for grid column switching (2 <-> 3 <-> 4)
    var pinchAccumulator by remember { mutableFloatStateOf(1f) }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackground()

        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.padding(bottom = bottomContentPadding),
                )
            },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = colors.cardBackground.copy(alpha = 0.88f),
                        titleContentColor = colors.label,
                    ),
                    navigationIcon = {
                        when {
                            isSelecting -> {
                                TextButton(
                                    onClick = {
                                        isSelecting = false
                                        selectedIds = emptySet()
                                    },
                                ) {
                                    Text("取消", color = colors.accent, fontWeight = FontWeight.Medium)
                                }
                            }
                            canGoUp -> {
                                IconButton(onClick = { navigateUp() }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "返回上级",
                                        tint = colors.accent,
                                    )
                                }
                            }
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(
                                start = if (layoutInfo.isTabletOrWide && !canGoUp && !isSelecting) 8.dp else 0.dp,
                            ),
                        ) {
                            if (isCryptDir && !isSelecting) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "加密目录",
                                    tint = colors.success,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = if (isSelecting) "已选 ${selectedIds.size} 项" else currentFolderTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    },
                    actions = {
                        if (isSelecting) {
                            TextButton(
                                onClick = {
                                    val allIds = displayedObjects.map { it.id }.toSet()
                                    selectedIds = if (selectedIds.size == allIds.size && allIds.isNotEmpty()) {
                                        emptySet()
                                    } else {
                                        allIds
                                    }
                                },
                            ) {
                                Text(
                                    text = if (selectedIds.size == displayedObjects.size && displayedObjects.isNotEmpty()) "全不选" else "全选",
                                    color = colors.accent,
                                )
                            }
                        } else {
                            if (server.allowMediaLibrary) {
                                IconButton(onClick = onOpenMediaLibrary) {
                                    Icon(
                                        imageVector = Icons.Rounded.VideoLibrary,
                                        contentDescription = "媒体库",
                                        tint = colors.accent,
                                    )
                                }
                            }
                            IconButton(onClick = { onOpenSearch(currentPath) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = "全局搜索",
                                    tint = colors.accent,
                                )
                            }
                            IconButton(
                                onClick = {
                                    val nextMode = if (settings.layoutMode == BrowserLayoutMode.GRID) {
                                        BrowserLayoutMode.LIST
                                    } else {
                                        BrowserLayoutMode.GRID
                                    }
                                    container.appState.updateSettings { it.copy(layoutMode = nextMode) }
                                },
                            ) {
                                Icon(
                                    imageVector = if (settings.layoutMode == BrowserLayoutMode.GRID) {
                                        Icons.AutoMirrored.Rounded.ViewList
                                    } else {
                                        Icons.Rounded.GridView
                                    },
                                    contentDescription = "切换视图",
                                    tint = colors.accent,
                                )
                            }
                            Box {
                                IconButton(onClick = { showOverflowMenu = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = "更多操作",
                                        tint = colors.accent,
                                    )
                                }
                                DropdownMenu(
                                    expanded = showOverflowMenu,
                                    onDismissRequest = { showOverflowMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(if (showInlineFilter) "隐藏目录筛选" else "筛选当前目录") },
                                        leadingIcon = { Icon(Icons.Rounded.FilterList, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            showInlineFilter = !showInlineFilter
                                            if (!showInlineFilter) filterQuery = ""
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("新建文件夹") },
                                        leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            newFolderName = ""
                                            showCreateFolderDialog = true
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("上传媒体") },
                                        leadingIcon = { Icon(Icons.Rounded.CloudUpload, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            mediaUploadLauncher.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                                            )
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (settings.pairSiblingVideoCovers) "✓ 同名封面配对" else "同名封面配对",
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.Rounded.Image, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            container.appState.updateSettings {
                                                it.copy(pairSiblingVideoCovers = !it.pairSiblingVideoCovers)
                                            }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("多选批量操作") },
                                        leadingIcon = { Icon(Icons.Rounded.SelectAll, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            isSelecting = true
                                            selectedIds = emptySet()
                                        },
                                    )
                                    HorizontalDivider()
                                    for (cols in listOf(2, 3, 4)) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (settings.gridColumnCount == cols) "✓ 网格列数：$cols 列" else "网格列数：$cols 列",
                                                )
                                            },
                                            leadingIcon = { Icon(Icons.Rounded.GridView, contentDescription = null) },
                                            onClick = {
                                                showOverflowMenu = false
                                                container.appState.updateSettings {
                                                    it.copy(
                                                        layoutMode = BrowserLayoutMode.GRID,
                                                        gridColumnCount = cols,
                                                    )
                                                }
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(if (settings.compactMediaWall) "✓ 紧凑媒体墙" else "紧凑媒体墙")
                                        },
                                        leadingIcon = { Icon(Icons.Rounded.ViewModule, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            container.appState.updateSettings {
                                                it.copy(
                                                    layoutMode = BrowserLayoutMode.GRID,
                                                    compactMediaWall = !it.compactMediaWall,
                                                )
                                            }
                                        },
                                    )
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text(if (isCurrentDirFavorite) "取消收藏当前目录" else "收藏当前目录") },
                                        leadingIcon = {
                                            Icon(
                                                if (isCurrentDirFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                                contentDescription = null,
                                                tint = colors.warning,
                                            )
                                        },
                                        onClick = {
                                            showOverflowMenu = false
                                            scope.launch {
                                                val folderObj = OpenListObject(
                                                    name = currentFolderTitle,
                                                    isDir = true,
                                                    type = 1,
                                                )
                                                val nowFav = container.appState.toggleFavorite(server, currentPath, folderObj)
                                                snackbarHostState.showSnackbar(if (nowFav) "已收藏目录" else "已取消收藏目录")
                                            }
                                        },
                                    )
                                    for (field in SortField.entries) {
                                        DropdownMenuItem(
                                            text = {
                                                val mark = if (settings.sortField == field) "✓ " else ""
                                                Text("${mark}按${field.label}排序")
                                            },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null) },
                                            onClick = {
                                                showOverflowMenu = false
                                                container.appState.updateSettings { it.copy(sortField = field) }
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(if (settings.sortAscending) "排序方向：升序 ↑" else "排序方向：降序 ↓") },
                                        leadingIcon = {
                                            Icon(
                                                if (settings.sortAscending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            showOverflowMenu = false
                                            container.appState.updateSettings { it.copy(sortAscending = !it.sortAscending) }
                                        },
                                    )
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("刷新并重建封面缓存") },
                                        leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            for (obj in rawObjects) {
                                                val p = PathUtils.join(currentPath, obj.wireName)
                                                container.thumbnailLoader.evict(server.id, p, obj)
                                            }
                                            thumbRefreshNonce++
                                            forceServerRefresh = true
                                            reloadNonce++
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("切换服务器") },
                                        leadingIcon = { Icon(Icons.Rounded.Dns, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            showServerSwitcherDialog = true
                                        },
                                    )
                                }
                            }
                        }
                        if (layoutInfo.isTabletOrWide) {
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
            ) {
                // Breadcrumb bar (when navigated below root or inside Crypt)
                if (breadcrumbs.size > 1 || isCryptDir) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        breadcrumbs.forEachIndexed { idx, crumb ->
                            val isLast = idx == breadcrumbs.lastIndex
                            Surface(
                                shape = CircleShape,
                                color = if (isLast) colors.accent.copy(alpha = 0.14f) else colors.glassSurface,
                                modifier = Modifier.clickable(enabled = !isLast) {
                                    currentPath = crumb.path
                                    filterQuery = ""
                                    isSelecting = false
                                    selectedIds = emptySet()
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (idx == 0) {
                                        Icon(
                                            imageVector = Icons.Rounded.Home,
                                            contentDescription = null,
                                            tint = if (isLast) colors.accent else colors.secondaryLabel,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                    Text(
                                        text = crumb.label,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        color = if (isLast) colors.accent else colors.secondaryLabel,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (!isLast) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.tertiaryLabel,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }

                // Upload progress banner
                AnimatedVisibility(visible = uploadStatusText != null) {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp),
                        cornerRadius = 12.dp,
                        tint = colors.accent,
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = uploadStatusText.orEmpty(),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { uploadProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = colors.accent,
                            )
                        }
                    }
                }

                // Collapsible inline filter bar
                AnimatedVisibility(
                    visible = showInlineFilter,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.cardBackground)
                            .border(0.5.dp, colors.separator, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FilterList,
                            contentDescription = null,
                            tint = colors.secondaryLabel,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        BasicTextField(
                            value = filterQuery,
                            onValueChange = { filterQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.label),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (filterQuery.isEmpty()) {
                                    Text(
                                        text = "筛选当前目录",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.tertiaryLabel,
                                    )
                                }
                                inner()
                            },
                        )
                        if (filterQuery.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清除",
                                tint = colors.secondaryLabel,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { filterQuery = "" },
                            )
                        }
                    }
                }

                // Filter chips row with counts
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = layoutInfo.contentHorizontalPadding, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(BrowserFilter.entries) { filter ->
                        val count = filterCounts[filter] ?: 0
                        val selected = selectedFilter == filter
                        if (filter == BrowserFilter.ALL || count > 0 || selected) {
                            Surface(
                                shape = CircleShape,
                                color = if (selected) colors.accent else colors.cardBackground,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .border(
                                        width = 0.5.dp,
                                        color = if (selected) colors.accent else colors.separator,
                                        shape = CircleShape,
                                    )
                                    .clickable { selectedFilter = filter },
                            ) {
                                Text(
                                    text = "${filter.label} ($count)",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (selected) Color.White else colors.label,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }

                // Main directory content with pull-to-refresh
                PullToRefreshBox(
                    isRefreshing = isRefreshing,
                    onRefresh = {
                        forceServerRefresh = true
                        reloadNonce++
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val availableWidthDp = maxWidth.value.roundToInt()

                        when {
                            isLoading && rawObjects.isEmpty() -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        CircularProgressIndicator(color = colors.accent)
                                        Spacer(modifier = Modifier.height(10.dp))
                                        Text(
                                            text = "正在加载目录...",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.secondaryLabel,
                                        )
                                    }
                                }
                            }
                            errorMessage != null && rawObjects.isEmpty() -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    GlassCard(
                                        modifier = Modifier
                                            .widthIn(max = 480.dp)
                                            .fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(20.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = "无法加载目录",
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.label,
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = errorMessage.orEmpty(),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.secondaryLabel,
                                            )
                                            Spacer(modifier = Modifier.height(14.dp))
                                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                TextButton(
                                                    onClick = {
                                                        forceServerRefresh = true
                                                        reloadNonce++
                                                    },
                                                ) {
                                                    Text("重试", color = colors.accent, fontWeight = FontWeight.SemiBold)
                                                }
                                                if (canGoUp) {
                                                    TextButton(onClick = { navigateUp() }) {
                                                        Text("返回上级", color = colors.secondaryLabel)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            displayedObjects.isEmpty() -> {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = if (rawObjects.isEmpty()) "此目录为空" else "没有符合筛选条件的项目",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colors.secondaryLabel,
                                        )
                                        if (selectedFilter != BrowserFilter.ALL || filterQuery.isNotEmpty()) {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            TextButton(
                                                onClick = {
                                                    selectedFilter = BrowserFilter.ALL
                                                    filterQuery = ""
                                                },
                                            ) {
                                                Text("重置筛选", color = colors.accent)
                                            }
                                        }
                                    }
                                }
                            }
                            settings.layoutMode == BrowserLayoutMode.GRID -> {
                                val compact = settings.compactMediaWall
                                val cols = AdaptiveLayoutMath.browserGridColumns(
                                    availableWidthDp = availableWidthDp,
                                    userColumns = settings.gridColumnCount,
                                    compactWall = compact,
                                )
                                val gridSpacing = if (compact) 4.dp else 12.dp
                                val horizontalPad = if (compact) 4.dp else layoutInfo.contentHorizontalPadding

                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(cols),
                                    contentPadding = PaddingValues(
                                        start = horizontalPad,
                                        end = horizontalPad,
                                        top = 6.dp,
                                        bottom = bottomContentPadding + if (isSelecting) 72.dp else 0.dp,
                                    ),
                                    horizontalArrangement = Arrangement.spacedBy(gridSpacing),
                                    verticalArrangement = Arrangement.spacedBy(gridSpacing),
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(settings.gridColumnCount) {
                                            detectTransformGestures { _, _, zoom, _ ->
                                                if (zoom != 1f) {
                                                    pinchAccumulator *= zoom
                                                    if (pinchAccumulator >= 1.28f) {
                                                        pinchAccumulator = 1f
                                                        val nextCols = (settings.gridColumnCount - 1).coerceIn(2, 4)
                                                        if (nextCols != settings.gridColumnCount) {
                                                            container.appState.updateSettings {
                                                                it.copy(gridColumnCount = nextCols)
                                                            }
                                                        }
                                                    } else if (pinchAccumulator <= 0.76f) {
                                                        pinchAccumulator = 1f
                                                        val nextCols = (settings.gridColumnCount + 1).coerceIn(2, 4)
                                                        if (nextCols != settings.gridColumnCount) {
                                                            container.appState.updateSettings {
                                                                it.copy(gridColumnCount = nextCols)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                ) {
                                    if (headerText.isNotEmpty()) {
                                        item(span = { GridItemSpan(maxLineSpan) }, key = "header_notice") {
                                            CollapsibleMarkdownNoticeCard(
                                                title = "目录公告",
                                                icon = Icons.Rounded.Campaign,
                                                tint = colors.accent,
                                                body = headerText,
                                                expanded = headerExpanded,
                                                onToggle = { headerExpanded = !headerExpanded },
                                                modifier = Modifier.padding(horizontal = if (compact) 10.dp else 0.dp, vertical = 2.dp),
                                            )
                                        }
                                    }

                                    items(items = displayedObjects, key = { it.id }) { obj ->
                                        val fullPath = PathUtils.join(currentPath, obj.wireName)
                                        val hist = historyMap[fullPath]
                                        val isFav = com.openlist.android.core.model.FavoriteItem.makeId(
                                            server.id,
                                            obj.isFolder,
                                            fullPath,
                                        ) in favoriteKeySet
                                        val isOffline = fullPath in offlinePathSet
                                        val isSelected = obj.id in selectedIds
                                        val siblingCover = coverPairing.videoToCoverPath[obj.id]

                                        BrowserGridCell(
                                            container = container,
                                            server = server,
                                            fullPath = fullPath,
                                            obj = obj,
                                            history = hist,
                                            isFavorite = isFav,
                                            isOffline = isOffline,
                                            isSelecting = isSelecting,
                                            isSelected = isSelected,
                                            isCompactWall = compact,
                                            siblingCoverPath = siblingCover,
                                            thumbRefreshNonce = thumbRefreshNonce,
                                            onClick = {
                                                if (isSelecting) {
                                                    selectedIds = if (isSelected) selectedIds - obj.id else selectedIds + obj.id
                                                } else {
                                                    openObject(obj)
                                                }
                                            },
                                            onLongClick = {
                                                if (!isSelecting) {
                                                    contextMenuTarget = obj
                                                }
                                            },
                                        )
                                    }

                                    if (readmeText.isNotEmpty()) {
                                        item(span = { GridItemSpan(maxLineSpan) }, key = "readme_notice") {
                                            CollapsibleMarkdownNoticeCard(
                                                title = "README",
                                                icon = Icons.Rounded.Description,
                                                tint = colors.teal,
                                                body = readmeText,
                                                expanded = readmeExpanded,
                                                onToggle = { readmeExpanded = !readmeExpanded },
                                                modifier = Modifier.padding(horizontal = if (compact) 10.dp else 0.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            else -> {
                                val listHorizontalPad = if (availableWidthDp >= 720) {
                                    layoutInfo.contentHorizontalPadding
                                } else {
                                    14.dp
                                }
                                val showWideColumns = availableWidthDp >= 820

                                LazyColumn(
                                    contentPadding = PaddingValues(
                                        start = listHorizontalPad,
                                        end = listHorizontalPad,
                                        top = 6.dp,
                                        bottom = bottomContentPadding + if (isSelecting) 72.dp else 0.dp,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    if (headerText.isNotEmpty()) {
                                        item(key = "header_notice") {
                                            CollapsibleMarkdownNoticeCard(
                                                title = "目录公告",
                                                icon = Icons.Rounded.Campaign,
                                                tint = colors.accent,
                                                body = headerText,
                                                expanded = headerExpanded,
                                                onToggle = { headerExpanded = !headerExpanded },
                                            )
                                        }
                                    }

                                    if (showWideColumns) {
                                        item(key = "list_column_header") {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                if (isSelecting) {
                                                    Spacer(modifier = Modifier.width(22.dp))
                                                }
                                                Spacer(modifier = Modifier.width(80.dp))
                                                Text(
                                                    text = "名称",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                                    color = colors.tertiaryLabel,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Text(
                                                    text = "大小",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                                    color = colors.tertiaryLabel,
                                                    textAlign = TextAlign.End,
                                                    modifier = Modifier.width(88.dp),
                                                )
                                                Text(
                                                    text = "修改日期",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                                    color = colors.tertiaryLabel,
                                                    textAlign = TextAlign.End,
                                                    modifier = Modifier.width(148.dp),
                                                )
                                                Spacer(modifier = Modifier.width(56.dp))
                                            }
                                        }
                                    }

                                    items(items = displayedObjects, key = { it.id }) { obj ->
                                        val fullPath = PathUtils.join(currentPath, obj.wireName)
                                        val hist = historyMap[fullPath]
                                        val isFav = com.openlist.android.core.model.FavoriteItem.makeId(
                                            server.id,
                                            obj.isFolder,
                                            fullPath,
                                        ) in favoriteKeySet
                                        val isOffline = fullPath in offlinePathSet
                                        val isSelected = obj.id in selectedIds
                                        val siblingCover = coverPairing.videoToCoverPath[obj.id]

                                        BrowserListRow(
                                            container = container,
                                            server = server,
                                            fullPath = fullPath,
                                            obj = obj,
                                            history = hist,
                                            isFavorite = isFav,
                                            isOffline = isOffline,
                                            isSelecting = isSelecting,
                                            isSelected = isSelected,
                                            siblingCoverPath = siblingCover,
                                            thumbRefreshNonce = thumbRefreshNonce,
                                            showWideColumns = showWideColumns,
                                            onClick = {
                                                if (isSelecting) {
                                                    selectedIds = if (isSelected) selectedIds - obj.id else selectedIds + obj.id
                                                } else {
                                                    openObject(obj)
                                                }
                                            },
                                            onLongClick = {
                                                if (!isSelecting) {
                                                    contextMenuTarget = obj
                                                }
                                            },
                                        )
                                    }

                                    if (readmeText.isNotEmpty()) {
                                        item(key = "readme_notice") {
                                            CollapsibleMarkdownNoticeCard(
                                                title = "README",
                                                icon = Icons.Rounded.Description,
                                                tint = colors.teal,
                                                body = readmeText,
                                                expanded = readmeExpanded,
                                                onToggle = { readmeExpanded = !readmeExpanded },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Batch selection floating glass bar
        AnimatedVisibility(
            visible = isSelecting,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    bottom = bottomContentPadding + 10.dp,
                    start = layoutInfo.contentHorizontalPadding,
                    end = layoutInfo.contentHorizontalPadding,
                ),
        ) {
            val selectedObjects = remember(displayedObjects, selectedIds) {
                displayedObjects.filter { it.id in selectedIds }
            }
            FloatingGlassCapsule(
                modifier = Modifier.widthIn(max = 560.dp),
            ) {
                BatchBarAction(
                    icon = Icons.Rounded.Star,
                    label = "收藏",
                    tint = colors.warning,
                    enabled = selectedObjects.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            for (obj in selectedObjects) {
                                val p = PathUtils.join(currentPath, obj.wireName)
                                if (!container.appState.isFavorite(server.id, obj.isFolder, p)) {
                                    container.appState.toggleFavorite(server, p, obj)
                                }
                            }
                            isSelecting = false
                            selectedIds = emptySet()
                            snackbarHostState.showSnackbar("已收藏所选 ${selectedObjects.size} 项")
                        }
                    },
                )
                BatchBarAction(
                    icon = Icons.Rounded.Link,
                    label = "直链",
                    tint = colors.accent,
                    enabled = selectedObjects.any { !it.isFolder },
                    onClick = {
                        copyDirectLinks(selectedObjects)
                        isSelecting = false
                        selectedIds = emptySet()
                    },
                )
                BatchBarAction(
                    icon = Icons.AutoMirrored.Rounded.DriveFileMove,
                    label = "移动",
                    tint = colors.teal,
                    enabled = selectedObjects.isNotEmpty(),
                    onClick = { moveTargets = selectedObjects },
                )
                BatchBarAction(
                    icon = Icons.Rounded.Delete,
                    label = "删除",
                    tint = colors.danger,
                    enabled = selectedObjects.isNotEmpty(),
                    onClick = {
                        alsoDeleteSiblingCover = true
                        deleteTargets = selectedObjects
                    },
                )
            }
        }
    }

    // Long-press context menu bottom sheet
    contextMenuTarget?.let { target ->
        val fullPath = PathUtils.join(currentPath, target.wireName)
        val isFav = com.openlist.android.core.model.FavoriteItem.makeId(
            server.id,
            target.isFolder,
            fullPath,
        ) in favoriteKeySet
        val isOffline = fullPath in offlinePathSet
        val offlineId = com.openlist.android.core.model.OfflineFileRecord.makeId(server.id, fullPath)
        val isDownloading = offlineId in activeDownloadIdSet
        val isTargetCrypt = container.appState.cryptContext(server, fullPath) != null

        ModalBottomSheet(
            onDismissRequest = { contextMenuTarget = null },
            containerColor = colors.cardBackground,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FileFormatIconBadge(obj = target, size = 38.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = target.name,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.label,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = buildString {
                            if (!target.isFolder) {
                                append(Formatters.formatBytes(target.size))
                                if (target.modifiedEpochMs > 0L) append(" · ")
                            }
                            if (target.modifiedEpochMs > 0L) {
                                append(Formatters.formatDate(target.modifiedEpochMs))
                            }
                        }
                        if (meta.isNotEmpty()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.secondaryLabel,
                            )
                        }
                    }
                }

                IosHairlineDivider(startIndent = 16.dp)

                ContextSheetAction(
                    icon = Icons.Rounded.PlayArrow,
                    tint = colors.accent,
                    label = if (target.isFolder) "打开目录" else if (target.isVideo || target.isAudio) "播放" else "打开预览",
                    onClick = {
                        contextMenuTarget = null
                        openObject(target)
                    },
                )

                if (target.isVideo && !isTargetCrypt) {
                    ContextSheetAction(
                        icon = Icons.Rounded.OpenInNew,
                        tint = colors.brandAccent,
                        label = "使用外部播放器打开...",
                        onClick = {
                            contextMenuTarget = null
                            showExternalPlayerSheet = fullPath to target
                        },
                    )
                }

                if (!target.isFolder) {
                    ContextSheetAction(
                        icon = if (isOffline) Icons.Rounded.CloudDone else Icons.Rounded.Download,
                        tint = if (isOffline) colors.success else colors.teal,
                        label = when {
                            isOffline -> "已离线下载"
                            isDownloading -> "正在离线下载..."
                            else -> "下载到本地离线"
                        },
                        enabled = !isOffline && !isDownloading,
                        onClick = {
                            contextMenuTarget = null
                            enqueueOfflineDownload(target)
                        },
                    )
                }

                if (target.isVideo || target.isImage) {
                    ContextSheetAction(
                        icon = Icons.Rounded.Refresh,
                        tint = colors.accent,
                        label = "重新生成封面",
                        onClick = {
                            contextMenuTarget = null
                            container.thumbnailLoader.evict(server.id, fullPath, target)
                            thumbRefreshNonce++
                        },
                    )
                }

                ContextSheetAction(
                    icon = if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    tint = colors.warning,
                    label = if (isFav) "取消收藏" else "加入收藏",
                    onClick = {
                        contextMenuTarget = null
                        scope.launch {
                            val nowFav = container.appState.toggleFavorite(server, fullPath, target)
                            snackbarHostState.showSnackbar(if (nowFav) "已收藏" else "已取消收藏")
                        }
                    },
                )

                if (!target.isFolder && !isTargetCrypt) {
                    ContextSheetAction(
                        icon = Icons.Rounded.ContentCopy,
                        tint = colors.accent,
                        label = "复制直链",
                        onClick = {
                            contextMenuTarget = null
                            copyDirectLinks(listOf(target))
                        },
                    )
                }

                IosHairlineDivider(startIndent = 16.dp)

                ContextSheetAction(
                    icon = Icons.Rounded.Edit,
                    tint = colors.label,
                    label = "重命名",
                    onClick = {
                        contextMenuTarget = null
                        renameInput = target.name
                        renameTarget = target
                    },
                )

                ContextSheetAction(
                    icon = Icons.AutoMirrored.Rounded.DriveFileMove,
                    tint = colors.label,
                    label = "移动到...",
                    onClick = {
                        contextMenuTarget = null
                        moveTargets = listOf(target)
                    },
                )

                ContextSheetAction(
                    icon = Icons.Rounded.Delete,
                    tint = colors.danger,
                    label = "删除",
                    onClick = {
                        contextMenuTarget = null
                        alsoDeleteSiblingCover = true
                        deleteTargets = listOf(target)
                    },
                )
            }
        }
    }

    // External player submenu sheet
    showExternalPlayerSheet?.let { (videoPath, videoObj) ->
        ModalBottomSheet(
            onDismissRequest = { showExternalPlayerSheet = null },
            containerColor = colors.cardBackground,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    text = "选择外部播放器",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
                IosHairlineDivider(startIndent = 16.dp)
                for (app in ExternalPlayerApp.entries) {
                    val installed = remember(app) { ExternalPlayerLauncher.isInstalled(context, app) }
                    val label = if (app == ExternalPlayerApp.SYSTEM) {
                        "系统选择器"
                    } else if (installed) {
                        "${app.displayName}（已安装）"
                    } else {
                        "${app.displayName}（未安装）"
                    }
                    ContextSheetAction(
                        icon = Icons.Rounded.OpenInNew,
                        tint = if (installed) colors.accent else colors.tertiaryLabel,
                        label = label,
                        enabled = installed,
                        onClick = {
                            showExternalPlayerSheet = null
                            launchExternalPlayer(videoPath, videoObj, app)
                        },
                    )
                }
            }
        }
    }

    // Password prompt dialog
    passwordPromptPath?.let { lockedPath ->
        AlertDialog(
            onDismissRequest = { passwordPromptPath = null },
            title = { Text("需要目录密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = passwordPromptMessage.ifBlank { "请输入 $lockedPath 的访问密码" },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryLabel,
                    )
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        label = { Text("访问密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        container.appState.setFolderPassword(server.id, lockedPath, passwordInput)
                        passwordInput = ""
                        passwordPromptPath = null
                        forceServerRefresh = true
                        reloadNonce++
                    },
                ) {
                    Text("确定", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { passwordPromptPath = null }) {
                    Text("取消")
                }
            },
        )
    }

    // Create Folder dialog
    if (showCreateFolderDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text("新建文件夹") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("文件夹名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newFolderName.trim().isNotEmpty(),
                    onClick = {
                        val name = newFolderName.trim()
                        showCreateFolderDialog = false
                        scope.launch {
                            try {
                                val wireFolderName = encodeNameIfRawCrypt(
                                    container,
                                    activeRemoteCryptProfile,
                                    name,
                                    isDir = true,
                                )
                                container.appState.api(server).mkdir(PathUtils.join(currentPath, wireFolderName))
                                forceServerRefresh = true
                                reloadNonce++
                                snackbarHostState.showSnackbar("已创建文件夹：$name")
                            } catch (e: Exception) {
                                snackbarHostState.showSnackbar("创建失败：${e.message ?: "未知错误"}")
                            }
                        }
                    },
                ) {
                    Text("创建", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    // Rename dialog
    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("新名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameInput.trim().isNotEmpty() && renameInput.trim() != target.name,
                    onClick = {
                        val newPlainName = renameInput.trim()
                        renameTarget = null
                        scope.launch {
                            try {
                                val wireNewName = encodeNameIfRawCrypt(
                                    container,
                                    activeRemoteCryptProfile,
                                    newPlainName,
                                    isDir = target.isFolder,
                                )
                                val srcPath = PathUtils.join(currentPath, target.wireName)
                                container.appState.api(server).rename(srcPath, wireNewName)
                                forceServerRefresh = true
                                reloadNonce++
                                snackbarHostState.showSnackbar("已重命名为 $newPlainName")
                            } catch (e: Exception) {
                                snackbarHostState.showSnackbar("重命名失败：${e.message ?: "未知错误"}")
                            }
                        }
                    },
                ) {
                    Text("保存", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("取消")
                }
            },
        )
    }

    // Delete confirmation dialog (with sibling cover option)
    if (deleteTargets.isNotEmpty()) {
        val pairedCoverNames = remember(deleteTargets, coverPairing) {
            deleteTargets.mapNotNull { obj ->
                coverPairing.videoToCoverPath[obj.id]?.let { PathUtils.lastPathComponent(it) }
            }.distinct()
        }
        AlertDialog(
            onDismissRequest = { deleteTargets = emptyList() },
            title = { Text("确认删除") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val summary = if (deleteTargets.size == 1) {
                        "确定要删除「${deleteTargets.first().name}」吗？此操作无法撤销。"
                    } else {
                        "确定要删除所选的 ${deleteTargets.size} 个项目吗？此操作无法撤销。"
                    }
                    Text(text = summary, style = MaterialTheme.typography.bodyMedium)
                    if (pairedCoverNames.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { alsoDeleteSiblingCover = !alsoDeleteSiblingCover },
                        ) {
                            Checkbox(
                                checked = alsoDeleteSiblingCover,
                                onCheckedChange = { alsoDeleteSiblingCover = it },
                            )
                            Text(
                                text = "同时删除 ${pairedCoverNames.size} 个同名配对封面",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.secondaryLabel,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val targets = deleteTargets
                        val includeCovers = alsoDeleteSiblingCover
                        deleteTargets = emptyList()
                        scope.launch {
                            try {
                                val namesToDelete = buildList {
                                    addAll(targets.map { it.wireName })
                                    if (includeCovers) {
                                        addAll(pairedCoverNames)
                                    }
                                }.distinct()
                                container.appState.api(server).remove(currentPath, namesToDelete)
                                isSelecting = false
                                selectedIds = emptySet()
                                forceServerRefresh = true
                                reloadNonce++
                                snackbarHostState.showSnackbar("已删除 ${namesToDelete.size} 项")
                            } catch (e: Exception) {
                                snackbarHostState.showSnackbar("删除失败：${e.message ?: "未知错误"}")
                            }
                        }
                    },
                ) {
                    Text("删除", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargets = emptyList() }) {
                    Text("取消")
                }
            },
        )
    }

    // Move dialog via DirectoryPickerDialog
    if (moveTargets.isNotEmpty()) {
        val excludedPaths = remember(moveTargets, currentPath) {
            moveTargets.filter { it.isFolder }.map { PathUtils.join(currentPath, it.wireName) }.toSet()
        }
        DirectoryPickerDialog(
            container = container,
            server = server,
            initialPath = currentPath,
            title = if (moveTargets.size == 1) "移动「${moveTargets.first().name}」到" else "移动 ${moveTargets.size} 项到",
            excludedPaths = excludedPaths,
            sourceCryptRemoteId = activeRemoteCryptProfile?.id,
            onSelect = { dstDir ->
                val targets = moveTargets
                moveTargets = emptyList()
                scope.launch {
                    try {
                        container.appState.api(server).move(
                            srcDir = currentPath,
                            dstDir = dstDir,
                            names = targets.map { it.wireName },
                        )
                        isSelecting = false
                        selectedIds = emptySet()
                        forceServerRefresh = true
                        reloadNonce++
                        snackbarHostState.showSnackbar("已移动到 $dstDir")
                    } catch (e: Exception) {
                        snackbarHostState.showSnackbar("移动失败：${e.message ?: "未知错误"}")
                    }
                }
            },
            onDismiss = { moveTargets = emptyList() },
        )
    }

    // Server switcher dialog
    if (showServerSwitcherDialog) {
        AlertDialog(
            onDismissRequest = { showServerSwitcherDialog = false },
            title = { Text("切换服务器") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (srv in servers) {
                        val isActive = srv.id == server.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isActive) colors.accent.copy(alpha = 0.12f) else Color.Transparent)
                                .clickable {
                                    showServerSwitcherDialog = false
                                    if (!isActive) {
                                        scope.launch { container.appState.selectServer(srv.id) }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = srv.displayName,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (isActive) colors.accent else colors.label,
                                )
                                Text(
                                    text = srv.baseUrlString,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.secondaryLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isActive) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "当前",
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showServerSwitcherDialog = false
                        onOpenServerSetup(null)
                    },
                ) {
                    Text("添加服务器", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showServerSwitcherDialog = false }) {
                    Text("关闭")
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowserGridCell(
    container: AppContainer,
    server: ServerConfig,
    fullPath: String,
    obj: OpenListObject,
    history: WatchHistoryItem?,
    isFavorite: Boolean,
    isOffline: Boolean,
    isSelecting: Boolean,
    isSelected: Boolean,
    isCompactWall: Boolean,
    siblingCoverPath: String?,
    thumbRefreshNonce: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val progress = history?.progressRatio ?: 0.0

    if (isCompactWall) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(6.dp))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        ) {
            FileThumbnailCard(
                container = container,
                server = server,
                path = fullPath,
                obj = obj,
                cornerRadius = 6.dp,
                showBadges = true,
                progressRatio = progress,
                siblingCoverPath = siblingCoverPath,
                isCompactTile = true,
                refreshNonce = thumbRefreshNonce,
                modifier = Modifier.fillMaxSize(),
            )
            if (isFavorite || isOffline) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (isFavorite) {
                        SmallOverlayBadgeIcon(Icons.Rounded.Star, colors.warning)
                    }
                    if (isOffline) {
                        SmallOverlayBadgeIcon(Icons.Rounded.CloudDone, colors.success)
                    }
                }
            }
            if (isSelecting) {
                SelectionCheckboxOverlay(
                    isSelected = isSelected,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            }
        }
    } else {
        GlassCard(
            cornerRadius = 14.dp,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f),
            ) {
                FileThumbnailCard(
                    container = container,
                    server = server,
                    path = fullPath,
                    obj = obj,
                    cornerRadius = 14.dp,
                    showBadges = true,
                    progressRatio = progress,
                    siblingCoverPath = siblingCoverPath,
                    isCompactTile = false,
                    refreshNonce = thumbRefreshNonce,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isFavorite || isOffline) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (isFavorite) {
                            SmallOverlayBadgeIcon(Icons.Rounded.Star, colors.warning)
                        }
                        if (isOffline) {
                            SmallOverlayBadgeIcon(Icons.Rounded.CloudDone, colors.success)
                        }
                    }
                }
                if (isSelecting) {
                    SelectionCheckboxOverlay(
                        isSelected = isSelected,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = obj.name,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                    ),
                    color = colors.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaText = if (obj.isFolder) {
                    if (obj.modifiedEpochMs > 0L) Formatters.formatShortDate(obj.modifiedEpochMs) else "文件夹"
                } else {
                    val sizeStr = Formatters.formatBytes(obj.size)
                    val dateStr = Formatters.formatShortDate(obj.modifiedEpochMs)
                    if (dateStr.isNotEmpty()) "$sizeStr · $dateStr" else sizeStr
                }
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowserListRow(
    container: AppContainer,
    server: ServerConfig,
    fullPath: String,
    obj: OpenListObject,
    history: WatchHistoryItem?,
    isFavorite: Boolean,
    isOffline: Boolean,
    isSelecting: Boolean,
    isSelected: Boolean,
    siblingCoverPath: String?,
    thumbRefreshNonce: Int,
    showWideColumns: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val progress = history?.progressRatio ?: 0.0

    GlassCard(
        cornerRadius = 14.dp,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (showWideColumns) 12.dp else 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isSelecting) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (isSelected) colors.accent else colors.tertiaryLabel,
                    modifier = Modifier.size(22.dp),
                )
            }

            FileThumbnailCard(
                container = container,
                server = server,
                path = fullPath,
                obj = obj,
                cornerRadius = 10.dp,
                showBadges = true,
                progressRatio = progress,
                siblingCoverPath = siblingCoverPath,
                isCompactTile = false,
                refreshNonce = thumbRefreshNonce,
                modifier = Modifier.size(width = 80.dp, height = 48.dp),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = obj.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!showWideColumns) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (!obj.isFolder) {
                            Text(
                                text = Formatters.formatBytes(obj.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.secondaryLabel,
                            )
                        } else {
                            Text(
                                text = "文件夹",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.secondaryLabel,
                            )
                        }
                        if (obj.modifiedEpochMs > 0L) {
                            Text(
                                text = "· ${Formatters.formatDate(obj.modifiedEpochMs)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.tertiaryLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (obj.isVideo && progress > 0.01) {
                    LinearProgressIndicator(
                        progress = { progress.toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape),
                        color = if (progress >= 0.90) colors.success else colors.accent,
                        trackColor = colors.separator,
                    )
                }
            }

            if (showWideColumns) {
                Text(
                    text = if (obj.isFolder) "文件夹" else Formatters.formatBytes(obj.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondaryLabel,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(88.dp),
                )
                Text(
                    text = if (obj.modifiedEpochMs > 0L) Formatters.formatDate(obj.modifiedEpochMs) else "—",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.tertiaryLabel,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(148.dp),
                )
            }

            Row(
                modifier = if (showWideColumns) Modifier.width(56.dp) else Modifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (showWideColumns) {
                    Arrangement.spacedBy(4.dp, Alignment.End)
                } else {
                    Arrangement.spacedBy(4.dp)
                },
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
                if (obj.isFolder) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colors.tertiaryLabel,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SmallOverlayBadgeIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
) {
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.56f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(12.dp),
        )
    }
}

@Composable
private fun SelectionCheckboxOverlay(
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(if (isSelected) colors.accent else Color.Black.copy(alpha = 0.45f))
            .border(1.5.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "已选",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun CollapsibleMarkdownNoticeCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    body: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
        tint = tint,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = colors.secondaryLabel,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    color = colors.secondaryLabel,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun BatchBarAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val effectiveTint = if (enabled) tint else colors.tertiaryLabel
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = effectiveTint,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = effectiveTint,
        )
    }
}

@Composable
private fun ContextSheetAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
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
            color = if (enabled) (if (tint == colors.danger) colors.danger else colors.label) else colors.tertiaryLabel,
        )
    }
}

private fun encodeNameIfRawCrypt(
    container: AppContainer,
    remoteProfile: CryptProfile?,
    plainName: String,
    isDir: Boolean,
): String {
    if (remoteProfile == null) return plainName
    val pwd = container.appState.cryptPassword(remoteProfile.id)
    if (pwd.isEmpty()) return plainName
    val salt = container.appState.cryptSalt(remoteProfile.id)
    val engine = RcloneCryptEngine.engine(remoteProfile, pwd, salt) ?: return plainName
    val mode = remoteProfile.filenameEncryption.trim().lowercase(Locale.ROOT)
    return when (mode) {
        "off" -> if (isDir) plainName else plainName + engine.effectiveEncryptedSuffix
        "standard" -> {
            if (isDir && !remoteProfile.directoryNameEncryption) plainName
            else engine.encryptSegment(plainName) ?: plainName
        }
        else -> plainName
    }
}

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun resolveUriDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
            } else {
                null
            }
        }
    }.getOrNull()
}
