package com.openlist.android.ui.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassButton
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.SpecularCard
import com.openlist.android.ui.theme.rememberGlassRimBrush
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun DirectoryPickerDialog(
    container: AppContainer,
    server: ServerConfig,
    initialPath: String,
    title: String = "选择目标目录",
    excludedPaths: Set<String> = emptySet(),
    sourceCryptRemoteId: String? = null,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val isTabletModal = layoutInfo.isTabletOrWide
    val scope = rememberCoroutineScope()
    val normalizedInitial = remember(initialPath) { PathUtils.normalizePath(initialPath) }
    val normalizedRoot = remember(server.rootPath) { PathUtils.normalizePath(server.rootPath) }
    val normalizedExcluded = remember(excludedPaths) {
        excludedPaths.map { PathUtils.normalizePath(it) }.toSet()
    }
    val cryptProfiles by container.appState.cryptProfiles.collectAsState()

    var currentPath by remember(normalizedInitial) { mutableStateOf(normalizedInitial) }
    var subdirs by remember { mutableStateOf<List<String>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var passwordPromptPath by remember { mutableStateOf<String?>(null) }
    var passwordInput by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var isVerifyingPassword by remember { mutableStateOf(false) }

    val canGoUp = currentPath != normalizedRoot && currentPath != "/"
    val currentCryptRemoteId = remember(cryptProfiles, server.id, currentPath) {
        findMatchingCryptRemoteProfile(cryptProfiles, server.id, currentPath)?.id
    }
    val crossesCryptBoundary = sourceCryptRemoteId != currentCryptRemoteId
    val isSameDirectory = currentPath == normalizedInitial

    fun isExcluded(candidatePath: String): Boolean {
        val norm = PathUtils.normalizePath(candidatePath)
        return normalizedExcluded.any { excluded ->
            norm == excluded || (if (excluded == "/") true else norm.startsWith("$excluded/"))
        }
    }

    val isExcludedDestination = isExcluded(currentPath)
    val canMoveHere = !isLoading &&
        errorMessage == null &&
        !isSameDirectory &&
        !isExcludedDestination &&
        !crossesCryptBoundary

    val isBlockingReason = crossesCryptBoundary || isExcludedDestination
    val destinationHint: String? = when {
        crossesCryptBoundary -> "禁止跨越加密远端与明文/其他加密边界移动，请在同一加密远端或通过 Crypt 挂载点操作。"
        isExcludedDestination -> "不能将文件夹移动到自身或其子目录中。"
        isSameDirectory -> "当前已在源目录，请选择其他目标目录。"
        else -> null
    }

    val breadcrumbs = remember(currentPath) {
        val norm = PathUtils.normalizePath(currentPath)
        val result = mutableListOf("/" to "/")
        if (norm != "/") {
            var acc = ""
            for (part in norm.removePrefix("/").split('/').filter { it.isNotEmpty() }) {
                acc = "$acc/$part"
                result.add(part to acc)
            }
        }
        result
    }

    LaunchedEffect(server.id, currentPath, reloadNonce) {
        isLoading = true
        errorMessage = null
        subdirs = emptyList()
        suspend fun fetchDirs(): List<String> {
            val api = container.appState.api(server)
            val pwd = container.appState.folderPassword(server.id, currentPath)
            return api.listDirs(path = currentPath, password = pwd)
        }
        try {
            subdirs = try {
                fetchDirs()
            } catch (e: OpenListApiError.Unauthorized) {
                if (container.appState.reauthenticateIfNeeded(server)) {
                    fetchDirs()
                } else {
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OpenListApiError.PasswordRequired) {
            passwordInput = container.appState.folderPassword(server.id, currentPath)
            passwordError = null
            passwordPromptPath = currentPath
            errorMessage = "该目录需要访问密码"
            subdirs = emptyList()
        } catch (e: OpenListApiError.HttpStatus) {
            val msg = e.message.orEmpty()
            if (e.statusCode == 403 && (msg.contains("password", ignoreCase = true) || msg.contains("密码"))) {
                passwordInput = container.appState.folderPassword(server.id, currentPath)
                passwordError = null
                passwordPromptPath = currentPath
                errorMessage = "该目录需要访问密码"
            } else {
                errorMessage = msg.takeIf { it.isNotBlank() } ?: "无法加载子目录 (HTTP ${e.statusCode})"
            }
            subdirs = emptyList()
        } catch (e: OpenListApiError.ServerError) {
            val msg = e.message.orEmpty()
            if (e.code == 403 && (msg.contains("password", ignoreCase = true) || msg.contains("密码"))) {
                passwordInput = container.appState.folderPassword(server.id, currentPath)
                passwordError = null
                passwordPromptPath = currentPath
                errorMessage = "该目录需要访问密码"
            } else {
                errorMessage = msg.takeIf { it.isNotBlank() } ?: "无法加载子目录 (${e.code})"
            }
            subdirs = emptyList()
        } catch (e: Exception) {
            errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "无法加载子目录"
            subdirs = emptyList()
        } finally {
            isLoading = false
        }
    }

    val density = LocalDensity.current
    var headerHeightDp by remember { mutableStateOf(118.dp) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler {
            if (passwordPromptPath != null) {
                if (!isVerifyingPassword) {
                    passwordPromptPath = null
                }
            } else if (canGoUp) {
                currentPath = PathUtils.parentPath(currentPath)
            } else {
                onDismiss()
            }
        }

        val rimBrush = rememberGlassRimBrush(colors)
        val modalShape = RoundedCornerShape(24.dp)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (isTabletModal) {
                        Modifier
                            .background(Color.Black.copy(alpha = if (colors.isDark) 0.48f else 0.24f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onDismiss,
                            )
                            .padding(24.dp)
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            LiquidGlassBackdropHost(
                modifier = if (isTabletModal) {
                    Modifier
                        .widthIn(max = 560.dp)
                        .heightIn(max = 720.dp)
                        .fillMaxWidth()
                        .shadow(
                            elevation = 18.dp,
                            shape = modalShape,
                            clip = false,
                            ambientColor = colors.glassShadow,
                            spotColor = colors.glassShadow,
                        )
                        .clip(modalShape)
                        .border(width = 0.75.dp, brush = rimBrush, shape = modalShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                } else {
                    Modifier.fillMaxSize()
                },
                content = {
                    AmbientGlassBackground()

                    val navBottom = if (isTabletModal) {
                        0.dp
                    } else {
                        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 560.dp)
                                .fillMaxWidth()
                                .padding(
                                    start = if (isTabletModal) 20.dp else 16.dp,
                                    end = if (isTabletModal) 20.dp else 16.dp,
                                    top = headerHeightDp + 12.dp,
                                    bottom = navBottom + 24.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            // Current Path Specular Section
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "当前路径",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = colors.secondaryLabel,
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                )
                                SpecularCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 20.dp,
                                ) {
                                    Text(
                                        text = currentPath,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                        ),
                                        color = colors.secondaryLabel,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    )

                                    if (canGoUp) {
                                        IosHairlineDivider(startIndent = 16.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    currentPath = PathUtils.parentPath(currentPath)
                                                }
                                                .padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                                contentDescription = null,
                                                tint = colors.accent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "返回上一级",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                color = colors.accent,
                                            )
                                        }
                                    }
                                }
                                if (!destinationHint.isNullOrBlank()) {
                                    Text(
                                        text = destinationHint,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp,
                                        ),
                                        color = if (isBlockingReason) colors.danger else colors.secondaryLabel,
                                        modifier = Modifier.padding(horizontal = 14.dp),
                                    )
                                }
                            }

                            // Subdirectories Specular Section
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "子目录",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = colors.secondaryLabel,
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                )
                                SpecularCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 20.dp,
                                ) {
                                    when {
                                        isLoading -> {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 26.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(24.dp),
                                                    strokeWidth = 2.5.dp,
                                                    color = colors.accent,
                                                )
                                            }
                                        }

                                        errorMessage != null -> {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(16.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = errorMessage.orEmpty(),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.danger,
                                                )
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    TextButton(onClick = { reloadNonce += 1 }) {
                                                        Text("重试", color = colors.accent)
                                                    }
                                                    if (errorMessage?.contains("密码") == true) {
                                                        TextButton(
                                                            onClick = {
                                                                passwordInput = container.appState.folderPassword(server.id, currentPath)
                                                                passwordError = null
                                                                passwordPromptPath = currentPath
                                                            },
                                                        ) {
                                                            Text("输入密码", color = colors.accent)
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        subdirs.isEmpty() -> {
                                            Text(
                                                text = "此目录下没有子文件夹",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.secondaryLabel,
                                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                            )
                                        }

                                        else -> {
                                            subdirs.forEachIndexed { idx, dirName ->
                                                val childPath = PathUtils.join(currentPath, dirName)
                                                val blocked = isExcluded(childPath)
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable(enabled = !blocked) {
                                                            currentPath = childPath
                                                        }
                                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    val iconShape = RoundedCornerShape(10.dp)
                                                    val iconTint = if (blocked) colors.tertiaryLabel else colors.accent
                                                    val badgeBrush = if (blocked) {
                                                        Brush.linearGradient(
                                                            listOf(
                                                                colors.tertiaryLabel.copy(alpha = if (colors.isDark) 0.20f else 0.12f),
                                                                colors.tertiaryLabel.copy(alpha = if (colors.isDark) 0.12f else 0.07f),
                                                            ),
                                                        )
                                                    } else {
                                                        Brush.linearGradient(
                                                            listOf(
                                                                Color(0xFF3894FF).copy(alpha = if (colors.isDark) 0.24f else 0.16f),
                                                                Color(0xFF1FC2D9).copy(alpha = if (colors.isDark) 0.14f else 0.10f),
                                                            ),
                                                        )
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .size(36.dp)
                                                            .clip(iconShape)
                                                            .background(badgeBrush),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Folder,
                                                            contentDescription = null,
                                                            tint = iconTint,
                                                            modifier = Modifier.size(20.dp),
                                                        )
                                                    }
                                                    Spacer(modifier = Modifier.width(12.dp))
                                                    Text(
                                                        text = dirName,
                                                        style = MaterialTheme.typography.bodyLarge.copy(
                                                            fontSize = 15.sp,
                                                            fontWeight = FontWeight.Medium,
                                                        ),
                                                        color = if (blocked) colors.tertiaryLabel else colors.label,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    if (blocked) {
                                                        Text(
                                                            text = "待移动项",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = colors.secondaryLabel,
                                                        )
                                                    } else {
                                                        Icon(
                                                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                                            contentDescription = null,
                                                            tint = colors.tertiaryLabel,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                }
                                                if (idx < subdirs.lastIndex) {
                                                    IosHairlineDivider(startIndent = 64.dp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))
                        }
                    }
                },
                overlay = {
                    // Floating Liquid Glass top bar + breadcrumb capsules
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .onSizeChanged { size ->
                                headerHeightDp = with(density) { size.height.toDp() }
                            },
                    ) {
                        if (isTabletModal) {
                            // Compact frameless iPadOS modal header without redundant statusBarsPadding
                            val topScrim = Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.00f to colors.groupedBackground.copy(alpha = if (colors.isDark) 0.84f else 0.78f),
                                    0.75f to colors.groupedBackground.copy(alpha = 0.42f),
                                    1.00f to Color.Transparent,
                                ),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(topScrim)
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                GlassPill(
                                    onClick = onDismiss,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = "取消",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = colors.accent,
                                    )
                                }
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                GlassPill(
                                    tint = if (canMoveHere) colors.accent else null,
                                    chromaticAberration = canMoveHere,
                                    onClick = if (canMoveHere) {
                                        {
                                            onSelect(currentPath)
                                            onDismiss()
                                        }
                                    } else {
                                        null
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = "移动到此处",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = if (canMoveHere) colors.accent else colors.tertiaryLabel,
                                    )
                                }
                            }
                        } else {
                            GlassTopBar(
                                title = title,
                                centerTitle = true,
                                leading = {
                                    GlassPill(
                                        onClick = onDismiss,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = "取消",
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            color = colors.accent,
                                        )
                                    }
                                },
                                trailing = {
                                    GlassPill(
                                        tint = if (canMoveHere) colors.accent else null,
                                        chromaticAberration = canMoveHere,
                                        onClick = if (canMoveHere) {
                                            {
                                                onSelect(currentPath)
                                                onDismiss()
                                            }
                                        } else {
                                            null
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = "移动到此处",
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = if (canMoveHere) colors.accent else colors.tertiaryLabel,
                                        )
                                    }
                                },
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = if (isTabletModal) 20.dp else 16.dp,
                                    vertical = 6.dp,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                modifier = Modifier
                                    .widthIn(max = 560.dp)
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                breadcrumbs.forEachIndexed { idx, (label, crumbPath) ->
                                    val isCurrent = idx == breadcrumbs.lastIndex
                                    val isAboveRoot = normalizedRoot != "/" &&
                                        crumbPath != normalizedRoot &&
                                        !crumbPath.startsWith("$normalizedRoot/")
                                    GlassPill(
                                        tint = if (isCurrent) colors.accent else null,
                                        chromaticAberration = isCurrent,
                                        onClick = if (!isCurrent && !isAboveRoot) {
                                            { currentPath = crumbPath }
                                        } else {
                                            null
                                        },
                                        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                            ),
                                            color = when {
                                                isCurrent -> colors.accent
                                                isAboveRoot -> colors.tertiaryLabel
                                                else -> colors.label
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (idx < breadcrumbs.lastIndex) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = colors.tertiaryLabel,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                // In-overlay Liquid Glass password prompt modal (live GPU refraction over picker list)
                passwordPromptPath?.let { targetPath ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = if (colors.isDark) 0.50f else 0.28f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                if (!isVerifyingPassword) passwordPromptPath = null
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        GlassCard(
                            modifier = Modifier
                                .padding(horizontal = 24.dp)
                                .widthIn(max = 420.dp)
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                ),
                            cornerRadius = 24.dp,
                            useBackdrop = true,
                            elevated = true,
                            chromaticAberration = true,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 22.dp, vertical = 20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    GlassCircle(
                                        size = 38.dp,
                                        tint = colors.accent,
                                        chromaticAberration = false,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Lock,
                                            contentDescription = null,
                                            tint = colors.accent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "输入目录密码",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.label,
                                        )
                                        Text(
                                            text = targetPath,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                            ),
                                            color = colors.secondaryLabel,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = passwordInput,
                                    onValueChange = {
                                        passwordInput = it
                                        passwordError = null
                                    },
                                    label = { Text("访问密码") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !isVerifyingPassword,
                                )

                                passwordError?.let { err ->
                                    Text(
                                        text = err,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.danger,
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    GlassButton(
                                        onClick = { passwordPromptPath = null },
                                        enabled = !isVerifyingPassword,
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                    ) {
                                        Text(
                                            text = "取消",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.secondaryLabel,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    GlassButton(
                                        prominent = true,
                                        enabled = !isVerifyingPassword,
                                        isLoading = isVerifyingPassword,
                                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                        onClick = {
                                            scope.launch {
                                                isVerifyingPassword = true
                                                passwordError = null
                                                try {
                                                    val api = container.appState.api(server)
                                                    api.listDirs(path = targetPath, password = passwordInput)
                                                    container.appState.setFolderPassword(server.id, targetPath, passwordInput)
                                                    passwordPromptPath = null
                                                    reloadNonce += 1
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    passwordError = e.message?.takeIf { it.isNotBlank() } ?: "密码验证失败"
                                                } finally {
                                                    isVerifyingPassword = false
                                                }
                                            }
                                        },
                                    ) {
                                        Text(
                                            text = if (isVerifyingPassword) "验证中…" else "确认",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color.White,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                },
            )
        }
    }
}
