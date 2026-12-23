package com.openlist.android.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val colors = LocalOpenListColors.current
    val scope = rememberCoroutineScope()

    val isLoaded by container.appState.isLoaded.collectAsState()
    val activeServer by container.appState.activeServer.collectAsState()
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

    val bottomContentPadding = if (currentAudioTrack != null) 160.dp else 96.dp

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

                // Main 4-tab content area
                Box(modifier = Modifier.fillMaxSize()) {
                    when (RootTab.entries[selectedTab.coerceIn(0, RootTab.entries.lastIndex)]) {
                        RootTab.BROWSE -> {
                            BrowserScreen(
                                container = container,
                                server = server,
                                externalNavigatePath = pendingBrowsePath,
                                onConsumeExternalNavigate = { pendingBrowsePath = null },
                                bottomContentPadding = bottomContentPadding,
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
                                onOpenSearch = { currentPath ->
                                    scopedSearchPath = currentPath
                                },
                                onOpenMediaLibrary = {
                                    showMediaLibrary = true
                                },
                                onOpenServerSetup = { editing ->
                                    serverSetupModal = ServerSetupModalState(editingServer = editing)
                                },
                            )
                        }

                        RootTab.RECENT -> {
                            RecentScreen(
                                container = container,
                                activeServer = server,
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
                            )
                        }

                        RootTab.SETTINGS -> {
                            SettingsScreen(
                                container = container,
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

                        RootTab.SEARCH -> {
                            GlobalSearchScreen(
                                container = container,
                                server = server,
                                initialScopePath = null,
                                showBackButton = false,
                                onBack = null,
                                bottomContentPadding = bottomContentPadding,
                                onNavigateToFolder = { folderPath ->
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
                    Surface(modifier = Modifier.fillMaxSize(), color = colors.groupedBackground) {
                        ServerSetupScreen(
                            container = container,
                            editingServer = modal.editingServer,
                            isInitialSetup = false,
                            onDone = { serverSetupModal = null },
                        )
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
