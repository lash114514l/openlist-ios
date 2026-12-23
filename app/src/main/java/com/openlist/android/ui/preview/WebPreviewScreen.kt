package com.openlist.android.ui.preview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.core.util.TextEncodingDetector
import com.openlist.android.data.network.OpenListApi
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCapsule
import com.openlist.android.ui.theme.GlassFloatingBar
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayInputStream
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
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val settings by container.appState.settings.collectAsState()
    val api = remember(server.id, server.baseUrlString) { container.appState.api(server) }
    val serverBase = remember(server.id, server.baseUrlString) {
        server.normalizedBaseUrl ?: server.baseUrlString
    }

    var allowJs by remember(settings.allowWebPreviewJs) {
        mutableStateOf(settings.allowWebPreviewJs)
    }
    var isLoading by remember { mutableStateOf(true) }
    var htmlPayload by remember { mutableStateOf<String?>(null) }
    var rawBytes by remember { mutableStateOf<ByteArray?>(null) }
    var knownDisplaySize by remember(localFile, obj.size) {
        mutableStateOf(localFile?.takeIf { it.exists() }?.length() ?: obj.size)
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var exceedsSizeCap by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    var webLoadProgress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var topChromeHeightPx by remember { mutableIntStateOf(0) }

    val isSvg = remember(obj.name) { obj.extension.equals("svg", ignoreCase = true) }

    // Navigate back inside WebView history before dismissing preview
    BackHandler(enabled = canGoBack) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
            canGoBack = wv.canGoBack()
            canGoForward = wv.canGoForward()
        } else {
            canGoBack = false
        }
    }

    LaunchedEffect(server.id, path, localFile, directUrlOverride, reloadNonce) {
        isLoading = true
        errorMessage = null
        exceedsSizeCap = false

        val initialSize = localFile?.takeIf { it.exists() }?.length() ?: obj.size
        knownDisplaySize = initialSize
        if (initialSize > WEB_PREVIEW_MAX_BYTES) {
            exceedsSizeCap = true
            isLoading = false
            return@LaunchedEffect
        }

        try {
            val bytes = withContext(Dispatchers.IO) {
                when {
                    localFile != null && localFile.exists() && localFile.isFile -> {
                        val len = localFile.length()
                        knownDisplaySize = len
                        if (len > WEB_PREVIEW_MAX_BYTES) {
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
                            knownDisplaySize = meta.plaintextSize
                            if (meta.plaintextSize > WEB_PREVIEW_MAX_BYTES) {
                                throw IllegalStateException("FILE_TOO_LARGE")
                            }
                            session.fetchDecryptedData(maxBytes = WEB_PREVIEW_MAX_BYTES)
                        } finally {
                            session.invalidate()
                        }
                    }

                    else -> {
                        val remote = resolveRemoteFileTarget(container, server, path, obj, directUrlOverride)
                        if (remote.size > 0L) knownDisplaySize = remote.size
                        if (remote.size > WEB_PREVIEW_MAX_BYTES) {
                            throw IllegalStateException("FILE_TOO_LARGE")
                        }
                        api.downloadData(remote.url, maxBytes = WEB_PREVIEW_MAX_BYTES)
                    }
                }
            }

            if (bytes.size.toLong() > WEB_PREVIEW_MAX_BYTES) {
                knownDisplaySize = maxOf(knownDisplaySize, bytes.size.toLong())
                exceedsSizeCap = true
                isLoading = false
                return@LaunchedEffect
            }

            val decoded = withContext(Dispatchers.Default) {
                TextEncodingDetector.decode(bytes, isTruncated = false)
            }
            rawBytes = bytes
            knownDisplaySize = maxOf(knownDisplaySize, bytes.size.toLong())
            htmlPayload = if (isSvg) wrapSvgInResponsiveHtml(decoded.text) else decoded.text
            isLoading = false
        } catch (ex: CancellationException) {
            throw ex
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

    fun prepareAndRunExternal(openExternally: Boolean) {
        val bytes = rawBytes
        if (localFile != null && localFile.exists()) {
            if (openExternally) {
                openLocalFileExternally(context, container, localFile, obj.name)
            } else {
                shareLocalFile(context, container, localFile, obj.name)
            }
        } else if (bytes != null) {
            scope.launch {
                try {
                    val cached = container.previewFileCache.saveBytes(
                        key = previewCacheKey(server, path, obj, directUrlOverride) + "|web",
                        extension = obj.extension.ifEmpty { "html" },
                        bytes = bytes,
                    )
                    if (openExternally) {
                        openLocalFileExternally(context, container, cached, obj.name)
                    } else {
                        shareLocalFile(context, container, cached, obj.name)
                    }
                } catch (ex: Exception) {
                    AppLogger.w("WebPreview", "Prepare web file failed: ${ex.message}")
                    Toast.makeText(
                        context,
                        if (openExternally) "外部打开失败" else "准备分享文件失败",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        } else {
            Toast.makeText(context, "内容尚未加载完成", Toast.LENGTH_SHORT).show()
        }
    }

    val topChromeDp = with(density) {
        if (topChromeHeightPx > 0) topChromeHeightPx.toDp() else 128.dp
    }

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            Box(modifier = Modifier.fillMaxSize()) {
                AmbientGlassBackground()

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topChromeDp),
                ) {
                    when {
                        isLoading -> {
                            PreviewLoadingView(message = "正在安全加载网页内容…")
                        }

                        exceedsSizeCap -> {
                            PreviewErrorView(
                                title = "文件超过 10 MB 网页预览限制",
                                message = "当前文件大小为 ${Formatters.formatBytes(knownDisplaySize)}，为保护内存安全已阻止 WebView 渲染，可改用源码模式分段查看。",
                                onRetry = null,
                                secondaryActionLabel = "查看源码",
                                onSecondaryAction = onOpenSource,
                            )
                        }

                        errorMessage != null -> {
                            PreviewErrorView(
                                title = "网页预览失败",
                                message = errorMessage ?: "未知错误",
                                onRetry = { reloadNonce += 1 },
                                secondaryActionLabel = "查看源码",
                                onSecondaryAction = onOpenSource,
                            )
                        }

                        htmlPayload != null -> {
                            val contentToRender = htmlPayload ?: ""
                            // Cleanly recreate WebView whenever allowJs toggles
                            key(allowJs) {
                                SandboxedWebView(
                                    html = contentToRender,
                                    allowJs = allowJs,
                                    api = api,
                                    serverBase = serverBase,
                                    onWebViewReady = { wv -> webViewRef = wv },
                                    onProgressChanged = { p -> webLoadProgress = p },
                                    onCanGoBackChanged = { back -> canGoBack = back },
                                    onCanGoForwardChanged = { forward -> canGoForward = forward },
                                )
                            }
                        }
                    }
                }
            }
        },
        overlay = {
            // Floating GPU-refracting Top Bar + Sandboxed JS Security Banner
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .onSizeChanged { size -> topChromeHeightPx = size.height },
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
                            text = " 源码",
                            color = colors.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    IconButton(
                        onClick = { prepareAndRunExternal(openExternally = false) },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "分享",
                            tint = colors.accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                // Liquid Glass security status bar (green when JS disabled, orange when JS enabled)
                val bannerColor = if (allowJs) colors.warning else colors.success
                val rimBrush = Brush.linearGradient(
                    colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.glassLiveBar)
                        .background(bannerColor.copy(alpha = if (colors.isDark) 0.16f else 0.10f))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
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
                        text = if (allowJs) "已启用 JavaScript（仅限沙箱预览）" else "沙箱安全模式：已禁用 JavaScript",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = bannerColor,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (allowJs) "禁用 JS" else "启用 JS",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(bannerColor)
                            .border(width = 0.5.dp, brush = rimBrush, shape = CircleShape)
                            .clickable {
                                allowJs = !allowJs
                                canGoBack = false
                                canGoForward = false
                                webLoadProgress = 0
                            }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
            }

            // Floating Liquid Glass loading progress pill
            androidx.compose.animation.AnimatedVisibility(
                visible = htmlPayload != null && webLoadProgress in 1..99,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = topChromeDp + 10.dp),
            ) {
                GlassCapsule(chromaticAberration = true) {
                    CircularProgressIndicator(
                        progress = { (webLoadProgress / 100f).coerceIn(0f, 1f) },
                        color = colors.accent,
                        trackColor = colors.label.copy(alpha = if (colors.isDark) 0.16f else 0.10f),
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "正在渲染 $webLoadProgress%",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colors.label,
                    )
                }
            }

            // Floating bottom Safari-style Liquid Glass browser navigation bar
            androidx.compose.animation.AnimatedVisibility(
                visible = htmlPayload != null && !isLoading && errorMessage == null && !exceedsSizeCap,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                GlassFloatingBar(
                    chromaticAberration = true,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(
                            enabled = canGoBack,
                            onClick = {
                                webViewRef?.let { wv ->
                                    if (wv.canGoBack()) {
                                        wv.goBack()
                                        canGoBack = wv.canGoBack()
                                        canGoForward = wv.canGoForward()
                                    }
                                }
                            },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "后退",
                                tint = if (canGoBack) colors.accent else colors.tertiaryLabel,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            enabled = canGoForward,
                            onClick = {
                                webViewRef?.let { wv ->
                                    if (wv.canGoForward()) {
                                        wv.goForward()
                                        canGoBack = wv.canGoBack()
                                        canGoForward = wv.canGoForward()
                                    }
                                }
                            },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = "前进",
                                tint = if (canGoForward) colors.accent else colors.tertiaryLabel,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            onClick = {
                                val wv = webViewRef
                                if (wv != null) {
                                    webLoadProgress = 10
                                    wv.reload()
                                } else {
                                    reloadNonce += 1
                                }
                            },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "重新加载",
                                tint = colors.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        IconButton(
                            onClick = { prepareAndRunExternal(openExternally = true) },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.OpenInNew,
                                contentDescription = "外部应用打开",
                                tint = colors.accent,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        },
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SandboxedWebView(
    html: String,
    allowJs: Boolean,
    api: OpenListApi,
    serverBase: String,
    onWebViewReady: (WebView?) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onCanGoBackChanged: (Boolean) -> Unit,
    onCanGoForwardChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    var localRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            localRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.webChromeClient = null
                    wv.webViewClient = WebViewClient()
                    wv.loadUrl("about:blank")
                    wv.clearHistory()
                    wv.removeAllViews()
                    wv.destroy()
                }
            }
            localRef = null
            onWebViewReady(null)
            onCanGoBackChanged(false)
            onCanGoForwardChanged(false)
            onProgressChanged(0)
        }
    }

    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White),
        factory = { ctx ->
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
                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        onProgressChanged(newProgress.coerceIn(0, 100))
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        onCanGoBackChanged(view?.canGoBack() == true)
                        onCanGoForwardChanged(view?.canGoForward() == true)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        onProgressChanged(100)
                        onCanGoBackChanged(view?.canGoBack() == true)
                        onCanGoForwardChanged(view?.canGoForward() == true)
                    }

                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        onCanGoBackChanged(view?.canGoBack() == true)
                        onCanGoForwardChanged(view?.canGoForward() == true)
                    }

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

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        val uri = request?.url ?: return null
                        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
                        // Strictly block local filesystem/content subresource reads
                        if (scheme == "file" || scheme == "content") {
                            return WebResourceResponse(
                                "text/plain",
                                "UTF-8",
                                403,
                                "Forbidden",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0)),
                            )
                        }
                        // Attach OpenList auth headers ONLY for exact same-origin server subresources
                        if ((scheme == "http" || scheme == "https") &&
                            request.method.equals("GET", ignoreCase = true)
                        ) {
                            val reqUrl = uri.toString()
                            if (PathUtils.isSameOrigin(reqUrl, serverBase)) {
                                val authHeaders = api.authHeadersForUrl(reqUrl)
                                if (authHeaders.isNotEmpty()) {
                                    return fetchSameOriginSubresource(reqUrl, authHeaders)
                                }
                            }
                        }
                        return null
                    }
                }
                tag = html
                loadDataWithBaseURL(
                    "about:blank",
                    html,
                    "text/html",
                    "UTF-8",
                    null,
                )
                localRef = this
                onWebViewReady(this)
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

private fun fetchSameOriginSubresource(
    url: String,
    authHeaders: Map<String, String>,
): WebResourceResponse? {
    return try {
        val reqBuilder = Request.Builder().url(url).get()
        for ((k, v) in authHeaders) {
            reqBuilder.header(k, v)
        }
        OpenListApi.defaultClient.newCall(reqBuilder.build()).execute().use { resp ->
            val contentTypeHeader = resp.header("Content-Type").orEmpty()
            val mime = contentTypeHeader.substringBefore(';').trim().ifEmpty { "application/octet-stream" }
            val charset = contentTypeHeader
                .substringAfter("charset=", "")
                .substringBefore(';')
                .trim()
                .ifEmpty { "UTF-8" }
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            WebResourceResponse(
                mime,
                charset,
                resp.code.coerceIn(100, 599),
                resp.message.ifBlank { "OK" },
                emptyMap(),
                ByteArrayInputStream(bytes),
            )
        }
    } catch (ex: Exception) {
        AppLogger.d("WebPreview", "Same-origin subresource fetch failed: ${ex.message}")
        null
    }
}

private fun handleSandboxedNavigation(context: Context, uri: Uri): Boolean {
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
