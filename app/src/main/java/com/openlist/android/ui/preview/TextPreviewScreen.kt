package com.openlist.android.ui.preview

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WrapText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.TextEncodingDetector
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCapsule
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassSurface
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.util.Locale

private const val TEXT_LARGE_FILE_THRESHOLD: Long = 2L * 1024L * 1024L // 2 MiB
private const val TEXT_HEAD_PREVIEW_BYTES: Long = 512L * 1024L // 512 KiB
private const val TEXT_CRYPT_MAX_FULL_BYTES: Long = 20L * 1024L * 1024L // 20 MiB
private const val TEXT_PLAIN_MAX_FULL_BYTES: Long = 50L * 1024L * 1024L // 50 MiB
private const val MAX_PRETTY_JSON_CHARS: Int = 4 * 1024 * 1024 // 4M chars cap for JSON AST pretty-print

@OptIn(ExperimentalSerializationApi::class)
private val prettyJsonFormatter = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

@Composable
internal fun TextPreviewScreen(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    localFile: File?,
    directUrlOverride: String?,
    cryptContext: CryptDirectContext?,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val settings by container.appState.settings.collectAsState()

    val isMarkdownFile = remember(obj.name) { obj.isMarkdown }
    val isJsonFile = remember(obj.name) { obj.isJson }

    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var rawText by remember { mutableStateOf("") }
    var encodingName by remember { mutableStateOf("UTF-8") }
    var isBinary by remember { mutableStateOf(false) }
    var isTruncated by remember { mutableStateOf(false) }
    var hitHardCap by remember { mutableStateOf(false) }
    var loadedByteCount by remember { mutableLongStateOf(0L) }
    var totalFileSize by remember { mutableLongStateOf(obj.size) }
    var requestFullLoad by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    var renderMarkdown by remember(obj.name) { mutableStateOf(isMarkdownFile) }
    var prettyJson by remember(obj.name) { mutableStateOf(isJsonFile) }
    var showLineNumbers by remember(obj.name) { mutableStateOf(!isMarkdownFile) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeMatchCursor by remember { mutableIntStateOf(0) }

    var topChromeHeightPx by remember { mutableIntStateOf(0) }
    var bottomChromeHeightPx by remember { mutableIntStateOf(0) }

    val fontSizeSp = settings.textPreviewFontSize.toFloat().coerceIn(10f, 26f)
    val wrapLines = settings.textPreviewWrapLines

    fun isInsideCryptTemp(file: File): Boolean = runCatching {
        val dirPath = container.previewFileCache.cryptTempDirectory.canonicalFile.path
        val filePath = file.canonicalFile.path
        filePath == dirPath || filePath.startsWith(dirPath + File.separator)
    }.getOrDefault(false)

    val isEncryptedText = remember(cryptContext, localFile) {
        cryptContext != null || (localFile != null && isInsideCryptTemp(localFile))
    }
    val ephemeralExportFiles = remember { mutableListOf<File>() }

    DisposableEffect(Unit) {
        onDispose {
            val exportsToDelete = ephemeralExportFiles.toList()
            ephemeralExportFiles.clear()
            if (exportsToDelete.isNotEmpty()) {
                container.appScope.launch(Dispatchers.IO) {
                    exportsToDelete.forEach { container.previewFileCache.deleteEphemeralFile(it) }
                }
            }
        }
    }

    // Close in-file search bar before dismissing screen on system Back
    BackHandler(enabled = showSearchBar) {
        showSearchBar = false
        searchQuery = ""
    }

    LaunchedEffect(server.id, path, localFile, directUrlOverride, requestFullLoad, reloadNonce) {
        isLoading = true
        errorMessage = null
        try {
            val loaded = withContext(Dispatchers.IO) {
                loadTextBytes(
                    container = container,
                    server = server,
                    path = path,
                    obj = obj,
                    localFile = localFile,
                    directUrlOverride = directUrlOverride,
                    cryptContext = cryptContext,
                    loadFull = requestFullLoad,
                )
            }
            val decoded = withContext(Dispatchers.Default) {
                val res = TextEncodingDetector.decode(loaded.bytes, isTruncated = loaded.truncated)
                val normalizedText = res.text.replace("\r\n", "\n").replace('\r', '\n')
                res.copy(text = normalizedText)
            }
            rawText = decoded.text
            encodingName = decoded.encodingName
            isBinary = decoded.isBinary
            isTruncated = loaded.truncated
            hitHardCap = loaded.hitHardCap
            loadedByteCount = loaded.bytes.size.toLong()
            if (loaded.knownTotalSize > 0L) {
                totalFileSize = loaded.knownTotalSize
            }
            isLoading = false
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            val safeName = if (isEncryptedText) "<crypt>" else obj.name
            AppLogger.e("TextPreview", "Load failed for $safeName: ${ex.message}")
            errorMessage = ex.message ?: "文本加载失败"
            isLoading = false
        }
    }

    // Off-main-thread JSON formatting & line splitting so multi-MB files never block UI
    val formattedTextState by produceState(
        initialValue = rawText to emptyList<String>(),
        keys = arrayOf<Any?>(rawText, isJsonFile, prettyJson, isTruncated),
    ) {
        value = withContext(Dispatchers.Default) {
            val formatted = if (isJsonFile && prettyJson && !isTruncated &&
                rawText.isNotBlank() && rawText.length <= MAX_PRETTY_JSON_CHARS
            ) {
                runCatching {
                    val parsed = prettyJsonFormatter.parseToJsonElement(rawText)
                    prettyJsonFormatter.encodeToString(
                        kotlinx.serialization.json.JsonElement.serializer(),
                        parsed,
                    )
                }.getOrDefault(rawText)
            } else {
                rawText
            }
            val splitLines = if (formatted.isEmpty()) emptyList() else formatted.split('\n')
            formatted to splitLines
        }
    }

    val displayText = formattedTextState.first
    val lines = formattedTextState.second

    // Off-main-thread search index matching
    val matchingLineIndices by produceState(
        initialValue = emptyList<Int>(),
        key1 = lines,
        key2 = searchQuery,
    ) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            value = emptyList()
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            val hits = ArrayList<Int>()
            for (index in lines.indices) {
                if (lines[index].contains(q, ignoreCase = true)) {
                    hits.add(index)
                }
            }
            hits
        }
    }

    LaunchedEffect(matchingLineIndices) {
        activeMatchCursor = 0
    }

    val listState = rememberLazyListState()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topChromeDp = with(density) { topChromeHeightPx.toDp() }
    val bottomChromeDp = with(density) { bottomChromeHeightPx.toDp() }
    val resolvedTopPadding = if (topChromeDp > 0.dp) topChromeDp + 10.dp else statusBarTop + 72.dp
    val resolvedBottomPadding = if (bottomChromeDp > 0.dp) bottomChromeDp + 18.dp else navBarBottom + 96.dp

    fun copyAllText() {
        if (displayText.length > 500_000) {
            Toast.makeText(context, "文本过大，请使用分享功能导出", Toast.LENGTH_SHORT).show()
        } else {
            copyTextToClipboard(context, obj.name, displayText, "已复制全部文本")
        }
    }

    LiquidGlassBackdropHost(
        content = {
            AmbientGlassBackground()

            // Main full-bleed scrollable content canvas gliding smoothly beneath floating Liquid Glass chrome
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.cardBackground.copy(alpha = if (colors.isDark) 0.78f else 0.84f)),
            ) {
                when {
                    isLoading -> {
                        PreviewLoadingView(
                            message = if (requestFullLoad) "正在加载全文…" else "正在读取文本内容…",
                            topPadding = resolvedTopPadding,
                        )
                    }

                    errorMessage != null -> {
                        PreviewErrorView(
                            title = "文本加载失败",
                            message = errorMessage ?: "未知错误",
                            topPadding = resolvedTopPadding,
                            onRetry = { reloadNonce += 1 },
                        )
                    }

                    isBinary -> {
                        PreviewErrorView(
                            title = "检测到二进制内容",
                            message = "该文件包含不可显示的二进制字节（非 UTF-8 / GB18030 纯文本），建议下载后用系统应用打开。",
                            topPadding = resolvedTopPadding,
                            onRetry = null,
                            secondaryActionLabel = "关闭",
                            onSecondaryAction = onDismiss,
                        )
                    }

                    renderMarkdown -> {
                        MarkdownContentView(
                            markdown = displayText,
                            fontSize = fontSizeSp.sp,
                            searchQuery = searchQuery.trim(),
                            maxReadableWidth = if (layoutInfo.isTabletOrWide) 960.dp else Dp.Unspecified,
                            horizontalPadding = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 18.dp,
                            topClearance = resolvedTopPadding + 4.dp,
                            bottomClearance = resolvedBottomPadding,
                        )
                    }

                    else -> {
                        val horizontalScrollState = rememberScrollState()
                        val activeLineIndex = matchingLineIndices.getOrNull(activeMatchCursor)
                        val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 10.dp
                        val codeModifier = if (wrapLines) {
                            Modifier.fillMaxSize()
                        } else {
                            Modifier
                                .fillMaxSize()
                                .horizontalScroll(horizontalScrollState)
                        }

                        val codeListContent: @Composable () -> Unit = {
                            SelectionContainer(modifier = Modifier.fillMaxSize()) {
                                LazyColumn(
                                    state = listState,
                                    modifier = codeModifier,
                                    contentPadding = PaddingValues(
                                        start = horizontalPad,
                                        end = horizontalPad,
                                        top = resolvedTopPadding,
                                        bottom = resolvedBottomPadding,
                                    ),
                                ) {
                                    itemsIndexed(lines) { index, line ->
                                        val trimmedQ = searchQuery.trim()
                                        val isLineMatched = trimmedQ.isNotEmpty() &&
                                            line.contains(trimmedQ, ignoreCase = true)
                                        val isActiveHit = activeLineIndex == index
                                        val rowBg = when {
                                            isActiveHit -> colors.warning.copy(alpha = if (colors.isDark) 0.28f else 0.22f)
                                            isLineMatched -> colors.accent.copy(alpha = if (colors.isDark) 0.16f else 0.10f)
                                            else -> Color.Transparent
                                        }

                                        Row(
                                            modifier = Modifier
                                                .then(if (wrapLines) Modifier.fillMaxWidth() else Modifier)
                                                .background(rowBg)
                                                .padding(vertical = 1.5.dp),
                                            verticalAlignment = Alignment.Top,
                                        ) {
                                            if (showLineNumbers) {
                                                Text(
                                                    text = "${index + 1}",
                                                    style = MaterialTheme.typography.bodySmall.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = (fontSizeSp - 1.5f).coerceAtLeast(9f).sp,
                                                        lineHeight = (fontSizeSp * 1.45f).sp,
                                                    ),
                                                    color = colors.tertiaryLabel,
                                                    textAlign = TextAlign.End,
                                                    modifier = Modifier
                                                        .width(42.dp)
                                                        .padding(end = 10.dp),
                                                )
                                            }

                                            Text(
                                                text = highlightSearchMatches(
                                                    text = line,
                                                    query = trimmedQ,
                                                    highlightBg = colors.warning.copy(alpha = 0.42f),
                                                    highlightFg = colors.label,
                                                ),
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = fontSizeSp.sp,
                                                    lineHeight = (fontSizeSp * 1.45f).sp,
                                                ),
                                                color = colors.label,
                                                softWrap = wrapLines,
                                                maxLines = if (wrapLines) Int.MAX_VALUE else 1,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (wrapLines && layoutInfo.isTabletOrWide) {
                            ReadableContentContainer(
                                maxWidth = 960.dp,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                codeListContent()
                            }
                        } else {
                            codeListContent()
                        }
                    }
                }
            }
        },
        overlay = {
            // Floating GPU-refracting Top Bar + Truncation Banner + Search Capsule
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { topChromeHeightPx = it.height },
            ) {
                PreviewTopBar(
                    title = obj.name,
                    subtitle = if (!isLoading && errorMessage == null) {
                        buildString {
                            append(encodingName)
                            if (lines.isNotEmpty()) append(" · ${lines.size} 行")
                            val shownBytes = if (totalFileSize > 0L) totalFileSize else loadedByteCount
                            if (shownBytes > 0L) append(" · ${Formatters.formatBytes(shownBytes)}")
                        }
                    } else {
                        null
                    },
                    isEncrypted = cryptContext != null,
                    onDismiss = onDismiss,
                ) {
                    if (!isLoading && errorMessage == null && !isBinary) {
                        if (isMarkdownFile) {
                            TextButton(
                                onClick = { renderMarkdown = !renderMarkdown },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(
                                    text = if (renderMarkdown) "源码" else "渲染",
                                    color = colors.accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        } else if (isJsonFile && !isTruncated && rawText.length <= MAX_PRETTY_JSON_CHARS) {
                            TextButton(
                                onClick = { prettyJson = !prettyJson },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(
                                    text = if (prettyJson) "原文" else "格式化",
                                    color = colors.accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }

                        IconButton(onClick = {
                            showSearchBar = !showSearchBar
                            if (!showSearchBar) searchQuery = ""
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "查找",
                                tint = if (showSearchBar) colors.accent else colors.secondaryLabel,
                            )
                        }

                        IconButton(onClick = ::copyAllText) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "复制全文",
                                tint = colors.accent,
                            )
                        }

                        IconButton(
                            onClick = {
                                if (displayText.length <= 200_000) {
                                    sharePlainText(context, obj.name, displayText)
                                } else {
                                    scope.launch {
                                        try {
                                            val file = if (isEncryptedText) {
                                                withContext(Dispatchers.IO) {
                                                    container.previewFileCache.createShareExportFile(obj.name).also { dst ->
                                                        dst.writeBytes(displayText.toByteArray(Charsets.UTF_8))
                                                    }
                                                }.also { ephemeralExportFiles.add(it) }
                                            } else {
                                                container.previewFileCache.saveBytes(
                                                    key = previewCacheKey(server, path, obj, directUrlOverride) + "|share",
                                                    extension = obj.extension.ifEmpty { "txt" },
                                                    bytes = displayText.toByteArray(Charsets.UTF_8),
                                                )
                                            }
                                            shareLocalFile(context, container, file, obj.name)
                                        } catch (ex: Exception) {
                                            AppLogger.w("TextPreview", "Share large text failed: ${ex.message}")
                                            Toast.makeText(context, "准备分享文件失败：${ex.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "分享",
                                tint = colors.accent,
                            )
                        }
                    }
                }

                // Truncation guard floating Liquid Glass banner
                androidx.compose.animation.AnimatedVisibility(visible = !isLoading && isTruncated && errorMessage == null) {
                    val maxCapLabel = if (cryptContext != null) "20 MB" else "50 MB"
                    val canLoadMore = !requestFullLoad && !hitHardCap &&
                        (cryptContext == null || totalFileSize <= TEXT_CRYPT_MAX_FULL_BYTES)
                    GlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(16.dp),
                        tint = colors.warning,
                        clear = true,
                        elevated = true,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = canLoadMore) { requestFullLoad = true }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = colors.warning,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = when {
                                    hitHardCap -> "已截取前 $maxCapLabel（超出预览内存上限）"
                                    !canLoadMore -> "已截断前 512 KB · 超过 $maxCapLabel 预览上限"
                                    else -> "已截断前 512 KB · 点此加载全部"
                                },
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = colors.warning,
                                modifier = Modifier.weight(1f),
                            )
                            if (canLoadMore) {
                                GlassPill(
                                    tint = colors.warning,
                                    onClick = { requestFullLoad = true },
                                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = "加载全文",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.warning,
                                    )
                                }
                            }
                        }
                    }
                }

                // Floating GPU-refracting Liquid Glass in-file search capsule
                androidx.compose.animation.AnimatedVisibility(visible = showSearchBar && !isLoading && !isBinary) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        GlassCapsule(
                            modifier = Modifier
                                .widthIn(max = 720.dp)
                                .fillMaxWidth(),
                            chromaticAberration = true,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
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
                                        text = "在文本中查找（忽略大小写）",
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
                                    contentDescription = "清除",
                                    tint = colors.secondaryLabel,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { searchQuery = "" },
                                )
                            }

                            if (searchQuery.isNotBlank()) {
                                val countText = if (matchingLineIndices.isEmpty()) {
                                    "0/0"
                                } else {
                                    "${activeMatchCursor + 1}/${matchingLineIndices.size}"
                                }
                                Text(
                                    text = countText,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = colors.secondaryLabel,
                                )
                                IconButton(
                                    onClick = {
                                        if (matchingLineIndices.isNotEmpty()) {
                                            activeMatchCursor =
                                                (activeMatchCursor - 1 + matchingLineIndices.size) % matchingLineIndices.size
                                            val target = matchingLineIndices[activeMatchCursor]
                                            scope.launch { listState.animateScrollToItem(target) }
                                        }
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "上一个", tint = colors.label)
                                }
                                IconButton(
                                    onClick = {
                                        if (matchingLineIndices.isNotEmpty()) {
                                            activeMatchCursor = (activeMatchCursor + 1) % matchingLineIndices.size
                                            val target = matchingLineIndices[activeMatchCursor]
                                            scope.launch { listState.animateScrollToItem(target) }
                                        }
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "下一个", tint = colors.label)
                                }
                            }
                        }
                    }
                }
            }

            // Floating GPU-refracting Liquid Glass bottom reader controls capsule
            androidx.compose.animation.AnimatedVisibility(
                visible = !isLoading && errorMessage == null && !isBinary,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 14.dp, vertical = 14.dp)
                    .onSizeChanged { bottomChromeHeightPx = it.height },
            ) {
                GlassCapsule(
                    modifier = Modifier
                        .widthIn(max = 720.dp)
                        .horizontalScroll(rememberScrollState()),
                    chromaticAberration = true,
                ) {
                    MetaPill(label = encodingName, color = colors.accent)

                    // Font size stepper A- / sp / A+
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (colors.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f),
                            )
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "A-",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (fontSizeSp > 10f) colors.accent else colors.tertiaryLabel,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(enabled = fontSizeSp > 10f) {
                                    val next = (fontSizeSp - 1f).coerceIn(10f, 26f).toDouble()
                                    container.appState.updateSettings { it.copy(textPreviewFontSize = next) }
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                        Text(
                            text = "${fontSizeSp.toInt()}sp",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = colors.secondaryLabel,
                            modifier = Modifier.padding(horizontal = 3.dp),
                        )
                        Text(
                            text = "A+",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (fontSizeSp < 26f) colors.accent else colors.tertiaryLabel,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(enabled = fontSizeSp < 26f) {
                                    val next = (fontSizeSp + 1f).coerceIn(10f, 26f).toDouble()
                                    container.appState.updateSettings { it.copy(textPreviewFontSize = next) }
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }

                    if (!renderMarkdown) {
                        TogglePill(
                            icon = Icons.Rounded.FormatListNumbered,
                            label = "行号",
                            active = showLineNumbers,
                            onClick = { showLineNumbers = !showLineNumbers },
                        )
                        TogglePill(
                            icon = Icons.Rounded.WrapText,
                            label = "换行",
                            active = wrapLines,
                            onClick = {
                                container.appState.updateSettings { it.copy(textPreviewWrapLines = !wrapLines) }
                            },
                        )
                    }

                    TogglePill(
                        icon = Icons.Rounded.Search,
                        label = "查找",
                        active = showSearchBar,
                        onClick = {
                            showSearchBar = !showSearchBar
                            if (!showSearchBar) searchQuery = ""
                        },
                    )

                    TogglePill(
                        icon = Icons.Rounded.ContentCopy,
                        label = "复制",
                        active = false,
                        onClick = ::copyAllText,
                    )

                    if (searchQuery.isNotBlank()) {
                        MetaPill(
                            label = "匹配 ${matchingLineIndices.size} 行",
                            color = if (matchingLineIndices.isNotEmpty()) colors.success else colors.warning,
                        )
                    }
                }
            }
        },
    )
}

