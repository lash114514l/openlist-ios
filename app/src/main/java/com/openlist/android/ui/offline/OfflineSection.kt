package com.openlist.android.ui.offline

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

@Composable
fun OfflineSection(
    container: AppContainer,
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

    var totalDiskBytes by remember { mutableLongStateOf(0L) }
    var deleteCandidate by remember { mutableStateOf<OfflineFileRecord?>(null) }

    LaunchedEffect(records.size, activeTasks.size, pausedTasks.size) {
        totalDiskBytes = container.offlineManager.totalDiskBytes()
    }

    val isEmpty = activeTasks.isEmpty() && pausedTasks.isEmpty() && records.isEmpty()

    if (isEmpty) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.DownloadForOffline,
                    contentDescription = null,
                    tint = colors.tertiaryLabel,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "暂无离线缓存",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.secondaryLabel,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "在文件列表中长按视频、图片或文档即可加入离线下载",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.tertiaryLabel,
                )
            }
        }
        return
    }

    fun openRecord(rec: OfflineFileRecord) {
        val file = container.offlineManager.localFile(rec)
        if (file != null && file.exists()) {
            onOpenLocalRecord(rec, file)
        } else {
            onShowMessage("本地离线文件已丢失")
        }
    }

    fun saveRecordToGallery(rec: OfflineFileRecord) {
        val file = container.offlineManager.localFile(rec)
        if (file == null || !file.exists()) {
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
        if (file == null || !file.exists()) {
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

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val cols = AdaptiveLayoutMath.cardListColumns(maxWidth.value.roundToInt())

        if (cols >= 2) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(cols),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = layoutInfo.contentHorizontalPadding,
                    end = layoutInfo.contentHorizontalPadding,
                    top = 6.dp,
                    bottom = bottomContentPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Active & paused downloads section
                if (activeTasks.isNotEmpty() || pausedTasks.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "downloads_header") {
                        OfflineDownloadsHeader(
                            activeCount = activeTasks.size,
                            pausedCount = pausedTasks.size,
                            onPauseAll = { container.offlineManager.pauseAll() },
                            onResumeAll = { container.offlineManager.resumeAll() },
                        )
                    }

                    items(items = activeTasks, key = { "active_${it.id}" }) { task ->
                        ActiveDownloadRow(
                            task = task,
                            onPause = { container.offlineManager.pauseDownload(task.id) },
                            onCancel = { container.offlineManager.cancelDownload(task.id) },
                        )
                    }

                    items(items = pausedTasks, key = { "paused_${it.id}" }) { paused ->
                        PausedDownloadRow(
                            record = paused,
                            onResume = { container.offlineManager.resumeDownload(paused.id) },
                            onCancel = { container.offlineManager.cancelDownload(paused.id) },
                        )
                    }
                }

                // Completed library section
                if (records.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "completed_header") {
                        OfflineCompletedHeader(
                            completedCount = records.size,
                            totalDiskBytes = totalDiskBytes,
                        )
                    }

                    items(items = records, key = { "done_${it.id}" }) { rec ->
                        CompletedOfflineRow(
                            record = rec,
                            onOpen = { openRecord(rec) },
                            onSaveToGallery = { saveRecordToGallery(rec) },
                            onShare = { shareRecord(rec) },
                            onDelete = { deleteCandidate = rec },
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 14.dp,
                    end = 14.dp,
                    top = 6.dp,
                    bottom = bottomContentPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Active & paused downloads section
                if (activeTasks.isNotEmpty() || pausedTasks.isNotEmpty()) {
                    item(key = "downloads_header") {
                        OfflineDownloadsHeader(
                            activeCount = activeTasks.size,
                            pausedCount = pausedTasks.size,
                            onPauseAll = { container.offlineManager.pauseAll() },
                            onResumeAll = { container.offlineManager.resumeAll() },
                        )
                    }

                    items(items = activeTasks, key = { "active_${it.id}" }) { task ->
                        ActiveDownloadRow(
                            task = task,
                            onPause = { container.offlineManager.pauseDownload(task.id) },
                            onCancel = { container.offlineManager.cancelDownload(task.id) },
                        )
                    }

                    items(items = pausedTasks, key = { "paused_${it.id}" }) { paused ->
                        PausedDownloadRow(
                            record = paused,
                            onResume = { container.offlineManager.resumeDownload(paused.id) },
                            onCancel = { container.offlineManager.cancelDownload(paused.id) },
                        )
                    }
                }

                // Completed library section
                if (records.isNotEmpty()) {
                    item(key = "completed_header") {
                        OfflineCompletedHeader(
                            completedCount = records.size,
                            totalDiskBytes = totalDiskBytes,
                        )
                    }

                    items(items = records, key = { "done_${it.id}" }) { rec ->
                        CompletedOfflineRow(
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
    }

    deleteCandidate?.let { rec ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("删除离线文件") },
            text = { Text("确定要删除本地缓存「${rec.name}」吗？（不会影响云端原文件）") },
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
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun OfflineDownloadsHeader(
    activeCount: Int,
    pausedCount: Int,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "下载队列 (${activeCount + pausedCount})",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.secondaryLabel,
            modifier = Modifier.weight(1f),
        )
        if (activeCount > 0) {
            TextButton(onClick = onPauseAll) {
                Text("全部暂停", color = colors.warning)
            }
        }
        if (pausedCount > 0) {
            TextButton(onClick = onResumeAll) {
                Text("全部继续", color = colors.accent)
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
            text = "已离线 ($completedCount)",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.secondaryLabel,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "占用 ${Formatters.formatBytes(totalDiskBytes)}",
            style = MaterialTheme.typography.labelSmall,
            color = colors.tertiaryLabel,
        )
    }
}

@Composable
private fun ActiveDownloadRow(
    task: ActiveDownloadTask,
    onPause: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    GlassCard(cornerRadius = 14.dp, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = task.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onPause, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Pause,
                        contentDescription = "暂停",
                        tint = colors.warning,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "取消",
                        tint = colors.secondaryLabel,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            LinearProgressIndicator(
                progress = { task.progress.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = if (task.isDecrypting) colors.success else colors.accent,
                trackColor = colors.separator,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val progressText = if (task.totalBytes > 0L) {
                    "${Formatters.formatBytes(task.bytesWritten)} / ${Formatters.formatBytes(task.totalBytes)}"
                } else {
                    Formatters.formatBytes(task.bytesWritten)
                }
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryLabel,
                )
                val statusText = when {
                    task.isDecrypting -> "本地流式解密中..."
                    task.speedBytesPerSecond > 0.0 -> {
                        val speed = Formatters.formatSpeed(task.speedBytesPerSecond)
                        val eta = task.etaSeconds?.let { " · 剩余 ${Formatters.formatEta(it)}" }.orEmpty()
                        "$speed$eta"
                    }
                    else -> "连接中..."
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (task.isDecrypting) colors.success else colors.accent,
                )
            }
        }
    }
}

@Composable
private fun PausedDownloadRow(
    record: PausedDownloadRecord,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val progress = if (record.totalBytes > 0L) {
        (record.bytesWritten.toFloat() / record.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    GlassCard(cornerRadius = 14.dp, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = record.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onResume, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "继续",
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "取消",
                        tint = colors.secondaryLabel,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = if (record.failedMessage != null) colors.danger else colors.warning,
                trackColor = colors.separator,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (record.totalBytes > 0L) {
                        "${Formatters.formatBytes(record.bytesWritten)} / ${Formatters.formatBytes(record.totalBytes)}"
                    } else {
                        "已暂停"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryLabel,
                )
                Text(
                    text = record.failedMessage?.takeIf { it.isNotBlank() } ?: "已暂停（点击继续）",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (record.failedMessage != null) colors.danger else colors.warning,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CompletedOfflineRow(
    record: OfflineFileRecord,
    onOpen: () -> Unit,
    onSaveToGallery: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    val syntheticObj = remember(record) {
        OpenListObject(
            name = record.name,
            size = record.sizeBytes,
            isDir = false,
            type = when {
                record.isVideo -> OpenListFileKind.VIDEO.raw
                record.isImage -> OpenListFileKind.IMAGE.raw
                else -> OpenListFileKind.UNKNOWN.raw
            },
        )
    }

    GlassCard(
        cornerRadius = 14.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileFormatIconBadge(obj = syntheticObj, size = 40.dp)

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = record.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDone,
                        contentDescription = null,
                        tint = colors.success,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "${Formatters.formatBytes(record.sizeBytes)} · ${record.serverName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "离线操作",
                        tint = colors.secondaryLabel,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (record.isVideo || record.isImage) {
                        DropdownMenuItem(
                            text = { Text("保存到相册") },
                            leadingIcon = { Icon(Icons.Rounded.SaveAlt, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onSaveToGallery()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("分享文件") },
                        leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onShare()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除本地缓存", color = colors.danger) },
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
}
