package com.openlist.android.ui.preview

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.FilePreviewCategory
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.LocalOpenListColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

@Composable
fun FilePreviewRouter(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    localFile: File? = null,
    directUrlOverride: String? = null,
    onOpenVideo: (path: String, obj: OpenListObject, directUrl: String?) -> Unit,
    onOpenImages: (images: List<Pair<String, OpenListObject>>, index: Int, directUrls: Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val cryptProfiles by container.appState.cryptProfiles.collectAsState()
    val cryptContext = remember(server.id, path, cryptProfiles, directUrlOverride) {
        if (directUrlOverride != null) null else container.appState.cryptContext(server, path)
    }
    val isEncryptedMount = cryptContext != null

    val viewToken = remember(server.id, path, obj.id) {
        "preview|${server.id}|${PathUtils.normalizePath(path)}|${UUID.randomUUID()}"
    }

    DisposableEffect(isEncryptedMount, viewToken) {
        if (isEncryptedMount) {
            container.appLockManager.setEncryptedContentActive(true, viewToken)
        }
        onDispose {
            container.appLockManager.setEncryptedContentActive(false, viewToken)
        }
    }

    // Resolve crypt-decrypted virtual filename so raw encrypted names (.bin or base32/base64 ciphertext)
    // route accurately by their decrypted extension (case-insensitive).
    val normalizedBaseObj = remember(obj, path, cryptContext) {
        val fallbackName = obj.name.ifBlank { PathUtils.lastPathComponent(path) }
        val base = if (fallbackName != obj.name) obj.copy(name = fallbackName) else obj
        if (cryptContext != null && base.rawName == null &&
            cryptContext.profile.filenameEncryption.equals("off", ignoreCase = true)
        ) {
            val trimmedSuffix = cryptContext.profile.encryptedSuffix.trim()
            val effectiveSuffix = when {
                trimmedSuffix.isEmpty() -> ".bin"
                trimmedSuffix.equals("none", ignoreCase = true) -> ""
                else -> trimmedSuffix
            }
            if (!base.isDir && effectiveSuffix.isNotEmpty() &&
                base.name.endsWith(effectiveSuffix, ignoreCase = true) &&
                base.name.length > effectiveSuffix.length
            ) {
                base.withDecryptedName(base.name.dropLast(effectiveSuffix.length))
            } else {
                base
            }
        } else {
            base
        }
    }

    val needsAsyncCryptNameDecode = remember(normalizedBaseObj, cryptContext) {
        cryptContext != null &&
            normalizedBaseObj.rawName == null &&
            !normalizedBaseObj.isDir &&
            cryptContext.profile.filenameEncryption.equals("standard", ignoreCase = true) &&
            resolvePreviewCategory(normalizedBaseObj) == FilePreviewCategory.OTHER
    }

    val cryptResolvedState by produceState<Pair<Boolean, OpenListObject>>(
        initialValue = (!needsAsyncCryptNameDecode) to normalizedBaseObj,
        key1 = normalizedBaseObj,
        key2 = cryptContext,
        key3 = needsAsyncCryptNameDecode,
    ) {
        if (!needsAsyncCryptNameDecode || cryptContext == null) {
            value = true to normalizedBaseObj
            return@produceState
        }
        val decodedObj = withContext(Dispatchers.Default) {
            val engine = RcloneCryptEngine.engine(
                profile = cryptContext.profile,
                password = cryptContext.password,
                salt = cryptContext.salt,
            )
            val decrypted = engine?.decryptedObjectName(normalizedBaseObj.name, isDir = normalizedBaseObj.isDir)
            if (!decrypted.isNullOrBlank() && decrypted != normalizedBaseObj.name) {
                normalizedBaseObj.withDecryptedName(decrypted)
            } else {
                normalizedBaseObj
            }
        }
        value = true to decodedObj
    }

    val isNameResolved = cryptResolvedState.first
    val resolvedObj = cryptResolvedState.second
    val resolvedCategory = remember(resolvedObj) { resolvePreviewCategory(resolvedObj) }

    val effectiveLocalFile = remember(localFile, server.id, path, directUrlOverride) {
        localFile?.takeIf { it.exists() && it.isFile }
            ?: if (directUrlOverride == null) {
                container.offlineManager.localFile(server.id, path)
            } else {
                null
            }
    }

    var forceTextMode by remember(server.id, path, obj.id, directUrlOverride) {
        mutableStateOf(false)
    }

    val isNativeTextCategory =
        resolvedCategory == FilePreviewCategory.TEXT || resolvedCategory == FilePreviewCategory.CODE

    // Intercept system back when viewing source/text from WebPreview or FileDetailFallback
    BackHandler(enabled = forceTextMode && !isNativeTextCategory) {
        forceTextMode = false
    }

    if (!isNameResolved) {
        Box(modifier = Modifier.fillMaxSize()) {
            AmbientGlassBackground()
            Column(modifier = Modifier.fillMaxSize()) {
                PreviewTopBar(
                    title = normalizedBaseObj.name.ifBlank { "文件预览" },
                    subtitle = "正在解析加密文件名…",
                    isEncrypted = true,
                    onDismiss = onDismiss,
                )
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    PreviewLoadingView(message = "正在解密文件类型…")
                }
            }
        }
        return
    }

    if (forceTextMode) {
        TextPreviewScreen(
            container = container,
            server = server,
            path = path,
            obj = resolvedObj,
            localFile = effectiveLocalFile,
            directUrlOverride = directUrlOverride,
            cryptContext = cryptContext,
            onDismiss = {
                if (isNativeTextCategory) {
                    onDismiss()
                } else {
                    forceTextMode = false
                }
            },
        )
        return
    }

    when (resolvedCategory) {
        FilePreviewCategory.PDF -> {
            PdfPreviewScreen(
                container = container,
                server = server,
                path = path,
                obj = resolvedObj,
                localFile = effectiveLocalFile,
                directUrlOverride = directUrlOverride,
                cryptContext = cryptContext,
                onDismiss = onDismiss,
            )
        }

        FilePreviewCategory.TEXT,
        FilePreviewCategory.CODE,
        -> {
            TextPreviewScreen(
                container = container,
                server = server,
                path = path,
                obj = resolvedObj,
                localFile = effectiveLocalFile,
                directUrlOverride = directUrlOverride,
                cryptContext = cryptContext,
                onDismiss = onDismiss,
            )
        }

        FilePreviewCategory.WEB -> {
            WebPreviewScreen(
                container = container,
                server = server,
                path = path,
                obj = resolvedObj,
                localFile = effectiveLocalFile,
                directUrlOverride = directUrlOverride,
                cryptContext = cryptContext,
                onOpenSource = { forceTextMode = true },
                onDismiss = onDismiss,
            )
        }

        FilePreviewCategory.ARCHIVE -> {
            ArchiveBrowserScreen(
                container = container,
                server = server,
                path = path,
                obj = resolvedObj,
                localFile = effectiveLocalFile,
                cryptContext = cryptContext,
                onOpenVideo = onOpenVideo,
                onOpenImages = onOpenImages,
                onDismiss = onDismiss,
            )
        }

        FilePreviewCategory.OFFICE,
        FilePreviewCategory.OTHER,
        FilePreviewCategory.VIDEO,
        FilePreviewCategory.IMAGE,
        FilePreviewCategory.AUDIO,
        FilePreviewCategory.FOLDER,
        -> {
            FileDetailFallbackScreen(
                container = container,
                server = server,
                path = path,
                obj = resolvedObj,
                localFile = effectiveLocalFile,
                directUrlOverride = directUrlOverride,
                cryptContext = cryptContext,
                onOpenAsText = { forceTextMode = true },
                onOpenVideo = if (resolvedCategory == FilePreviewCategory.VIDEO) {
                    { onOpenVideo(path, resolvedObj, directUrlOverride) }
                } else {
                    null
                },
                onOpenImages = if (resolvedCategory == FilePreviewCategory.IMAGE) {
                    {
                        val overrides = directUrlOverride?.let { mapOf(path to it) } ?: emptyMap()
                        onOpenImages(listOf(path to resolvedObj), 0, overrides)
                    }
                } else {
                    null
                },
                onDismiss = onDismiss,
            )
        }
    }
}

