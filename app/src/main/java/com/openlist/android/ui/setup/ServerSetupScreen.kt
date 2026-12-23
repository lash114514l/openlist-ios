package com.openlist.android.ui.setup

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
import com.openlist.android.ui.theme.IosGroupedSection
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.ReadableContentContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSetupScreen(
    container: AppContainer,
    editingServer: ServerConfig?,
    isInitialSetup: Boolean,
    onDone: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val appState = container.appState
    val scope = rememberCoroutineScope()

    var name by remember(editingServer?.id) { mutableStateOf("") }
    var baseUrlString by remember(editingServer?.id) { mutableStateOf("") }
    var authMode by remember(editingServer?.id) { mutableStateOf(AuthMode.PASSWORD) }
    var username by remember(editingServer?.id) { mutableStateOf("admin") }
    var password by remember(editingServer?.id) { mutableStateOf("") }
    var otpCode by remember(editingServer?.id) { mutableStateOf("") }
    var token by remember(editingServer?.id) { mutableStateOf("") }
    var rootPath by remember(editingServer?.id) { mutableStateOf("/") }

    var passwordVisible by remember { mutableStateOf(false) }
    var tokenVisible by remember { mutableStateOf(false) }
    var needsTwoFactor by remember(editingServer?.id) { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var saveJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(editingServer?.id) {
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

    DisposableEffect(Unit) {
        onDispose {
            saveJob?.cancel()
            saveJob = null
        }
    }

    fun testAndSave() {
        errorMessage = null
        statusMessage = null

        val normalizedBase = PathUtils.normalizeServerBaseUrl(baseUrlString)
        if (normalizedBase == null) {
            errorMessage = "服务器地址格式无效。"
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

        val normalizedRoot = PathUtils.normalizePath(rootPath)
        isTesting = true
        saveJob?.cancel()

        saveJob = scope.launch {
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
                isTesting = false
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackground()

        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = if (editingServer == null) "添加服务器" else "编辑服务器",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.label,
                        )
                    },
                    navigationIcon = {
                        if (!isInitialSetup) {
                            TextButton(
                                onClick = {
                                    saveJob?.cancel()
                                    saveJob = null
                                    onDone()
                                },
                            ) {
                                Text("取消", color = colors.accent, fontSize = 16.sp)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = colors.glassSurface,
                    ),
                )
            },
        ) { innerPadding ->
            val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp
            val verticalPad = if (layoutInfo.isTabletOrWide) 24.dp else 12.dp
            val readableMaxWidth = if (layoutInfo.isTabletOrWide) 580.dp else Dp.Unspecified

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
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
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        val iconShape = RoundedCornerShape(16.dp)
                        Image(
                            painter = painterResource(id = R.drawable.brand_icon),
                            contentDescription = "OpenList",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(62.dp)
                                .shadow(
                                    elevation = 10.dp,
                                    shape = iconShape,
                                    ambientColor = colors.teal.copy(alpha = 0.28f),
                                    spotColor = colors.teal.copy(alpha = 0.28f),
                                )
                                .clip(iconShape)
                                .border(
                                    width = 0.75.dp,
                                    brush = Brush.linearGradient(
                                        listOf(
                                            Color.White.copy(alpha = 0.35f),
                                            Color.White.copy(alpha = 0.08f),
                                        ),
                                    ),
                                    shape = iconShape,
                                ),
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(
                                text = "连接 OpenList",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = colors.label,
                            )
                            Text(
                                text = "液态玻璃界面 · 视频封面预览 · 图片画廊",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = colors.secondaryLabel,
                            )
                        }
                    }
                }

                IosGroupedSection(
                    title = "服务器",
                    footer = "支持 HTTP / HTTPS 与反向代理子路径（如 https://example.com/openlist）。",
                ) {
                    IosFormInputRow(
                        value = baseUrlString,
                        onValueChange = { baseUrlString = it },
                        placeholder = "例如 https://pan.example.com 或 192.168.1.10:5244",
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Next,
                        ),
                    )
                    IosHairlineDivider(startIndent = 16.dp)
                    IosFormInputRow(
                        value = name,
                        onValueChange = { name = it },
                        placeholder = "显示名称（可选，自动获取站点标题）",
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    )
                    IosHairlineDivider(startIndent = 16.dp)
                    IosFormInputRow(
                        value = rootPath,
                        onValueChange = { rootPath = it },
                        placeholder = "起始目录（默认 /）",
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Next,
                        ),
                    )
                }

                val authModes = remember { listOf(AuthMode.GUEST, AuthMode.PASSWORD, AuthMode.TOKEN) }
                val authLabels = remember { listOf("游客", "账号密码", "Token") }

                IosGroupedSection(title = "认证") {
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        IosSegmentedControl(
                            items = authLabels,
                            selectedIndex = authModes.indexOf(authMode).coerceAtLeast(0),
                            onSelect = { idx ->
                                authMode = authModes[idx]
                                errorMessage = null
                                needsTwoFactor = false
                            },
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
                                onValueChange = { username = it },
                                placeholder = "用户名",
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Next,
                                ),
                            )
                            IosHairlineDivider(startIndent = 16.dp)
                            IosFormInputRow(
                                value = password,
                                onValueChange = { password = it },
                                placeholder = "密码",
                                isSecret = !passwordVisible,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    imeAction = if (needsTwoFactor) ImeAction.Next else ImeAction.Done,
                                ),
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
                                    onValueChange = { otpCode = it },
                                    placeholder = "二步验证码 (6 位 OTP)",
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Number,
                                        imeAction = ImeAction.Done,
                                    ),
                                )
                            }
                        }

                        AuthMode.TOKEN -> {
                            IosFormInputRow(
                                value = token,
                                onValueChange = { token = it },
                                placeholder = "OpenList Token（直接填入令牌，无需前缀）",
                                isSecret = !tokenVisible,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Done,
                                ),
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
                    IosGroupedSection {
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
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = colors.danger,
                            )
                        }
                    }
                }

                statusMessage?.let { msg ->
                    IosGroupedSection {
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
                            )
                        }
                    }
                }

                Button(
                    onClick = { testAndSave() },
                    enabled = !isTesting && baseUrlString.trim().isNotEmpty(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = Color.White,
                        disabledContainerColor = colors.accent.copy(alpha = 0.42f),
                        disabledContentColor = Color.White.copy(alpha = 0.72f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "正在连接...",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (editingServer == null) "测试连接并保存" else "验证并更新",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun IosFormInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    isSecret: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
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
