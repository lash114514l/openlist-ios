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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowBackIosNew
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
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.UploadFile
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
import com.openlist.android.core.model.FavoriteItem
import com.openlist.android.core.model.FsListResponse
import com.openlist.android.core.model.OfflineFileRecord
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
import com.openlist.android.ui.theme.GlassCapsule
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassFloatingBar
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalPadSidebarState
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.PadFloatingToolbar
import com.openlist.android.ui.theme.PadSidebarToggleButton
import com.openlist.android.ui.theme.SpecularCard
import com.openlist.android.ui.theme.liquidGlass
import com.openlist.android.ui.theme.specularCard
import kotlinx.coroutines.CancellationException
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
    val videoToCoverObject: Map<String, OpenListObject>,
    val pairedCoverWireNames: Set<String>,
)

private fun computeSiblingCoverPairing(
    currentPath: String,
    objects: List<OpenListObject>,
    enabled: Boolean,
): SiblingCoverPairing {
    if (!enabled || objects.isEmpty()) {
        return SiblingCoverPairing(emptyMap(), emptyMap(), emptySet())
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
        return SiblingCoverPairing(emptyMap(), emptyMap(), emptySet())
    }
    val videoToCover = HashMap<String, String>()
    val videoToCoverObj = HashMap<String, OpenListObject>()
    val pairedWireNames = HashSet<String>()
    for (obj in objects) {
        if (obj.isFolder || !obj.isVideo) continue
        val stem = PathUtils.fileStem(obj.name).lowercase(Locale.ROOT)
        val matched = imagesByStem[stem]?.second ?: continue
        val coverPath = PathUtils.join(currentPath, matched.wireName)
        videoToCover[obj.id] = coverPath
        videoToCoverObj[obj.id] = matched
        pairedWireNames.add(matched.wireName)
    }
    return SiblingCoverPairing(videoToCover, videoToCoverObj, pairedWireNames)
}

/**
 * Returns sibling cover objects that belong EXCLUSIVELY to [targets] (i.e. no other remaining
 * video in [allObjects] shares the same cover wireName). Prevents deleting or moving a shared cover.
 */
private fun exclusiveSiblingCovers(
    targets: List<OpenListObject>,
    allObjects: List<OpenListObject>,
    pairing: SiblingCoverPairing,
): List<OpenListObject> {
    if (targets.isEmpty() || pairing.videoToCoverObject.isEmpty()) return emptyList()
    val targetIds = targets.map { it.id }.toSet()
    val retainedCoverWireNames = HashSet<String>()
    for (obj in allObjects) {
        if (obj.id in targetIds) continue
        pairing.videoToCoverObject[obj.id]?.let { retainedCoverWireNames.add(it.wireName) }
    }
    val seen = HashSet<String>()
    val result = ArrayList<OpenListObject>()
    for (t in targets) {
        val cover = pairing.videoToCoverObject[t.id] ?: continue
        if (cover.wireName in retainedCoverWireNames) continue
        if (seen.add(cover.wireName)) {
            result.add(cover)
        }
    }
    return result
}

private fun isValidEntryName(raw: String): String? {
    val trimmed = raw.trim()
    return when {
        trimmed.isEmpty() -> "名称不能为空"
        trimmed == "." || trimmed == ".." -> "名称不能为 . 或 .."
        trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains('\u0000') ->
            "名称不能包含路径分隔符 / 或 \\"
        else -> null
    }
}

