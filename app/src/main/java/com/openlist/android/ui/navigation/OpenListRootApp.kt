package com.openlist.android.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.R
import com.openlist.android.core.model.FavoriteItem
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.browser.BrowserScreen
import com.openlist.android.ui.gallery.ImageGalleryScreen
import com.openlist.android.ui.medialibrary.MediaLibraryScreen
import com.openlist.android.ui.player.ExpandedAudioPlayerSheet
import com.openlist.android.ui.player.MiniAudioPlayerBar
import com.openlist.android.ui.player.VideoPlayerScreen
import com.openlist.android.ui.preview.FilePreviewRouter
import com.openlist.android.ui.recent.RecentScreen
import com.openlist.android.ui.search.GlobalSearchScreen
import com.openlist.android.ui.settings.AppLockOverlay
import com.openlist.android.ui.settings.CryptSettingsScreen
import com.openlist.android.ui.settings.LogViewerScreen
import com.openlist.android.ui.settings.SettingsScreen
import com.openlist.android.ui.setup.ServerSetupScreen
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ProvideWindowLayoutInfo
import com.openlist.android.ui.theme.WindowWidthTier
import kotlinx.coroutines.launch
import java.io.File

private enum class RootTab(val label: String, val icon: ImageVector) {
    BROWSE("浏览", Icons.Rounded.Folder),
    RECENT("最近", Icons.Rounded.History),
    SETTINGS("设置", Icons.Rounded.Settings),
    SEARCH("搜索", Icons.Rounded.Search),
}

private data class VideoOverlayState(
    val server: ServerConfig,
    val initialPath: String,
    val initialObject: OpenListObject,
    val playlist: List<Pair<String, OpenListObject>>,
    val localFile: File? = null,
    val directUrlOverride: String? = null,
)

private data class ImageGalleryOverlayState(
    val server: ServerConfig,
    val images: List<Pair<String, OpenListObject>>,
    val initialIndex: Int,
    val localFile: File? = null,
    val directUrlOverrides: Map<String, String> = emptyMap(),
)

private data class FilePreviewOverlayState(
    val server: ServerConfig,
    val path: String,
    val obj: OpenListObject,
    val localFile: File? = null,
    val directUrlOverride: String? = null,
)

private data class ServerSetupModalState(
    val editingServer: ServerConfig?,
)

