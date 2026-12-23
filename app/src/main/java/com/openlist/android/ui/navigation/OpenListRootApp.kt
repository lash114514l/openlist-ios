package com.openlist.android.ui.navigation

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.openlist.android.BuildConfig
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
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassFloatingBar
import com.openlist.android.ui.theme.LocalAmbientBackdrop
import com.openlist.android.ui.theme.LocalContentBackdrop
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalPadSidebarState
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.PadSidebarState
import com.openlist.android.ui.theme.ProvideWindowLayoutInfo
import com.openlist.android.ui.theme.WindowWidthTier
import com.openlist.android.ui.theme.liquidGlass
import com.openlist.android.ui.theme.rememberGlassRimBrush
import kotlinx.coroutines.launch
import java.io.File
import java.net.URI

private enum class RootTab(
    val label: String,
    val sidebarLabel: String,
    val icon: ImageVector,
) {
    BROWSE("浏览", "全部文件", Icons.Rounded.Folder),
    RECENT("最近", "最近使用", Icons.Rounded.History),
    SETTINGS("设置", "设置", Icons.Rounded.Settings),
    SEARCH("搜索", "全局搜索", Icons.Rounded.Search),
    MEDIA("媒体库", "媒体库", Icons.Rounded.VideoLibrary),
}