private data class LoadedTextPayload(
    val bytes: ByteArray,
    val truncated: Boolean,
    val hitHardCap: Boolean,
    val knownTotalSize: Long,
)

private suspend fun loadTextBytes(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    localFile: File?,
    directUrlOverride: String?,
    cryptContext: CryptDirectContext?,
    loadFull: Boolean,
): LoadedTextPayload {
    if (localFile != null && localFile.exists() && localFile.isFile) {
        val len = localFile.length()
        val shouldTruncateHead = !loadFull && len > TEXT_LARGE_FILE_THRESHOLD
        val hitCap = loadFull && len > TEXT_PLAIN_MAX_FULL_BYTES
        val maxRead = if (shouldTruncateHead) TEXT_HEAD_PREVIEW_BYTES else minOf(len, TEXT_PLAIN_MAX_FULL_BYTES)
        val bytes = FileInputStream(localFile).use { input ->
            val buf = ByteArray(maxRead.toInt().coerceAtLeast(0))
            var offset = 0
            while (offset < buf.size) {
                val read = input.read(buf, offset, buf.size - offset)
                if (read <= 0) break
                offset += read
            }
            if (offset == buf.size) buf else buf.copyOf(offset)
        }
        return LoadedTextPayload(
            bytes = bytes,
            truncated = shouldTruncateHead || hitCap || len > bytes.size.toLong(),
            hitHardCap = hitCap,
            knownTotalSize = len,
        )
    }

    if (directUrlOverride == null && cryptContext != null) {
        val session = container.cryptProxyServer.createDirectSession(
            context = cryptContext,
            virtualOrRemotePath = path,
            fileName = obj.name,
            allowTailPrefetch = false,
        ) ?: throw IllegalStateException("无法初始化加密直连会话")
        try {
            val meta = session.ensureMetadata()
            val plainSize = meta.plaintextSize
            return when {
                !loadFull && (plainSize > TEXT_LARGE_FILE_THRESHOLD || plainSize <= 0L) -> {
                    val head = session.fetchDecryptedHeadBytes(TEXT_HEAD_PREVIEW_BYTES)
                    LoadedTextPayload(
                        bytes = head,
                        truncated = plainSize > head.size.toLong(),
                        hitHardCap = false,
                        knownTotalSize = plainSize,
                    )
                }
                plainSize > TEXT_CRYPT_MAX_FULL_BYTES -> {
                    val capped = session.fetchDecryptedHeadBytes(TEXT_CRYPT_MAX_FULL_BYTES)
                    LoadedTextPayload(
                        bytes = capped,
                        truncated = true,
                        hitHardCap = true,
                        knownTotalSize = plainSize,
                    )
                }
                else -> {
                    val full = session.fetchDecryptedData(maxBytes = TEXT_CRYPT_MAX_FULL_BYTES)
                    LoadedTextPayload(
                        bytes = full,
                        truncated = plainSize > full.size.toLong(),
                        hitHardCap = plainSize > TEXT_CRYPT_MAX_FULL_BYTES,
                        knownTotalSize = plainSize,
                    )
                }
            }
        } finally {
            session.invalidate()
        }
    }

    val api = container.appState.api(server)
    val remote = resolveRemoteFileTarget(container, server, path, obj, directUrlOverride)
    val knownSize = remote.size
    return if (!loadFull && (knownSize > TEXT_LARGE_FILE_THRESHOLD || knownSize <= 0L)) {
        val (head, truncated) = api.fetchRangeBytes(remote.url, TEXT_HEAD_PREVIEW_BYTES)
        LoadedTextPayload(
            bytes = head,
            truncated = truncated || (knownSize > head.size.toLong()),
            hitHardCap = false,
            knownTotalSize = maxOf(knownSize, head.size.toLong()),
        )
    } else if (knownSize > TEXT_PLAIN_MAX_FULL_BYTES) {
        val (capped, truncated) = api.fetchRangeBytes(remote.url, TEXT_PLAIN_MAX_FULL_BYTES)
        LoadedTextPayload(
            bytes = capped,
            truncated = truncated || knownSize > capped.size.toLong(),
            hitHardCap = true,
            knownTotalSize = knownSize,
        )
    } else {
        val full = api.downloadData(remote.url, maxBytes = TEXT_PLAIN_MAX_FULL_BYTES)
        val total = maxOf(knownSize, full.size.toLong())
        val wasCapped = total > full.size.toLong()
        LoadedTextPayload(
            bytes = full,
            truncated = wasCapped,
            hitHardCap = wasCapped,
            knownTotalSize = total,
        )
    }
}