@Composable
fun OpenListRootApp(
    container: AppContainer,
    onRequestBiometric: () -> Unit,
) {
    ProvideWindowLayoutInfo {
        val layoutInfo = LocalWindowLayoutInfo.current
        val colors = LocalOpenListColors.current
        val scope = rememberCoroutineScope()

        val isLoaded by container.appState.isLoaded.collectAsState()
        val activeServer by container.appState.activeServer.collectAsState()
        val servers by container.appState.servers.collectAsState()
        val favorites by container.appState.favorites.collectAsState()
        val navResetNonce by container.appState.navResetNonce.collectAsState()

        val isLocked by container.appLockManager.isLocked.collectAsState()
        val isPrivacyShieldActive by container.appLockManager.isPrivacyShieldActive.collectAsState()
        val offlineError by container.offlineManager.lastErrorMessage.collectAsState()
        val currentAudioTrack by container.audioPlayerManager.currentTrack.collectAsState()

        var selectedTab by remember { mutableIntStateOf(0) }
        var pendingBrowsePath by remember { mutableStateOf<String?>(null) }

        // Full-screen overlay stack state
        var scopedSearchPath by remember { mutableStateOf<String?>(null) }
        var showMediaLibrary by remember { mutableStateOf(false) }
        var serverSetupModal by remember { mutableStateOf<ServerSetupModalState?>(null) }
        var showCryptSettings by remember { mutableStateOf(false) }
        var showLogViewer by remember { mutableStateOf(false) }
        var showExpandedAudioSheet by remember { mutableStateOf(false) }

        var filePreviewOverlay by remember { mutableStateOf<FilePreviewOverlayState?>(null) }
        var imageGalleryOverlay by remember { mutableStateOf<ImageGalleryOverlayState?>(null) }
        var videoOverlay by remember { mutableStateOf<VideoOverlayState?>(null) }

        // Reset navigation & transient overlays when server switches or navResetNonce increments
        LaunchedEffect(navResetNonce) {
            if (navResetNonce > 0) {
                selectedTab = 0
                pendingBrowsePath = null
                scopedSearchPath = null
                showMediaLibrary = false
                filePreviewOverlay = null
                imageGalleryOverlay = null
                videoOverlay = null
            }
        }

        val bottomContentPadding = when (layoutInfo.widthTier) {
            WindowWidthTier.COMPACT -> if (currentAudioTrack != null) 160.dp else 96.dp
            WindowWidthTier.MEDIUM, WindowWidthTier.EXPANDED -> if (currentAudioTrack != null) 96.dp else 28.dp
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when {
                !isLoaded -> {
                    AmbientGlassBackground()
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = colors.accent)
                    }
                }
                activeServer == null -> {
                    ServerSetupScreen(
                        container = container,
                        editingServer = null,
                        isInitialSetup = true,
                        onDone = {},
                    )
                }
                else -> {
                    val server = activeServer!!

                    val renderActiveTab: @Composable () -> Unit = {
                        RootTabContent(
                            selectedTab = selectedTab,
                            container = container,
                            server = server,
                            pendingBrowsePath = pendingBrowsePath,
                            onConsumeExternalNavigate = { pendingBrowsePath = null },
                            bottomContentPadding = bottomContentPadding,
                            onNavigateToFolder = { targetServer, folderPath ->
                                scope.launch {
                                    if (targetServer.id != server.id) {
                                        container.appState.selectServer(targetServer.id)
                                    }
                                    pendingBrowsePath = folderPath
                                    selectedTab = RootTab.BROWSE.ordinal
                                }
                            },
                            onNavigateCurrentServerFolder = { folderPath ->
                                pendingBrowsePath = folderPath
                                selectedTab = RootTab.BROWSE.ordinal
                            },
                            onOpenVideo = { targetServer, path, obj, playlist, localFile ->
                                videoOverlay = VideoOverlayState(
                                    server = targetServer,
                                    initialPath = path,
                                    initialObject = obj,
                                    playlist = playlist,
                                    localFile = localFile,
                                )
                            },
                            onOpenImages = { targetServer, images, initialIndex, localFile ->
                                imageGalleryOverlay = ImageGalleryOverlayState(
                                    server = targetServer,
                                    images = images,
                                    initialIndex = initialIndex,
                                    localFile = localFile,
                                )
                            },
                            onOpenFilePreview = { targetServer, path, obj, localFile ->
                                filePreviewOverlay = FilePreviewOverlayState(
                                    server = targetServer,
                                    path = path,
                                    obj = obj,
                                    localFile = localFile,
                                )
                            },
                            onOpenSearch = { currentPath ->
                                scopedSearchPath = currentPath
                            },
                            onOpenMediaLibrary = {
                                showMediaLibrary = true
                            },
                            onOpenServerSetup = { editing ->
                                serverSetupModal = ServerSetupModalState(editingServer = editing)
                            },
                            onOpenCryptSettings = {
                                showCryptSettings = true
                            },
                            onOpenLogViewer = {
                                showLogViewer = true
                            },
                        )
                    }

                    // Adaptive root navigation shell:
                    // COMPACT (<600dp): floating glass bottom tab bar + docked mini player
                    // MEDIUM (600..839dp): sleek left glass Navigation Rail
                    // EXPANDED (>=840dp): iPadOS NavigationSplitView-style permanent glass sidebar
                    when (layoutInfo.widthTier) {
                        WindowWidthTier.COMPACT -> {
                            Box(modifier = Modifier.fillMaxSize()) {
                                renderActiveTab()

                                // Docked MiniAudioPlayerBar + iOS-style floating glass 4-tab bottom bar
                                Column(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .navigationBarsPadding()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (currentAudioTrack != null) {
                                        MiniAudioPlayerBar(
                                            audioManager = container.audioPlayerManager,
                                            onExpand = { showExpandedAudioSheet = true },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }

                                    IosFloatingTabBar(
                                        selectedIndex = selectedTab,
                                        onSelect = { selectedTab = it },
                                    )
                                }
                            }
                        }

                        WindowWidthTier.MEDIUM -> {
                            Box(modifier = Modifier.fillMaxSize()) {
                                AmbientGlassBackground()
                                Row(modifier = Modifier.fillMaxSize()) {
                                    PadGlassNavigationRail(
                                        selectedIndex = selectedTab,
                                        onSelect = { selectedTab = it },
                                    )

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight(),
                                    ) {
                                        renderActiveTab()

                                        if (currentAudioTrack != null) {
                                            MiniAudioPlayerBar(
                                                audioManager = container.audioPlayerManager,
                                                onExpand = { showExpandedAudioSheet = true },
                                                modifier = Modifier
                                                    .align(Alignment.BottomEnd)
                                                    .navigationBarsPadding()
                                                    .padding(end = 20.dp, bottom = 16.dp)
                                                    .widthIn(max = 400.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        WindowWidthTier.EXPANDED -> {
                            val serverFolderFavorites = remember(favorites, server.id) {
                                favorites
                                    .filter { it.serverId == server.id && it.isFolder }
                                    .take(6)
                            }

                            Box(modifier = Modifier.fillMaxSize()) {
                                AmbientGlassBackground()
                                Row(modifier = Modifier.fillMaxSize()) {
                                    PadGlassSidebar(
                                        selectedIndex = selectedTab,
                                        onSelectTab = { selectedTab = it },
                                        activeServer = server,
                                        servers = servers,
                                        onSelectServer = { srvId ->
                                            scope.launch { container.appState.selectServer(srvId) }
                                        },
                                        onAddServer = {
                                            serverSetupModal = ServerSetupModalState(editingServer = null)
                                        },
                                        favoriteFolders = serverFolderFavorites,
                                        onOpenFavoriteFolder = { folderPath ->
                                            pendingBrowsePath = folderPath
                                            selectedTab = RootTab.BROWSE.ordinal
                                        },
                                    )

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight(),
                                    ) {
                                        renderActiveTab()

                                        if (currentAudioTrack != null) {
                                            MiniAudioPlayerBar(
                                                audioManager = container.audioPlayerManager,
                                                onExpand = { showExpandedAudioSheet = true },
                                                modifier = Modifier
                                                    .align(Alignment.BottomEnd)
                                                    .navigationBarsPadding()
                                                    .padding(end = 22.dp, bottom = 18.dp)
                                                    .widthIn(max = 420.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Scoped GlobalSearch overlay launched from Browse screen's search action
                    scopedSearchPath?.let { scopeDir ->
                        BackHandler { scopedSearchPath = null }
                        Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
                            GlobalSearchScreen(
                                container = container,
                                server = server,
                                initialScopePath = scopeDir,
                                showBackButton = true,
                                onBack = { scopedSearchPath = null },
                                bottomContentPadding = 32.dp,
                                onNavigateToFolder = { folderPath ->
                                    scopedSearchPath = null
                                    pendingBrowsePath = folderPath
                                    selectedTab = RootTab.BROWSE.ordinal
                                },
                                onOpenVideo = { path, obj, playlist, localFile ->
                                    videoOverlay = VideoOverlayState(
                                        server = server,
                                        initialPath = path,
                                        initialObject = obj,
                                        playlist = playlist,
                                        localFile = localFile,
                                    )
                                },
                                onOpenImages = { images, initialIndex, localFile ->
                                    imageGalleryOverlay = ImageGalleryOverlayState(
                                        server = server,
                                        images = images,
                                        initialIndex = initialIndex,
                                        localFile = localFile,
                                    )
                                },
                                onOpenFilePreview = { path, obj, localFile ->
                                    filePreviewOverlay = FilePreviewOverlayState(
                                        server = server,
                                        path = path,
                                        obj = obj,
                                        localFile = localFile,
                                    )
                                },
                            )
                        }
                    }

                    // Media Library full-screen overlay
                    if (showMediaLibrary) {
                        BackHandler { showMediaLibrary = false }
                        Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
                            MediaLibraryScreen(
                                container = container,
                                server = server,
                                onBack = { showMediaLibrary = false },
                                onOpenVideo = { path, obj, directUrl ->
                                    videoOverlay = VideoOverlayState(
                                        server = server,
                                        initialPath = path,
                                        initialObject = obj,
                                        playlist = listOf(path to obj),
                                        localFile = null,
                                        directUrlOverride = directUrl,
                                    )
                                },
                                onOpenImages = { images, index, directUrls ->
                                    imageGalleryOverlay = ImageGalleryOverlayState(
                                        server = server,
                                        images = images,
                                        initialIndex = index,
                                        localFile = null,
                                        directUrlOverrides = directUrls,
                                    )
                                },
                            )
                        }
                    }

                    // Settings sub-pages (Crypt Settings, Log Viewer, Server Setup Modal)
                    if (showCryptSettings) {
                        BackHandler { showCryptSettings = false }
                        Surface(modifier = Modifier.fillMaxSize(), color = colors.groupedBackground) {
                            CryptSettingsScreen(
                                container = container,
                                onBack = { showCryptSettings = false },
                            )
                        }
                    }

                    if (showLogViewer) {
                        BackHandler { showLogViewer = false }
                        Surface(modifier = Modifier.fillMaxSize(), color = colors.groupedBackground) {
                            LogViewerScreen(
                                onBack = { showLogViewer = false },
                            )
                        }
                    }

                    serverSetupModal?.let { modal ->
                        BackHandler { serverSetupModal = null }
                        if (layoutInfo.isTabletOrWide) {
                            val sheetShape = RoundedCornerShape(24.dp)
                            val rimBrush = Brush.linearGradient(
                                colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = if (colors.isDark) 0.56f else 0.36f))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = { serverSetupModal = null },
                                    )
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .widthIn(max = 620.dp)
                                        .heightIn(max = 760.dp)
                                        .fillMaxSize()
                                        .shadow(
                                            elevation = if (colors.isDark) 24.dp else 16.dp,
                                            shape = sheetShape,
                                            ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.50f else 0.22f),
                                            spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.50f else 0.22f),
                                        )
                                        .clip(sheetShape)
                                        .border(width = 0.75.dp, brush = rimBrush, shape = sheetShape)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClick = {},
                                        ),
                                    shape = sheetShape,
                                    color = colors.groupedBackground,
                                ) {
                                    ServerSetupScreen(
                                        container = container,
                                        editingServer = modal.editingServer,
                                        isInitialSetup = false,
                                        onDone = { serverSetupModal = null },
                                    )
                                }
                            }
                        } else {
                            Surface(modifier = Modifier.fillMaxSize(), color = colors.groupedBackground) {
                                ServerSetupScreen(
                                    container = container,
                                    editingServer = modal.editingServer,
                                    isInitialSetup = false,
                                    onDone = { serverSetupModal = null },
                                )
                            }
                        }
                    }

                    // File Preview Router full-screen overlay (PDF, Office, Code/Text, Web, Archive)
                    filePreviewOverlay?.let { preview ->
                        BackHandler { filePreviewOverlay = null }
                        Surface(modifier = Modifier.fillMaxSize(), color = colors.groupedBackground) {
                            FilePreviewRouter(
                                container = container,
                                server = preview.server,
                                path = preview.path,
                                obj = preview.obj,
                                localFile = preview.localFile,
                                directUrlOverride = preview.directUrlOverride,
                                onOpenVideo = { vPath, vObj, directUrl ->
                                    videoOverlay = VideoOverlayState(
                                        server = preview.server,
                                        initialPath = vPath,
                                        initialObject = vObj,
                                        playlist = listOf(vPath to vObj),
                                        localFile = null,
                                        directUrlOverride = directUrl,
                                    )
                                },
                                onOpenImages = { images, idx, directUrls ->
                                    imageGalleryOverlay = ImageGalleryOverlayState(
                                        server = preview.server,
                                        images = images,
                                        initialIndex = idx,
                                        localFile = null,
                                        directUrlOverrides = directUrls,
                                    )
                                },
                                onDismiss = { filePreviewOverlay = null },
                            )
                        }
                    }

                    // Image Gallery full-screen overlay
                    imageGalleryOverlay?.let { gallery ->
                        BackHandler { imageGalleryOverlay = null }
                        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
                            ImageGalleryScreen(
                                container = container,
                                server = gallery.server,
                                images = gallery.images,
                                initialIndex = gallery.initialIndex,
                                localFile = gallery.localFile,
                                directUrlOverrides = gallery.directUrlOverrides,
                                onDismiss = { imageGalleryOverlay = null },
                            )
                        }
                    }

                    // Video Player full-screen overlay
                    videoOverlay?.let { player ->
                        BackHandler { videoOverlay = null }
                        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
                            VideoPlayerScreen(
                                container = container,
                                server = player.server,
                                initialPath = player.initialPath,
                                initialObject = player.initialObject,
                                playlist = player.playlist,
                                localFile = player.localFile,
                                directUrlOverride = player.directUrlOverride,
                                onDismiss = { videoOverlay = null },
                            )
                        }
                    }

                    // Expanded Audio Player Sheet
                    if (showExpandedAudioSheet && currentAudioTrack != null) {
                        ExpandedAudioPlayerSheet(
                            audioManager = container.audioPlayerManager,
                            onDismiss = { showExpandedAudioSheet = false },
                        )
                    }
                }
            }

            // Offline error alert dialog
            offlineError?.let { errMsg ->
                AlertDialog(
                    onDismissRequest = { container.offlineManager.clearLastError() },
                    title = { Text("离线下载提示") },
                    text = { Text(errMsg) },
                    confirmButton = {
                        TextButton(onClick = { container.offlineManager.clearLastError() }) {
                            Text("知道了", color = colors.accent)
                        }
                    },
                )
            }

            // Top-level AppLock / Privacy Shield overlay covering EVERYTHING
            if (isLocked || isPrivacyShieldActive) {
                AppLockOverlay(
                    appLockManager = container.appLockManager,
                    onRequestBiometric = onRequestBiometric,
                )
            }
        }
    }
}

@Composable
private fun RootTabContent(
    selectedTab: Int,
    container: AppContainer,
    server: ServerConfig,
    pendingBrowsePath: String?,
    onConsumeExternalNavigate: () -> Unit,
    bottomContentPadding: Dp,
    onNavigateToFolder: (ServerConfig, String) -> Unit,
    onNavigateCurrentServerFolder: (String) -> Unit,
    onOpenVideo: (ServerConfig, String, OpenListObject, List<Pair<String, OpenListObject>>, File?) -> Unit,
    onOpenImages: (ServerConfig, List<Pair<String, OpenListObject>>, Int, File?) -> Unit,
    onOpenFilePreview: (ServerConfig, String, OpenListObject, File?) -> Unit,
    onOpenSearch: (String) -> Unit,
    onOpenMediaLibrary: () -> Unit,
    onOpenServerSetup: (ServerConfig?) -> Unit,
    onOpenCryptSettings: () -> Unit,
    onOpenLogViewer: () -> Unit,
) {
    when (RootTab.entries[selectedTab.coerceIn(0, RootTab.entries.lastIndex)]) {
        RootTab.BROWSE -> {
            BrowserScreen(
                container = container,
                server = server,
                externalNavigatePath = pendingBrowsePath,
                onConsumeExternalNavigate = onConsumeExternalNavigate,
                bottomContentPadding = bottomContentPadding,
                onOpenVideo = { path, obj, playlist, localFile ->
                    onOpenVideo(server, path, obj, playlist, localFile)
                },
                onOpenImages = { images, initialIndex, localFile ->
                    onOpenImages(server, images, initialIndex, localFile)
                },
                onOpenFilePreview = { path, obj, localFile ->
                    onOpenFilePreview(server, path, obj, localFile)
                },
                onOpenSearch = onOpenSearch,
                onOpenMediaLibrary = onOpenMediaLibrary,
                onOpenServerSetup = onOpenServerSetup,
            )
        }

        RootTab.RECENT -> {
            RecentScreen(
                container = container,
                activeServer = server,
                bottomContentPadding = bottomContentPadding,
                onNavigateToFolder = onNavigateToFolder,
                onOpenVideo = onOpenVideo,
                onOpenImages = onOpenImages,
                onOpenFilePreview = onOpenFilePreview,
            )
        }

        RootTab.SETTINGS -> {
            SettingsScreen(
                container = container,
                onOpenServerSetup = onOpenServerSetup,
                onOpenCryptSettings = onOpenCryptSettings,
                onOpenLogViewer = onOpenLogViewer,
            )
        }

        RootTab.SEARCH -> {
            GlobalSearchScreen(
                container = container,
                server = server,
                initialScopePath = null,
                showBackButton = false,
                onBack = null,
                bottomContentPadding = bottomContentPadding,
                onNavigateToFolder = onNavigateCurrentServerFolder,
                onOpenVideo = { path, obj, playlist, localFile ->
                    onOpenVideo(server, path, obj, playlist, localFile)
                },
                onOpenImages = { images, initialIndex, localFile ->
                    onOpenImages(server, images, initialIndex, localFile)
                },
                onOpenFilePreview = { path, obj, localFile ->
                    onOpenFilePreview(server, path, obj, localFile)
                },
            )
        }
    }
}

@Composable
private fun IosFloatingTabBar(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val shape = RoundedCornerShape(28.dp)
    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (colors.isDark) 14.dp else 8.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.42f else 0.12f),
                spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.42f else 0.12f),
            )
            .clip(shape)
            .background(colors.glassCapsuleSurface)
            .border(width = 0.75.dp, brush = rimBrush, shape = shape)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RootTab.entries.forEachIndexed { idx, tab ->
            val selected = idx == selectedIndex
            val interactionSource = remember { MutableInteractionSource() }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(
                        if (selected) colors.accent.copy(alpha = if (colors.isDark) 0.22f else 0.12f)
                        else Color.Transparent,
                    )
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = { onSelect(idx) },
                    )
                    .padding(vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = tab.icon,
                    contentDescription = tab.label,
                    tint = if (selected) colors.accent else colors.secondaryLabel,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = tab.label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) colors.accent else colors.secondaryLabel,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PadGlassNavigationRail(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val surfaceColor = colors.cardBackground.copy(alpha = if (colors.isDark) 0.88f else 0.92f)
    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )
    val trailingDividerBrush = Brush.verticalGradient(
        colors = listOf(
            colors.glassBorder,
            colors.separator.copy(alpha = if (colors.isDark) 0.75f else 0.65f),
            colors.glassBorderTrailing,
        ),
    )

    Box(
        modifier = modifier
            .width(84.dp)
            .fillMaxHeight()
            .background(surfaceColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val brandShape = RoundedCornerShape(10.dp)
            Image(
                painter = painterResource(id = R.drawable.brand_icon),
                contentDescription = "OpenList",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(36.dp)
                    .clip(brandShape)
                    .border(width = 0.75.dp, brush = rimBrush, shape = brandShape),
            )

            Spacer(modifier = Modifier.height(10.dp))

            RootTab.entries.forEachIndexed { idx, tab ->
                val selected = idx == selectedIndex
                val capsuleShape = RoundedCornerShape(16.dp)
                val interactionSource = remember { MutableInteractionSource() }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(capsuleShape)
                        .background(
                            if (selected) colors.accent.copy(alpha = if (colors.isDark) 0.22f else 0.13f)
                            else Color.Transparent,
                        )
                        .then(
                            if (selected) {
                                Modifier.border(width = 0.75.dp, brush = rimBrush, shape = capsuleShape)
                            } else {
                                Modifier
                            },
                        )
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { onSelect(idx) },
                        )
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = if (selected) colors.accent else colors.secondaryLabel,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (selected) colors.accent else colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Subtle trailing hairline glass border
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(0.75.dp)
                .background(trailingDividerBrush),
        )
    }
}

