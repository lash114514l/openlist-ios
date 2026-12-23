package com.openlist.android.ui.preview

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.TextEncodingDetector
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.LocalOpenListColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private const val WEB_PREVIEW_MAX_BYTES: Long = 10L * 1024L * 1024L // 10 MiB

@Composable
internal fun WebPreviewScreen(
    container: AppContainer,
    server: ServerConfig,
    path: String,
    obj: OpenListObject,
    localFile: File?,
    directUrlOverride: String?,
    cryptContext: CryptDirectContext?,
    onOpenSource: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.appState.settings.collectAsState()

    var allowJs by remember(settings.allowWebPreviewJs) {
        mutableStateOf(settings.allowWebPreviewJs)
    }
    var isLoading by remember { mutableStateOf(true) }
    var htmlPayload by remember { mutableStateOf<String?>(null) }
    var rawBytes by remember { mutableStateOf<ByteArray?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var exceedsSizeCap by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    val isSvg = remember(obj.name) { obj.extension.equals("svg", ignoreCase = true) }

    LaunchedEffect(server.id, path, localFile, directUrlOverride, reloadNonce) {
        isLoading = true
        errorMessage = null
        exceedsSizeCap = false

        val knownSize = localFile?.length() ?: obj.size
        if (knownSize > WEB_PREVIEW_MAX_BYTES) {
            exceedsSizeCap = true
            isLoading = false
            return@LaunchedEffect
        }

        try {
            val bytes = withContext(Dispatchers.IO) {
                when {
                    localFile != null && localFile.exists() && localFile.isFile -> {
                        if (localFile.length() > WEB_PREVIEW_MAX_BYTES) {
                            throw IllegalStateException("FILE_TOO_LARGE")
                        }
                        localFile.readBytes()
                    }

                    directUrlOverride == null && cryptContext != null -> {
                        val session = container.cryptProxyServer.createDirectSession(
                            context = cryptContext,
                            virtualOrRemotePath = path,
                            fileName = obj.name,
                            allowTailPrefetch = false,
                        ) ?: throw IllegalStateException("无法初始化加密直连会话")
                        try {
                            val meta = session.ensureMetadata()
                            if (meta.plaintextSize > WEB_PREVIEW_MAX_BYTES) {
                                throw IllegalStateException("FILE_TOO_LARGE")
                            }
                            session.fetchDecryptedData(maxBytes = WEB_PREVIEW_MAX_BYTES)
                        } finally {
                            session.invalidate()
                        }
                    }

                    else -> {
                        val api = container.appState.api(server)
                        val remote = resolveRemoteFileTarget(container, server, path, obj, directUrlOverride)
                        if (remote.size > WEB_PREVIEW_MAX_BYTES) {
                            throw IllegalStateException("FILE_TOO_LARGE")
                        }
                        api.downloadData(remote.url, maxBytes = WEB_PREVIEW_MAX_BYTES)
                    }
                }
            }

            if (bytes.size.toLong() > WEB_PREVIEW_MAX_BYTES) {
                exceedsSizeCap = true
                isLoading = false
                return@LaunchedEffect
            }

            val decoded = withContext(Dispatchers.Default) {
                TextEncodingDetector.decode(bytes, isTruncated = false)
            }
            rawBytes = bytes
            htmlPayload = if (isSvg) wrapSvgInResponsiveHtml(decoded.text) else decoded.text
            isLoading = false
        } catch (ex: Exception) {
            if (ex.message == "FILE_TOO_LARGE") {
                exceedsSizeCap = true
            } else {
                AppLogger.e("WebPreview", "Load failed for ${obj.name}: ${ex.message}")
                errorMessage = ex.message ?: "网页加载失败"
            }
            isLoading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
    ) {
        PreviewTopBar(
            title = obj.name,
            subtitle = if (isSvg) "SVG 矢量图 · 沙箱预览" else "HTML 沙箱预览",
            isEncrypted = cryptContext != null,
            onDismiss = onDismiss,
        ) {
            TextButton(
                onClick = onOpenSource,
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Code,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = " 查看源码",
                    color = colors.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            IconButton(
                onClick = {
                    val bytes = rawBytes
                    if (localFile != null && localFile.exists()) {
                        shareLocalFile(context, container, localFile, obj.name)
                    } else if (bytes != null) {
                        scope.launch {
                            val cached = container.previewFileCache.saveBytes(
                                key = previewCacheKey(server, path, obj, directUrlOverride) + "|web",
                                extension = obj.extension.ifEmpty { "html" },
                                bytes = bytes,
                            )
                            shareLocalFile(context, container, cached, obj.name)
                        }
                    } else {
                        Toast.makeText(context, "内容尚未加载完成", Toast.LENGTH_SHORT).show()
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

        // Persistent top security banner (green when JS disabled, orange when JS enabled)
        val bannerColor = if (allowJs) colors.warning else colors.success
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(bannerColor.copy(alpha = if (colors.isDark) 0.20f else 0.12f))
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (allowJs) Icons.Rounded.Warning else Icons.Rounded.Shield,
                contentDescription = null,
                tint = bannerColor,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = if (allowJs) "已启用 JavaScript" else "沙箱安全模式：已禁用 JavaScript",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = bannerColor,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (allowJs) "禁用 JS" else "启用 JS",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(bannerColor)
                    .clickable { allowJs = !allowJs }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
        HorizontalDivider(thickness = 0.5.dp, color = colors.separator)

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.White)
                .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            when {
                isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.groupedBackground),
                    ) {
                        PreviewLoadingView(message = "正在安全加载网页内容…")
                    }
                }

                exceedsSizeCap -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.groupedBackground),
                    ) {
                        PreviewErrorView(
                            title = "文件超过 10 MB 网页预览限制",
                            message = "当前文件大小为 ${Formatters.formatBytes(localFile?.length() ?: obj.size)}，为保护内存安全已阻止 WebView 渲染，可改用源码模式分段查看。",
                            onRetry = null,
                            secondaryActionLabel = "查看源码",
                            onSecondaryAction = onOpenSource,
                        )
                    }
                }

                errorMessage != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.groupedBackground),
                    ) {
                        PreviewErrorView(
                            title = "网页预览失败",
                            message = errorMessage ?: "未知错误",
                            onRetry = { reloadNonce += 1 },
                            secondaryActionLabel = "查看源码",
                            onSecondaryAction = onOpenSource,
                        )
                    }
                }

                htmlPayload != null -> {
                    val contentToRender = htmlPayload ?: ""
                    // Cleanly recreate WebView whenever allowJs toggles
                    key(allowJs) {
                        SandboxedWebView(
                            html = contentToRender,
                            allowJs = allowJs,
                        )
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SandboxedWebView(
    html: String,
    allowJs: Boolean,
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.clearHistory()
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            runCatching {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(false)
            }
            WebView(ctx).apply {
                settings.apply {
                    javaScriptEnabled = allowJs
                    domStorageEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    databaseEnabled = false
                    builtInZoomControls = true
                    displayZoomControls = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                }
                runCatching {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val uri = request?.url ?: return true
                        return handleSandboxedNavigation(context, uri)
                    }

                    @Suppress("DEPRECATION")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                        val parsed = url?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return true
                        return handleSandboxedNavigation(context, parsed)
                    }
                }
                loadDataWithBaseURL(
                    "about:blank",
                    html,
                    "text/html",
                    "UTF-8",
                    null,
                )
                webViewRef = this
            }
        },
        update = { view ->
            if (view.tag != html) {
                view.tag = html
                view.loadDataWithBaseURL(
                    "about:blank",
                    html,
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
        },
    )
}

private fun handleSandboxedNavigation(context: android.content.Context, uri: Uri): Boolean {
    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
    if (scheme == "about" || scheme == "data") {
        return false
    }
    if (scheme == "http" || scheme == "https" || scheme == "mailto") {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, "无法在外部浏览器打开链接", Toast.LENGTH_SHORT).show()
        }
        return true
    }
    // Block all other schemes (file:, content:, javascript:, intent:, etc.)
    return true
}

private fun wrapSvgInResponsiveHtml(svgSource: String): String {
    return """
        <!DOCTYPE html>
        <html>
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=6.0, user-scalable=yes" />
          <style>
            html, body {
              margin: 0;
              padding: 16px;
              min-height: 100vh;
              box-sizing: border-box;
              background: #FFFFFF;
              display: flex;
              align-items: center;
              justify-content: center;
            }
            svg {
              max-width: 100%;
              height: auto;
              display: block;
            }
          </style>
        </head>
        <body>
          $svgSource
        </body>
        </html>
    """.trimIndent()
}