private fun highlightSearchMatches(
    text: String,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
): AnnotatedString {
    if (query.isEmpty() || text.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var cursor = 0
        while (cursor < text.length) {
            val idx = text.indexOf(query, startIndex = cursor, ignoreCase = true)
            if (idx < 0) {
                append(text.substring(cursor))
                break
            }
            if (idx > cursor) {
                append(text.substring(cursor, idx))
            }
            val end = (idx + query.length).coerceAtMost(text.length)
            withStyle(
                SpanStyle(
                    background = highlightBg,
                    color = highlightFg,
                    fontWeight = FontWeight.SemiBold,
                ),
            ) {
                append(text.substring(idx, end))
            }
            cursor = end.coerceAtLeast(idx + 1)
        }
    }
}

internal sealed class MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock()
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock()
    data class Quote(val text: String) : MarkdownBlock()
    data class Bullet(val marker: String, val text: String) : MarkdownBlock()
    data object Divider : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
}

private val mdHeadingRegex = Regex("^#{1,6}\\s+.*")
private val mdOrderedListRegex = Regex("^\\d+\\.\\s+.*")

internal fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = ArrayList<MarkdownBlock>()
    var i = 0
    while (i < lines.size) {
        val startI = i
        val raw = lines[i]
        val trimmed = raw.trim()
        when {
            trimmed.isEmpty() -> {
                i++
            }

            trimmed.startsWith("```") -> {
                val lang = trimmed.removePrefix("```").trim()
                val sb = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[i])
                    i++
                }
                if (i < lines.size) i++
                blocks.add(MarkdownBlock.CodeBlock(lang, sb.toString()))
            }

            mdHeadingRegex.matches(trimmed) -> {
                val hashes = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 6)
                val text = trimmed.drop(hashes).trim()
                blocks.add(MarkdownBlock.Heading(hashes, text))
                i++
            }

            trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                blocks.add(MarkdownBlock.Divider)
                i++
            }

            trimmed.startsWith(">") -> {
                val quoteLines = ArrayList<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines.add(lines[i].trim().removePrefix(">").trimStart())
                    i++
                }
                blocks.add(MarkdownBlock.Quote(quoteLines.joinToString("\n")))
            }

            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") -> {
                blocks.add(MarkdownBlock.Bullet("•", trimmed.drop(2).trim()))
                i++
            }

            mdOrderedListRegex.matches(trimmed) -> {
                val dot = trimmed.indexOf('.')
                val marker = trimmed.substring(0, dot + 1)
                val content = trimmed.substring(dot + 1).trim()
                blocks.add(MarkdownBlock.Bullet(marker, content))
                i++
            }

            else -> {
                val para = ArrayList<String>()
                while (i < lines.size) {
                    val cur = lines[i].trim()
                    if (cur.isEmpty() ||
                        cur.startsWith("```") ||
                        mdHeadingRegex.matches(cur) ||
                        cur == "---" || cur == "***" || cur == "___" ||
                        cur.startsWith(">") ||
                        cur.startsWith("- ") ||
                        cur.startsWith("* ") ||
                        cur.startsWith("+ ") ||
                        mdOrderedListRegex.matches(cur)
                    ) {
                        break
                    }
                    para.add(lines[i])
                    i++
                }
                if (para.isEmpty() && i < lines.size) {
                    para.add(lines[i])
                    i++
                }
                blocks.add(MarkdownBlock.Paragraph(para.joinToString("\n")))
            }
        }
        if (i == startI) {
            blocks.add(MarkdownBlock.Paragraph(lines[i]))
            i++
        }
    }
    return blocks
}

