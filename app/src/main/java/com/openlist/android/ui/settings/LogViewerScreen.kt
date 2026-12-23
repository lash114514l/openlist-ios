package com.openlist.android.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.LogEntry
import com.openlist.android.core.util.LogLevel
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun LogViewerScreen(
    onBack: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val entries by AppLogger.entries.collectAsState()
    var selectedLevel by remember { mutableStateOf<LogLevel?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }

    val filteredEntries = remember(entries, selectedLevel, searchQuery) {
        val q = searchQuery.trim()
        entries.asReversed().filter { entry ->
            (selectedLevel == null || entry.level == selectedLevel) &&
                (q.isEmpty() ||
                    entry.message.contains(q, ignoreCase = true) ||
                    entry.category.contains(q, ignoreCase = true) ||
                    entry.level.name.contains(q, ignoreCase = true))
        }
    }

    fun buildFilteredLogText(): String {
        val q = searchQuery.trim().takeIf { it.isNotEmpty() }
        return AppLogger.exportText(
            filterLevel = selectedLevel,
            filterCategory = null,
            query = q,
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackground()

        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardBackground.copy(alpha = 0.94f))
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .height(52.dp)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = colors.accent,
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "运行日志",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "显示 ${filteredEntries.size} / ${entries.size} 条",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondaryLabel,
                    )
                }

                IconButton(
                    onClick = {
                        val exported = buildFilteredLogText()
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("OpenList Logs", exported))
                        Toast.makeText(context, "已复制 ${filteredEntries.size} 条日志", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "复制日志",
                        tint = colors.accent,
                    )
                }

                IconButton(
                    onClick = {
                        scope.launch {
                            exportAndShareLogs(context, buildFilteredLogText())
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "导出并分享日志",
                        tint = colors.accent,
                    )
                }

                IconButton(
                    onClick = {
                        if (entries.isNotEmpty()) {
                            showClearConfirm = true
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "清空日志",
                        tint = if (entries.isNotEmpty()) colors.danger else colors.tertiaryLabel,
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = colors.separator)

            val readableMaxWidth = if (layoutInfo.isTabletOrWide) 1040.dp else Dp.Unspecified
            val filterHorizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 14.dp
            val listHorizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 12.dp

            // Search bar & Level filter chips
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardBackground.copy(alpha = 0.88f)),
            ) {
                ReadableContentContainer(maxWidth = readableMaxWidth) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = filterHorizontalPad, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.elevatedSurface)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = colors.secondaryLabel,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "按模块或关键词过滤日志…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.tertiaryLabel,
                                    )
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.label),
                                    cursorBrush = SolidColor(colors.accent),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清除搜索",
                                    tint = colors.secondaryLabel,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { searchQuery = "" },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LogFilterChip(
                                label = "ALL (${entries.size})",
                                selected = selectedLevel == null,
                                tint = colors.accent,
                                onClick = { selectedLevel = null },
                            )
                            LogLevel.entries.forEach { level ->
                                val count = entries.count { it.level == level }
                                LogFilterChip(
                                    label = "${level.name} ($count)",
                                    selected = selectedLevel == level,
                                    tint = logLevelColor(level, colors),
                                    onClick = {
                                        selectedLevel = if (selectedLevel == level) null else level
                                    },
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = colors.separator)

            // Monospace Log List
            if (filteredEntries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (entries.isEmpty()) "暂无运行日志" else "没有匹配的日志记录",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryLabel,
                    )
                }
            } else {
                ReadableContentContainer(
                    maxWidth = readableMaxWidth,
                    modifier = Modifier.weight(1f),
                ) {
                    SelectionContainer(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.navigationBars),
                            contentPadding = PaddingValues(horizontal = listHorizontalPad, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(filteredEntries, key = { it.id }) { entry ->
                                LogEntryCard(entry = entry)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空运行日志") },
            text = { Text("确定要清空当前内存中的全部 ${entries.size} 条诊断日志吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        AppLogger.clear()
                        Toast.makeText(context, "已清空日志", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("清空", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }
}

@Composable
private fun LogFilterChip(
    label: String,
    selected: Boolean,
    tint: Color,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        ),
        color = if (selected) Color.White else tint,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) tint else colors.elevatedSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun LogEntryCard(entry: LogEntry) {
    val colors = LocalOpenListColors.current
    val levelColor = logLevelColor(entry.level, colors)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.cardBackground)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = entry.level.name,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                ),
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(levelColor)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
            Text(
                text = entry.category,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                ),
                color = colors.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = AppLogger.formatTimestamp(entry.timestampMs),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                ),
                color = colors.tertiaryLabel,
            )
        }
        Text(
            text = entry.message,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            ),
            color = colors.label,
        )
    }
}

private fun logLevelColor(
    level: LogLevel,
    colors: com.openlist.android.ui.theme.OpenListColors,
): Color = when (level) {
    LogLevel.DEBUG -> colors.secondaryLabel
    LogLevel.INFO -> colors.accent
    LogLevel.WARN -> colors.warning
    LogLevel.ERROR -> colors.danger
}

private suspend fun exportAndShareLogs(context: Context, text: String) {
    val fileResult = withContext(Dispatchers.IO) {
        runCatching {
            val exportDir = File(context.cacheDir, "openlist_logs").apply { mkdirs() }
            val logFile = File(exportDir, "openlist_android_logs.txt")
            logFile.writeText(text, Charsets.UTF_8)
            logFile
        }
    }

    fileResult.fold(
        onSuccess = { file ->
            runCatching {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "OpenList Android 运行日志")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(intent, "导出运行日志")
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(chooser)
            }.onFailure {
                shareLogTextFallback(context, text)
            }
        },
        onFailure = {
            shareLogTextFallback(context, text)
        },
    )
}

private fun shareLogTextFallback(context: Context, text: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "OpenList Android 运行日志")
            putExtra(Intent.EXTRA_TEXT, text.take(150_000))
        }
        val chooser = Intent.createChooser(intent, "分享运行日志")
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }.onFailure { ex ->
        Toast.makeText(context, "导出日志失败：${ex.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
    }
}