private fun filterIcon(filter: BrowserFilter): ImageVector = when (filter) {
    BrowserFilter.ALL -> Icons.Rounded.Apps
    BrowserFilter.VIDEO -> Icons.Rounded.Movie
    BrowserFilter.IMAGE -> Icons.Rounded.Image
    BrowserFilter.AUDIO -> Icons.Rounded.MusicNote
    BrowserFilter.DOCUMENT -> Icons.Rounded.Description
    BrowserFilter.ARCHIVE -> Icons.Rounded.FolderZip
    BrowserFilter.FOLDER -> Icons.Rounded.Folder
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

private fun fileTypeLabel(obj: OpenListObject): String = when {
    obj.isFolder -> "文件夹"
    obj.isVideo -> "视频"
    obj.isImage -> "图片"
    obj.isAudio -> "音频"
    obj.isDocumentLike -> "文档"
    obj.isArchive -> "压缩包"
    else -> "文件"
}

private fun sanitizeProviderName(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return when (trimmed.lowercase(Locale.ROOT)) {
        "unknown", "none", "null", "n/a" -> null
        else -> trimmed
    }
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
    val sidebarState = LocalPadSidebarState.current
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
    var lastLoadedPath by remember(server.id) { mutableStateOf<String?>(null) }
    var rawObjects by remember(server.id) { mutableStateOf<List<OpenListObject>>(emptyList()) }
    var headerText by remember(server.id) { mutableStateOf("") }
    var readmeText by remember(server.id) { mutableStateOf("") }
    var canWrite by remember(server.id) { mutableStateOf(false) }
    var serverTotalCount by remember(server.id) { mutableStateOf(0L) }
    var providerName by remember(server.id) { mutableStateOf("") }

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
    var showSortMenu by remember { mutableStateOf(false) }
    var showAddMenu by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showServerSwitcherDialog by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var newFolderError by remember { mutableStateOf<String?>(null) }

    var passwordPromptPath by remember { mutableStateOf<String?>(null) }
    var passwordPromptMessage by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    var passwordVerifyError by remember { mutableStateOf<String?>(null) }
    var isVerifyingPassword by remember { mutableStateOf(false) }

    var contextMenuTarget by remember { mutableStateOf<OpenListObject?>(null) }
    var showExternalPlayerSheet by remember { mutableStateOf<Pair<String, OpenListObject>?>(null) }
    var renameTarget by remember { mutableStateOf<OpenListObject?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }

    var deleteTargets by remember { mutableStateOf<List<OpenListObject>>(emptyList()) }
    var alsoDeleteSiblingCover by remember { mutableStateOf(true) }

    var moveTargets by remember { mutableStateOf<List<OpenListObject>>(emptyList()) }

    // Multi-select batch mode
    var isSelecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isBatchBusy by remember { mutableStateOf(false) }

    // Upload progress banner
    var uploadStatusText by remember { mutableStateOf<String?>(null) }
    var uploadProgress by remember { mutableFloatStateOf(0f) }

    // Account for system gesture navigation bar inset so floating TabBar + MiniAudioPlayerBar never cover items
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val effectiveBottomPadding = bottomContentPadding + navBarBottom + 14.dp

    // External path navigation (from Favorites or Global Search)
    LaunchedEffect(externalNavigatePath) {
        val target = externalNavigatePath?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        currentPath = PathUtils.normalizePath(target)
        filterQuery = ""
        showInlineFilter = false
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
    val isRawCryptRemoteDir = activeRemoteCryptProfile != null

    // Track encrypted content active token for AppLock / recents privacy shield
    val privacyToken = remember { "browser-${UUID.randomUUID()}" }
    DisposableEffect(server.id, currentPath, isCryptDir) {
        container.appLockManager.setEncryptedContentActive(isCryptDir, privacyToken)
        onDispose {
            container.appLockManager.setEncryptedContentActive(false, privacyToken)
        }
    }

    val canGoUp = currentPath != rootPath && currentPath != "/"

    fun navigateToPath(targetPath: String) {
        val norm = PathUtils.normalizePath(targetPath)
        if (norm == currentPath) return
        currentPath = norm
        filterQuery = ""
        showInlineFilter = false
        selectedFilter = BrowserFilter.ALL
        isSelecting = false
        selectedIds = emptySet()
    }

    fun navigateUp() {
        if (!canGoUp) return
        val parent = PathUtils.parentPath(currentPath)
        val clamped = if (rootPath != "/" && !parent.startsWith(rootPath)) rootPath else parent
        navigateToPath(clamped)
    }

    // Android System Back: exit multi-select -> close inline filter -> navigate to parent folder
    BackHandler(enabled = isSelecting || showInlineFilter || canGoUp) {
        when {
            isSelecting -> {
                isSelecting = false
                selectedIds = emptySet()
            }
            showInlineFilter -> {
                showInlineFilter = false
                filterQuery = ""
            }
            canGoUp -> navigateUp()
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
                val label = engine?.decryptedLastComponent(acc, isDir = true) ?: seg
                list.add(BreadcrumbItem(acc, label))
            }
        }
        list
    }

    val currentFolderTitle = breadcrumbs.lastOrNull()?.label ?: server.displayName

    // Directory fetch with 401 auto-reauth, PasswordRequired/403 handling, Crypt name decryption, and VaultIndex update
    LaunchedEffect(server.id, currentPath, reloadNonce, cryptProfiles) {
        val doRefresh = forceServerRefresh
        forceServerRefresh = false
        val pathChanged = lastLoadedPath != currentPath
        if (pathChanged) {
            // Clear stale previous-directory state immediately on navigation
            rawObjects = emptyList()
            headerText = ""
            readmeText = ""
            canWrite = false
            serverTotalCount = 0L
            providerName = ""
            isLoading = true
        } else if (rawObjects.isEmpty() || !doRefresh) {
            isLoading = true
        } else {
            isRefreshing = true
        }
        errorMessage = null

        suspend fun fetchOnce(): FsListResponse {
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
            serverTotalCount = response.total.takeIf { it > 0L } ?: mapped.size.toLong()
            providerName = response.provider.trim()
            lastLoadedPath = currentPath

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
        } catch (e: CancellationException) {
            throw e
        } catch (e: OpenListApiError.PasswordRequired) {
            val target = e.path.ifBlank { currentPath }
            passwordInput = container.appState.folderPassword(server.id, target)
            passwordVerifyError = null
            passwordPromptPath = target
            passwordPromptMessage = e.message?.takeIf { it.isNotBlank() } ?: "该目录需要访问密码"
            errorMessage = passwordPromptMessage
        } catch (e: OpenListApiError.HttpStatus) {
            val msg = e.message.orEmpty()
            if (e.statusCode == 403 && (msg.contains("password", ignoreCase = true) || msg.contains("密码"))) {
                passwordInput = container.appState.folderPassword(server.id, currentPath)
                passwordVerifyError = null
                passwordPromptPath = currentPath
                passwordPromptMessage = msg.ifBlank { "该目录需要访问密码" }
                errorMessage = passwordPromptMessage
            } else {
                errorMessage = msg.takeIf { it.isNotBlank() } ?: "加载目录失败 (HTTP ${e.statusCode})"
            }
        } catch (e: OpenListApiError.ServerError) {
            val msg = e.message.orEmpty()
            if (e.code == 403 && (msg.contains("password", ignoreCase = true) || msg.contains("密码"))) {
                passwordInput = container.appState.folderPassword(server.id, currentPath)
                passwordVerifyError = null
                passwordPromptPath = currentPath
                passwordPromptMessage = msg.ifBlank { "该目录需要访问密码" }
                errorMessage = passwordPromptMessage
            } else {
                errorMessage = msg.takeIf { it.isNotBlank() } ?: "加载目录失败 (${e.code})"
            }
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

    val activeCategoryCount = remember(filterCounts) {
        BrowserFilter.entries.count { it != BrowserFilter.ALL && (filterCounts[it] ?: 0) > 0 }
    }
    val showCategoryFilterStrip = activeCategoryCount > 1 || selectedFilter != BrowserFilter.ALL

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
    val activeDownloadMap = remember(activeDownloads) {
        activeDownloads.associateBy { it.id }
    }

    val isCurrentDirFavorite = remember(favoriteKeySet, server.id, currentPath) {
        FavoriteItem.makeId(server.id, true, currentPath) in favoriteKeySet
    }

    // Unified upload executor guarding canWrite & raw crypt remote write safety
    fun uploadUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (!canWrite) {
            scope.launch { snackbarHostState.showSnackbar("当前目录没有写入权限") }
            return
        }
        if (isRawCryptRemoteDir) {
            scope.launch {
                snackbarHostState.showSnackbar("禁止向原始加密远端直接上传明文，请切换到 Crypt 挂载目录后再上传")
            }
            return
        }
        val targetDir = currentPath
        scope.launch {
            var successCount = 0
            var failCount = 0
            for ((idx, uri) in uris.withIndex()) {
                val displayName = resolveUriDisplayName(context, uri)
                    ?.replace('/', '_')
                    ?.replace('\\', '_')
                    ?: "upload_${System.currentTimeMillis()}_${idx + 1}.bin"
                uploadStatusText = "正在上传 (${idx + 1}/${uris.size})：$displayName"
                uploadProgress = 0f
                val remotePath = PathUtils.join(targetDir, displayName)
                val tempFile = File(context.cacheDir, "upload_${UUID.randomUUID()}_$displayName")
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(tempFile).use { output ->
                                input.copyTo(output)
                            }
                        } ?: error("无法读取所选文件")
                    }
                    suspend fun doUpload() {
                        container.appState.api(server).uploadFile(
                            remotePath = remotePath,
                            file = tempFile,
                            overwrite = true,
                            onProgress = { uploaded, total ->
                                if (total > 0L) {
                                    uploadProgress = (uploaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                }
                            },
                        )
                    }
                    try {
                        doUpload()
                    } catch (e: OpenListApiError.Unauthorized) {
                        if (container.appState.reauthenticateIfNeeded(server)) {
                            doUpload()
                        } else {
                            throw e
                        }
                    }
                    successCount++
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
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

    // Document picker (any file type) + Media picker
    val documentUploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        uploadUris(uris)
    }

    val mediaUploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(10),
    ) { uris: List<Uri> ->
        uploadUris(uris)
    }

    fun launchExternalPlayer(
        path: String,
        obj: OpenListObject,
        app: ExternalPlayerApp,
        fallbackToBuiltIn: (() -> Unit)? = null,
    ) {
        scope.launch {
            if (container.appState.cryptContext(server, path) != null) {
                if (fallbackToBuiltIn != null) {
                    fallbackToBuiltIn()
                } else {
                    snackbarHostState.showSnackbar("加密文件仅支持内置播放器播放")
                }
                return@launch
            }
            val localFile = container.offlineManager.localFileFast(server.id, path)
            if (localFile != null && localFile.isFile && localFile.exists()) {
                val result = ExternalPlayerLauncher.launchFile(context, app, localFile, obj.name)
                result.onFailure { err ->
                    if (fallbackToBuiltIn != null) {
                        fallbackToBuiltIn()
                    } else {
                        snackbarHostState.showSnackbar(err.message ?: "启动外部播放器失败")
                    }
                }
                return@launch
            }

            val api = container.appState.api(server)
            val pwd = container.appState.folderPassword(server.id, PathUtils.parentPath(path))
            val url = runCatching {
                val info = api.getFile(path, password = pwd)
                val raw = info.rawUrl.trim()
                if (raw.isNotEmpty()) {
                    PathUtils.resolveMediaUrl(raw, server.baseUrlString)
                } else {
                    PathUtils.resolveMediaUrl(
                        PathUtils.directFileUrl(server.baseUrlString, path, info.sign.ifEmpty { obj.sign }),
                        server.baseUrlString,
                    )
                }
            }.getOrNull() ?: PathUtils.resolveMediaUrl(
                PathUtils.directFileUrl(server.baseUrlString, path, obj.sign),
                server.baseUrlString,
            )

            if (url.isNullOrBlank()) {
                if (fallbackToBuiltIn != null) {
                    fallbackToBuiltIn()
                } else {
                    snackbarHostState.showSnackbar("无法获取有效的 HTTP/HTTPS 视频播放链接")
                }
                return@launch
            }
            val result = ExternalPlayerLauncher.launch(context, app, url, obj.name)
            result.onFailure { err ->
                if (fallbackToBuiltIn != null) {
                    fallbackToBuiltIn()
                } else {
                    snackbarHostState.showSnackbar(err.message ?: "启动外部播放器失败")
                }
            }
        }
    }

    // Audio queue builder: [idx-20..idx+20], resolving tapped track via api.getFile for signed/password URLs
    fun openAudioFile(tappedObj: OpenListObject) {
        val audioList = displayedObjects.filter { it.isAudio }
        val tappedIndex = audioList.indexOfFirst { it.id == tappedObj.id }
        if (tappedIndex < 0) return
        val start = maxOf(0, tappedIndex - 20)
        val endInclusive = minOf(audioList.lastIndex, tappedIndex + 20)
        val slice = audioList.subList(start, endInclusive + 1)
        val relativeStart = tappedIndex - start
        val pwd = container.appState.folderPassword(server.id, currentPath)

        scope.launch {
            val api = container.appState.api(server)
            val tracks = withContext(Dispatchers.IO) {
                slice.mapIndexedNotNull { idx, audioObj ->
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
                            // Resolve via api.getFile for the tapped track or password-protected folders
                            val base = server.normalizedBaseUrl ?: server.baseUrlString
                            val resolvedUrl = if (idx == relativeStart || pwd.isNotEmpty() || audioObj.sign.isEmpty()) {
                                runCatching {
                                    val info = api.getFile(fullPath, password = pwd)
                                    val raw = info.rawUrl.trim()
                                    if (raw.isNotEmpty()) {
                                        PathUtils.resolveMediaUrl(raw, base)
                                    } else {
                                        PathUtils.resolveMediaUrl(
                                            PathUtils.directFileUrl(
                                                serverBase = base,
                                                path = fullPath,
                                                sign = info.sign.ifEmpty { audioObj.sign },
                                            ),
                                            base,
                                        )
                                    }
                                }.getOrNull()
                            } else {
                                null
                            } ?: PathUtils.resolveMediaUrl(
                                PathUtils.directFileUrl(
                                    serverBase = base,
                                    path = fullPath,
                                    sign = audioObj.sign,
                                ),
                                base,
                            )
                            if (!resolvedUrl.isNullOrBlank()) {
                                AudioTrackItem(
                                    id = "${server.id}|$fullPath",
                                    serverId = server.id,
                                    serverName = server.displayName,
                                    path = fullPath,
                                    title = audioObj.name,
                                    url = resolvedUrl,
                                    headers = api.authHeadersForUrl(resolvedUrl),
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
            navigateToPath(fullPath)
            return
        }
        val localFile = container.offlineManager.localFileFast(server.id, fullPath)
        when {
            obj.isVideo -> {
                val playlist = displayedObjects
                    .filter { it.isVideo }
                    .map { PathUtils.join(currentPath, it.wireName) to it }
                val preferred = settings.preferredPlayer
                val isTargetCrypt = container.appState.cryptContext(server, fullPath) != null
                if (localFile == null &&
                    !isTargetCrypt &&
                    preferred != ExternalPlayerApp.SYSTEM &&
                    ExternalPlayerLauncher.isInstalled(context, preferred)
                ) {
                    launchExternalPlayer(
                        path = fullPath,
                        obj = obj,
                        app = preferred,
                        fallbackToBuiltIn = { onOpenVideo(fullPath, obj, playlist, null) },
                    )
                } else {
                    onOpenVideo(fullPath, obj, playlist, localFile)
                }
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

    fun enqueueOfflineDownload(obj: OpenListObject, showToast: Boolean = true) {
        if (obj.isFolder) return
        val fullPath = PathUtils.join(currentPath, obj.wireName)
        val cryptCtx = container.appState.cryptContext(server, fullPath)
        if (cryptCtx != null) {
            container.offlineManager.enqueueCryptDirect(cryptCtx, fullPath, obj)
        } else {
            val pwd = container.appState.folderPassword(server.id, currentPath)
            container.offlineManager.enqueue(server, fullPath, obj, folderPassword = pwd)
        }
        if (showToast) {
            scope.launch {
                snackbarHostState.showSnackbar("已加入离线下载：${obj.name}")
            }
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
                        PathUtils.resolveMediaUrl(raw, server.baseUrlString)
                    } else {
                        PathUtils.resolveMediaUrl(
                            PathUtils.directFileUrl(server.baseUrlString, fullPath, info.sign.ifEmpty { obj.sign }),
                            server.baseUrlString,
                        )
                    }
                }.getOrNull() ?: PathUtils.resolveMediaUrl(
                    PathUtils.directFileUrl(server.baseUrlString, fullPath, obj.sign),
                    server.baseUrlString,
                )
                val sanitized = resolved?.let { PathUtils.sanitizedShareUrl(it) }
                if (!sanitized.isNullOrBlank()) {
                    urls.add(sanitized)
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

    // Pinch gesture accumulator for grid column switching (2 <-> 3 <-> 4)
    var pinchAccumulator by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current
    var headerHeightDp by remember { mutableStateOf(if (layoutInfo.isTabletOrWide) 84.dp else 158.dp) }
    val pullRefreshState = rememberPullToRefreshState()

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            AmbientGlassBackground()

            // Main directory content with pull-to-refresh scrolling underneath floating Liquid Glass chrome
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                state = pullRefreshState,
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullRefreshState,
                        isRefreshing = isRefreshing,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = headerHeightDp),
                    )
                },
                onRefresh = {
                    forceServerRefresh = true
                    reloadNonce++
                },
                modifier = Modifier.fillMaxSize(),
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val availableWidthDp = maxWidth.value.roundToInt()

                    when {
                        isLoading && rawObjects.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = headerHeightDp, bottom = effectiveBottomPadding),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassCard(cornerRadius = 18.dp) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(28.dp),
                                            strokeWidth = 2.5.dp,
                                            color = colors.accent,
                                        )
                                        Spacer(modifier = Modifier.height(10.dp))
                                        Text(
                                            text = "正在加载目录...",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.secondaryLabel,
                                        )
                                    }
                                }
                            }
                        }
                        errorMessage != null && rawObjects.isEmpty() -> {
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
                                GlassCard(
                                    modifier = Modifier
                                        .widthIn(max = 480.dp)
                                        .fillMaxWidth(),
                                    cornerRadius = 20.dp,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(22.dp),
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
                                            textAlign = TextAlign.Center,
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
                                            if (errorMessage?.contains("密码") == true) {
                                                TextButton(
                                                    onClick = {
                                                        passwordInput = container.appState.folderPassword(server.id, currentPath)
                                                        passwordVerifyError = null
                                                        passwordPromptPath = currentPath
                                                    },
                                                ) {
                                                    Text("输入密码", color = colors.accent, fontWeight = FontWeight.SemiBold)
                                                }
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
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = headerHeightDp, bottom = effectiveBottomPadding),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassCard(cornerRadius = 20.dp) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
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
                        }
                        settings.layoutMode == BrowserLayoutMode.GRID -> {
                            val compact = settings.compactMediaWall
                            val cols = AdaptiveLayoutMath.browserGridColumns(
                                availableWidthDp = availableWidthDp,
                                userColumns = settings.gridColumnCount,
                                compactWall = compact,
                            )
                            val gridSpacing = when {
                                compact -> 4.dp
                                layoutInfo.isTabletOrWide -> 16.dp
                                else -> 12.dp
                            }
                            val horizontalPad = if (compact) 4.dp else layoutInfo.contentHorizontalPadding

                            LazyVerticalGrid(
                                columns = GridCells.Fixed(cols),
                                contentPadding = PaddingValues(
                                    start = horizontalPad,
                                    end = horizontalPad,
                                    top = headerHeightDp + 6.dp,
                                    bottom = effectiveBottomPadding + if (isSelecting && !layoutInfo.isTabletOrWide) 76.dp else 0.dp,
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
                                    val isFav = FavoriteItem.makeId(server.id, obj.isFolder, fullPath) in favoriteKeySet
                                    val isOffline = fullPath in offlinePathSet
                                    val downloadId = OfflineFileRecord.makeId(server.id, fullPath)
                                    val activeTask = activeDownloadMap[downloadId]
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
                                        downloadProgress = activeTask?.progress?.toFloat(),
                                        isSelecting = isSelecting,
                                        isSelected = isSelected,
                                        isCompactWall = compact,
                                        isTabletOrWide = layoutInfo.isTabletOrWide,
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

                                item(span = { GridItemSpan(maxLineSpan) }, key = "footer_summary") {
                                    DirectoryFooterPill(
                                        shownCount = displayedObjects.size,
                                        totalCount = serverTotalCount,
                                        provider = providerName,
                                        canWrite = canWrite,
                                    )
                                }
                            }
                        }
                        else -> {
                            // Unified iOS 26 SpecularCard(22.dp) for <= 200 items, virtualized translucent fallback for > 200 items
                            val listHorizontalPad = layoutInfo.contentHorizontalPadding
                            val showWideColumns = layoutInfo.isTabletOrWide && availableWidthDp >= 640
                            val useUnifiedSpecularCard = displayedObjects.size <= 200

                            LazyColumn(
                                contentPadding = PaddingValues(
                                    start = listHorizontalPad,
                                    end = listHorizontalPad,
                                    top = headerHeightDp + 6.dp,
                                    bottom = effectiveBottomPadding + if (isSelecting && !layoutInfo.isTabletOrWide) 76.dp else 0.dp,
                                ),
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
                                            modifier = Modifier.padding(bottom = 10.dp),
                                        )
                                    }
                                }

                                if (showWideColumns) {
                                    item(key = "list_column_header") {
                                        PadTableColumnHeader(
                                            isSelecting = isSelecting,
                                            sortField = settings.sortField,
                                            sortAscending = settings.sortAscending,
                                            onSelectSort = { clickedField ->
                                                container.appState.updateSettings { current ->
                                                    if (current.sortField == clickedField) {
                                                        current.copy(sortAscending = !current.sortAscending)
                                                    } else {
                                                        current.copy(
                                                            sortField = clickedField,
                                                            sortAscending = clickedField == SortField.NAME,
                                                        )
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }

                                if (useUnifiedSpecularCard) {
                                    item(key = "specular_file_list") {
                                        SpecularCard(
                                            cornerRadius = 22.dp,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            displayedObjects.forEachIndexed { idx, obj ->
                                                val fullPath = PathUtils.join(currentPath, obj.wireName)
                                                val hist = historyMap[fullPath]
                                                val isFav = FavoriteItem.makeId(server.id, obj.isFolder, fullPath) in favoriteKeySet
                                                val isOffline = fullPath in offlinePathSet
                                                val downloadId = OfflineFileRecord.makeId(server.id, fullPath)
                                                val activeTask = activeDownloadMap[downloadId]
                                                val isSelected = obj.id in selectedIds
                                                val siblingCover = coverPairing.videoToCoverPath[obj.id]
                                                val isFirst = idx == 0
                                                val isLast = idx == displayedObjects.lastIndex

                                                BrowserGroupedListRow(
                                                    container = container,
                                                    server = server,
                                                    fullPath = fullPath,
                                                    obj = obj,
                                                    history = hist,
                                                    isFavorite = isFav,
                                                    isOffline = isOffline,
                                                    downloadProgress = activeTask?.progress?.toFloat(),
                                                    isSelecting = isSelecting,
                                                    isSelected = isSelected,
                                                    siblingCoverPath = siblingCover,
                                                    thumbRefreshNonce = thumbRefreshNonce,
                                                    showWideColumns = showWideColumns,
                                                    isPadTableStyle = layoutInfo.isTabletOrWide,
                                                    insideSpecularCard = true,
                                                    isFirst = isFirst,
                                                    isLast = isLast,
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
                                        }
                                    }
                                } else {
                                    itemsIndexed(items = displayedObjects, key = { _, it -> it.id }) { idx, obj ->
                                        val fullPath = PathUtils.join(currentPath, obj.wireName)
                                        val hist = historyMap[fullPath]
                                        val isFav = FavoriteItem.makeId(server.id, obj.isFolder, fullPath) in favoriteKeySet
                                        val isOffline = fullPath in offlinePathSet
                                        val downloadId = OfflineFileRecord.makeId(server.id, fullPath)
                                        val activeTask = activeDownloadMap[downloadId]
                                        val isSelected = obj.id in selectedIds
                                        val siblingCover = coverPairing.videoToCoverPath[obj.id]
                                        val isFirst = idx == 0
                                        val isLast = idx == displayedObjects.lastIndex

                                        BrowserGroupedListRow(
                                            container = container,
                                            server = server,
                                            fullPath = fullPath,
                                            obj = obj,
                                            history = hist,
                                            isFavorite = isFav,
                                            isOffline = isOffline,
                                            downloadProgress = activeTask?.progress?.toFloat(),
                                            isSelecting = isSelecting,
                                            isSelected = isSelected,
                                            siblingCoverPath = siblingCover,
                                            thumbRefreshNonce = thumbRefreshNonce,
                                            showWideColumns = showWideColumns,
                                            isPadTableStyle = layoutInfo.isTabletOrWide,
                                            insideSpecularCard = false,
                                            isFirst = isFirst,
                                            isLast = isLast,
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
                                            modifier = Modifier.padding(top = 12.dp),
                                        )
                                    }
                                }

                                item(key = "footer_summary") {
                                    DirectoryFooterPill(
                                        shownCount = displayedObjects.size,
                                        totalCount = serverTotalCount,
                                        provider = providerName,
                                        canWrite = canWrite,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        overlay = {
            val selectedObjects = remember(displayedObjects, selectedIds) {
                displayedObjects.filter { it.id in selectedIds }
            }
            val hasSelectedFiles = remember(selectedObjects) { selectedObjects.any { !it.isFolder } }

            // Shared menu composables so Pad and Phone preserve identical functionality with zero drift
            @Composable
            fun SortDropdownMenuContent() {
                DropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { showSortMenu = false },
                    containerColor = colors.glassCapsuleSurface,
                ) {
                    for (field in SortField.entries) {
                        DropdownMenuItem(
                            text = {
                                val mark = if (settings.sortField == field) "✓ " else ""
                                Text("${mark}按${field.label}排序")
                            },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null) },
                            onClick = {
                                showSortMenu = false
                                container.appState.updateSettings { it.copy(sortField = field) }
                            },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(if (settings.sortAscending) "当前：升序 ↑" else "当前：降序 ↓") },
                        leadingIcon = {
                            Icon(
                                if (settings.sortAscending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            showSortMenu = false
                            container.appState.updateSettings { it.copy(sortAscending = !it.sortAscending) }
                        },
                    )
                }
            }

            @Composable
            fun AddDropdownMenuContent() {
                DropdownMenu(
                    expanded = showAddMenu,
                    onDismissRequest = { showAddMenu = false },
                    containerColor = colors.glassCapsuleSurface,
                ) {
                    if (!isRawCryptRemoteDir) {
                        DropdownMenuItem(
                            text = { Text("上传文件") },
                            leadingIcon = { Icon(Icons.Rounded.UploadFile, contentDescription = null) },
                            onClick = {
                                showAddMenu = false
                                documentUploadLauncher.launch(arrayOf("*/*"))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("上传照片/视频") },
                            leadingIcon = { Icon(Icons.Rounded.CloudUpload, contentDescription = null) },
                            onClick = {
                                showAddMenu = false
                                mediaUploadLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                                )
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("新建文件夹") },
                        leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
                        onClick = {
                            showAddMenu = false
                            newFolderName = ""
                            newFolderError = null
                            showCreateFolderDialog = true
                        },
                    )
                }
            }

            @Composable
            fun OverflowDropdownMenuContent(includePadQuickShortcuts: Boolean) {
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = { showOverflowMenu = false },
                    containerColor = colors.glassCapsuleSurface,
                ) {
                    if (includePadQuickShortcuts) {
                        if (server.allowMediaLibrary) {
                            DropdownMenuItem(
                                text = { Text("媒体库") },
                                leadingIcon = { Icon(Icons.Rounded.VideoLibrary, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    onOpenMediaLibrary()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("全局搜索") },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            onClick = {
                                showOverflowMenu = false
                                onOpenSearch(currentPath)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (showInlineFilter) "隐藏目录筛选" else "筛选当前目录") },
                        leadingIcon = { Icon(Icons.Rounded.FilterList, contentDescription = null) },
                        onClick = {
                            showOverflowMenu = false
                            showInlineFilter = !showInlineFilter
                            if (!showInlineFilter) filterQuery = ""
                        },
                    )
                    if (canWrite) {
                        DropdownMenuItem(
                            text = { Text("新建文件夹") },
                            leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
                            onClick = {
                                showOverflowMenu = false
                                newFolderName = ""
                                newFolderError = null
                                showCreateFolderDialog = true
                            },
                        )
                        if (!isRawCryptRemoteDir) {
                            DropdownMenuItem(
                                text = { Text("上传文件") },
                                leadingIcon = { Icon(Icons.Rounded.UploadFile, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    documentUploadLauncher.launch(arrayOf("*/*"))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("上传照片/视频") },
                                leadingIcon = { Icon(Icons.Rounded.CloudUpload, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    mediaUploadLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                                    )
                                },
                            )
                        }
                    }
                    DropdownMenuItem(
                        text = {
                            Text(if (settings.pairSiblingVideoCovers) "✓ 同名封面配对" else "同名封面配对")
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

            // Apple iOS 26 / iPadOS 26 Floating Liquid Glass Header Stack (live GPU refraction over scrolling files)
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { size ->
                        headerHeightDp = with(density) { size.height.toDp() }
                    },
            ) {
                if (layoutInfo.isTabletOrWide) {
                    // iPadOS 26: Single frameless PadFloatingToolbar (zero boxed header / divider seam / duplicate pills)
                    if (isSelecting) {
                        PadFloatingToolbar(
                            title = "已选择 ${selectedIds.size} 项",
                            subtitle = if (displayedObjects.isNotEmpty()) "共 ${displayedObjects.size} 项" else null,
                            leading = {
                                if (sidebarState.hasPersistentSidebar && !sidebarState.isSidebarExpanded) {
                                    PadSidebarToggleButton()
                                }
                                GlassPill(
                                    onClick = {
                                        isSelecting = false
                                        selectedIds = emptySet()
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = "取消",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = colors.accent,
                                    )
                                }
                            },
                            trailing = {
                                GlassPill(
                                    chromaticAberration = false,
                                    onClick = {
                                        val allIds = displayedObjects.map { it.id }.toSet()
                                        selectedIds = if (selectedIds.size == allIds.size && allIds.isNotEmpty()) {
                                            emptySet()
                                        } else {
                                            allIds
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = if (selectedIds.size == displayedObjects.size && displayedObjects.isNotEmpty()) "全不选" else "全选",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = colors.accent,
                                    )
                                }
                                GlassCapsule(
                                    chromaticAberration = true,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    if (isBatchBusy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.accent,
                                        )
                                    }
                                    BatchBarAction(
                                        icon = Icons.Rounded.Star,
                                        label = "收藏",
                                        tint = colors.warning,
                                        enabled = !isBatchBusy && selectedObjects.isNotEmpty(),
                                        onClick = {
                                            scope.launch {
                                                isBatchBusy = true
                                                try {
                                                    for (obj in selectedObjects) {
                                                        val p = PathUtils.join(currentPath, obj.wireName)
                                                        if (!container.appState.isFavorite(server.id, obj.isFolder, p)) {
                                                            container.appState.toggleFavorite(server, p, obj)
                                                        }
                                                    }
                                                    isSelecting = false
                                                    selectedIds = emptySet()
                                                    snackbarHostState.showSnackbar("已收藏所选 ${selectedObjects.size} 项")
                                                } finally {
                                                    isBatchBusy = false
                                                }
                                            }
                                        },
                                    )
                                    BatchBarAction(
                                        icon = Icons.Rounded.Download,
                                        label = "离线",
                                        tint = colors.teal,
                                        enabled = !isBatchBusy && hasSelectedFiles,
                                        onClick = {
                                            val files = selectedObjects.filter { !it.isFolder }
                                            for (fileObj in files) {
                                                enqueueOfflineDownload(fileObj, showToast = false)
                                            }
                                            isSelecting = false
                                            selectedIds = emptySet()
                                            scope.launch {
                                                snackbarHostState.showSnackbar("已加入 ${files.size} 个离线下载任务")
                                            }
                                        },
                                    )
                                    BatchBarAction(
                                        icon = Icons.Rounded.Link,
                                        label = "直链",
                                        tint = colors.accent,
                                        enabled = !isBatchBusy && hasSelectedFiles,
                                        onClick = {
                                            copyDirectLinks(selectedObjects)
                                            isSelecting = false
                                            selectedIds = emptySet()
                                        },
                                    )
                                    if (canWrite) {
                                        BatchBarAction(
                                            icon = Icons.AutoMirrored.Rounded.DriveFileMove,
                                            label = "移动",
                                            tint = colors.brandAccent,
                                            enabled = !isBatchBusy && selectedObjects.isNotEmpty(),
                                            onClick = { moveTargets = selectedObjects },
                                        )
                                        BatchBarAction(
                                            icon = Icons.Rounded.Delete,
                                            label = "删除",
                                            tint = colors.danger,
                                            enabled = !isBatchBusy && selectedObjects.isNotEmpty(),
                                            onClick = {
                                                alsoDeleteSiblingCover = true
                                                deleteTargets = selectedObjects
                                            },
                                        )
                                    }
                                }
                            },
                        )
                    } else {
                        val rootDisplayLabel = if (server.displayName.equals("OpenList", ignoreCase = true)) {
                            "全部文件"
                        } else {
                            server.displayName
                        }
                        val rootDisplayTitle = if (rootPath == "/") rootDisplayLabel else currentFolderTitle

                        val padBreadcrumbScroll = rememberScrollState()
                        LaunchedEffect(currentPath, breadcrumbs.size) {
                            if (canGoUp) {
                                padBreadcrumbScroll.animateScrollTo(padBreadcrumbScroll.maxValue)
                            }
                        }

                        PadFloatingToolbar(
                            title = rootDisplayTitle,
                            subtitle = null,
                            leading = when {
                                canGoUp -> {
                                    {
                                        if (sidebarState.hasPersistentSidebar && !sidebarState.isSidebarExpanded) {
                                            PadSidebarToggleButton()
                                        }
                                        GlassCircle(
                                            size = 36.dp,
                                            chromaticAberration = false,
                                            onClick = { navigateUp() },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.ArrowBackIosNew,
                                                contentDescription = "返回上级",
                                                tint = colors.accent,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                                layoutInfo.isExpanded -> null
                                else -> {
                                    // Medium rail layout has no sidebar server list; keep compact switcher accessible
                                    {
                                        GlassPill(
                                            chromaticAberration = false,
                                            onClick = { showServerSwitcherDialog = true },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Dns,
                                                contentDescription = "切换服务器",
                                                tint = colors.accent,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Icon(
                                                imageVector = Icons.Rounded.UnfoldMore,
                                                contentDescription = null,
                                                tint = colors.secondaryLabel,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            },
                            titleContent = if (canGoUp) {
                                {
                                    if (isCryptDir) {
                                        GlassPill(
                                            tint = colors.success,
                                            chromaticAberration = false,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Lock,
                                                contentDescription = null,
                                                tint = colors.success,
                                                modifier = Modifier.size(12.dp),
                                            )
                                            Text(
                                                text = if (isRawCryptRemoteDir) "已解密" else "Crypt",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = colors.success,
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .horizontalScroll(padBreadcrumbScroll),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        breadcrumbs.forEachIndexed { idx, crumb ->
                                            val isLast = idx == breadcrumbs.lastIndex
                                            val crumbLabel = if (idx == 0 && rootPath == "/") rootDisplayLabel else crumb.label
                                            if (isLast) {
                                                Text(
                                                    text = crumbLabel,
                                                    style = MaterialTheme.typography.titleMedium.copy(
                                                        fontSize = 18.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        letterSpacing = (-0.2).sp,
                                                    ),
                                                    color = colors.label,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                                )
                                            } else {
                                                Text(
                                                    text = crumbLabel,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        fontSize = 15.sp,
                                                        fontWeight = FontWeight.Medium,
                                                    ),
                                                    color = colors.secondaryLabel,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .clickable { navigateToPath(crumb.path) }
                                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                                )
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                                    contentDescription = null,
                                                    tint = colors.tertiaryLabel,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                null
                            },
                            trailing = {
                                // Standalone circular Search orb matching iOS 26 floating Liquid Glass
                                GlassCircle(
                                    size = 40.dp,
                                    tint = if (showInlineFilter) colors.accent else null,
                                    chromaticAberration = true,
                                    onClick = {
                                        showInlineFilter = !showInlineFilter
                                        if (!showInlineFilter) filterQuery = ""
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = "搜索当前目录",
                                        tint = colors.accent,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }

                                // Refined action capsule cluster (View Toggle | Sort | + | …)
                                GlassCapsule(
                                    modifier = Modifier.height(40.dp),
                                    chromaticAberration = true,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    // View-mode toggle (Grid / List)
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                val nextMode = if (settings.layoutMode == BrowserLayoutMode.GRID) {
                                                    BrowserLayoutMode.LIST
                                                } else {
                                                    BrowserLayoutMode.GRID
                                                }
                                                container.appState.updateSettings { it.copy(layoutMode = nextMode) }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = if (settings.layoutMode == BrowserLayoutMode.GRID) {
                                                Icons.AutoMirrored.Rounded.ViewList
                                            } else {
                                                Icons.Rounded.GridView
                                            },
                                            contentDescription = "切换视图",
                                            tint = colors.accent,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }

                                    // Sort trigger
                                    Box {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .clickable { showSortMenu = true },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.SwapVert,
                                                contentDescription = "排序",
                                                tint = colors.accent,
                                                modifier = Modifier.size(19.dp),
                                            )
                                        }
                                        SortDropdownMenuContent()
                                    }

                                    // Create / Upload trigger
                                    if (canWrite) {
                                        Box {
                                            Box(
                                                modifier = Modifier
                                                    .size(32.dp)
                                                    .clip(CircleShape)
                                                    .clickable { showAddMenu = true },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Add,
                                                    contentDescription = "上传与新建",
                                                    tint = colors.accent,
                                                    modifier = Modifier.size(19.dp),
                                                )
                                            }
                                            AddDropdownMenuContent()
                                        }
                                    }

                                    // Overflow menu trigger
                                    Box {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .clickable { showOverflowMenu = true },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.MoreHoriz,
                                                contentDescription = "更多操作",
                                                tint = colors.accent,
                                                modifier = Modifier.size(19.dp),
                                            )
                                        }
                                        OverflowDropdownMenuContent(includePadQuickShortcuts = true)
                                    }
                                }
                            },
                        )
                    }
                } else {
                    // Phone (COMPACT): Preserve existing iOS 26 GlassTopBar + breadcrumb/action bar 100% intact
                    if (isSelecting) {
                        GlassTopBar(
                            title = "已选 ${selectedIds.size} 项",
                            centerTitle = true,
                            leading = {
                                GlassPill(
                                    onClick = {
                                        isSelecting = false
                                        selectedIds = emptySet()
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = "取消",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = colors.accent,
                                    )
                                }
                            },
                            trailing = {
                                GlassPill(
                                    chromaticAberration = true,
                                    onClick = {
                                        val allIds = displayedObjects.map { it.id }.toSet()
                                        selectedIds = if (selectedIds.size == allIds.size && allIds.isNotEmpty()) {
                                            emptySet()
                                        } else {
                                            allIds
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = if (selectedIds.size == displayedObjects.size && displayedObjects.isNotEmpty()) "全不选" else "全选",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = colors.accent,
                                    )
                                }
                            },
                        )
                    } else {
                        GlassTopBar(
                            title = currentFolderTitle,
                            subtitle = if (isCryptDir) {
                                if (isRawCryptRemoteDir) "Crypt 已解密" else "Crypt 挂载"
                            } else {
                                null
                            },
                            centerTitle = true,
                            leading = {
                                if (canGoUp) {
                                    GlassCircle(
                                        size = 36.dp,
                                        onClick = { navigateUp() },
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                            contentDescription = "返回上级",
                                            tint = colors.accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                } else {
                                    GlassCircle(
                                        size = 36.dp,
                                        onClick = { showServerSwitcherDialog = true },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Dns,
                                            contentDescription = "切换服务器",
                                            tint = colors.accent,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                }
                            },
                            trailing = {
                                Box {
                                    GlassCircle(
                                        size = 36.dp,
                                        onClick = { showOverflowMenu = true },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreHoriz,
                                            contentDescription = "更多操作",
                                            tint = colors.accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    OverflowDropdownMenuContent(includePadQuickShortcuts = false)
                                }
                            },
                        )
                    }

                    // Phone Floating Liquid Glass Breadcrumb / Server Pill + Quick-Action GlassCapsule Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (breadcrumbs.size > 1 || isCryptDir) {
                                if (isCryptDir) {
                                    GlassPill(
                                        tint = colors.success,
                                        chromaticAberration = true,
                                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Lock,
                                            contentDescription = null,
                                            tint = colors.success,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = if (isRawCryptRemoteDir) "Crypt 已解密" else "Crypt 挂载",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.success,
                                        )
                                    }
                                }

                                breadcrumbs.forEachIndexed { idx, crumb ->
                                    val isLast = idx == breadcrumbs.lastIndex
                                    GlassPill(
                                        tint = if (isLast) colors.accent else null,
                                        chromaticAberration = isLast,
                                        onClick = if (!isLast) {
                                            { navigateToPath(crumb.path) }
                                        } else {
                                            null
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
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
                                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium,
                                            ),
                                            color = if (isLast) colors.accent else colors.label,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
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
                            } else {
                                GlassPill(
                                    chromaticAberration = true,
                                    onClick = { showServerSwitcherDialog = true },
                                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Dns,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = server.displayName,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.UnfoldMore,
                                        contentDescription = "切换服务器",
                                        tint = colors.secondaryLabel,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }

                        if (!isSelecting) {
                            GlassCapsule(
                                chromaticAberration = true,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            ) {
                                if (server.allowMediaLibrary) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable(onClick = onOpenMediaLibrary),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.VideoLibrary,
                                            contentDescription = "媒体库",
                                            tint = colors.accent,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .clickable { onOpenSearch(currentPath) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = "全局搜索",
                                        tint = colors.accent,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            val nextMode = if (settings.layoutMode == BrowserLayoutMode.GRID) {
                                                BrowserLayoutMode.LIST
                                            } else {
                                                BrowserLayoutMode.GRID
                                            }
                                            container.appState.updateSettings { it.copy(layoutMode = nextMode) }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (settings.layoutMode == BrowserLayoutMode.GRID) {
                                            Icons.AutoMirrored.Rounded.ViewList
                                        } else {
                                            Icons.Rounded.GridView
                                        },
                                        contentDescription = "切换视图",
                                        tint = colors.accent,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }

                                Box {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .clickable { showSortMenu = true },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Sort,
                                            contentDescription = "排序",
                                            tint = colors.accent,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                    SortDropdownMenuContent()
                                }

                                if (canWrite && !isRawCryptRemoteDir) {
                                    Box {
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .clip(CircleShape)
                                                .clickable { showAddMenu = true },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Add,
                                                contentDescription = "上传与新建",
                                                tint = colors.accent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        AddDropdownMenuContent()
                                    }
                                }
                            }
                        }
                    }
                }

                // Inline Liquid Glass search field smoothly revealed beneath PadFloatingToolbar on Pad
                if (layoutInfo.isTabletOrWide) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showInlineFilter,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp)
                                .liquidGlass(
                                    shape = CircleShape,
                                    elevated = true,
                                    chromaticAberration = true,
                                )
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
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
                                            text = "搜索当前目录文件名…",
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
                            Text(
                                text = "关闭",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.accent,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        filterQuery = ""
                                        showInlineFilter = false
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                // Floating Liquid Glass category filter pills (hidden automatically when <= 1 non-empty category)
                if (showCategoryFilterStrip) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(BrowserFilter.entries) { filter ->
                            val count = filterCounts[filter] ?: 0
                            val selected = selectedFilter == filter
                            if (filter == BrowserFilter.ALL || count > 0 || selected) {
                                GlassPill(
                                    tint = if (selected) colors.accent else null,
                                    chromaticAberration = selected,
                                    onClick = { selectedFilter = filter },
                                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp),
                                ) {
                                    Icon(
                                        imageVector = filterIcon(filter),
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = "${filter.label} $count",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = if (selected) colors.accent else colors.label,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                // Upload progress floating Liquid Glass banner
                androidx.compose.animation.AnimatedVisibility(visible = uploadStatusText != null) {
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp),
                        cornerRadius = 16.dp,
                        tint = colors.accent,
                        useBackdrop = true,
                        elevated = true,
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = uploadStatusText.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = colors.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${(uploadProgress * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.accent,
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { uploadProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = colors.accent,
                                trackColor = colors.separator,
                            )
                        }
                    }
                }

                // Phone collapsible inline Liquid Glass filter capsule
                if (!layoutInfo.isTabletOrWide) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showInlineFilter,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = layoutInfo.contentHorizontalPadding, vertical = 4.dp)
                                .liquidGlass(
                                    shape = CircleShape,
                                    elevated = true,
                                    chromaticAberration = true,
                                )
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FilterList,
                                contentDescription = null,
                                tint = colors.accent,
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
                                            text = "筛选当前目录文件名…",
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
                }
            }

            // Phone Floating Liquid Glass multi-select action bar (Pad embeds batch actions directly in PadFloatingToolbar)
            androidx.compose.animation.AnimatedVisibility(
                visible = isSelecting && !layoutInfo.isTabletOrWide,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        bottom = effectiveBottomPadding - 2.dp,
                        start = layoutInfo.contentHorizontalPadding,
                        end = layoutInfo.contentHorizontalPadding,
                    ),
            ) {
                GlassFloatingBar(
                    chromaticAberration = true,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                    modifier = Modifier.widthIn(max = 600.dp),
                ) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accent.copy(alpha = if (colors.isDark) 0.24f else 0.14f))
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        ) {
                            if (isBatchBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accent,
                                )
                            } else {
                                Text(
                                    text = "已选 ${selectedObjects.size}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.accent,
                                )
                            }
                        }
                        BatchBarAction(
                            icon = Icons.Rounded.Star,
                            label = "收藏",
                            tint = colors.warning,
                            enabled = !isBatchBusy && selectedObjects.isNotEmpty(),
                            onClick = {
                                scope.launch {
                                    isBatchBusy = true
                                    try {
                                        for (obj in selectedObjects) {
                                            val p = PathUtils.join(currentPath, obj.wireName)
                                            if (!container.appState.isFavorite(server.id, obj.isFolder, p)) {
                                                container.appState.toggleFavorite(server, p, obj)
                                            }
                                        }
                                        isSelecting = false
                                        selectedIds = emptySet()
                                        snackbarHostState.showSnackbar("已收藏所选 ${selectedObjects.size} 项")
                                    } finally {
                                        isBatchBusy = false
                                    }
                                }
                            },
                        )
                        BatchBarAction(
                            icon = Icons.Rounded.Download,
                            label = "离线",
                            tint = colors.teal,
                            enabled = !isBatchBusy && hasSelectedFiles,
                            onClick = {
                                val files = selectedObjects.filter { !it.isFolder }
                                for (fileObj in files) {
                                    enqueueOfflineDownload(fileObj, showToast = false)
                                }
                                isSelecting = false
                                selectedIds = emptySet()
                                scope.launch {
                                    snackbarHostState.showSnackbar("已加入 ${files.size} 个离线下载任务")
                                }
                            },
                        )
                        BatchBarAction(
                            icon = Icons.Rounded.Link,
                            label = "直链",
                            tint = colors.accent,
                            enabled = !isBatchBusy && hasSelectedFiles,
                            onClick = {
                                copyDirectLinks(selectedObjects)
                                isSelecting = false
                                selectedIds = emptySet()
                            },
                        )
                        if (canWrite) {
                            BatchBarAction(
                                icon = Icons.AutoMirrored.Rounded.DriveFileMove,
                                label = "移动",
                                tint = colors.brandAccent,
                                enabled = !isBatchBusy && selectedObjects.isNotEmpty(),
                                onClick = { moveTargets = selectedObjects },
                            )
                            BatchBarAction(
                                icon = Icons.Rounded.Delete,
                                label = "删除",
                                tint = colors.danger,
                                enabled = !isBatchBusy && selectedObjects.isNotEmpty(),
                                onClick = {
                                    alsoDeleteSiblingCover = true
                                    deleteTargets = selectedObjects
                                },
                            )
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = effectiveBottomPadding + if (isSelecting && !layoutInfo.isTabletOrWide) 64.dp else 0.dp),
            )
        },
    )

    // Long-press context menu bottom sheet
    contextMenuTarget?.let { target ->
        val fullPath = PathUtils.join(currentPath, target.wireName)
        val isFav = FavoriteItem.makeId(server.id, target.isFolder, fullPath) in favoriteKeySet
        val isOffline = fullPath in offlinePathSet
        val offlineId = OfflineFileRecord.makeId(server.id, fullPath)
        val isDownloading = offlineId in activeDownloadMap
        val isTargetCrypt = container.appState.cryptContext(server, fullPath) != null

        ModalBottomSheet(
            onDismissRequest = { contextMenuTarget = null },
            containerColor = colors.glassCapsuleSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 28.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FileFormatIconBadge(obj = target, size = 40.dp)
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

                if (canWrite) {
                    IosHairlineDivider(startIndent = 16.dp)

                    ContextSheetAction(
                        icon = Icons.Rounded.Edit,
                        tint = colors.label,
                        label = "重命名",
                        onClick = {
                            contextMenuTarget = null
                            renameInput = target.name
                            renameError = null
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
    }

    // External player submenu sheet
    showExternalPlayerSheet?.let { (videoPath, videoObj) ->
        ModalBottomSheet(
            onDismissRequest = { showExternalPlayerSheet = null },
            containerColor = colors.glassCapsuleSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 28.dp),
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

    // Password prompt dialog with live API verification & rollback protection (matches PasswordPromptSheet.swift)
    passwordPromptPath?.let { lockedPath ->
        AlertDialog(
            containerColor = colors.glassFallbackElevated,
            onDismissRequest = {
                if (!isVerifyingPassword) {
                    passwordPromptPath = null
                    passwordVerifyError = null
                }
            },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = colors.accent,
                )
            },
            title = { Text("需要目录密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = lockedPath,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.secondaryLabel,
                    )
                    if (passwordPromptMessage.isNotBlank()) {
                        Text(
                            text = passwordPromptMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryLabel,
                        )
                    }
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = {
                            passwordInput = it
                            passwordVerifyError = null
                        },
                        label = { Text("访问密码") },
                        singleLine = true,
                        enabled = !isVerifyingPassword,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    passwordVerifyError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.danger,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isVerifyingPassword && passwordInput.isNotEmpty(),
                    onClick = {
                        val candidate = passwordInput
                        scope.launch {
                            isVerifyingPassword = true
                            passwordVerifyError = null
                            try {
                                val api = container.appState.api(server)
                                api.listDirectory(path = lockedPath, password = candidate, refresh = true)
                                container.appState.setFolderPassword(server.id, lockedPath, candidate)
                                passwordInput = ""
                                passwordPromptPath = null
                                forceServerRefresh = true
                                reloadNonce++
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                passwordVerifyError = e.message?.takeIf { it.isNotBlank() } ?: "密码错误或验证失败"
                            } finally {
                                isVerifyingPassword = false
                            }
                        }
                    },
                ) {
                    Text(
                        text = if (isVerifyingPassword) "验证中…" else "确认",
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isVerifyingPassword,
                    onClick = {
                        passwordPromptPath = null
                        passwordVerifyError = null
                    },
                ) {
                    Text("取消")
                }
            },
        )
    }

    // Create Folder dialog with entry-name validation & crypt write-safety
    if (showCreateFolderDialog) {
        AlertDialog(
            containerColor = colors.glassFallbackElevated,
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text("新建文件夹") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = {
                            newFolderName = it
                            newFolderError = null
                        },
                        label = { Text("文件夹名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    newFolderError?.let { err ->
                        Text(text = err, style = MaterialTheme.typography.bodySmall, color = colors.danger)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newFolderName.trim().isNotEmpty(),
                    onClick = {
                        val name = newFolderName.trim()
                        val validationErr = isValidEntryName(name)
                        if (validationErr != null) {
                            newFolderError = validationErr
                            return@TextButton
                        }
                        val wireFolderName = encodeNameIfRawCrypt(
                            container = container,
                            remoteProfile = activeRemoteCryptProfile,
                            plainName = name,
                            isDir = true,
                        )
                        if (wireFolderName == null) {
                            newFolderError = "当前加密远端不支持此文件名编码模式，请通过 Crypt 挂载点操作"
                            return@TextButton
                        }
                        showCreateFolderDialog = false
                        scope.launch {
                            try {
                                container.appState.api(server).mkdir(PathUtils.join(currentPath, wireFolderName))
                                forceServerRefresh = true
                                reloadNonce++
                                snackbarHostState.showSnackbar("已创建文件夹：$name")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                snackbarHostState.showSnackbar("创建失败：${e.message ?: "未知错误"}")
                            }
                        }
                    },
                ) {
                    Text("创建", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    // Rename dialog with entry-name validation, crypt safety, and exclusive sibling cover rename
    renameTarget?.let { target ->
        AlertDialog(
            containerColor = colors.glassFallbackElevated,
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = {
                            renameInput = it
                            renameError = null
                        },
                        label = { Text("新名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    renameError?.let { err ->
                        Text(text = err, style = MaterialTheme.typography.bodySmall, color = colors.danger)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = renameInput.trim().isNotEmpty() && renameInput.trim() != target.name,
                    onClick = {
                        val newPlainName = renameInput.trim()
                        val validationErr = isValidEntryName(newPlainName)
                        if (validationErr != null) {
                            renameError = validationErr
                            return@TextButton
                        }
                        val wireNewName = encodeNameIfRawCrypt(
                            container = container,
                            remoteProfile = activeRemoteCryptProfile,
                            plainName = newPlainName,
                            isDir = target.isFolder,
                        )
                        if (wireNewName == null) {
                            renameError = "当前加密远端不支持此文件名编码模式，请通过 Crypt 挂载点操作"
                            return@TextButton
                        }
                        val exclusiveCover = exclusiveSiblingCovers(listOf(target), rawObjects, coverPairing).firstOrNull()
                        renameTarget = null
                        scope.launch {
                            try {
                                val api = container.appState.api(server)
                                val srcPath = PathUtils.join(currentPath, target.wireName)
                                api.rename(srcPath, wireNewName)

                                // Also rename exclusive paired cover sidecar if renaming a video
                                if (exclusiveCover != null && settings.pairSiblingVideoCovers) {
                                    val newStem = PathUtils.fileStem(newPlainName)
                                    val coverExt = exclusiveCover.extension
                                    if (newStem.isNotEmpty() && coverExt.isNotEmpty()) {
                                        val newCoverPlain = "$newStem.$coverExt"
                                        val newCoverWire = encodeNameIfRawCrypt(
                                            container = container,
                                            remoteProfile = activeRemoteCryptProfile,
                                            plainName = newCoverPlain,
                                            isDir = false,
                                        )
                                        if (newCoverWire != null && newCoverWire != exclusiveCover.wireName) {
                                            runCatching {
                                                api.rename(PathUtils.join(currentPath, exclusiveCover.wireName), newCoverWire)
                                            }
                                        }
                                    }
                                }
                                forceServerRefresh = true
                                reloadNonce++
                                snackbarHostState.showSnackbar("已重命名为 $newPlainName")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                snackbarHostState.showSnackbar("重命名失败：${e.message ?: "未知错误"}")
                            }
                        }
                    },
                ) {
                    Text("保存", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("取消")
                }
            },
        )
    }

    // Delete confirmation dialog (only exclusive sibling covers offered)
    if (deleteTargets.isNotEmpty()) {
        val pairedCoverNames = remember(deleteTargets, rawObjects, coverPairing) {
            exclusiveSiblingCovers(deleteTargets, rawObjects, coverPairing).map { it.wireName }
        }
        AlertDialog(
            containerColor = colors.glassFallbackElevated,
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
                                text = "同时删除 ${pairedCoverNames.size} 个独占配对封面",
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
                            } catch (e: CancellationException) {
                                throw e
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

    // Move dialog via DirectoryPickerDialog (moves exclusive paired sibling covers together & guards same-dir/crypt)
    if (moveTargets.isNotEmpty()) {
        val excludedPaths = remember(moveTargets, currentPath) {
            moveTargets.filter { it.isFolder }.map { PathUtils.join(currentPath, it.wireName) }.toSet()
        }
        val exclusiveCoversToMove = remember(moveTargets, rawObjects, coverPairing, settings.pairSiblingVideoCovers) {
            if (settings.pairSiblingVideoCovers) {
                exclusiveSiblingCovers(moveTargets, rawObjects, coverPairing).map { it.wireName }
            } else {
                emptyList()
            }
        }
        DirectoryPickerDialog(
            container = container,
            server = server,
            initialPath = currentPath,
            title = if (moveTargets.size == 1) "移动「${moveTargets.first().name}」到" else "移动 ${moveTargets.size} 项到",
            excludedPaths = excludedPaths,
            sourceCryptRemoteId = activeRemoteCryptProfile?.id,
            onSelect = { dstDir ->
                val normDst = PathUtils.normalizePath(dstDir)
                val targets = moveTargets
                moveTargets = emptyList()
                if (normDst == currentPath) return@DirectoryPickerDialog
                val dstCryptId = findMatchingCryptRemoteProfile(cryptProfiles, server.id, normDst)?.id
                if (dstCryptId != activeRemoteCryptProfile?.id) {
                    scope.launch {
                        snackbarHostState.showSnackbar("禁止跨越加密远端与明文边界移动")
                    }
                    return@DirectoryPickerDialog
                }
                scope.launch {
                    try {
                        val namesToMove = (targets.map { it.wireName } + exclusiveCoversToMove).distinct()
                        container.appState.api(server).move(
                            srcDir = currentPath,
                            dstDir = normDst,
                            names = namesToMove,
                        )
                        isSelecting = false
                        selectedIds = emptySet()
                        forceServerRefresh = true
                        reloadNonce++
                        snackbarHostState.showSnackbar("已移动 ${namesToMove.size} 项到 $normDst")
                    } catch (e: CancellationException) {
                        throw e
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
            containerColor = colors.glassFallbackElevated,
            onDismissRequest = { showServerSwitcherDialog = false },
            title = { Text("切换服务器") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (srv in servers) {
                        val isActive = srv.id == server.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isActive) colors.accent.copy(alpha = 0.14f) else Color.Transparent)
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

@Composable
private fun DirectoryFooterPill(
    shownCount: Int,
    totalCount: Long,
    provider: String,
    canWrite: Boolean,
) {
    val colors = LocalOpenListColors.current
    val cleanProvider = sanitizeProviderName(provider)
    val summary = buildString {
        append("$shownCount 个项目")
        if (totalCount > shownCount) append(" / 共 $totalCount 个")
        if (cleanProvider != null) append(" · $cleanProvider")
        if (!canWrite) append(" · 只读")
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = summary,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                fontFeatureSettings = "tnum",
            ),
            color = colors.tertiaryLabel,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PadTableColumnHeader(
    isSelecting: Boolean,
    sortField: SortField,
    sortAscending: Boolean,
    onSelectSort: (SortField) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val inactiveColor = colors.secondaryLabel.copy(alpha = 0.70f)
    val activeColor = colors.label.copy(alpha = 0.88f)
    val headerTextStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (isSelecting) {
            Spacer(modifier = Modifier.width(22.dp))
        }
        Spacer(modifier = Modifier.width(38.dp))

        val isNameActive = sortField == SortField.NAME
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(6.dp))
                .clickable { onSelectSort(SortField.NAME) }
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "名称",
                style = headerTextStyle,
                color = if (isNameActive) activeColor else inactiveColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (isNameActive) {
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = if (sortAscending) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (sortAscending) "升序" else "降序",
                    tint = colors.accent,
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        Text(
            text = "类型",
            style = headerTextStyle,
            color = inactiveColor,
            textAlign = TextAlign.Start,
            maxLines = 1,
            modifier = Modifier.width(84.dp),
        )

        val isSizeActive = sortField == SortField.SIZE
        Row(
            modifier = Modifier
                .width(96.dp)
                .clip(RoundedCornerShape(6.dp))
                .clickable { onSelectSort(SortField.SIZE) }
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "大小",
                style = headerTextStyle,
                color = if (isSizeActive) activeColor else inactiveColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (isSizeActive) {
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = if (sortAscending) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (sortAscending) "升序" else "降序",
                    tint = colors.accent,
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        val isModifiedActive = sortField == SortField.MODIFIED
        Row(
            modifier = Modifier
                .width(152.dp)
                .clip(RoundedCornerShape(6.dp))
                .clickable { onSelectSort(SortField.MODIFIED) }
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "修改时间",
                style = headerTextStyle,
                color = if (isModifiedActive) activeColor else inactiveColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (isModifiedActive) {
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = if (sortAscending) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (sortAscending) "升序" else "降序",
                    tint = colors.accent,
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        Spacer(modifier = Modifier.width(24.dp))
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
    downloadProgress: Float?,
    isSelecting: Boolean,
    isSelected: Boolean,
    isCompactWall: Boolean,
    isTabletOrWide: Boolean = false,
    siblingCoverPath: String?,
    thumbRefreshNonce: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val progress = history?.progressRatio ?: 0.0
    val selectionBorderMod = if (isSelected) {
        Modifier.border(
            width = 2.dp,
            brush = Brush.linearGradient(listOf(colors.accent, colors.teal)),
            shape = RoundedCornerShape(if (isCompactWall) 8.dp else 20.dp),
        )
    } else {
        Modifier
    }

    if (isCompactWall) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(8.dp))
                .then(selectionBorderMod)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        ) {
            FileThumbnailCard(
                container = container,
                server = server,
                path = fullPath,
                obj = obj,
                cornerRadius = 8.dp,
                showBadges = true,
                progressRatio = progress,
                siblingCoverPath = siblingCoverPath,
                isCompactTile = true,
                refreshNonce = thumbRefreshNonce,
                modifier = Modifier.fillMaxSize(),
            )
            if (isFavorite || isOffline || downloadProgress != null) {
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
                    } else if (downloadProgress != null) {
                        SmallDownloadProgressBadge(downloadProgress)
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
    } else if (isTabletOrWide) {
        val selectedFill = if (isSelected) {
            if (colors.isDark) Color(0xCC1E2C42) else Color(0xEBEBF4FF)
        } else {
            null
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .specularCard(
                    cornerRadius = 20.dp,
                    fillColor = selectedFill,
                    elevation = 8.dp,
                )
                .then(selectionBorderMod)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(6.dp),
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
                    showBorder = true,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isFavorite || isOffline || downloadProgress != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (isFavorite) {
                            SmallOverlayBadgeIcon(Icons.Rounded.Star, colors.warning)
                        }
                        if (isOffline) {
                            SmallOverlayBadgeIcon(Icons.Rounded.CloudDone, colors.success)
                        } else if (downloadProgress != null) {
                            SmallDownloadProgressBadge(downloadProgress)
                        }
                    }
                }
                if (isSelecting) {
                    SelectionCheckboxOverlay(
                        isSelected = isSelected,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = obj.name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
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
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 12.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        val selectedFill = if (isSelected) {
            if (colors.isDark) Color(0xCC1E2C42) else Color(0xEBEBF4FF)
        } else {
            null
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .specularCard(
                    cornerRadius = 20.dp,
                    fillColor = selectedFill,
                    elevation = 6.dp,
                )
                .then(selectionBorderMod)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(6.dp),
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
                    showBorder = true,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isFavorite || isOffline || downloadProgress != null) {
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
                        } else if (downloadProgress != null) {
                            SmallDownloadProgressBadge(downloadProgress)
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
                    .padding(start = 6.dp, end = 6.dp, top = 7.dp, bottom = 4.dp),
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
private fun BrowserGroupedListRow(
    container: AppContainer,
    server: ServerConfig,
    fullPath: String,
    obj: OpenListObject,
    history: WatchHistoryItem?,
    isFavorite: Boolean,
    isOffline: Boolean,
    downloadProgress: Float?,
    isSelecting: Boolean,
    isSelected: Boolean,
    siblingCoverPath: String?,
    thumbRefreshNonce: Int,
    showWideColumns: Boolean = false,
    isPadTableStyle: Boolean = false,
    insideSpecularCard: Boolean = false,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val progress = history?.progressRatio ?: 0.0
    val selectedBg = colors.accent.copy(alpha = if (colors.isDark) 0.22f else 0.10f)
    val fallbackSurface = if (colors.isDark) Color(0xB31C1E26) else Color.White.copy(alpha = 0.78f)
    val rowContainerModifier = if (insideSpecularCard) {
        Modifier
            .fillMaxWidth()
            .background(if (isSelected) selectedBg else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        val rowShape = RoundedCornerShape(
            topStart = if (isFirst) 22.dp else 0.dp,
            topEnd = if (isFirst) 22.dp else 0.dp,
            bottomStart = if (isLast) 22.dp else 0.dp,
            bottomEnd = if (isLast) 22.dp else 0.dp,
        )
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(if (isSelected) selectedBg else fallbackSurface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    }

    if (isPadTableStyle) {
        val showMediaThumb = !obj.isFolder && (
            obj.isImage ||
                obj.isVideo ||
                obj.thumb.isNotBlank() ||
                !siblingCoverPath.isNullOrBlank()
            )

        Column(modifier = rowContainerModifier) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 58.dp)
                    .padding(horizontal = 18.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (isSelecting) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (isSelected) colors.accent else colors.tertiaryLabel,
                        modifier = Modifier.size(22.dp),
                    )
                }

                if (showMediaThumb) {
                    FileThumbnailCard(
                        container = container,
                        server = server,
                        path = fullPath,
                        obj = obj,
                        cornerRadius = 10.dp,
                        showBadges = false,
                        progressRatio = progress,
                        siblingCoverPath = siblingCoverPath,
                        isCompactTile = true,
                        refreshNonce = thumbRefreshNonce,
                        showBorder = false,
                        modifier = Modifier.size(38.dp),
                    )
                } else {
                    FileFormatIconBadge(
                        obj = obj,
                        size = 38.dp,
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
                            text = obj.name,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                                fontSize = 15.5.sp,
                                lineHeight = 21.sp,
                            ),
                            color = colors.label,
                            maxLines = if (showWideColumns) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (obj.rawName != null) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "已加密",
                                tint = colors.success,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        if (showWideColumns) {
                            if (isFavorite) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = "已收藏",
                                    tint = colors.warning,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            if (isOffline) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDone,
                                    contentDescription = "已离线",
                                    tint = colors.success,
                                    modifier = Modifier.size(14.dp),
                                )
                            } else if (downloadProgress != null) {
                                CircularProgressIndicator(
                                    progress = { downloadProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 1.8.dp,
                                    color = colors.accent,
                                )
                            }
                        }
                    }

                    if (!showWideColumns) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (obj.isFolder) "文件夹" else Formatters.formatBytes(obj.size),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 12.5.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = colors.secondaryLabel,
                            )
                            if (obj.modifiedEpochMs > 0L) {
                                Text(
                                    text = "· ${Formatters.formatDate(obj.modifiedEpochMs)}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 12.5.sp,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = colors.secondaryLabel,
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
                        text = fileTypeLabel(obj),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                        color = colors.secondaryLabel,
                        textAlign = TextAlign.Start,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(84.dp),
                    )
                    Text(
                        text = if (obj.isFolder) "—" else Formatters.formatBytes(obj.size),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = if (obj.isFolder) colors.tertiaryLabel else colors.secondaryLabel,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(96.dp),
                    )
                    Text(
                        text = if (obj.modifiedEpochMs > 0L) Formatters.formatDate(obj.modifiedEpochMs) else "—",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.secondaryLabel,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(152.dp),
                    )
                    Box(
                        modifier = Modifier.width(24.dp),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        if (obj.isFolder) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.tertiaryLabel,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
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
                        } else if (downloadProgress != null) {
                            CircularProgressIndicator(
                                progress = { downloadProgress.coerceIn(0f, 1f) },
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent,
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

            if (!isLast) {
                IosHairlineDivider(startIndent = if (isSelecting) 106.dp else 70.dp)
            }
        }
        return
    }

    // Phone (COMPACT) layout inside unified SpecularCard (or translucent fallback for > 200 items)
    Column(modifier = rowContainerModifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (showWideColumns) 14.dp else 12.dp, vertical = 10.dp),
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

            // Clean thumbnail without cluttered overlays on compact list row
            FileThumbnailCard(
                container = container,
                server = server,
                path = fullPath,
                obj = obj,
                cornerRadius = 10.dp,
                showBadges = false,
                progressRatio = progress,
                siblingCoverPath = siblingCoverPath,
                isCompactTile = true,
                refreshNonce = thumbRefreshNonce,
                modifier = Modifier.size(width = 72.dp, height = 44.dp),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = obj.name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 15.sp,
                    ),
                    color = colors.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!showWideColumns) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (obj.isFolder) "文件夹" else Formatters.formatBytes(obj.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.secondaryLabel,
                        )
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
                    modifier = Modifier.width(152.dp),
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
                } else if (downloadProgress != null) {
                    CircularProgressIndicator(
                        progress = { downloadProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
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

        if (!isLast) {
            IosHairlineDivider(startIndent = if (isSelecting) 130.dp else 96.dp)
        }
    }
}

@Composable
private fun SmallOverlayBadgeIcon(
    icon: ImageVector,
    tint: Color,
) {
    Box(
        modifier = Modifier
            .size(21.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.42f))
            .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape),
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
private fun SmallDownloadProgressBadge(progress: Float) {
    val colors = LocalOpenListColors.current
    Box(
        modifier = Modifier
            .size(21.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.42f))
            .border(0.5.dp, Color.White.copy(alpha = 0.34f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier.size(13.dp),
            strokeWidth = 1.8.dp,
            color = colors.teal,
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
            .background(if (isSelected) colors.accent else Color.Black.copy(alpha = 0.42f))
            .border(1.5.dp, Color.White.copy(alpha = if (isSelected) 0.95f else 0.78f), CircleShape),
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
    icon: ImageVector,
    tint: Color,
    body: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        tint = tint,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun BatchBarAction(
    icon: ImageVector,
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
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = effectiveTint,
            modifier = Modifier.size(17.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = effectiveTint,
            maxLines = 1,
        )
    }
}

@Composable
private fun ContextSheetAction(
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
            color = if (enabled) (if (tint == colors.danger) colors.danger else colors.label) else colors.tertiaryLabel,
        )
    }
}

/**
 * Encodes a plaintext entry name when operating inside a raw encrypted remote directory.
 * Returns `null` if the profile's key is unavailable or filename encryption mode cannot be
 * safely encoded on-device (preventing plaintext corruption in raw crypt remotes).
 */
private fun encodeNameIfRawCrypt(
    container: AppContainer,
    remoteProfile: CryptProfile?,
    plainName: String,
    isDir: Boolean,
): String? {
    if (remoteProfile == null) return plainName
    val pwd = container.appState.cryptPassword(remoteProfile.id)
    if (pwd.isEmpty()) return null
    val salt = container.appState.cryptSalt(remoteProfile.id)
    val engine = RcloneCryptEngine.engine(remoteProfile, pwd, salt) ?: return null
    val mode = remoteProfile.filenameEncryption.trim().lowercase(Locale.ROOT)
    return when (mode) {
        "off" -> if (isDir) plainName else plainName + engine.effectiveEncryptedSuffix
        "standard" -> {
            if (isDir && !remoteProfile.directoryNameEncryption) plainName
            else engine.encryptSegment(plainName)
        }
        else -> null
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
