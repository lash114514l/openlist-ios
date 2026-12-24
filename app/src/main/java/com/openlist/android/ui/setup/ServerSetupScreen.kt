package com.openlist.android.ui.setup

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.R
import com.openlist.android.core.model.AuthMode
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApi
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassButton
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosGroupedSection
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Sanitizes user-typed server URLs (trims whitespace, converts full-width IME punctuation)
 * and delegates scheme defaulting and validation directly to [PathUtils.normalizeServerBaseUrl]
 * so public hosts (including custom ports like `example.com:5244`) default to `https://` while
 * verified local/private hosts default to `http://`.
 */
private fun normalizeInputServerUrl(raw: String): String? {
    val cleaned = raw
        .trim()
        .replace('：', ':')
        .replace('／', '/')
        .replace(Regex("\\s+"), "")
    if (cleaned.isEmpty()) return null
    return PathUtils.normalizeServerBaseUrl(cleaned)
}

@Composable
fun ServerSetupScreen(
    container: AppContainer,
    editingServer: ServerConfig?,
    isInitialSetup: Boolean,
    onDone: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val focusManager = LocalFocusManager.current
    val appState = container.appState
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val editKey = editingServer?.id
    var name by remember(editKey) { mutableStateOf("") }
    var baseUrlString by remember(editKey) { mutableStateOf("") }
    var authMode by remember(editKey) { mutableStateOf(AuthMode.PASSWORD) }
    var username by remember(editKey) { mutableStateOf("admin") }
    var password by remember(editKey) { mutableStateOf("") }
    var otpCode by remember(editKey) { mutableStateOf("") }
    var token by remember(editKey) { mutableStateOf("") }
    var rootPath by remember(editKey) { mutableStateOf("/") }

    var passwordVisible by remember(editKey) { mutableStateOf(false) }
    var tokenVisible by remember(editKey) { mutableStateOf(false) }
    var needsTwoFactor by remember(editKey) { mutableStateOf(false) }
    var isTesting by remember(editKey) { mutableStateOf(false) }
    var errorMessage by remember(editKey) { mutableStateOf<String?>(null) }
    var statusMessage by remember(editKey) { mutableStateOf<String?>(null) }
    var saveJob by remember(editKey) { mutableStateOf<Job?>(null) }
    var pendingCleartextConfirmUrl by remember(editKey) { mutableStateOf<String?>(null) }

    LaunchedEffect(editKey) {
        if (editingServer != null) {
            name = editingServer.name
            baseUrlString = editingServer.baseUrlString
            authMode = editingServer.authMode
            username = editingServer.username.ifEmpty { "admin" }
            rootPath = editingServer.rootPath
            token = appState.tokenFor(editingServer.id)
            password = appState.passwordFor(editingServer.id)
        }
    }

    // Smoothly bring 2FA input or error banner into view above the soft keyboard
    LaunchedEffect(errorMessage, needsTwoFactor) {
        if (errorMessage != null || needsTwoFactor) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            saveJob?.cancel()
            saveJob = null
        }
    }

    val previewNormalizedUrl = remember(baseUrlString) {
        if (baseUrlString.isBlank()) null else normalizeInputServerUrl(baseUrlString)
    }

    fun testAndSave(allowCleartextPublic: Boolean = false) {
        if (isTesting) return
        focusManager.clearFocus()
        errorMessage = null
        statusMessage = null

        val normalizedBase = normalizeInputServerUrl(baseUrlString)
        if (normalizedBase == null) {
            errorMessage = "服务器地址格式无效，请输入有效的 http:// 或 https:// 地址（或局域网 IP:端口）。"
            return
        }

        if (authMode == AuthMode.PASSWORD) {
            if (username.trim().isEmpty() || password.isEmpty()) {
                errorMessage = "请填写用户名和密码。"
                return
            }
        } else if (authMode == AuthMode.TOKEN) {
            if (token.trim().isEmpty()) {
                errorMessage = "请填写 Token。"
                return
            }
        }

        if (!allowCleartextPublic && PathUtils.isCleartextPublicUrl(normalizedBase)) {
            pendingCleartextConfirmUrl = normalizedBase
            return
        }
        pendingCleartextConfirmUrl = null

        val normalizedRoot = PathUtils.normalizePath(rootPath)
        isTesting = true
        saveJob?.cancel()

        val launchedJob = scope.launch {
            try {
                val probeApi = OpenListApi(baseUrl = normalizedBase, token = "")
                val settings = runCatching { probeApi.getPublicSettings() }.getOrDefault(emptyMap())
                val siteTitle = settings["site_title"]?.takeIf { it.isNotBlank() }
                val version = settings["version"]?.takeIf { it.isNotBlank() }
                val mediaEnabled = settings["media_enabled"] == "true"

                var resolvedToken: String? = null
                var resolvedPassword: String? = null

                when (authMode) {
                    AuthMode.GUEST -> {
                        val guestApi = OpenListApi(baseUrl = normalizedBase, token = "")
                        try {
                            guestApi.listDirectory(path = normalizedRoot)
                        } catch (_: OpenListApiError.PasswordRequired) {
                            // Folder is password-protected; guest access to server succeeded.
                        }
                        resolvedToken = ""
                        resolvedPassword = ""
                    }

                    AuthMode.PASSWORD -> {
                        val cleanUser = username.trim()
                        val obtainedToken = probeApi.loginHash(
                            username = cleanUser,
                            password = password,
                            otpCode = otpCode.trim(),
                        )
                        resolvedToken = obtainedToken
                        resolvedPassword = password
                        val authedApi = OpenListApi(baseUrl = normalizedBase, token = obtainedToken)
                        try {
                            authedApi.listDirectory(path = normalizedRoot)
                        } catch (_: OpenListApiError.PasswordRequired) {
                            // Folder is password-protected; login still succeeded.
                        }
                    }

                    AuthMode.TOKEN -> {
                        val cleanToken = token.trim()
                        val authedApi = OpenListApi(baseUrl = normalizedBase, token = cleanToken)
                        authedApi.getMe()
                        try {
                            authedApi.listDirectory(path = normalizedRoot)
                        } catch (_: OpenListApiError.PasswordRequired) {
                            // Folder is password-protected; token is still valid.
                        }
                        resolvedToken = cleanToken
                        resolvedPassword = ""
                    }
                }

                val cleanedName = name.trim()
                val config = ServerConfig(
                    id = editingServer?.id ?: UUID.randomUUID().toString(),
                    name = cleanedName.ifEmpty { siteTitle.orEmpty() },
                    baseUrlString = normalizedBase,
                    authMode = authMode,
                    username = if (authMode == AuthMode.PASSWORD) username.trim() else "",
                    rootPath = normalizedRoot,
                    siteTitle = siteTitle,
                    serverVersion = version,
                    allowMediaLibrary = mediaEnabled,
                )

                appState.addOrUpdateServer(
                    server = config,
                    token = resolvedToken,
                    password = resolvedPassword,
                    selectAsActive = true,
                )

                statusMessage = if (version != null) "连接成功（OpenList $version）" else "连接成功"
                onDone()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: OpenListApiError.TwoFactorRequired) {
                needsTwoFactor = true
                errorMessage = "请输入 2FA 验证码（${e.message.orEmpty()}）"
            } catch (e: Exception) {
                errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "连接服务器失败，请检查地址与认证信息。"
            } finally {
                if (saveJob === coroutineContext[Job]) {
                    isTesting = false
                    saveJob = null
                }
            }
        }
        saveJob = launchedJob
    }

    val moveFocusNext = remember(focusManager) {
        KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
    }
    val submitKeyboardActions = KeyboardActions(
        onDone = {
            focusManager.clearFocus()
            if (!isTesting && baseUrlString.trim().isNotEmpty()) {
                testAndSave()
            }
        },
        onNext = { focusManager.moveFocus(FocusDirection.Down) },
    )

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            AmbientGlassBackground()
        },
        overlay = { meshBackdrop ->
            Column(modifier = Modifier.fillMaxSize()) {
                GlassTopBar(
                    title = if (editingServer == null) "添加服务器" else "编辑服务器",
                    backdrop = meshBackdrop,
                    leading = if (!isInitialSetup) {
                        {
                            GlassPill(
                                clear = true,
                                backdrop = meshBackdrop,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                                onClick = {
                                    saveJob?.cancel()
                                    saveJob = null
                                    isTesting = false
                                    onDone()
                                },
                            ) {
                                Text(
                                    text = "取消",
                                    color = colors.accent,
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                )

                val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp
                val verticalPad = if (layoutInfo.isTabletOrWide) 24.dp else 14.dp
                val readableMaxWidth = if (layoutInfo.isTabletOrWide) 580.dp else Dp.Unspecified

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                        .verticalScroll(scrollState),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    ReadableContentContainer(maxWidth = readableMaxWidth) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = horizontalPad, vertical = verticalPad),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            if (isInitialSetup) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    GlassCircle(
                                        size = 76.dp,
                                        backdrop = meshBackdrop,
                                        chromaticAberration = true,
                                    ) {
                                        val iconShape = RoundedCornerShape(16.dp)
                                        Image(
                                            painter = painterResource(id = R.drawable.brand_icon),
                                            contentDescription = "OpenList",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(54.dp)
                                                .shadow(
                                                    elevation = 8.dp,
                                                    shape = iconShape,
                                                    ambientColor = colors.teal.copy(alpha = 0.28f),
                                                    spotColor = colors.teal.copy(alpha = 0.28f),
                                                )
                                                .clip(iconShape)
                                                .border(
                                                    width = 0.75.dp,
                                                    brush = Brush.linearGradient(
                                                        listOf(
                                                            Color.White.copy(alpha = 0.50f),
                                                            Color.White.copy(alpha = 0.12f),
                                                        ),
                                                    ),
                                                    shape = iconShape,
                                                ),
                                        )
                                    }

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "连接 OpenList",
                                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                            color = colors.label,
                                        )
                                        GlassPill(
                                            clear = true,
                                            backdrop = meshBackdrop,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                text = "液态玻璃界面 · 视频封面预览 · 图片画廊",
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                                                color = colors.secondaryLabel,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }

                            val urlFooter = when {
                                baseUrlString.isNotBlank() && previewNormalizedUrl == null ->
                                    "地址格式暂无法解析，请检查域名、端口或协议前缀。"
                                previewNormalizedUrl != null && PathUtils.isCleartextPublicUrl(previewNormalizedUrl) ->
                                    "警告：公网明文 HTTP（$previewNormalizedUrl）会暴露凭据与令牌，且 Android 网络安全策略默认拦截公网明文流量，强烈建议改用 HTTPS。"
                                baseUrlString.isNotBlank() && !baseUrlString.trim().contains("://") && previewNormalizedUrl != null ->
                                    "将自动补全为：$previewNormalizedUrl"
                                else ->
                                    "支持 HTTP / HTTPS 与反向代理子路径（如 https://example.com/openlist）；公网地址默认使用 HTTPS。"
                            }

                            IosGroupedSection(
                                title = "服务器",
                                footer = urlFooter,
                                backdrop = meshBackdrop,
                                useBackdrop = true,
                            ) {
                                IosFormInputRow(
                                    value = baseUrlString,
                                    onValueChange = {
                                        baseUrlString = it
                                        errorMessage = null
                                        needsTwoFactor = false
                                        pendingCleartextConfirmUrl = null
                                    },
                                    placeholder = "例如 https://pan.example.com 或 192.168.1.10:5244",
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        capitalization = KeyboardCapitalization.None,
                                        autoCorrectEnabled = false,
                                        imeAction = ImeAction.Next,
                                    ),
                                    keyboardActions = moveFocusNext,
                                    trailing = if (previewNormalizedUrl != null && !baseUrlString.trim().contains("://")) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Link,
                                                contentDescription = null,
                                                tint = colors.accent.copy(alpha = 0.78f),
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                )
                                IosHairlineDivider(startIndent = 16.dp)
                                IosFormInputRow(
                                    value = name,
                                    onValueChange = { name = it },
                                    placeholder = "显示名称（可选，自动获取站点标题）",
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                    keyboardActions = moveFocusNext,
                                )
                                IosHairlineDivider(startIndent = 16.dp)
                                IosFormInputRow(
                                    value = rootPath,
                                    onValueChange = { rootPath = it },
                                    placeholder = "起始目录（默认 /）",
                                    keyboardOptions = KeyboardOptions(
                                        capitalization = KeyboardCapitalization.None,
                                        autoCorrectEnabled = false,
                                        imeAction = if (authMode == AuthMode.GUEST) ImeAction.Done else ImeAction.Next,
                                    ),
                                    keyboardActions = if (authMode == AuthMode.GUEST) submitKeyboardActions else moveFocusNext,
                                )
                            }

                            val authModes = remember { listOf(AuthMode.GUEST, AuthMode.PASSWORD, AuthMode.TOKEN) }
                            val authLabels = remember { listOf("游客", "账号密码", "Token") }

                            IosGroupedSection(
                                title = "认证",
                                backdrop = meshBackdrop,
                                useBackdrop = true,
                            ) {
                                Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                    IosSegmentedControl(
                                        items = authLabels,
                                        selectedIndex = authModes.indexOf(authMode).coerceAtLeast(0),
                                        onSelect = { idx ->
                                            authMode = authModes[idx]
                                            errorMessage = null
                                            needsTwoFactor = false
                                        },
                                        backdrop = meshBackdrop,
                                    )
                                }

                                IosHairlineDivider(startIndent = 16.dp)

                                when (authMode) {
                                    AuthMode.GUEST -> {
                                        Text(
                                            text = "不携带 Authorization 头，仅当服务端未禁用访客账号时可用。",
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                            color = colors.secondaryLabel,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                        )
                                    }

                                    AuthMode.PASSWORD -> {
                                        IosFormInputRow(
                                            value = username,
                                            onValueChange = {
                                                username = it
                                                errorMessage = null
                                                needsTwoFactor = false
                                            },
                                            placeholder = "用户名",
                                            keyboardOptions = KeyboardOptions(
                                                capitalization = KeyboardCapitalization.None,
                                                autoCorrectEnabled = false,
                                                imeAction = ImeAction.Next,
                                            ),
                                            keyboardActions = moveFocusNext,
                                        )
                                        IosHairlineDivider(startIndent = 16.dp)
                                        IosFormInputRow(
                                            value = password,
                                            onValueChange = {
                                                password = it
                                                errorMessage = null
                                            },
                                            placeholder = "密码",
                                            isSecret = !passwordVisible,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Password,
                                                capitalization = KeyboardCapitalization.None,
                                                autoCorrectEnabled = false,
                                                imeAction = if (needsTwoFactor) ImeAction.Next else ImeAction.Done,
                                            ),
                                            keyboardActions = if (needsTwoFactor) moveFocusNext else submitKeyboardActions,
                                            trailing = {
                                                IconButton(
                                                    onClick = { passwordVisible = !passwordVisible },
                                                    modifier = Modifier.size(32.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = if (passwordVisible) {
                                                            Icons.Rounded.VisibilityOff
                                                        } else {
                                                            Icons.Rounded.Visibility
                                                        },
                                                        contentDescription = "切换密码可见",
                                                        tint = colors.secondaryLabel,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                }
                                            },
                                        )
                                        if (needsTwoFactor) {
                                            IosHairlineDivider(startIndent = 16.dp)
                                            IosFormInputRow(
                                                value = otpCode,
                                                onValueChange = {
                                                    otpCode = it
                                                    errorMessage = null
                                                },
                                                placeholder = "二步验证码 (6 位 OTP)",
                                                keyboardOptions = KeyboardOptions(
                                                    keyboardType = KeyboardType.Number,
                                                    imeAction = ImeAction.Done,
                                                ),
                                                keyboardActions = submitKeyboardActions,
                                            )
                                        }
                                    }

                                    AuthMode.TOKEN -> {
                                        IosFormInputRow(
                                            value = token,
                                            onValueChange = {
                                                token = it
                                                errorMessage = null
                                            },
                                            placeholder = "OpenList Token（直接填入令牌，无需前缀）",
                                            isSecret = !tokenVisible,
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Password,
                                                capitalization = KeyboardCapitalization.None,
                                                autoCorrectEnabled = false,
                                                imeAction = ImeAction.Done,
                                            ),
                                            keyboardActions = submitKeyboardActions,
                                            trailing = {
                                                IconButton(
                                                    onClick = { tokenVisible = !tokenVisible },
                                                    modifier = Modifier.size(32.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = if (tokenVisible) {
                                                            Icons.Rounded.VisibilityOff
                                                        } else {
                                                            Icons.Rounded.Visibility
                                                        },
                                                        contentDescription = "切换令牌可见",
                                                        tint = colors.secondaryLabel,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                }
                                            },
                                        )
                                        IosHairlineDivider(startIndent = 16.dp)
                                        Text(
                                            text = "可在 OpenList 后台「设置 → 其他 → 令牌」获取，或使用任意有效 JWT。",
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                            color = colors.secondaryLabel,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                        )
                                    }
                                }
                            }

                            errorMessage?.let { msg ->
                                GlassCard(
                                    cornerRadius = 16.dp,
                                    tint = colors.danger,
                                    backdrop = meshBackdrop,
                                    useBackdrop = true,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Warning,
                                            contentDescription = null,
                                            tint = colors.danger,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = msg,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontSize = 13.sp,
                                                lineHeight = 18.sp,
                                            ),
                                            color = colors.danger,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }

                            statusMessage?.let { msg ->
                                GlassCard(
                                    cornerRadius = 16.dp,
                                    tint = colors.success,
                                    backdrop = meshBackdrop,
                                    useBackdrop = true,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = null,
                                            tint = colors.success,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = msg,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                            color = colors.success,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }

                            GlassButton(
                                onClick = { testAndSave() },
                                prominent = true,
                                enabled = !isTesting && baseUrlString.trim().isNotEmpty(),
                                isLoading = isTesting,
                                backdrop = meshBackdrop,
                                chromaticAberration = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp),
                            ) {
                                if (isTesting) {
                                    Text(
                                        text = "正在连接...",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color.White,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.VerifiedUser,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = if (editingServer == null) "测试连接并保存" else "验证并更新",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color.White,
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(24.dp))
                        }
                    }
                }
            }
        },
    )

    pendingCleartextConfirmUrl?.let { cleartextUrl ->
        AlertDialog(
            onDismissRequest = { pendingCleartextConfirmUrl = null },
            containerColor = if (colors.isDark) Color(0xFF1C1C22) else Color(0xFFF9FAFE),
            title = {
                Text(
                    text = "公网明文 HTTP 安全警告",
                    color = colors.warning,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "您正在通过未加密的明文 HTTP 连接公网地址：\n$cleartextUrl\n\n" +
                        "用户名、密码与访问令牌将以明文在网络中传输，存在窃听与中间人篡改风险。" +
                        "此外，Android 应用网络安全策略（network_security_config）默认禁止公网明文 HTTP 流量，连接可能直接被系统拦截。强烈建议改用 https://。",
                    color = colors.secondaryLabel,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCleartextConfirmUrl = null
                        testAndSave(allowCleartextPublic = true)
                    },
                ) {
                    Text(
                        text = "了解风险并继续",
                        color = colors.danger,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingCleartextConfirmUrl = null },
                ) {
                    Text(
                        text = "取消并修改为 HTTPS",
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
        )
    }
}

@Composable
private fun IosFormInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    isSecret: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                    color = colors.tertiaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    color = colors.label,
                ),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                visualTransformation = if (isSecret) {
                    PasswordVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}
