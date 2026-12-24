package com.openlist.android.ui.preview

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.FilePreviewCategory
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassButton
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosGroupedSection
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSettingsRow
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
internal fun FileDetailFallbackScreen(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    localFile: File?,
    directUrlOverride: String?,
    cryptContext: CryptDirectContext?,
    onOpenAsText: () -> Unit,
    onOpenVideo: (() -> Unit)? = null,
    onOpenImages: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val normalizedPath = remember(path) { PathUtils.normalizePath(path) }
    val ext = remember(obj.name) { PathUtils.fileExtension(obj.name).lowercase(Locale.ROOT) }
    val category = remember(obj) { resolvePreviewCategory(obj) }
    val isEbook = remember(ext) { ext in setOf("epub", "mobi", "azw", "azw3", "fb2", "djvu") }

    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeOfflineTasks by container.offlineManager.activeTasks.collectAsState()
    val offlineLocalFile = remember(offlineRecords, server.id, normalizedPath, directUrlOverride) {
        if (directUrlOverride == null) {
            container.offlineManager.localFile(server.id, normalizedPath)?.takeIf { it.exists() && it.isFile }
        } else {
            null
        }
    }
    val resolvedLocalFile = remember(localFile, offlineLocalFile) {
        localFile?.takeIf { it.exists() && it.isFile } ?: offlineLocalFile
    }
    val isOfflineDownloaded = remember(offlineRecords, server.id, normalizedPath, directUrlOverride) {
        directUrlOverride == null && container.offlineManager.isDownloaded(server.id, normalizedPath)
    }
    val isOfflineDownloading = remember(activeOfflineTasks, server.id, normalizedPath, directUrlOverride) {
        directUrlOverride == null && container.offlineManager.isDownloading(server.id, normalizedPath)
    }

    // Hydrate accurate size and modified timestamp from local file or remote /api/fs/get if missing
    var hydratedSize by remember(normalizedPath, obj.size, resolvedLocalFile) {
        mutableLongStateOf(
            resolvedLocalFile?.length()?.takeIf { it > 0L } ?: obj.size,
        )
    }
    var hydratedModifiedMs by remember(normalizedPath, obj.modifiedEpochMs, resolvedLocalFile) {
        mutableLongStateOf(
            when {
                obj.modifiedEpochMs > 0L -> obj.modifiedEpochMs
                resolvedLocalFile != null && resolvedLocalFile.lastModified() > 0L -> resolvedLocalFile.lastModified()
                else -> 0L
            },
        )
    }

    LaunchedEffect(normalizedPath, obj.size, obj.modifiedEpochMs, resolvedLocalFile, directUrlOverride) {
        if (resolvedLocalFile != null || directUrlOverride != null) return@LaunchedEffect
        if (hydratedSize > 0L && hydratedModifiedMs > 0L) return@LaunchedEffect
        runCatching {
            val api = container.appState.api(server)
            val folderPwd = container.appState.folderPassword(server.id, normalizedPath)
            api.getFile(normalizedPath, password = folderPwd)
        }.onSuccess { meta ->
            if (hydratedSize <= 0L && meta.size > 0L) hydratedSize = meta.size
            val parsedMs = Formatters.parseOpenListDateMs(meta.modified)
            if (hydratedModifiedMs <= 0L && parsedMs > 0L) hydratedModifiedMs = parsedMs
        }
    }

    var isDownloadingForAction by remember { mutableStateOf(false) }
    var actionLabel by remember { mutableStateOf("") }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember(hydratedSize) { mutableLongStateOf(hydratedSize) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var topBarHeightPx by remember { mutableStateOf(0) }
    val ephemeralExportFiles = remember { mutableListOf<File>() }

    fun isInsideCryptTemp(file: File): Boolean = runCatching {
        val dirPath = container.previewFileCache.cryptTempDirectory.canonicalFile.path
        val filePath = file.canonicalFile.path
        filePath == dirPath || filePath.startsWith(dirPath + File.separator)
    }.getOrDefault(false)

    DisposableEffect(Unit) {
        onDispose {
            activeJob?.cancel()
            activeJob = null
            val exportsToDelete = ephemeralExportFiles.toList()
            ephemeralExportFiles.clear()
            if (exportsToDelete.isNotEmpty()) {
                container.appScope.launch(Dispatchers.IO) {
                    exportsToDelete.forEach { container.previewFileCache.deleteEphemeralFile(it) }
                }
            }
        }
    }

    BackHandler(enabled = isDownloadingForAction) {
        activeJob?.cancel()
        isDownloadingForAction = false
    }

    suspend fun ensureCachedLocalFile(): File {
        resolvedLocalFile?.let { existing ->
            if (isInsideCryptTemp(existing)) {
                val exportCopy = withContext(Dispatchers.IO) {
                    container.previewFileCache.createShareExportFile(obj.name).also { dst ->
                        existing.copyTo(dst, overwrite = true)
                    }
                }
                ephemeralExportFiles.add(exportCopy)
                return exportCopy
            }
            return existing
        }

        if (directUrlOverride == null && cryptContext != null) {
            val session = container.cryptProxyServer.createDirectSession(
                context = cryptContext,
                virtualOrRemotePath = normalizedPath,
                fileName = obj.name,
                allowTailPrefetch = false,
            ) ?: throw IllegalStateException("无法初始化加密直连会话")
            val target = withContext(Dispatchers.IO) {
                container.previewFileCache.createShareExportFile(obj.name)
            }
            try {
                session.downloadDecryptedToFile(target) { written, total ->
                    downloadedBytes = written
                    if (total > 0L) totalBytes = total
                }
                ephemeralExportFiles.add(target)
                return target
            } catch (ex: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) {
                    container.previewFileCache.deleteEphemeralFile(target)
                }
                throw ex
            } finally {
                session.invalidate()
            }
        }

        val cacheKey = previewCacheKey(server, normalizedPath, obj, directUrlOverride)
        val cached = withContext(Dispatchers.IO) {
            container.previewFileCache.existingFile(cacheKey, ext)
        }
        if (cached != null) return cached

        val remote = resolveRemoteFileTarget(container, server, normalizedPath, obj, directUrlOverride)
        if (remote.size > 0L) totalBytes = remote.size
        return container.previewFileCache.downloadToCache(
            key = cacheKey,
            extension = ext,
            url = remote.url,
            headers = remote.headers,
            onProgress = { written, total ->
                downloadedBytes = written
                if (total > 0L) totalBytes = total
            },
        )
    }

    fun runFileAction(label: String, onReady: (File) -> Unit) {
        if (isDownloadingForAction) return
        isDownloadingForAction = true
        actionLabel = label
        downloadedBytes = 0L
        totalBytes = hydratedSize
        activeJob = scope.launch {
            try {
                val file = ensureCachedLocalFile()
                isDownloadingForAction = false
                onReady(file)
            } catch (_: CancellationException) {
                isDownloadingForAction = false
            } catch (ex: Exception) {
                isDownloadingForAction = false
                val safeName = if (cryptContext != null) "<crypt>" else obj.name
                AppLogger.e("FileDetail", "$label failed for $safeName: ${ex.message}")
                Toast.makeText(context, "${label}失败：${ex.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val (iconVector, iconTint) = when {
        isEbook -> Icons.Rounded.MenuBook to colors.purple
        category == FilePreviewCategory.OFFICE -> Icons.Rounded.Description to colors.warning
        category == FilePreviewCategory.VIDEO -> Icons.Rounded.PlayArrow to colors.purple
        category == FilePreviewCategory.IMAGE -> Icons.Rounded.Image to colors.success
        else -> Icons.Rounded.InsertDriveFile to colors.accent
    }

    val topBarHeightDp = with(density) {
        if (topBarHeightPx > 0) topBarHeightPx.toDp() else 92.dp
    }
    val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp
    val verticalPad = if (layoutInfo.isTabletOrWide) 24.dp else 18.dp
    val readableMaxWidth = if (layoutInfo.isTabletOrWide) 600.dp else Dp.Unspecified

    // Separate ambient backdrop so the hero GlassCard refracts the live radial mesh with zero self-sampling
    val ambientBackdrop = rememberLayerBackdrop()

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            Box(modifier = Modifier.fillMaxSize()) {
                AmbientGlassBackground(
                    modifier = Modifier.layerBackdrop(ambientBackdrop),
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    ReadableContentContainer(maxWidth = readableMaxWidth) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = horizontalPad,
                                    end = horizontalPad,
                                    top = topBarHeightDp + verticalPad,
                                    bottom = verticalPad,
                                )
                                .windowInsetsPadding(WindowInsets.navigationBars),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            // Hero GPU Lens-Refracted Liquid Glass Card matching iOS 26 FileDetailFallbackSheet
                            GlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 24.dp,
                                backdrop = ambientBackdrop,
                                useBackdrop = true,
                                elevated = true,
                                chromaticAberration = true,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    GlassCircle(
                                        size = 84.dp,
                                        tint = iconTint,
                                        clear = false,
                                        backdrop = ambientBackdrop,
                                    ) {
                                        Icon(
                                            imageVector = iconVector,
                                            contentDescription = null,
                                            tint = iconTint,
                                            modifier = Modifier.size(40.dp),
                                        )
                                    }

                                    SelectionContainer {
                                        Text(
                                            text = obj.name,
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = colors.label,
                                            textAlign = TextAlign.Center,
                                        )
                                    }

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (ext.isNotEmpty()) {
                                            GlassPill(
                                                tint = iconTint,
                                                backdrop = ambientBackdrop,
                                                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 3.dp),
                                            ) {
                                                Text(
                                                    text = ext.uppercase(Locale.ROOT),
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontWeight = FontWeight.Bold,
                                                        fontFamily = FontFamily.Monospace,
                                                    ),
                                                    color = iconTint,
                                                )
                                            }
                                        }
                                        if (hydratedSize > 0L) {
                                            Text(
                                                text = Formatters.formatBytes(hydratedSize),
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                ),
                                                color = colors.secondaryLabel,
                                            )
                                        }
                                        if (hydratedModifiedMs > 0L) {
                                            Text(
                                                text = "· ${Formatters.formatDate(hydratedModifiedMs)}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = colors.secondaryLabel,
                                            )
                                        }
                                    }

                                    if (isDownloadingForAction) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        val progress = if (totalBytes > 0L) {
                                            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                        } else {
                                            null
                                        }
                                        val progressTrack = colors.label.copy(alpha = if (colors.isDark) 0.14f else 0.10f)
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (progress != null) {
                                                LinearProgressIndicator(
                                                    progress = { progress },
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(4.dp)),
                                                    color = colors.accent,
                                                    trackColor = progressTrack,
                                                )
                                            } else {
                                                LinearProgressIndicator(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(4.dp)),
                                                    color = colors.accent,
                                                    trackColor = progressTrack,
                                                )
                                            }
                                            Text(
                                                text = "$actionLabel · ${Formatters.formatBytes(downloadedBytes)}" +
                                                    if (totalBytes > 0L) " / ${Formatters.formatBytes(totalBytes)}" else "",
                                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                color = colors.secondaryLabel,
                                            )
                                        }
                                    }

                                    // Optional built-in media action when a decrypted video/image lands here
                                    if (onOpenVideo != null) {
                                        GlassButton(
                                            onClick = onOpenVideo,
                                            prominent = true,
                                            backdrop = ambientBackdrop,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PlayArrow,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "使用内置播放器播放",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = Color.White,
                                            )
                                        }
                                    } else if (onOpenImages != null) {
                                        GlassButton(
                                            onClick = onOpenImages,
                                            prominent = true,
                                            backdrop = ambientBackdrop,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Image,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "使用内置画廊查看",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = Color.White,
                                            )
                                        }
                                    }

                                    // Primary CTA: Open externally via FileProvider
                                    GlassButton(
                                        onClick = {
                                            runFileAction("准备打开文件") { file ->
                                                openLocalFileExternally(context, container, file, obj.name)
                                            }
                                        },
                                        prominent = onOpenVideo == null && onOpenImages == null,
                                        enabled = !isDownloadingForAction,
                                        isLoading = isDownloadingForAction,
                                        backdrop = ambientBackdrop,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        val isProminent = onOpenVideo == null && onOpenImages == null
                                        val contentTint = if (isProminent) Color.White else colors.accent
                                        if (isDownloadingForAction) {
                                            Text(
                                                text = "正在准备文件…",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = contentTint,
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.OpenInNew,
                                                contentDescription = null,
                                                tint = contentTint,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = if (resolvedLocalFile != null) "用系统应用打开" else "下载并用系统应用打开",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = contentTint,
                                            )
                                        }
                                    }
                                }
                            }

                            // Secondary actions in Translucent Liquid Glass Grouped Section
                            IosGroupedSection(
                                title = "更多操作",
                                footer = if (isEbook) {
                                    "提示：电子书可点击「分享文件」导入外部阅读器应用。"
                                } else {
                                    null
                                },
                            ) {
                                IosSettingsRow(
                                    icon = Icons.Rounded.TextFields,
                                    iconTint = colors.teal,
                                    title = "尝试以纯文本打开",
                                    subtitle = "适用于日志、配置、脚本或无后缀文本文件",
                                    onClick = onOpenAsText,
                                )

                                if (directUrlOverride == null && localFile == null) {
                                    IosHairlineDivider()
                                    IosSettingsRow(
                                        icon = if (isOfflineDownloaded) Icons.Rounded.CloudDone else Icons.Rounded.CloudDownload,
                                        iconTint = if (isOfflineDownloaded) colors.success else colors.accent,
                                        title = when {
                                            isOfflineDownloaded -> "已离线保存"
                                            isOfflineDownloading -> "正在离线下载…"
                                            else -> "离线下载"
                                        },
                                        subtitle = if (cryptContext != null) "复用 UCDP 本地解密并落盘" else null,
                                        showChevron = !isOfflineDownloaded && !isOfflineDownloading,
                                        onClick = {
                                            if (!isOfflineDownloaded && !isOfflineDownloading) {
                                                container.offlineManager.enqueue(server, normalizedPath, obj)
                                                Toast.makeText(context, "已加入离线下载队列", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                    )
                                }

                                if (cryptContext == null) {
                                    IosHairlineDivider()
                                    IosSettingsRow(
                                        icon = Icons.Rounded.ContentCopy,
                                        iconTint = colors.purple,
                                        title = "复制直链",
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    val target = resolveRemoteFileTarget(
                                                        container = container,
                                                        server = server,
                                                        path = normalizedPath,
                                                        obj = obj,
                                                        directUrlOverride = directUrlOverride,
                                                    )
                                                    val strippedPass = PathUtils.containsArchivePassword(target.url)
                                                    val safeUrl = PathUtils.sanitizedShareUrl(target.url)
                                                    val toastMessage = if (strippedPass) {
                                                        "已复制文件直链（已自动移除压缩包密码）"
                                                    } else {
                                                        "已复制文件直链"
                                                    }
                                                    copyTextToClipboard(context, "直链", safeUrl, toastMessage)
                                                } catch (ex: Exception) {
                                                    Toast.makeText(
                                                        context,
                                                        "获取直链失败：${ex.message ?: "未知错误"}",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                            }
                                        },
                                    )
                                }

                                IosHairlineDivider()
                                IosSettingsRow(
                                    icon = Icons.Rounded.Share,
                                    iconTint = colors.success,
                                    title = "分享文件",
                                    onClick = {
                                        runFileAction("准备分享文件") { file ->
                                            shareLocalFile(context, container, file, obj.name)
                                        }
                                    },
                                )
                            }

                            // File metadata section (tap path to copy)
                            IosGroupedSection(title = "文件属性") {
                                IosSettingsRow(
                                    title = "路径",
                                    value = normalizedPath,
                                    showChevron = false,
                                    onClick = {
                                        copyTextToClipboard(context, "文件路径", normalizedPath, "已复制文件路径")
                                    },
                                )
                                IosHairlineDivider(startIndent = 16.dp)
                                IosSettingsRow(
                                    title = "MIME 类型",
                                    value = PathUtils.mimeTypeForName(obj.name),
                                    showChevron = false,
                                )
                                IosHairlineDivider(startIndent = 16.dp)
                                IosSettingsRow(
                                    title = "大小",
                                    value = if (hydratedSize > 0L) Formatters.formatBytes(hydratedSize) else "未知",
                                    showChevron = false,
                                )
                                IosHairlineDivider(startIndent = 16.dp)
                                IosSettingsRow(
                                    title = "修改时间",
                                    value = if (hydratedModifiedMs > 0L) Formatters.formatDate(hydratedModifiedMs) else "未知",
                                    showChevron = false,
                                )
                            }
                        }
                    }
                }
            }
        },
        overlay = {
            GlassTopBar(
                title = "文件详情",
                subtitle = obj.name,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .onSizeChanged { size -> topBarHeightPx = size.height },
                leading = {
                    GlassCircle(
                        size = 36.dp,
                        clear = true,
                        onClick = {
                            activeJob?.cancel()
                            onDismiss()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
                trailing = if (cryptContext != null) {
                    {
                        GlassCircle(
                            size = 32.dp,
                            tint = colors.brandAccent,
                            clear = true,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "加密直连",
                                tint = colors.brandAccent,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else {
                    null
                },
            )
        },
    )
}