private fun formatInlineMarkdown(
    text: String,
    codeBg: Color,
    accentColor: Color,
    searchQuery: String,
    highlightBg: Color,
): AnnotatedString {
    val base = buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end > i + 2) {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                            append(text.substring(i + 2, end))
                        }
                        i = end + 2
                    } else {
                        append(text[i++])
                    }
                }

                text[i] == '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        withStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                background = codeBg,
                                color = accentColor,
                            ),
                        ) {
                            append(" ${text.substring(i + 1, end)} ")
                        }
                        i = end + 1
                    } else {
                        append(text[i++])
                    }
                }

                text[i] == '*' && !text.startsWith("**", i) -> {
                    val end = text.indexOf('*', i + 1)
                    if (end > i + 1) {
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                            append(text.substring(i + 1, end))
                        }
                        i = end + 1
                    } else {
                        append(text[i++])
                    }
                }

                else -> append(text[i++])
            }
        }
    }

    if (searchQuery.isEmpty() || base.text.isEmpty()) return base
    val plain = base.text
    return buildAnnotatedString {
        append(base)
        var cursor = 0
        while (cursor < plain.length) {
            val idx = plain.indexOf(searchQuery, startIndex = cursor, ignoreCase = true)
            if (idx < 0) break
            val end = (idx + searchQuery.length).coerceAtMost(plain.length)
            if (end > idx) {
                addStyle(SpanStyle(background = highlightBg), idx, end)
            }
            cursor = end.coerceAtLeast(idx + 1)
        }
    }
}

