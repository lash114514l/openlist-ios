package com.openlist.android.ui.preview

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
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

    val fontSizeSp = settings.textPreviewFontSize.toFloat().coerceIn(10f, 26f)
    val wrapLines = settings.textPreviewWrapLines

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
                TextEncodingDetector.decode(loaded.bytes, isTruncated = loaded.truncated)
            }
            rawText = decoded.text
            encodingName = decoded.encodingName
            isBinary = decoded.isBinary
            isTruncated = loaded.truncated
            loadedByteCount = loaded.bytes.size.toLong()
            if (loaded.knownTotalSize > 0L) {
                totalFileSize = loaded.knownTotalSize
            }
            isLoading = false
        } catch (ex: Exception) {
            AppLogger.e("TextPreview", "Load failed for ${obj.name}: ${ex.message}")
            errorMessage = ex.message ?: "文本加载失败"
            isLoading = false
        }
    }

    val displayText = remember(rawText, isJsonFile, prettyJson, isTruncated) {
        if (isJsonFile && prettyJson && !isTruncated && rawText.isNotBlank()) {
            runCatching {
                val parsed = prettyJsonFormatter.parseToJsonElement(rawText)
                prettyJsonFormatter.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), parsed)
            }.getOrDefault(rawText)
        } else {
            rawText
        }
    }

    val lines = remember(displayText) {
        if (displayText.isEmpty()) emptyList() else displayText.split("\n")
    }

    val matchingLineIndices = remember(lines, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            emptyList()
        } else {
            lines.mapIndexedNotNull { index, line ->
                if (line.contains(q, ignoreCase = true)) index else null
            }
        }
    }

    LaunchedEffect(matchingLineIndices) {
        activeMatchCursor = 0
    }

    val listState = rememberLazyListState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
    ) {
        PreviewTopBar(
            title = obj.name,
            subtitle = if (!isLoading && errorMessage == null) {
                buildString {
                    append(encodingName)
                    if (lines.isNotEmpty()) append(" · ${lines.size} 行")
                    if (totalFileSize > 0L) append(" · ${Formatters.formatBytes(totalFileSize)}")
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
                } else if (isJsonFile && !isTruncated) {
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

                IconButton(onClick = { showSearchBar = !showSearchBar }) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "查找",
                        tint = if (showSearchBar) colors.accent else colors.secondaryLabel,
                    )
                }

                IconButton(
                    onClick = {
                        copyTextToClipboard(context, obj.name, displayText, "已复制全部文本")
                    },
                ) {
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
                                val file = container.previewFileCache.saveBytes(
                                    key = previewCacheKey(server, path, obj, directUrlOverride) + "|share",
                                    extension = obj.extension.ifEmpty { "txt" },
                                    bytes = displayText.toByteArray(Charsets.UTF_8),
                                )
                                shareLocalFile(context, container, file, obj.name)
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

        // Truncated 512 KB orange guard banner
        AnimatedVisibility(visible = !isLoading && isTruncated && errorMessage == null) {
            val cryptTooLarge = cryptContext != null && totalFileSize > TEXT_CRYPT_MAX_FULL_BYTES
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.warning.copy(alpha = if (colors.isDark) 0.22f else 0.14f))
                    .clickable(enabled = !cryptTooLarge) { requestFullLoad = true }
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
                    text = if (cryptTooLarge) {
                        "已截断前 512 KB · 加密盘文本超过 20 MB 上限"
                    } else {
                        "已截断前 512 KB · 点此加载全部"
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.warning,
                    modifier = Modifier.weight(1f),
                )
                if (!cryptTooLarge) {
                    Text(
                        text = "加载全文",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.warning)
                            .clickable { requestFullLoad = true }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // In-file search bar
        AnimatedVisibility(visible = showSearchBar && !isLoading && !isBinary) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardBackground)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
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
                        modifier = Modifier.size(30.dp),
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
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "下一个", tint = colors.label)
                    }
                }
            }
        }

        // Metadata pills & quick controls bar
        if (!isLoading && errorMessage == null && !isBinary) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.cardBackground.copy(alpha = 0.72f))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetaPill(label = encodingName, color = colors.accent)
                MetaPill(label = "${lines.size} 行", color = colors.secondaryLabel)
                MetaPill(
                    label = Formatters.formatBytes(if (totalFileSize > 0L) totalFileSize else loadedByteCount),
                    color = colors.secondaryLabel,
                )
                if (searchQuery.isNotBlank()) {
                    MetaPill(
                        label = "匹配 ${matchingLineIndices.size} 行",
                        color = if (matchingLineIndices.isNotEmpty()) colors.success else colors.warning,
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                // Font size A- / A+
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.elevatedSurface)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "A-",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (fontSizeSp > 10f) colors.accent else colors.tertiaryLabel,
                        modifier = Modifier
                            .clickable(enabled = fontSizeSp > 10f) {
                                val next = (fontSizeSp - 1f).coerceIn(10f, 26f).toDouble()
                                container.appState.updateSettings { it.copy(textPreviewFontSize = next) }
                            }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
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
                            .clickable(enabled = fontSizeSp < 26f) {
                                val next = (fontSizeSp + 1f).coerceIn(10f, 26f).toDouble()
                                container.appState.updateSettings { it.copy(textPreviewFontSize = next) }
                            }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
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
            }
            HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
        }

        // Main content area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.cardBackground)
                .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            when {
                isLoading -> {
                    PreviewLoadingView(
                        message = if (requestFullLoad) "正在加载全文…" else "正在读取文本内容…",
                    )
                }

                errorMessage != null -> {
                    PreviewErrorView(
                        title = "文本加载失败",
                        message = errorMessage ?: "未知错误",
                        onRetry = { reloadNonce += 1 },
                    )
                }

                isBinary -> {
                    PreviewErrorView(
                        title = "检测到二进制内容",
                        message = "该文件包含不可显示的二进制字节（非 UTF-8 / GB18030 纯文本），建议下载后用系统应用打开。",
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
                                contentPadding = PaddingValues(horizontal = horizontalPad, vertical = 10.dp),
                            ) {
                                itemsIndexed(lines) { index, line ->
                                    val isLineMatched = searchQuery.isNotBlank() &&
                                        line.contains(searchQuery.trim(), ignoreCase = true)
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
                                                query = searchQuery.trim(),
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
    }
}

private data class LoadedTextPayload(
    val bytes: ByteArray,
    val truncated: Boolean,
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
        val shouldTruncate = !loadFull && len > TEXT_LARGE_FILE_THRESHOLD
        val maxRead = if (shouldTruncate) TEXT_HEAD_PREVIEW_BYTES else minOf(len, TEXT_PLAIN_MAX_FULL_BYTES)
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
        return LoadedTextPayload(bytes = bytes, truncated = shouldTruncate || len > maxRead, knownTotalSize = len)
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
            return if (!loadFull && plainSize > TEXT_LARGE_FILE_THRESHOLD) {
                val head = session.fetchDecryptedHeadBytes(TEXT_HEAD_PREVIEW_BYTES)
                LoadedTextPayload(bytes = head, truncated = plainSize > head.size.toLong(), knownTotalSize = plainSize)
            } else {
                val full = session.fetchDecryptedData(maxBytes = TEXT_CRYPT_MAX_FULL_BYTES)
                LoadedTextPayload(bytes = full, truncated = false, knownTotalSize = plainSize)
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
        LoadedTextPayload(bytes = head, truncated = truncated, knownTotalSize = knownSize)
    } else {
        val full = api.downloadData(remote.url, maxBytes = TEXT_PLAIN_MAX_FULL_BYTES)
        LoadedTextPayload(bytes = full, truncated = false, knownTotalSize = maxOf(knownSize, full.size.toLong()))
    }
}

private fun highlightSearchMatches(
    text: String,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
): AnnotatedString {
    if (query.isEmpty()) return AnnotatedString(text)
    val lowerText = text.lowercase(Locale.ROOT)
    val lowerQuery = query.lowercase(Locale.ROOT)
    return buildAnnotatedString {
        var cursor = 0
        while (cursor < text.length) {
            val idx = lowerText.indexOf(lowerQuery, startIndex = cursor)
            if (idx < 0) {
                append(text.substring(cursor))
                break
            }
            if (idx > cursor) {
                append(text.substring(cursor, idx))
            }
            withStyle(
                SpanStyle(
                    background = highlightBg,
                    color = highlightFg,
                    fontWeight = FontWeight.SemiBold,
                ),
            ) {
                append(text.substring(idx, idx + query.length))
            }
            cursor = idx + query.length
        }
    }
}

private sealed class MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock()
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock()
    data class Quote(val text: String) : MarkdownBlock()
    data class Bullet(val marker: String, val text: String) : MarkdownBlock()
    data object Divider : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
}

private fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val lines = markdown.replace("\r\n", "\n").split("\n")
    val blocks = ArrayList<MarkdownBlock>()
    var i = 0
    while (i < lines.size) {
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

            trimmed.matches(Regex("^#{1,6}\\s+.*")) -> {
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

            Regex("^\\d+\\.\\s+.*").matches(trimmed) -> {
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
                        cur.startsWith("#") ||
                        cur.startsWith(">") ||
                        cur.startsWith("- ") ||
                        cur.startsWith("* ") ||
                        cur == "---" || cur == "***" || cur == "___" ||
                        Regex("^\\d+\\.\\s+.*").matches(cur)
                    ) {
                        break
                    }
                    para.add(lines[i])
                    i++
                }
                blocks.add(MarkdownBlock.Paragraph(para.joinToString("\n")))
            }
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

    if (searchQuery.isEmpty()) return base
    val plain = base.text
    val lower = plain.lowercase(Locale.ROOT)
    val qLower = searchQuery.lowercase(Locale.ROOT)
    return buildAnnotatedString {
        append(base)
        var cursor = 0
        while (cursor < lower.length) {
            val idx = lower.indexOf(qLower, cursor)
            if (idx < 0) break
            addStyle(SpanStyle(background = highlightBg), idx, idx + qLower.length)
            cursor = idx + qLower.length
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
) {
    val colors = LocalOpenListColors.current
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val codeBg = colors.elevatedSurface
    val highlightBg = colors.warning.copy(alpha = 0.42f)

    val listContent: @Composable () -> Unit = {
        SelectionContainer(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 16.dp),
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
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.elevatedSurface)
                                    .border(0.5.dp, colors.separator, RoundedCornerShape(10.dp))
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
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(colors.accent.copy(alpha = if (colors.isDark) 0.10f else 0.06f))
                                    .padding(vertical = 8.dp, horizontal = 10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(20.dp)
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
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(colors.elevatedSurface)
            .padding(horizontal = 8.dp, vertical = 4.dp),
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
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) colors.accent.copy(alpha = 0.16f) else colors.elevatedSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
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
