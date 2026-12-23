package com.openlist.android.ui.preview

import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.FilePreviewCategory
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.IosGroupedSection
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSettingsRow
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val ext = remember(obj.name) { obj.extension.lowercase(Locale.ROOT) }
    val isEbook = remember(ext) { ext in setOf("epub", "mobi", "azw", "azw3", "fb2", "djvu") }

    val offlineRecords by container.offlineManager.records.collectAsState()
    val activeOfflineTasks by container.offlineManager.activeTasks.collectAsState()
    val isOfflineDownloaded = remember(offlineRecords, server.id, path) {
        directUrlOverride == null && container.offlineManager.isDownloaded(server.id, path)
    }
    val isOfflineDownloading = remember(activeOfflineTasks, server.id, path) {
        directUrlOverride == null && container.offlineManager.isDownloading(server.id, path)
    }

    var isDownloadingForAction by remember { mutableStateOf(false) }
    var actionLabel by remember { mutableStateOf("") }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(obj.size) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    suspend fun ensureCachedLocalFile(): File {
        if (localFile != null && localFile.exists() && localFile.isFile) {
            return localFile
        }
        val cacheKey = previewCacheKey(server, path, obj, directUrlOverride)
        val cached = withContext(Dispatchers.IO) {
            container.previewFileCache.existingFile(cacheKey, ext)
        }
        if (cached != null) return cached

        return if (directUrlOverride == null && cryptContext != null) {
            val session = container.cryptProxyServer.createDirectSession(
                context = cryptContext,
                virtualOrRemotePath = path,
                fileName = obj.name,
                allowTailPrefetch = false,
            ) ?: throw IllegalStateException("无法初始化加密直连会话")
            val target = container.previewFileCache.targetFile(cacheKey, ext)
            try {
                session.downloadDecryptedToFile(target) { written, total ->
                    downloadedBytes = written
                    if (total > 0L) totalBytes = total
                }
                target
            } finally {
                session.invalidate()
            }
        } else {
            val remote = resolveRemoteFileTarget(container, server, path, obj, directUrlOverride)
            if (remote.size > 0L) totalBytes = remote.size
            container.previewFileCache.downloadToCache(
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
    }

    fun runFileAction(label: String, onReady: (File) -> Unit) {
        if (isDownloadingForAction) return
        isDownloadingForAction = true
        actionLabel = label
        downloadedBytes = 0L
        totalBytes = obj.size
        activeJob = scope.launch {
            try {
                val file = ensureCachedLocalFile()
                isDownloadingForAction = false
                onReady(file)
            } catch (_: CancellationException) {
                isDownloadingForAction = false
            } catch (ex: Exception) {
                isDownloadingForAction = false
                AppLogger.e("FileDetail", "$label failed for ${obj.name}: ${ex.message}")
                Toast.makeText(context, "${label}失败：${ex.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val (iconVector, iconTint) = when {
        isEbook -> Icons.Rounded.MenuBook to colors.purple
        obj.category == FilePreviewCategory.OFFICE -> Icons.Rounded.Description to colors.warning
        else -> Icons.Rounded.InsertDriveFile to colors.accent
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackground()

        Column(modifier = Modifier.fillMaxSize()) {
            PreviewTopBar(
                title = "文件详情",
                subtitle = obj.name,
                isEncrypted = cryptContext != null,
                onDismiss = {
                    activeJob?.cancel()
                    onDismiss()
                },
            )

            val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp
            val verticalPad = if (layoutInfo.isTabletOrWide) 24.dp else 18.dp
            val readableMaxWidth = if (layoutInfo.isTabletOrWide) 600.dp else Dp.Unspecified

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.navigationBars),
                contentAlignment = Alignment.TopCenter,
            ) {
                ReadableContentContainer(maxWidth = readableMaxWidth) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPad, vertical = verticalPad),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                // Hero Glass Card
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 20.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(iconTint.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = iconVector,
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(42.dp),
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
                                Text(
                                    text = ext.uppercase(Locale.ROOT),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = iconTint,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(iconTint.copy(alpha = 0.14f))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            if (obj.size > 0L) {
                                Text(
                                    text = Formatters.formatBytes(obj.size),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.secondaryLabel,
                                )
                            }
                            if (obj.modifiedEpochMs > 0L) {
                                Text(
                                    text = "· ${Formatters.formatDate(obj.modifiedEpochMs)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.secondaryLabel,
                                )
                            }
                        }

                        if (isDownloadingForAction) {
                            Spacer(modifier = Modifier.height(4.dp))
                            val progress = if (totalBytes > 0L) {
                                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            } else {
                                null
                            }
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
                                        trackColor = colors.elevatedSurface,
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(4.dp)),
                                        color = colors.accent,
                                        trackColor = colors.elevatedSurface,
                                    )
                                }
                                Text(
                                    text = "$actionLabel · ${Formatters.formatBytes(downloadedBytes)}" +
                                        if (totalBytes > 0L) " / ${Formatters.formatBytes(totalBytes)}" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.secondaryLabel,
                                )
                            }
                        }

                        // Primary CTA button
                        Button(
                            onClick = {
                                runFileAction("准备打开文件") { file ->
                                    openLocalFileExternally(context, container, file, obj.name)
                                }
                            },
                            enabled = !isDownloadingForAction,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                        ) {
                            if (isDownloadingForAction) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("正在准备文件…", fontWeight = FontWeight.SemiBold)
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("下载并用系统应用打开", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                // Secondary actions in iOS Grouped Section
                IosGroupedSection(title = "更多操作") {
                    IosSettingsRow(
                        icon = Icons.Rounded.TextFields,
                        iconTint = colors.teal,
                        title = "尝试以纯文本打开",
                        subtitle = "适用于日志、配置、脚本或无后缀文本文件",
                        onClick = onOpenAsText,
                    )

                    if (directUrlOverride == null) {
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
                                    container.offlineManager.enqueue(server, path, obj)
                                    Toast.makeText(context, "已加入离线下载队列", Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }

                    IosHairlineDivider()
                    IosSettingsRow(
                        icon = Icons.Rounded.ContentCopy,
                        iconTint = colors.purple,
                        title = "复制直链",
                        subtitle = if (cryptContext != null) "加密盘文件将复制服务端访问链接" else null,
                        onClick = {
                            scope.launch {
                                try {
                                    val target = resolveRemoteFileTarget(
                                        container = container,
                                        server = server,
                                        path = path,
                                        obj = obj,
                                        directUrlOverride = directUrlOverride,
                                    )
                                    copyTextToClipboard(context, "直链", target.url, "已复制文件直链")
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

                // File metadata section
                IosGroupedSection(title = "文件属性") {
                    IosSettingsRow(
                        title = "路径",
                        value = PathUtils.normalizePath(path),
                        showChevron = false,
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
                        value = if (obj.size > 0L) Formatters.formatBytes(obj.size) else "未知",
                        showChevron = false,
                    )
                    IosHairlineDivider(startIndent = 16.dp)
                    IosSettingsRow(
                        title = "修改时间",
                        value = Formatters.formatDate(obj.modifiedEpochMs),
                        showChevron = false,
                    )
                }
                    }
                }
            }
        }
    }
}