/**
 * Case-insensitive extension-first preview category resolution matching iOS `FilePreviewRouter.swift`.
 * Guards against misclassified server `type` hints (e.g., `.svg` tagged as IMAGE or `.PDF`/`.MD`/`.CBZ`
 * with uppercase extensions or `type = 0`).
 */
internal fun resolvePreviewCategory(obj: OpenListObject): FilePreviewCategory {
    if (obj.isDir) return FilePreviewCategory.FOLDER
    val ext = PathUtils.fileExtension(obj.name).lowercase(Locale.ROOT)
    return when {
        ext in PathUtils.pdfExtensions -> FilePreviewCategory.PDF
        ext in PathUtils.webExtensions -> FilePreviewCategory.WEB
        ext in PathUtils.archiveExtensions -> FilePreviewCategory.ARCHIVE
        ext in PathUtils.officeExtensions -> FilePreviewCategory.OFFICE
        ext in PathUtils.codeExtensions && ext != "ts" -> FilePreviewCategory.CODE
        ext in PathUtils.textExtensions -> FilePreviewCategory.TEXT
        ext in PathUtils.videoExtensions -> FilePreviewCategory.VIDEO
        ext in PathUtils.imageExtensions -> FilePreviewCategory.IMAGE
        ext in PathUtils.audioExtensions -> FilePreviewCategory.AUDIO
        else -> PathUtils.detectCategory(obj.name, obj.isDir, obj.type)
    }
}