@Composable
private fun MarkdownContentView(
    markdown: String,
    fontSize: TextUnit,
    searchQuery: String,
    maxReadableWidth: Dp = Dp.Unspecified,
    horizontalPadding: Dp = 18.dp,
    topClearance: Dp = 16.dp,
    bottomClearance: Dp = 92.dp,
) {
    val colors = LocalOpenListColors.current
    val blocks by produceState(initialValue = emptyList<MarkdownBlock>(), key1 = markdown) {
        value = withContext(Dispatchers.Default) {
            parseMarkdownBlocks(markdown)
        }
    }
    val codeBg = colors.label.copy(alpha = if (colors.isDark) 0.10f else 0.06f)
    val highlightBg = colors.warning.copy(alpha = 0.42f)

    val listContent: @Composable () -> Unit = {
        SelectionContainer(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = topClearance,
                    bottom = bottomClearance,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(blocks) { _, block ->
                    when (block) {
                        is MarkdownBlock.Heading -> {
                            val sizeDelta = when (block.level) {
                                1 -> 9f
                                2 -> 6f
                                3 -> 4f
                                4 -> 2f
                                else -> 0.5f
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = formatInlineMarkdown(block.text, codeBg, colors.accent, searchQuery, highlightBg),
                                    style = MaterialTheme.typography.titleLarge.copy(
                                        fontSize = (fontSize.value + sizeDelta).sp,
                                        fontWeight = FontWeight.Bold,
                                        lineHeight = ((fontSize.value + sizeDelta) * 1.3f).sp,
                                    ),
                                    color = colors.label,
                                )
                                if (block.level <= 2) {
                                    HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
                                }
                            }
                        }

                        is MarkdownBlock.CodeBlock -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(colors.glassSurface)
                                    .border(0.6.dp, colors.glassBorder.copy(alpha = if (colors.isDark) 0.35f else 0.72f), RoundedCornerShape(14.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (block.language.isNotBlank()) {
                                    Text(
                                        text = block.language.uppercase(Locale.ROOT),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.secondaryLabel,
                                    )
                                }
                                Text(
                                    text = block.code,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = (fontSize.value - 1f).coerceAtLeast(10f).sp,
                                        lineHeight = (fontSize.value * 1.4f).sp,
                                    ),
                                    color = colors.label,
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                )
                            }
                        }

                        is MarkdownBlock.Quote -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.accent.copy(alpha = if (colors.isDark) 0.12f else 0.06f))
                                    .padding(vertical = 8.dp, horizontal = 10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(colors.accent),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = formatInlineMarkdown(block.text, codeBg, colors.accent, searchQuery, highlightBg),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = fontSize,
                                        lineHeight = (fontSize.value * 1.5f).sp,
                                    ),
                                    color = colors.secondaryLabel,
                                )
                            }
                        }

                        is MarkdownBlock.Bullet -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = block.marker,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = fontSize,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = colors.accent,
                                )
                                Text(
                                    text = formatInlineMarkdown(block.text, codeBg, colors.accent, searchQuery, highlightBg),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = fontSize,
                                        lineHeight = (fontSize.value * 1.55f).sp,
                                    ),
                                    color = colors.label,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        MarkdownBlock.Divider -> {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 4.dp),
                                thickness = 1.dp,
                                color = colors.separator,
                            )
                        }

                        is MarkdownBlock.Paragraph -> {
                            Text(
                                text = formatInlineMarkdown(block.text, codeBg, colors.accent, searchQuery, highlightBg),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = fontSize,
                                    lineHeight = (fontSize.value * 1.6f).sp,
                                ),
                                color = colors.label,
                            )
                        }
                    }
                }
            }
        }
    }

    if (maxReadableWidth != Dp.Unspecified) {
        ReadableContentContainer(
            maxWidth = maxReadableWidth,
            modifier = Modifier.fillMaxSize(),
        ) {
            listContent()
        }
    } else {
        listContent()
    }
}

@Composable
private fun MetaPill(
    label: String,
    color: Color,
) {
    val colors = LocalOpenListColors.current
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = if (colors.isDark) 0.18f else 0.12f))
            .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}

@Composable
private fun TogglePill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(
                if (active) {
                    colors.accent.copy(alpha = if (colors.isDark) 0.24f else 0.16f)
                } else {
                    colors.label.copy(alpha = if (colors.isDark) 0.08f else 0.06f)
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) colors.accent else colors.secondaryLabel,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = if (active) colors.accent else colors.secondaryLabel,
        )
    }
}
