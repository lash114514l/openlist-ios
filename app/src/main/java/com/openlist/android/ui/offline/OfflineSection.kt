package com.openlist.android.ui.offline

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.openlist.android.core.model.ActiveDownloadTask
import com.openlist.android.core.model.OfflineFileRecord
import com.openlist.android.core.model.OpenListFileKind
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.PausedDownloadRecord
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.browser.FileFormatIconBadge
import com.openlist.android.ui.theme.AdaptiveLayoutMath
import com.openlist.android.ui.theme.EmptyStateGlassCard
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

@Composable
fun OfflineSection(
    container: AppContainer,
    topContentPadding: Dp = 4.dp,
    bottomContentPadding: Dp = 96.dp,
    onShowMessage: (String) -> Unit,
    onOpenLocalRecord: (OfflineFileRecord, File) -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val records by container.offlineManager.records.collectAsState()
    val activeTasks by container.offlineManager.activeTasks.collectAsState()
    val pausedTasks by container.offlineManager.pausedTasks.collectAsState()
    val lastError by container.offlineManager.lastErrorMessage.collectAsState()

    val navBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val effectiveBottomPadding = bottomContentPadding + navBottomInset + 12.dp

    var totalDiskBytes by remember { mutableLongStateOf(0L) }
    var deleteCandidate by remember { mutableStateOf<OfflineFileRecord?>(null) }

    val recordsBytesKey = remember(records) { records.sumOf { it.sizeBytes } }
    LaunchedEffect(records.size, recordsBytesKey, activeTasks.size, pausedTasks.size) {
        totalDiskBytes = container.offlineManager.totalDiskBytes()
    }

    LaunchedEffect(lastError) {
        val msg = lastError?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        onShowMessage(msg)
        container.offlineManager.clearLastError()
    }

    val isEmpty = activeTasks.isEmpty() && pausedTasks.isEmpty() && records.isEmpty()

    if (isEmpty) {
        EmptyStateGlassCard(
            icon = Icons.Rounded.DownloadForOffline,
            title = "暂无离线缓存",
            description = "长按视频、图片或文档选择「下载离线缓存」，弱网或无网络时也能直接流畅观看。",
            modifier = Modifier.padding(top = topContentPadding, bottom = effectiveBottomPadding),
        )
        return
    }

    fun openRecord(rec: OfflineFileRecord) {
        val file = container.offlineManager.localFile(rec)
        if (file.exists() && file.isFile) {
            onOpenLocalRecord(rec, file)
        } else {
            onShowMessage("本地缓存文件已不存在，请删除后重新下载")
        }
    }

    fun saveRecordToGallery(rec: OfflineFileRecord) {
        val file = container.offlineManager.localFile(rec)
        if (!file.exists()) {
            onShowMessage("本地文件不存在，无法导出")
        } else {
            scope.launch {
                val res = container.offlineManager.saveFileToGallery(
                    file = file,
                    displayName = rec.name,
                    isVideo = rec.isVideo,
                )
                res.onSuccess {
                    onShowMessage("已保存到系统相册：${rec.name}")
                }.onFailure { err ->
                    onShowMessage("保存相册失败：${err.message ?: "未知错误"}")
                }
            }
        }
    }

    fun shareRecord(rec: OfflineFileRecord) {
        val file = container.offlineManager.localFile(rec)
        if (!file.exists()) {
            onShowMessage("本地文件不存在，无法分享")
        } else {
            runCatching {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                val mime = PathUtils.mimeTypeForName(rec.name)
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TITLE, rec.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(sendIntent, "分享 ${rec.name}"))
            }.onFailure { err ->
                onShowMessage("分享失败：${err.message ?: "未知错误"}")
            }
        }
    }

    val hasRunningActive = activeTasks.any { !it.isPaused && it.failedMessage == null }
    val hasResumable = pausedTasks.isNotEmpty() || activeTasks.any { it.isPaused || it.failedMessage != null }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val cols = AdaptiveLayoutMath.cardListColumns(maxWidth.value.roundToInt())

        if (cols >= 2) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(cols),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = layoutInfo.contentHorizontalPadding,
                    end = layoutInfo.contentHorizontalPadding,
                    top = topContentPadding,
                    bottom = effectiveBottomPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (activeTasks.isNotEmpty() || pausedTasks.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "downloads_header") {
                        OfflineDownloadsHeader(
                            totalCount = activeTasks.size + pausedTasks.size,
                            hasRunningActive = hasRunningActive,
                            hasResumable = hasResumable,
                            onPauseAll = { container.offlineManager.pauseAll() },
                            onResumeAll = { container.offlineManager.resumeAll() },
                        )
                    }

                    items(items = activeTasks, key = { "active_${it.id}" }) { task ->
                        GlassCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                            ActiveDownloadRowContent(
                                task = task,
                                onPause = { container.offlineManager.pauseDownload(task.id) },
                                onResume = { container.offlineManager.resumeDownload(task.id) },
                                onCancel = { container.offlineManager.cancelDownload(task.id) },
                            )
                        }
                    }

                    items(items = pausedTasks, key = { "paused_${it.id}" }) { paused ->
                        GlassCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                            PausedDownloadRowContent(
                                record = paused,
                                onResume = { container.offlineManager.resumeDownload(paused.id) },
                                onCancel = { container.offlineManager.cancelDownload(paused.id) },
                            )
                        }
                    }
                }

                if (records.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "completed_header") {
                        OfflineCompletedHeader(
                            completedCount = records.size,
                            totalDiskBytes = totalDiskBytes,
                        )
                    }

                    items(items = records, key = { "done_${it.id}" }) { rec ->
                        GlassCard(cornerRadius = 16.dp, modifier = Modifier.fillMaxWidth()) {
                            CompletedOfflineRowContent(
                                record = rec,
                                onOpen = { openRecord(rec) },
                                onSaveToGallery = { saveRecordToGallery(rec) },
                                onShare = { shareRecord(rec) },
                                onDelete = { deleteCandidate = rec },
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = topContentPadding,
                    bottom = effectiveBottomPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Grouped Liquid Glass download queue section
                if (activeTasks.isNotEmpty() || pausedTasks.isNotEmpty()) {
                    item(key = "downloads_grouped_section") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            OfflineDownloadsHeader(
                                totalCount = activeTasks.size + pausedTasks.size,
                                hasRunningActive = hasRunningActive,
                                hasResumable = hasResumable,
                                onPauseAll = { container.offlineManager.pauseAll() },
                                onResumeAll = { container.offlineManager.resumeAll() },
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            GlassCard(
                                cornerRadius = 18.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                activeTasks.forEachIndexed { idx, task ->
                                    ActiveDownloadRowContent(
                                        task = task,
                                        onPause = { container.offlineManager.pauseDownload(task.id) },
                                        onResume = { container.offlineManager.resumeDownload(task.id) },
                                        onCancel = { container.offlineManager.cancelDownload(task.id) },
                                    )
                                    val hasMore = idx < activeTasks.lastIndex || pausedTasks.isNotEmpty()
                                    if (hasMore) {
                                        IosHairlineDivider(startIndent = 56.dp)
                                    }
                                }
                                pausedTasks.forEachIndexed { idx, paused ->
                                    PausedDownloadRowContent(
                                        record = paused,
                                        onResume = { container.offlineManager.resumeDownload(paused.id) },
                                        onCancel = { container.offlineManager.cancelDownload(paused.id) },
                                    )
                                    if (idx < pausedTasks.lastIndex) {
                                        IosHairlineDivider(startIndent = 56.dp)
                                    }
                                }
                            }
                        }
                    }
                }

                // Grouped Liquid Glass completed offline library section
                if (records.isNotEmpty()) {
                    item(key = "completed_grouped_section") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            OfflineCompletedHeader(
                                completedCount = records.size,
                                totalDiskBytes = totalDiskBytes,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            GlassCard(
                                cornerRadius = 18.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                records.forEachIndexed { idx, rec ->
                                    CompletedOfflineRowContent(
                                        record = rec,
                                        onOpen = { openRecord(rec) },
                                        onSaveToGallery = { saveRecordToGallery(rec) },
                                        onShare = { shareRecord(rec) },
                                        onDelete = { deleteCandidate = rec },
                                    )
                                    if (idx < records.lastIndex) {
                                        IosHairlineDivider(startIndent = 64.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    deleteCandidate?.let { rec ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            containerColor = colors.glassFallbackElevated,
            title = { Text("删除离线文件", fontWeight = FontWeight.SemiBold, color = colors.label) },
            text = {
                Text(
                    "确定要删除本地缓存「${rec.name}」吗？（不会影响云端原文件）",
                    color = colors.secondaryLabel,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteCandidate = null
                        container.offlineManager.deleteRecord(rec.id)
                        onShowMessage("已删除离线缓存")
                    },
                ) {
                    Text("删除", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }
}

@Composable
private fun OfflineDownloadsHeader(
    totalCount: Int,
    hasRunningActive: Boolean,
    hasResumable: Boolean,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "下载任务（$totalCount）",
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = colors.secondaryLabel,
            modifier = Modifier.weight(1f),
        )
        if (hasRunningActive) {
            GlassPill(
                tint = colors.warning,
                onClick = onPauseAll,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "全部暂停",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.warning,
                )
            }
        }
        if (hasResumable) {
            GlassPill(
                tint = colors.accent,
                onClick = onResumeAll,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "全部继续",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accent,
                )
            }
        }
    }
}

@Composable
private fun OfflineCompletedHeader(
    completedCount: Int,
    totalDiskBytes: Long,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "已缓存（$completedCount）",
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = colors.secondaryLabel,
            modifier = Modifier.weight(1f),
        )
        GlassPill(
            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 3.dp),
        ) {
            Text(
                text = "共占用 ${Formatters.formatBytes(totalDiskBytes)}",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                ),
                color = colors.secondaryLabel,
            )
        }
    }
}

@Composable
private fun ActiveDownloadRowContent(
    task: ActiveDownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val hasFailed = !task.failedMessage.isNullOrBlank()
    val stateColor = when {
        hasFailed -> colors.danger
        task.isPaused -> colors.warning
        task.isDecrypting -> colors.success
        else -> colors.accent
    }
    val clampedProgress = task.progress.toFloat().coerceIn(0f, 1f)
    val percent = (clampedProgress * 100f).roundToInt().coerceIn(0, 100)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DownloadTypeIcon(
            name = task.name,
            isVideo = task.isVideo,
            isImage = false,
            tint = stateColor,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = task.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            LinearProgressIndicator(
                progress = { clampedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = stateColor,
                trackColor = colors.separator,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val statusText = when {
                    hasFailed -> "失败：${task.failedMessage}"
                    task.isDecrypting -> "本地流式解密中..."
                    task.isPaused -> "已暂停"
                    else -> buildString {
                        append(Formatters.formatBytes(task.bytesWritten))
                        if (task.totalBytes > 0L) {
                            append(" / ")
                            append(Formatters.formatBytes(task.totalBytes))
                        }
                        if (task.speedBytesPerSecond > 1024.0) {
                            append(" · ")
                            append(Formatters.formatSpeed(task.speedBytesPerSecond))
                        }
                        val eta = task.etaSeconds
                        if (eta != null && eta.isFinite() && eta < 86_400.0 * 7) {
                            append(" · 剩 ")
                            append(Formatters.formatEta(eta))
                        }
                    }
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = if (hasFailed || task.isDecrypting || task.isPaused) stateColor else colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = stateColor,
                )
            }
        }

        // Primary action: Retry / Resume / Pause
        val primaryIcon = when {
            hasFailed -> Icons.Rounded.Refresh
            task.isPaused -> Icons.Rounded.PlayArrow
            else -> Icons.Rounded.Pause
        }
        val primaryTint = when {
            hasFailed -> colors.warning
            task.isPaused -> colors.success
            else -> colors.accent
        }
        val primaryDesc = when {
            hasFailed -> "重试"
            task.isPaused -> "继续"
            else -> "暂停"
        }
        TactileCircleAction(
            icon = primaryIcon,
            contentDescription = primaryDesc,
            tint = primaryTint,
            onClick = { if (hasFailed || task.isPaused) onResume() else onPause() },
        )
        TactileCircleAction(
            icon = Icons.Rounded.Close,
            contentDescription = "取消",
            tint = colors.secondaryLabel,
            onClick = onCancel,
        )
    }
}

@Composable
private fun PausedDownloadRowContent(
    record: PausedDownloadRecord,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val hasFailed = !record.failedMessage.isNullOrBlank()
    val stateColor = if (hasFailed) colors.danger else colors.warning
    val effectiveTotal = if (record.totalBytes > 0L) record.totalBytes else record.expectedSize
    val progress = if (effectiveTotal > 0L) {
        (record.bytesWritten.toFloat() / effectiveTotal.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val percent = (progress * 100f).roundToInt().coerceIn(0, 100)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DownloadTypeIcon(
            name = record.name,
            isVideo = record.isVideo,
            isImage = record.isImage,
            tint = stateColor,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = record.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = stateColor,
                trackColor = colors.separator,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val detailText = if (hasFailed) {
                    "失败：${record.failedMessage}"
                } else if (effectiveTotal > 0L) {
                    "${Formatters.formatBytes(record.bytesWritten)} / ${Formatters.formatBytes(effectiveTotal)} · 已暂停"
                } else if (record.bytesWritten > 0L) {
                    "${Formatters.formatBytes(record.bytesWritten)} · 已暂停"
                } else {
                    "${record.serverName} · 已暂停（点击继续）"
                }
                Text(
                    text = detailText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = stateColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = stateColor,
                )
            }
        }

        TactileCircleAction(
            icon = if (hasFailed) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow,
            contentDescription = if (hasFailed) "重试" else "继续",
            tint = if (hasFailed) colors.warning else colors.success,
            onClick = onResume,
        )
        TactileCircleAction(
            icon = Icons.Rounded.Close,
            contentDescription = "取消",
            tint = colors.secondaryLabel,
            onClick = onCancel,
        )
    }
}

@Composable
private fun CompletedOfflineRowContent(
    record: OfflineFileRecord,
    onOpen: () -> Unit,
    onSaveToGallery: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    val syntheticObj = remember(record) {
        val ext = PathUtils.fileExtension(record.name)
        val kind = when {
            record.isVideo -> OpenListFileKind.VIDEO.raw
            record.isImage -> OpenListFileKind.IMAGE.raw
            ext in PathUtils.audioExtensions -> OpenListFileKind.AUDIO.raw
            else -> OpenListFileKind.UNKNOWN.raw
        }
        OpenListObject(
            name = record.name,
            size = record.sizeBytes,
            isDir = false,
            modified = Formatters.formatIsoTimestamp(record.downloadedAtMs),
            type = kind,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FileFormatIconBadge(obj = syntheticObj, size = 40.dp)

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = record.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CloudDone,
                    contentDescription = null,
                    tint = colors.success,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = "${record.serverName} · ${Formatters.formatBytes(record.sizeBytes)} · ${Formatters.formatRelativeDate(record.downloadedAtMs)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = "离线操作",
                    tint = colors.secondaryLabel,
                    modifier = Modifier.size(20.dp),
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = colors.glassCapsuleSurface,
            ) {
                if (record.isVideo || record.isImage) {
                    DropdownMenuItem(
                        text = { Text("保存到系统相册", color = colors.label) },
                        leadingIcon = { Icon(Icons.Rounded.SaveAlt, contentDescription = null, tint = colors.accent) },
                        onClick = {
                            menuExpanded = false
                            onSaveToGallery()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text("系统分享", color = colors.label) },
                    leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null, tint = colors.accent) },
                    onClick = {
                        menuExpanded = false
                        onShare()
                    },
                )
                DropdownMenuItem(
                    text = { Text("删除离线文件", color = colors.danger) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = colors.danger)
                    },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun DownloadTypeIcon(
    name: String,
    isVideo: Boolean,
    isImage: Boolean,
    tint: Color,
) {
    val colors = LocalOpenListColors.current
    val ext = remember(name) { PathUtils.fileExtension(name) }
    val icon: ImageVector = when {
        isVideo || ext in PathUtils.videoExtensions -> Icons.Rounded.Movie
        isImage || ext in PathUtils.imageExtensions -> Icons.Rounded.Image
        ext in PathUtils.audioExtensions -> Icons.Rounded.AudioFile
        else -> Icons.Rounded.InsertDriveFile
    }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        tint.copy(alpha = if (colors.isDark) 0.24f else 0.18f),
                        tint.copy(alpha = if (colors.isDark) 0.12f else 0.08f),
                    ),
                ),
            )
            .border(
                width = 0.65.dp,
                brush = Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = if (colors.isDark) 0.28f else 0.62f),
                        tint.copy(alpha = 0.36f),
                    ),
                ),
                shape = shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun TactileCircleAction(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        tint.copy(alpha = if (colors.isDark) 0.24f else 0.18f),
                        tint.copy(alpha = if (colors.isDark) 0.12f else 0.08f),
                    ),
                ),
            )
            .border(
                width = 0.65.dp,
                brush = Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = if (colors.isDark) 0.28f else 0.62f),
                        tint.copy(alpha = 0.34f),
                    ),
                ),
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(17.dp),
        )
    }
}
