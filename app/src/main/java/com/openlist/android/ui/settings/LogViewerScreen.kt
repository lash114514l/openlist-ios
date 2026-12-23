package com.openlist.android.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.openlist.android.ui.theme.EmptyStateGlassCard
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
import com.openlist.android.ui.theme.ReadableContentContainer
import com.openlist.android.ui.theme.SpecularCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val ALL_CATEGORIES = "全部"
private const val MAX_CLIPBOARD_LOG_CHARS = 250_000

@Composable
fun LogViewerScreen(
    onBack: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val entries by AppLogger.entries.collectAsState()
    var selectedLevel by remember { mutableStateOf<LogLevel?>(null) }
    var selectedCategory by remember { mutableStateOf(ALL_CATEGORIES) }
    var searchQuery by remember { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }
    var topChromeHeightPx by remember { mutableIntStateOf(0) }

    val categories = remember(entries) {
        val unique = entries.map { it.category }.distinct().sorted()
        listOf(ALL_CATEGORIES) + unique
    }

    // Reset category filter if previously selected category no longer exists after clear/trim
    LaunchedEffect(categories) {
        if (selectedCategory != ALL_CATEGORIES && selectedCategory !in categories) {
            selectedCategory = ALL_CATEGORIES
        }
    }

    val filteredEntries = remember(entries, selectedLevel, selectedCategory, searchQuery) {
        val q = searchQuery.trim()
        entries.asReversed().filter { entry ->
            (selectedLevel == null || entry.level == selectedLevel) &&
                (selectedCategory == ALL_CATEGORIES || entry.category == selectedCategory) &&
                (q.isEmpty() ||
                    entry.message.contains(q, ignoreCase = true) ||
                    entry.category.contains(q, ignoreCase = true) ||
                    entry.level.name.contains(q, ignoreCase = true))
        }
    }

    fun buildFilteredLogText(): String {
        val q = searchQuery.trim().takeIf { it.isNotEmpty() }
        val cat = selectedCategory.takeIf { it != ALL_CATEGORIES }
        return AppLogger.exportText(
            filterLevel = selectedLevel,
            filterCategory = cat,
            query = q,
        )
    }

    fun copyFilteredLogs() {
        if (filteredEntries.isEmpty()) return
        val exported = buildFilteredLogText()
        if (exported.isEmpty()) return
        val clipped = if (exported.length > MAX_CLIPBOARD_LOG_CHARS) {
            exported.takeLast(MAX_CLIPBOARD_LOG_CHARS)
        } else {
            exported
        }
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("OpenList Logs", clipped))
            val msg = if (exported.length > MAX_CLIPBOARD_LOG_CHARS) {
                "日志较长，已复制末尾 ${MAX_CLIPBOARD_LOG_CHARS / 1000}K 字符（完整日志请使用导出）"
            } else {
                "已复制 ${filteredEntries.size} 条日志"
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "复制失败，请使用导出文件分享", Toast.LENGTH_SHORT).show()
        }
    }

    val readableMaxWidth = if (layoutInfo.isTabletOrWide) 1040.dp else Dp.Unspecified
    val filterHorizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 14.dp
    val listHorizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 12.dp
    val topChromeDp = with(density) {
        if (topChromeHeightPx > 0) topChromeHeightPx.toDp() else 188.dp
    }
    val bottomClearance = if (entries.isNotEmpty()) 96.dp else 28.dp

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            Box(modifier = Modifier.fillMaxSize()) {
                AmbientGlassBackground()

                if (filteredEntries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                start = if (layoutInfo.isTabletOrWide) listHorizontalPad else 0.dp,
                                end = if (layoutInfo.isTabletOrWide) listHorizontalPad else 0.dp,
                                top = topChromeDp + 12.dp,
                                bottom = bottomClearance,
                            )
                            .windowInsetsPadding(WindowInsets.navigationBars),
                    ) {
                        EmptyStateGlassCard(
                            icon = Icons.Rounded.BugReport,
                            title = if (entries.isEmpty()) "暂无运行日志" else "没有匹配的日志记录",
                            description = if (entries.isEmpty()) {
                                "复现操作（如浏览目录、加载封面、播放视频或解密文件）后即可在此查看详细诊断信息。"
                            } else {
                                "尝试调整日志级别、模块筛选或清空搜索关键词。"
                            },
                            actionTitle = if (entries.isNotEmpty() && (selectedLevel != null || selectedCategory != ALL_CATEGORIES || searchQuery.isNotBlank())) {
                                "重置筛选条件"
                            } else {
                                null
                            },
                            onAction = {
                                selectedLevel = null
                                selectedCategory = ALL_CATEGORIES
                                searchQuery = ""
                            },
                        )
                    }
                } else {
                    ReadableContentContainer(
                        maxWidth = readableMaxWidth,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (layoutInfo.isTabletOrWide) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .windowInsetsPadding(WindowInsets.navigationBars)
                                    .padding(
                                        start = listHorizontalPad,
                                        end = listHorizontalPad,
                                        top = topChromeDp + 8.dp,
                                        bottom = 16.dp,
                                    ),
                            ) {
                                SpecularCard(
                                    cornerRadius = 20.dp,
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    SelectionContainer(modifier = Modifier.fillMaxSize()) {
                                        LazyColumn(
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(
                                                top = 6.dp,
                                                bottom = bottomClearance,
                                            ),
                                        ) {
                                            itemsIndexed(filteredEntries, key = { _, it -> it.id }) { idx, entry ->
                                                LogConsoleRow(entry = entry)
                                                if (idx < filteredEntries.lastIndex) {
                                                    IosHairlineDivider(startIndent = 14.dp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            SelectionContainer(modifier = Modifier.fillMaxSize()) {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(
                                        start = listHorizontalPad,
                                        end = listHorizontalPad,
                                        top = topChromeDp + 8.dp,
                                        bottom = bottomClearance,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(filteredEntries, key = { it.id }) { entry ->
                                        LogEntryCard(entry = entry)
                                    }
                                    item(key = "logs_nav_spacer") {
                                        Spacer(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        overlay = {
            // Floating GPU-refracting Top Bar + Search Capsule + Level/Category Filter Pills
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { size -> topChromeHeightPx = size.height },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val logSubtitle = if (filteredEntries.size != entries.size) {
                    "已筛选 ${filteredEntries.size} / ${entries.size} 条"
                } else {
                    "共 ${entries.size} 条脱敏诊断日志"
                }

                if (layoutInfo.isTabletOrWide) {
                    val sidebarState = LocalPadSidebarState.current
                    PadFloatingToolbar(
                        title = "运行日志（${filteredEntries.size}）",
                        subtitle = logSubtitle,
                        horizontalPadding = layoutInfo.contentHorizontalPadding,
                        leading = {
                            if (sidebarState.hasPersistentSidebar && !sidebarState.isSidebarExpanded) {
                                PadSidebarToggleButton()
                            }
                            GlassCircle(
                                size = 36.dp,
                                clear = true,
                                onClick = onBack,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowBackIosNew,
                                    contentDescription = "返回",
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        },
                        trailing = {
                            GlassCircle(
                                size = 36.dp,
                                tint = if (entries.isNotEmpty()) colors.danger else null,
                                clear = true,
                                onClick = if (entries.isNotEmpty()) {
                                    { showClearConfirm = true }
                                } else {
                                    null
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = "清空日志",
                                    tint = if (entries.isNotEmpty()) colors.danger else colors.tertiaryLabel,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                    )
                } else {
                    GlassTopBar(
                        title = "运行日志（${filteredEntries.size}）",
                        subtitle = logSubtitle,
                        leading = {
                            GlassCircle(
                                size = 36.dp,
                                clear = true,
                                onClick = onBack,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "返回",
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                        trailing = {
                            GlassCircle(
                                size = 34.dp,
                                tint = if (entries.isNotEmpty()) colors.danger else null,
                                clear = true,
                                onClick = if (entries.isNotEmpty()) {
                                    { showClearConfirm = true }
                                } else {
                                    null
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Delete,
                                    contentDescription = "清空日志",
                                    tint = if (entries.isNotEmpty()) colors.danger else colors.tertiaryLabel,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                    )
                }

                ReadableContentContainer(maxWidth = readableMaxWidth) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = filterHorizontalPad, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassCapsule(
                            modifier = Modifier.fillMaxWidth(),
                            chromaticAberration = true,
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = colors.secondaryLabel,
                                modifier = Modifier.size(16.dp),
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "按模块或关键词搜索日志…",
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

                        // Combined Level + Category Liquid Glass capsule filter bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LogFilterChip(
                                label = "全部级别 (${entries.size})",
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

                            if (categories.size > 1) {
                                Box(
                                    modifier = Modifier
                                        .padding(horizontal = 3.dp)
                                        .width(1.dp)
                                        .height(16.dp)
                                        .background(colors.separator.copy(alpha = if (colors.isDark) 0.30f else 0.18f)),
                                )
                                categories.forEach { category ->
                                    LogFilterChip(
                                        label = category,
                                        selected = selectedCategory == category,
                                        tint = colors.teal,
                                        onClick = { selectedCategory = category },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Floating bottom Copy / Export / Clear Liquid Glass action dock
            androidx.compose.animation.AnimatedVisibility(
                visible = entries.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                GlassFloatingBar(
                    chromaticAberration = true,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassPill(
                            tint = if (filteredEntries.isNotEmpty()) colors.accent else null,
                            clear = filteredEntries.isEmpty(),
                            onClick = if (filteredEntries.isNotEmpty()) ({ copyFilteredLogs() }) else null,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "复制日志",
                                tint = if (filteredEntries.isNotEmpty()) colors.accent else colors.tertiaryLabel,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "复制",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (filteredEntries.isNotEmpty()) colors.accent else colors.tertiaryLabel,
                            )
                        }

                        GlassPill(
                            tint = if (filteredEntries.isNotEmpty()) colors.teal else null,
                            clear = filteredEntries.isEmpty(),
                            onClick = if (filteredEntries.isNotEmpty()) {
                                {
                                    scope.launch {
                                        exportAndShareLogs(context, buildFilteredLogText())
                                    }
                                }
                            } else {
                                null
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "导出并分享日志",
                                tint = if (filteredEntries.isNotEmpty()) colors.teal else colors.tertiaryLabel,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "导出",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (filteredEntries.isNotEmpty()) colors.teal else colors.tertiaryLabel,
                            )
                        }

                        GlassPill(
                            tint = colors.danger,
                            onClick = { showClearConfirm = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "清空日志",
                                tint = colors.danger,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "清空",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.danger,
                            )
                        }
                    }
                }
            }
        },
    )

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            title = { Text("清空运行日志") },
            text = { Text("确定要清空当前内存中的全部 ${entries.size} 条诊断日志吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        AppLogger.clear()
                        selectedCategory = ALL_CATEGORIES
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
    GlassPill(
        tint = if (selected) tint else null,
        clear = !selected,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (selected) tint else colors.label,
        )
    }
}

@Composable
private fun LogConsoleRow(entry: LogEntry) {
    val colors = LocalOpenListColors.current
    val levelColor = logLevelColor(entry.level, colors)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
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
                color = levelColor,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(levelColor.copy(alpha = 0.16f))
                    .padding(horizontal = 7.dp, vertical = 1.dp),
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

@Composable
private fun LogEntryCard(entry: LogEntry) {
    val colors = LocalOpenListColors.current
    val levelColor = logLevelColor(entry.level, colors)

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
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
                    color = levelColor,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(levelColor.copy(alpha = 0.16f))
                        .padding(horizontal = 7.dp, vertical = 1.dp),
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
}

private fun logLevelColor(
    level: LogLevel,
    colors: com.openlist.android.ui.theme.OpenListColors,
): Color = when (level) {
    LogLevel.DEBUG -> colors.secondaryLabel
    LogLevel.INFO -> colors.teal
    LogLevel.WARN -> colors.warning
    LogLevel.ERROR -> colors.danger
}

private suspend fun exportAndShareLogs(context: Context, text: String) {
    if (text.isBlank()) {
        Toast.makeText(context, "暂无可导出的日志", Toast.LENGTH_SHORT).show()
        return
    }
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