private val PrimaryCompactTabs = listOf(RootTab.BROWSE, RootTab.RECENT, RootTab.SETTINGS)
private val PadBrowseTabs = listOf(RootTab.BROWSE, RootTab.MEDIA, RootTab.RECENT, RootTab.SEARCH)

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
        val settings by container.appState.settings.collectAsState()
        val navResetNonce by container.appState.navResetNonce.collectAsState()

        val isLocked by container.appLockManager.isLocked.collectAsState()
        val isPrivacyShieldActive by container.appLockManager.isPrivacyShieldActive.collectAsState()
        val offlineError by container.offlineManager.lastErrorMessage.collectAsState()
        val currentAudioTrack by container.audioPlayerManager.currentTrack.collectAsState()

        var selectedTab by remember { mutableIntStateOf(0) }
        var padSidebarExpanded by remember { mutableStateOf(true) }
        // Keyed by target serverId so cross-server folder jumps survive navResetNonce increments cleanly
        var pendingBrowseTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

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

        val padSidebarState = remember(layoutInfo.useNavigationSidebar, padSidebarExpanded) {
            PadSidebarState(
                hasPersistentSidebar = layoutInfo.useNavigationSidebar,
                isSidebarExpanded = padSidebarExpanded,
                onToggleSidebar = { padSidebarExpanded = !padSidebarExpanded },
            )
        }

        // Preserve Media Library view cleanly if a tablet window resizes down to compact width
        LaunchedEffect(layoutInfo.isCompact) {
            if (layoutInfo.isCompact && selectedTab == RootTab.MEDIA.ordinal) {
                selectedTab = RootTab.BROWSE.ordinal
                showMediaLibrary = true
            }
        }

        // Clear expanded audio sheet state if playback stops/finishes externally
        LaunchedEffect(currentAudioTrack) {
            if (currentAudioTrack == null) {
                showExpandedAudioSheet = false
            }
        }

        // Reset transient navigation overlays when server switches or navResetNonce increments,
        // preserving any pending cross-server folder jump targeting the newly active server.
        LaunchedEffect(navResetNonce) {
            if (navResetNonce > 0) {
                selectedTab = RootTab.BROWSE.ordinal
                val currentActiveId = container.appState.activeServer.value?.id
                if (pendingBrowseTarget?.first != currentActiveId) {
                    pendingBrowseTarget = null
                }
                scopedSearchPath = null
                showMediaLibrary = false
                filePreviewOverlay = null
                imageGalleryOverlay = null
                videoOverlay = null
            }
        }

        // Account for actual system navigation bar height (gesture pill or 3-button bar)
        // so floating TabBar and MiniAudioPlayerBar never overlap scrollable list content.
        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val bottomContentPadding = when (layoutInfo.widthTier) {
            WindowWidthTier.COMPACT -> navBarBottom + if (currentAudioTrack != null) 168.dp else 100.dp
            WindowWidthTier.MEDIUM, WindowWidthTier.EXPANDED -> navBarBottom + if (currentAudioTrack != null) 98.dp else 28.dp
        }

        val ambientBackdrop = rememberLayerBackdrop()
        val rootContentBackdrop = rememberLayerBackdrop()
        val appLockBackdrop = rememberLayerBackdrop()

        Box(modifier = Modifier.fillMaxSize()) {
            // Everything beneath AppLockOverlay is recorded into appLockBackdrop so the lock screen
            // renders genuine heavy-blur Liquid Glass over live app content with zero self-sampling.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(appLockBackdrop),
            ) {
                CompositionLocalProvider(
                    LocalAmbientBackdrop provides ambientBackdrop,
                    LocalContentBackdrop provides null,
                    LocalPadSidebarState provides padSidebarState,
                ) {
                    val currentServer = activeServer
                    when {
                        !isLoaded -> {
                            AmbientGlassBackground(
                                modifier = Modifier.layerBackdrop(ambientBackdrop),
                            )
                            CompositionLocalProvider(LocalContentBackdrop provides ambientBackdrop) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    GlassCircle(
                                        size = 76.dp,
                                        backdrop = ambientBackdrop,
                                        chromaticAberration = true,
                                    ) {
                                        CircularProgressIndicator(
                                            color = colors.accent,
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(30.dp),
                                        )
                                    }
                                }
                            }
                        }

                        currentServer == null -> {
                            ServerSetupScreen(
                                container = container,
                                editingServer = null,
                                isInitialSetup = true,
                                onDone = {},
                            )
                        }

                        else -> {
                            // Return to primary Browse tab before exiting app when on secondary tabs
                            BackHandler(enabled = selectedTab != RootTab.BROWSE.ordinal) {
                                selectedTab = RootTab.BROWSE.ordinal
                            }

                            val pendingBrowsePath = pendingBrowseTarget
                                ?.takeIf { it.first == currentServer.id }
                                ?.second

                            val renderActiveTab: @Composable () -> Unit = {
                                RootTabContent(
                                    selectedTab = selectedTab,
                                    container = container,
                                    server = currentServer,
                                    pendingBrowsePath = pendingBrowsePath,
                                    onConsumeExternalNavigate = { pendingBrowseTarget = null },
                                    bottomContentPadding = bottomContentPadding,
                                    onReturnToBrowse = { selectedTab = RootTab.BROWSE.ordinal },
                                    onNavigateToFolder = { targetServer, folderPath ->
                                        pendingBrowseTarget = targetServer.id to folderPath
                                        selectedTab = RootTab.BROWSE.ordinal
                                        if (targetServer.id != currentServer.id) {
                                            scope.launch {
                                                container.appState.selectServer(targetServer.id)
                                            }
                                        }
                                    },
                                    onNavigateCurrentServerFolder = { folderPath ->
                                        pendingBrowseTarget = currentServer.id to folderPath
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
                                    onOpenMediaVideo = { path, obj, directUrl ->
                                        videoOverlay = VideoOverlayState(
                                            server = currentServer,
                                            initialPath = path,
                                            initialObject = obj,
                                            playlist = listOf(path to obj),
                                            localFile = null,
                                            directUrlOverride = directUrl,
                                        )
                                    },
                                    onOpenMediaImages = { images, index, directUrls ->
                                        imageGalleryOverlay = ImageGalleryOverlayState(
                                            server = currentServer,
                                            images = images,
                                            initialIndex = index,
                                            localFile = null,
                                            directUrlOverrides = directUrls,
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
                                        if (layoutInfo.isTabletOrWide) {
                                            selectedTab = RootTab.MEDIA.ordinal
                                        } else {
                                            showMediaLibrary = true
                                        }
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

                            val targetStartChromePadding = when (layoutInfo.widthTier) {
                                WindowWidthTier.COMPACT -> 0.dp
                                WindowWidthTier.MEDIUM -> 84.dp
                                WindowWidthTier.EXPANDED -> if (padSidebarExpanded) 256.dp else 0.dp
                            }
                            val startChromePadding by animateDpAsState(
                                targetValue = targetStartChromePadding,
                                animationSpec = spring(
                                    stiffness = Spring.StiffnessMediumLow,
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                ),
                                label = "pad_start_chrome_padding",
                            )
                            val sidebarRevealProgress by animateFloatAsState(
                                targetValue = if (padSidebarExpanded) 1f else 0f,
                                animationSpec = spring(
                                    stiffness = Spring.StiffnessMediumLow,
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                ),
                                label = "pad_sidebar_reveal",
                            )

                            // Adaptive root navigation shell:
                            // Layer 1 (captured into rootContentBackdrop): AmbientGlassBackground + active tab content
                            // Layer 2 (strict sibling outside rootContentBackdrop): floating Liquid Glass TabBar /
                            //   Search Orb / MiniAudioPlayerBar / Pad Navigation Rail / Pad Sidebar
                            Box(modifier = Modifier.fillMaxSize()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .layerBackdrop(rootContentBackdrop),
                                ) {
                                    CompositionLocalProvider(
                                        LocalAmbientBackdrop provides ambientBackdrop,
                                        LocalContentBackdrop provides null,
                                        LocalPadSidebarState provides padSidebarState,
                                    ) {
                                        AmbientGlassBackground(
                                            modifier = Modifier.layerBackdrop(ambientBackdrop),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(start = startChromePadding.coerceAtLeast(0.dp)),
                                        ) {
                                            renderActiveTab()
                                        }
                                    }
                                }

                                // Strict sibling overlay layer receiving rootContentBackdrop for real GPU
                                // blur + vibrancy + lens refraction with zero self-sampling recursion.
                                CompositionLocalProvider(
                                    LocalContentBackdrop provides rootContentBackdrop,
                                    LocalAmbientBackdrop provides ambientBackdrop,
                                    LocalPadSidebarState provides padSidebarState,
                                ) {
                                    when (layoutInfo.widthTier) {
                                        WindowWidthTier.COMPACT -> {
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

                                        WindowWidthTier.MEDIUM -> {
                                            PadGlassNavigationRail(
                                                selectedIndex = selectedTab,
                                                onSelect = { selectedTab = it },
                                                backdrop = rootContentBackdrop,
                                                modifier = Modifier.align(Alignment.CenterStart),
                                            )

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

                                        WindowWidthTier.EXPANDED -> {
                                            val serverFolderFavorites = remember(favorites, currentServer.id) {
                                                favorites
                                                    .filter { it.serverId == currentServer.id && it.isFolder }
                                                    .take(6)
                                            }

                                            if (padSidebarExpanded || sidebarRevealProgress > 0.01f) {
                                                val sidebarOffsetX = (-264.dp) * (1f - sidebarRevealProgress)
                                                PadGlassSidebar(
                                                    selectedIndex = selectedTab,
                                                    onSelectTab = { selectedTab = it },
                                                    activeServer = currentServer,
                                                    servers = servers,
                                                    onSelectServer = { srvId ->
                                                        scope.launch { container.appState.selectServer(srvId) }
                                                    },
                                                    onAddServer = {
                                                        serverSetupModal = ServerSetupModalState(editingServer = null)
                                                    },
                                                    favoriteFolders = serverFolderFavorites,
                                                    onOpenFavoriteFolder = { folderPath ->
                                                        pendingBrowseTarget = currentServer.id to folderPath
                                                        selectedTab = RootTab.BROWSE.ordinal
                                                    },
                                                    onCollapseSidebar = { padSidebarExpanded = false },
                                                    appLockEnabled = settings.appLockEnabled,
                                                    backdrop = rootContentBackdrop,
                                                    modifier = Modifier
                                                        .align(Alignment.CenterStart)
                                                        .offset(x = sidebarOffsetX)
                                                        .graphicsLayer {
                                                            alpha = sidebarRevealProgress.coerceIn(0f, 1f)
                                                        },
                                                )
                                            }

                                            if (currentAudioTrack != null) {
                                                MiniAudioPlayerBar(
                                                    audioManager = container.audioPlayerManager,
                                                    onExpand = { showExpandedAudioSheet = true },
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .navigationBarsPadding()
                                                        .padding(end = 24.dp, bottom = 18.dp)
                                                        .widthIn(max = 420.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Scoped GlobalSearch overlay launched from Browse screen's search action
                            scopedSearchPath?.let { scopeDir ->
                                BackHandler { scopedSearchPath = null }
                                OverlaySurfaceContainer(backgroundColor = colors.groupedBackground) {
                                    GlobalSearchScreen(
                                        container = container,
                                        server = currentServer,
                                        initialScopePath = scopeDir,
                                        showBackButton = true,
                                        onBack = { scopedSearchPath = null },
                                        bottomContentPadding = navBarBottom + 32.dp,
                                        onNavigateToFolder = { folderPath ->
                                            scopedSearchPath = null
                                            pendingBrowseTarget = currentServer.id to folderPath
                                            selectedTab = RootTab.BROWSE.ordinal
                                        },
                                        onOpenVideo = { path, obj, playlist, localFile ->
                                            videoOverlay = VideoOverlayState(
                                                server = currentServer,
                                                initialPath = path,
                                                initialObject = obj,
                                                playlist = playlist,
                                                localFile = localFile,
                                            )
                                        },
                                        onOpenImages = { images, initialIndex, localFile ->
                                            imageGalleryOverlay = ImageGalleryOverlayState(
                                                server = currentServer,
                                                images = images,
                                                initialIndex = initialIndex,
                                                localFile = localFile,
                                            )
                                        },
                                        onOpenFilePreview = { path, obj, localFile ->
                                            filePreviewOverlay = FilePreviewOverlayState(
                                                server = currentServer,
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
                                OverlaySurfaceContainer(backgroundColor = colors.groupedBackground) {
                                    MediaLibraryScreen(
                                        container = container,
                                        server = currentServer,
                                        onBack = { showMediaLibrary = false },
                                        onOpenVideo = { path, obj, directUrl ->
                                            videoOverlay = VideoOverlayState(
                                                server = currentServer,
                                                initialPath = path,
                                                initialObject = obj,
                                                playlist = listOf(path to obj),
                                                localFile = null,
                                                directUrlOverride = directUrl,
                                            )
                                        },
                                        onOpenImages = { images, index, directUrls ->
                                            imageGalleryOverlay = ImageGalleryOverlayState(
                                                server = currentServer,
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
                                OverlaySurfaceContainer(backgroundColor = colors.groupedBackground) {
                                    CryptSettingsScreen(
                                        container = container,
                                        onBack = { showCryptSettings = false },
                                    )
                                }
                            }

                            if (showLogViewer) {
                                BackHandler { showLogViewer = false }
                                OverlaySurfaceContainer(backgroundColor = colors.groupedBackground) {
                                    LogViewerScreen(
                                        onBack = { showLogViewer = false },
                                    )
                                }
                            }

                            serverSetupModal?.let { modal ->
                                BackHandler { serverSetupModal = null }
                                if (layoutInfo.isTabletOrWide) {
                                    val sheetShape = RoundedCornerShape(28.dp)
                                    val rimBrush = rememberGlassRimBrush(colors)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = if (colors.isDark) 0.58f else 0.34f))
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = { serverSetupModal = null },
                                            )
                                            .imePadding()
                                            .padding(24.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Surface(
                                            modifier = Modifier
                                                .widthIn(max = 620.dp)
                                                .heightIn(max = 760.dp)
                                                .fillMaxSize()
                                                .shadow(
                                                    elevation = if (colors.isDark) 26.dp else 18.dp,
                                                    shape = sheetShape,
                                                    ambientColor = colors.glassShadow,
                                                    spotColor = colors.glassShadow,
                                                )
                                                .clip(sheetShape)
                                                .border(width = 0.85.dp, brush = rimBrush, shape = sheetShape)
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
                                    OverlaySurfaceContainer(backgroundColor = colors.groupedBackground) {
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
                                OverlaySurfaceContainer(backgroundColor = colors.groupedBackground) {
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
                                OverlaySurfaceContainer(backgroundColor = Color.Black) {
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
                                OverlaySurfaceContainer(backgroundColor = Color.Black) {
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

                            // Expanded Audio Player Sheet (suppressed while locked/shielded so its Dialog window
                            // can never appear above AppLockOverlay)
                            if (showExpandedAudioSheet && currentAudioTrack != null && !isLocked && !isPrivacyShieldActive) {
                                ExpandedAudioPlayerSheet(
                                    audioManager = container.audioPlayerManager,
                                    onDismiss = { showExpandedAudioSheet = false },
                                )
                            }
                        }
                    }
                }
            }

            // Offline error alert dialog (suppressed while locked/shielded so its Dialog window
            // cannot render above AppLockOverlay)
            if (!isLocked && !isPrivacyShieldActive) {
                offlineError?.let { errMsg ->
                    AlertDialog(
                        onDismissRequest = { container.offlineManager.clearLastError() },
                        containerColor = if (colors.isDark) Color(0xFF1C1C22) else Color(0xFFF9FAFE),
                        title = {
                            Text(
                                text = "离线下载提示",
                                color = colors.label,
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        text = {
                            Text(
                                text = errMsg,
                                color = colors.secondaryLabel,
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { container.offlineManager.clearLastError() }) {
                                Text("知道了", color = colors.accent, fontWeight = FontWeight.SemiBold)
                            }
                        },
                    )
                }
            }

            // Top-level AppLock / Privacy Shield overlay always composed strictly OUTSIDE
            // appLockBackdrop so it blurs the live underlying app screen with zero recursion.
            CompositionLocalProvider(
                LocalContentBackdrop provides appLockBackdrop,
                LocalAmbientBackdrop provides ambientBackdrop,
            ) {
                AppLockOverlay(
                    appLockManager = container.appLockManager,
                    onRequestBiometric = onRequestBiometric,
                )
            }
        }
    }
}

/**
 * Full-screen overlay wrapper that absorbs pointer events so taps never pass through
 * to the underlying navigation bar or content layers.
 */
@Composable
private fun OverlaySurfaceContainer(
    backgroundColor: Color,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        color = backgroundColor,
        content = content,
    )
}

@Composable
private fun RootTabContent(
    selectedTab: Int,
    container: AppContainer,
    server: ServerConfig,
    pendingBrowsePath: String?,
    onConsumeExternalNavigate: () -> Unit,
    bottomContentPadding: Dp,
    onReturnToBrowse: () -> Unit,
    onNavigateToFolder: (ServerConfig, String) -> Unit,
    onNavigateCurrentServerFolder: (String) -> Unit,
    onOpenVideo: (ServerConfig, String, OpenListObject, List<Pair<String, OpenListObject>>, File?) -> Unit,
    onOpenImages: (ServerConfig, List<Pair<String, OpenListObject>>, Int, File?) -> Unit,
    onOpenMediaVideo: (path: String, obj: OpenListObject, directUrl: String?) -> Unit,
    onOpenMediaImages: (images: List<Pair<String, OpenListObject>>, index: Int, directUrls: Map<String, String>) -> Unit,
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

        RootTab.MEDIA -> {
            MediaLibraryScreen(
                container = container,
                server = server,
                onBack = onReturnToBrowse,
                onOpenVideo = onOpenMediaVideo,
                onOpenImages = onOpenMediaImages,
            )
        }
    }
}

/**
 * Apple iOS 26 floating Liquid Glass TabBar matching `ContentView.swift` (`TabView` with `Tab(role: .search)`):
 * - Primary 3-tab floating Liquid Glass capsule with real GPU `drawBackdrop` + `lens(chromaticAberration = true)`
 *   and a smooth spring-animated sliding luminous glass active pill with press bounce
 * - Detached circular Liquid Glass Search orb on the trailing edge with chromatic edge refraction
 */
@Composable
private fun IosFloatingTabBar(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val contentBackdrop = LocalContentBackdrop.current
    val supportsGpuBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val rimBrush = rememberGlassRimBrush(colors)
    val isSearchSelected = selectedIndex == RootTab.SEARCH.ordinal
    val primarySelectedIdx = selectedIndex.coerceIn(0, PrimaryCompactTabs.lastIndex)

    // Pre-allocate interaction sources so the active sliding pill can bounce smoothly on press.
    val tabInteractions = remember { List(PrimaryCompactTabs.size) { MutableInteractionSource() } }
    val pressedStates = tabInteractions.map { it.collectIsPressedAsState().value }
    val anyTabPressed = pressedStates.any { it }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Primary 3-tab Liquid Glass floating pill with GPU vibrancy, blur, and chromatic lens
        GlassFloatingBar(
            modifier = Modifier
                .weight(1f)
                .height(62.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(5.dp),
            backdrop = contentBackdrop,
            blurRadius = 18.dp,
            chromaticAberration = true,
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val tabWidth = maxWidth / PrimaryCompactTabs.size
                val indicatorOffset by animateDpAsState(
                    targetValue = tabWidth * primarySelectedIdx,
                    animationSpec = spring(
                        stiffness = Spring.StiffnessMediumLow,
                        dampingRatio = 0.78f,
                    ),
                    label = "tab_sliding_capsule_offset",
                )
                val indicatorAlpha by animateFloatAsState(
                    targetValue = if (isSearchSelected) 0f else 1f,
                    animationSpec = spring(stiffness = Spring.StiffnessMedium),
                    label = "tab_sliding_capsule_alpha",
                )
                val pillScaleX by animateFloatAsState(
                    targetValue = if (anyTabPressed) 1.04f else 1f,
                    animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.68f),
                    label = "tab_sliding_capsule_scale_x",
                )
                val pillScaleY by animateFloatAsState(
                    targetValue = if (anyTabPressed) 0.94f else 1f,
                    animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.68f),
                    label = "tab_sliding_capsule_scale_y",
                )

                // Sliding luminous Liquid Glass active capsule with live refraction & specular highlight
                val activePillModifier = if (contentBackdrop != null && supportsGpuBlur) {
                    Modifier
                        .liquidGlass(
                            shape = CircleShape,
                            tint = colors.accent,
                            clear = false,
                            elevated = true,
                            elevation = 4.dp,
                            borderWidth = 0.75.dp,
                            backdrop = contentBackdrop,
                            blurRadius = 10.dp,
                            refractionHeight = 8.dp,
                            refractionAmount = 16.dp,
                            chromaticAberration = false,
                        )
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = if (colors.isDark) 0.16f else 0.42f),
                                    Color.Transparent,
                                ),
                            ),
                        )
                } else {
                    Modifier
                        .shadow(
                            elevation = if (colors.isDark) 4.dp else 3.dp,
                            shape = CircleShape,
                            clip = false,
                            ambientColor = colors.glassShadow,
                            spotColor = colors.glassShadow,
                        )
                        .clip(CircleShape)
                        .background(colors.glassActivePill)
                        .background(
                            colors.accent.copy(alpha = if (colors.isDark) 0.18f else 0.08f),
                        )
                        .border(width = 0.75.dp, brush = rimBrush, shape = CircleShape)
                }

                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .graphicsLayer {
                            alpha = indicatorAlpha
                            scaleX = pillScaleX
                            scaleY = pillScaleY
                        }
                        .then(activePillModifier),
                )

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PrimaryCompactTabs.forEachIndexed { idx, tab ->
                        val selected = idx == selectedIndex
                        val pressed = pressedStates[idx]
                        val tint by animateColorAsState(
                            targetValue = if (selected) colors.accent else colors.secondaryLabel,
                            label = "tab_tint_$idx",
                        )
                        val iconScale by animateFloatAsState(
                            targetValue = when {
                                pressed -> 0.92f
                                selected -> 1.07f
                                else -> 1.0f
                            },
                            animationSpec = spring(
                                stiffness = Spring.StiffnessMedium,
                                dampingRatio = 0.70f,
                            ),
                            label = "tab_scale_$idx",
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = tabInteractions[idx],
                                    indication = null,
                                    onClick = { onSelect(idx) },
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = tint,
                                modifier = Modifier
                                    .size(22.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = tint,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // Detached iOS 26 circular Liquid Glass Search orb (`Tab(role: .search)`)
        val searchIconTint by animateColorAsState(
            targetValue = if (isSearchSelected) Color.White else colors.label,
            label = "search_orb_tint",
        )
        GlassCircle(
            size = 62.dp,
            tint = if (isSearchSelected) colors.accent else null,
            backdrop = contentBackdrop,
            chromaticAberration = true,
            onClick = { onSelect(RootTab.SEARCH.ordinal) },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isSearchSelected) {
                            val selectedAlpha = if (contentBackdrop != null && supportsGpuBlur) 0.66f else 0.90f
                            Modifier.background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        colors.accent.copy(alpha = selectedAlpha),
                                        colors.brandAccent.copy(alpha = (selectedAlpha + 0.08f).coerceAtMost(0.95f)),
                                    ),
                                ),
                            )
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = RootTab.SEARCH.label,
                    tint = searchIconTint,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

@Composable
private fun PadGlassNavigationRail(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdrop: Backdrop? = LocalContentBackdrop.current,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val rimBrush = rememberGlassRimBrush(colors)
    val panelShape = RoundedCornerShape(24.dp)

    Box(
        modifier = modifier
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(start = 10.dp, top = 8.dp, bottom = 8.dp)
            .width(74.dp)
            .fillMaxHeight()
            .liquidGlass(
                shape = panelShape,
                clear = false,
                elevated = true,
                elevation = if (colors.isDark) 14.dp else 8.dp,
                borderWidth = 0.85.dp,
                backdrop = backdrop,
                blurRadius = 20.dp,
                refractionHeight = 14.dp,
                refractionAmount = 26.dp,
                chromaticAberration = false,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 7.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val brandShape = RoundedCornerShape(10.dp)
            Image(
                painter = painterResource(id = R.drawable.brand_icon),
                contentDescription = "OpenList",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(36.dp)
                    .shadow(
                        elevation = 6.dp,
                        shape = brandShape,
                        ambientColor = colors.accent.copy(alpha = 0.25f),
                        spotColor = colors.accent.copy(alpha = 0.25f),
                    )
                    .clip(brandShape)
                    .border(width = 0.75.dp, brush = rimBrush, shape = brandShape),
            )

            Spacer(modifier = Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PadBrowseTabs.forEach { tab ->
                    PadRailItem(
                        tab = tab,
                        selected = tab.ordinal == selectedIndex,
                        onClick = { onSelect(tab.ordinal) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(
                thickness = 0.5.dp,
                color = colors.separator.copy(alpha = 0.55f),
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(modifier = Modifier.height(6.dp))

            PadRailItem(
                tab = RootTab.SETTINGS,
                selected = RootTab.SETTINGS.ordinal == selectedIndex,
                onClick = { onSelect(RootTab.SETTINGS.ordinal) },
            )
        }
    }
}

@Composable
private fun PadRailItem(
    tab: RootTab,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val rimBrush = rememberGlassRimBrush(colors)
    val capsuleShape = RoundedCornerShape(15.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.72f),
        label = "rail_scale_${tab.name}",
    )
    val tint by animateColorAsState(
        targetValue = if (selected) colors.accent else colors.secondaryLabel,
        label = "rail_tint_${tab.name}",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(
                if (selected) {
                    Modifier.shadow(
                        elevation = if (colors.isDark) 4.dp else 3.dp,
                        shape = capsuleShape,
                        clip = false,
                        ambientColor = colors.glassShadow,
                        spotColor = colors.glassShadow,
                    )
                } else {
                    Modifier
                },
            )
            .clip(capsuleShape)
            .background(
                if (selected) colors.glassActivePill else Color.Transparent,
            )
            .then(
                if (selected) {
                    Modifier
                        .background(colors.accent.copy(alpha = if (colors.isDark) 0.16f else 0.08f))
                        .border(width = 0.75.dp, brush = rimBrush, shape = capsuleShape)
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 9.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = tab.icon,
            contentDescription = tab.label,
            tint = tint,
            modifier = Modifier.size(21.dp),
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = tab.label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
    onCollapseSidebar: () -> Unit,
    appLockEnabled: Boolean,
    backdrop: Backdrop? = LocalContentBackdrop.current,
    modifier: Modifier = Modifier,
) {
    val colors = LocalOpenListColors.current
    val rimBrush = rememberGlassRimBrush(colors)
    val panelShape = RoundedCornerShape(24.dp)
    val activeHostSubtitle = remember(activeServer.id, activeServer.baseUrlString, activeServer.name, activeServer.siteTitle) {
        activeServer.hostLabel()
    }

    Box(
        modifier = modifier
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp)
            .width(244.dp)
            .fillMaxHeight()
            .liquidGlass(
                shape = panelShape,
                clear = false,
                elevated = true,
                elevation = if (colors.isDark) 16.dp else 9.dp,
                borderWidth = 0.85.dp,
                backdrop = backdrop,
                blurRadius = 20.dp,
                refractionHeight = 14.dp,
                refractionAmount = 26.dp,
                chromaticAberration = false,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            // Brand Header with online host indicator & collapse toggle (zero OpenList/OpenList duplication)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val brandShape = RoundedCornerShape(10.dp)
                Image(
                    painter = painterResource(id = R.drawable.brand_icon),
                    contentDescription = "OpenList",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(34.dp)
                        .shadow(
                            elevation = 5.dp,
                            shape = brandShape,
                            ambientColor = colors.accent.copy(alpha = 0.25f),
                            spotColor = colors.accent.copy(alpha = 0.25f),
                        )
                        .clip(brandShape)
                        .border(width = 0.75.dp, brush = rimBrush, shape = brandShape),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "OpenList",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.2).sp,
                        ),
                        color = colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(colors.success),
                        )
                        Text(
                            text = activeHostSubtitle,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = colors.secondaryLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Subtle collapse-sidebar toggle button
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            if (colors.isDark) Color.White.copy(alpha = 0.08f)
                            else Color.Black.copy(alpha = 0.05f),
                        )
                        .border(
                            width = 0.5.dp,
                            color = colors.separator.copy(alpha = 0.65f),
                            shape = CircleShape,
                        )
                        .clickable(onClick = onCollapseSidebar),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronLeft,
                        contentDescription = "收起侧边栏",
                        tint = colors.secondaryLabel,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Scrollable middle body: Browse -> Servers -> Personal Favorites
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
                // Section 1: Browse
                Text(
                    text = "浏览",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp,
                    ),
                    color = colors.tertiaryLabel,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )

                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    PadBrowseTabs.forEach { tab ->
                        SidebarNavItemRow(
                            label = tab.sidebarLabel,
                            icon = tab.icon,
                            selected = tab.ordinal == selectedIndex,
                            onClick = { onSelectTab(tab.ordinal) },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Section 2: Servers quick-switch with count badge
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "服务器",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.5.sp,
                        ),
                        color = colors.tertiaryLabel,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (colors.isDark) Color.White.copy(alpha = 0.08f)
                                else Color.Black.copy(alpha = 0.06f),
                            )
                            .padding(horizontal = 7.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${servers.size}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = colors.tertiaryLabel,
                            maxLines = 1,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    servers.forEach { srv ->
                        val isActive = srv.id == activeServer.id
                        val rowShape = RoundedCornerShape(11.dp)
                        val hostCaption = remember(srv.id, srv.baseUrlString, srv.name, srv.siteTitle, srv.authMode) {
                            val host = srv.hostLabel()
                            if (!host.equals(srv.displayName, ignoreCase = true)) host
                            else srv.authMode.displayName
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 38.dp)
                                .clip(rowShape)
                                .background(
                                    if (isActive) colors.accent.copy(alpha = if (colors.isDark) 0.16f else 0.09f)
                                    else Color.Transparent,
                                )
                                .clickable { onSelectServer(srv.id) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Dns,
                                contentDescription = null,
                                tint = if (isActive) colors.accent else colors.secondaryLabel,
                                modifier = Modifier.size(16.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = srv.displayName,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = 13.5.sp,
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (isActive) colors.label else colors.secondaryLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = hostCaption,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                    color = colors.tertiaryLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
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

                    // Compact subtle "+ 添加服务器" action row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .clickable(onClick = onAddServer)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "添加服务器",
                            tint = colors.accent,
                            modifier = Modifier.size(17.dp),
                        )
                        Text(
                            text = "添加服务器",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Section 3: Personal Favorites (always populated with rows or subtle discovery hint)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "个人收藏",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.5.sp,
                        ),
                        color = colors.tertiaryLabel,
                        modifier = Modifier.weight(1f),
                    )
                    if (favoriteFolders.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (colors.isDark) Color.White.copy(alpha = 0.08f)
                                    else Color.Black.copy(alpha = 0.06f),
                                )
                                .padding(horizontal = 7.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${favoriteFolders.size}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = colors.tertiaryLabel,
                                maxLines = 1,
                            )
                        }
                    }
                }

                if (favoriteFolders.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        favoriteFolders.forEach { fav ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 36.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .clickable { onOpenFavoriteFolder(fav.path) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = colors.warning,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = fav.name.ifBlank { fav.path },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                                    color = colors.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                } else {
                    val hintShape = RoundedCornerShape(12.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp, vertical = 2.dp)
                            .clip(hintShape)
                            .background(
                                if (colors.isDark) Color.White.copy(alpha = 0.04f)
                                else Color.Black.copy(alpha = 0.03f),
                            )
                            .border(
                                width = 0.5.dp,
                                color = colors.separator.copy(alpha = 0.45f),
                                shape = hintShape,
                            )
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BookmarkBorder,
                            contentDescription = null,
                            tint = colors.tertiaryLabel,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "长按文件夹可添加到收藏",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            ),
                            color = colors.tertiaryLabel,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Pinned Bottom Footer: Settings + Compact App Version & Privacy Lock Indicator
            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(
                thickness = 0.5.dp,
                color = colors.separator.copy(alpha = 0.65f),
            )
            Spacer(modifier = Modifier.height(8.dp))

            SidebarNavItemRow(
                label = RootTab.SETTINGS.sidebarLabel,
                icon = RootTab.SETTINGS.icon,
                selected = selectedIndex == RootTab.SETTINGS.ordinal,
                onClick = { onSelectTab(RootTab.SETTINGS.ordinal) },
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "OpenList v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colors.tertiaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (appLockEnabled) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = "应用锁已开启",
                            tint = colors.success,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "隐私锁",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = colors.tertiaryLabel,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarNavItemRow(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val rimBrush = rememberGlassRimBrush(colors)
    val pillShape = RoundedCornerShape(13.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 0.74f),
        label = "sidebar_scale_$label",
    )
    val tint by animateColorAsState(
        targetValue = if (selected) colors.accent else colors.secondaryLabel,
        label = "sidebar_tint_$label",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(
                if (selected) {
                    Modifier.shadow(
                        elevation = if (colors.isDark) 4.dp else 3.dp,
                        shape = pillShape,
                        clip = false,
                        ambientColor = colors.glassShadow,
                        spotColor = colors.glassShadow,
                    )
                } else {
                    Modifier
                },
            )
            .clip(pillShape)
            .background(
                if (selected) colors.glassActivePill else Color.Transparent,
            )
            .then(
                if (selected) {
                    Modifier
                        .background(colors.accent.copy(alpha = if (colors.isDark) 0.16f else 0.08f))
                        .border(width = 0.75.dp, brush = rimBrush, shape = pillShape)
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = label,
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

private fun ServerConfig.hostLabel(): String {
    val rawUrl = normalizedBaseUrl ?: baseUrlString
    val uri = runCatching { URI(rawUrl) }.getOrNull()
    val host = uri?.host?.takeIf { it.isNotBlank() }
    if (host != null) {
        val port = uri.port
        return if (port > 0 && port != 80 && port != 443) "$host:$port" else host
    }
    return displayName.takeIf { !it.equals("OpenList", ignoreCase = true) } ?: "已连接"
}