// -----------------------------------------------------------------------------
// Shared Internal Helpers for Preview Screens
// -----------------------------------------------------------------------------

internal data class ResolvedRemoteTarget(
    val url: String,
    val headers: Map<String, String>,
    val size: Long,
)

internal suspend fun resolveRemoteFileTarget(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    directUrlOverride: String?,
): ResolvedRemoteTarget {
    val api = container.appState.api(server)
    val serverBase = server.normalizedBaseUrl ?: server.baseUrlString

    if (!directUrlOverride.isNullOrBlank()) {
        val resolved = PathUtils.resolveMediaUrl(directUrlOverride, serverBase) ?: directUrlOverride
        return ResolvedRemoteTarget(
            url = resolved,
            headers = api.authHeadersForUrl(resolved),
            size = obj.size,
        )
    }

    val normalizedPath = PathUtils.normalizePath(path)
    val folderPassword = container.appState.folderPassword(server.id, normalizedPath)
    val info = runCatching {
        api.getFile(normalizedPath, password = folderPassword)
    }.getOrNull()

    val effectiveSign = info?.sign?.takeIf { it.isNotEmpty() } ?: obj.sign
    val resolvedUrl = info?.rawUrl
        ?.takeIf { it.isNotBlank() }
        ?.let { raw -> PathUtils.resolveMediaUrl(raw, serverBase) }
        ?: PathUtils.directFileUrl(serverBase, normalizedPath, sign = effectiveSign)

    val resolvedSize = when {
        info != null && info.size > 0L -> info.size
        else -> obj.size
    }

    return ResolvedRemoteTarget(
        url = resolvedUrl,
        headers = api.authHeadersForUrl(resolvedUrl),
        size = resolvedSize,
    )
}

internal fun previewCacheKey(
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    directUrlOverride: String?,
): String {
    val base = directUrlOverride?.takeIf { it.isNotBlank() }
        ?: "${server.id}|${PathUtils.normalizePath(path)}"
    return "preview|$base|${obj.modified}|${obj.size}"
}

internal fun copyTextToClipboard(
    context: Context,
    label: String,
    text: String,
    toastMessage: String = "已复制到剪贴板",
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}