@Composable
private fun PadGlassSidebar(
    selectedIndex: Int,
    onSelectTab: (Int) -> Unit,
    activeServer: ServerConfig,
    servers: List<ServerConfig>,
    onSelectServer: (String) -> Unit,
    onAddServer: () -> Unit,
    favoriteFolders: List<FavoriteItem>,
    onOpenFavoriteFolder: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val surfaceColor = colors.cardBackground.copy(alpha = if (colors.isDark) 0.88f else 0.92f)
    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )
    val trailingDividerBrush = Brush.verticalGradient(
        colors = listOf(
            colors.glassBorder,
            colors.separator.copy(alpha = if (colors.isDark) 0.75f else 0.65f),
            colors.glassBorderTrailing,
        ),
    )

    Box(
        modifier = modifier
            .width(244.dp)
            .fillMaxHeight()
            .background(surfaceColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 16.dp),
        ) {
            // Brand Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val brandShape = RoundedCornerShape(10.dp)
                Image(
                    painter = painterResource(id = R.drawable.brand_icon),
                    contentDescription = "OpenList",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(brandShape)
                        .border(width = 0.75.dp, brush = rimBrush, shape = brandShape),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "OpenList",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                        color = colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = activeServer.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Primary Navigation section
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RootTab.entries.forEachIndexed { idx, tab ->
                    val selected = idx == selectedIndex
                    val pillShape = RoundedCornerShape(12.dp)
                    val interactionSource = remember { MutableInteractionSource() }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(pillShape)
                            .background(
                                if (selected) colors.accent.copy(alpha = if (colors.isDark) 0.22f else 0.13f)
                                else Color.Transparent,
                            )
                            .then(
                                if (selected) {
                                    Modifier.border(width = 0.75.dp, brush = rimBrush, shape = pillShape)
                                } else {
                                    Modifier
                                },
                            )
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                onClick = { onSelectTab(idx) },
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) colors.accent else colors.secondaryLabel,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (selected) colors.accent else colors.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(
                thickness = 0.5.dp,
                color = colors.separator.copy(alpha = 0.65f),
            )
            Spacer(modifier = Modifier.height(12.dp))

            // Servers quick-switch section
            Text(
                text = "服务器",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.4.sp,
                ),
                color = colors.tertiaryLabel,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                servers.forEach { srv ->
                    val isActive = srv.id == activeServer.id
                    val rowShape = RoundedCornerShape(10.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .background(
                                if (isActive) colors.accent.copy(alpha = if (colors.isDark) 0.14f else 0.08f)
                                else Color.Transparent,
                            )
                            .clickable { onSelectServer(srv.id) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Dns,
                            contentDescription = null,
                            tint = if (isActive) colors.accent else colors.secondaryLabel,
                            modifier = Modifier.size(17.dp),
                        )
                        Text(
                            text = srv.displayName,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (isActive) colors.label else colors.secondaryLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isActive) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "当前服务器",
                                tint = colors.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // Compact "添加服务器" row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onAddServer)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "添加服务器",
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "添加服务器",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Favorite Folders quick-jump section
            if (favoriteFolders.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = colors.separator.copy(alpha = 0.65f),
                )
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "收藏目录",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.4.sp,
                    ),
                    color = colors.tertiaryLabel,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    favoriteFolders.forEach { fav ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onOpenFavoriteFolder(fav.path) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = colors.accent.copy(alpha = 0.9f),
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = fav.name.ifBlank { fav.path },
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // Trailing hairline divider
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(0.75.dp)
                .background(trailingDividerBrush),
        )
    }
}