internal fun shareLocalFile(context: Context, container: AppContainer, file: File, fileName: String) {
    try {
        val uri = container.previewFileCache.contentUri(context, file)
        val mime = PathUtils.mimeTypeForName(fileName)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            putExtra(Intent.EXTRA_TITLE, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "分享文件")
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    } catch (ex: Exception) {
        AppLogger.w("Preview", "Share file failed: ${ex.message}")
        Toast.makeText(context, "无法拉起系统分享：${ex.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
    }
}

internal fun sharePlainText(context: Context, title: String, text: String) {
    try {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(intent, "分享文本")
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    } catch (ex: Exception) {
        AppLogger.w("Preview", "Share text failed: ${ex.message}")
        Toast.makeText(context, "分享失败：${ex.message ?: "未知错误"}", Toast.LENGTH_SHORT).show()
    }
}

internal fun openLocalFileExternally(context: Context, container: AppContainer, file: File, fileName: String) {
    try {
        val uri = container.previewFileCache.contentUri(context, file)
        val mime = PathUtils.mimeTypeForName(fileName)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "用其他应用打开")
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    } catch (ex: Exception) {
        AppLogger.w("Preview", "Open external failed: ${ex.message}")
        Toast.makeText(context, "未找到可打开此文件的应用", Toast.LENGTH_SHORT).show()
    }
}

/**
 * Apple iOS 26 / iPadOS 26 Liquid Glass translucent navigation header bar with
 * specular circular close button and trailing action slot.
 */
@Composable
internal fun PreviewTopBar(
    title: String,
    subtitle: String? = null,
    isEncrypted: Boolean = false,
    onDismiss: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = LocalOpenListColors.current
    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.glassCapsuleSurface)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .shadow(
                        elevation = if (colors.isDark) 4.dp else 2.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.30f else 0.08f),
                        spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.30f else 0.08f),
                    )
                    .clip(CircleShape)
                    .background(colors.glassSurface)
                    .border(width = 0.6.dp, brush = rimBrush, shape = CircleShape)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    tint = colors.label,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 2.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (isEncrypted) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.success.copy(alpha = if (colors.isDark) 0.22f else 0.14f))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "加密盘内容",
                                tint = colors.success,
                                modifier = Modifier.size(11.dp),
                            )
                        }
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = if (colors.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.07f),
        )
    }
}

@Composable
internal fun PreviewLoadingView(
    message: String,
    progress: Float? = null,
    detail: String? = null,
    onCancel: (() -> Unit)? = null,
) {
    val colors = LocalOpenListColors.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        GlassCard(
            modifier = Modifier
                .widthIn(max = 340.dp)
                .fillMaxWidth(),
            cornerRadius = 24.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (progress != null && progress in 0f..1f) {
                    CircularProgressIndicator(
                        progress = { progress },
                        color = colors.accent,
                        trackColor = colors.elevatedSurface,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(44.dp),
                    )
                } else {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(38.dp),
                    )
                }

                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    textAlign = TextAlign.Center,
                )

                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryLabel,
                        textAlign = TextAlign.Center,
                    )
                }

                if (onCancel != null) {
                    Button(
                        onClick = onCancel,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.danger.copy(alpha = if (colors.isDark) 0.20f else 0.12f),
                            contentColor = colors.danger,
                        ),
                        shape = CircleShape,
                    ) {
                        Text("取消", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PreviewErrorView(
    title: String = "无法预览该文件",
    message: String,
    onRetry: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    tertiaryActionLabel: String? = null,
    onTertiaryAction: (() -> Unit)? = null,
) {
    val colors = LocalOpenListColors.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        GlassCard(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth(),
            cornerRadius = 24.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(colors.warning.copy(alpha = if (colors.isDark) 0.22f else 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = colors.warning,
                        modifier = Modifier.size(32.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.label,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    color = colors.secondaryLabel,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onRetry != null) {
                        Button(
                            onClick = onRetry,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = Color.White,
                            ),
                            shape = CircleShape,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("重试", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (secondaryActionLabel != null && onSecondaryAction != null) {
                        Button(
                            onClick = onSecondaryAction,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.elevatedSurface,
                                contentColor = colors.label,
                            ),
                            shape = CircleShape,
                        ) {
                            Text(secondaryActionLabel, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                if (tertiaryActionLabel != null && onTertiaryAction != null) {
                    Button(
                        onClick = onTertiaryAction,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent.copy(alpha = if (colors.isDark) 0.20f else 0.12f),
                            contentColor = colors.accent,
                        ),
                        shape = CircleShape,
                    ) {
                        Text(tertiaryActionLabel, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
