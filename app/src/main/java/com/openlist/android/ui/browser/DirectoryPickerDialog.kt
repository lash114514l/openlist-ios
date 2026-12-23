package com.openlist.android.ui.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.LocalOpenListColors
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

    val rimBrush = Brush.linearGradient(
        colors = listOf(colors.glassBorder, colors.glassBorderTrailing),
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler {
            if (passwordPromptPath != null) {
                passwordPromptPath = null
            } else if (canGoUp) {
                currentPath = PathUtils.parentPath(currentPath)
            } else {
                onDismiss()
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            AmbientGlassBackground()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Frosted Liquid Glass floating header bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.glassCapsuleSurface)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .widthIn(max = 680.dp)
                            .fillMaxWidth()
                            .align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.glassSurface)
                                .border(0.6.dp, rimBrush, CircleShape)
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = 14.dp, vertical = 7.dp),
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
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = colors.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )

                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (canMoveHere) {
                                        colors.accent.copy(alpha = if (colors.isDark) 0.28f else 0.16f)
                                    } else {
                                        colors.glassSurface.copy(alpha = 0.6f)
                                    },
                                )
                                .border(
                                    width = 0.7.dp,
                                    color = if (canMoveHere) colors.accent.copy(alpha = 0.5f) else colors.glassBorderTrailing,
                                    shape = CircleShape,
                                )
                                .clickable(enabled = canMoveHere) {
                                    onSelect(currentPath)
                                    onDismiss()
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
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
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.separator)

                Column(
                    modifier = Modifier
                        .widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Breadcrumb glass strip for quick parent jumps
                    Row(
                        modifier = Modifier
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
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (isCurrent) {
                                            colors.accent.copy(alpha = if (colors.isDark) 0.24f else 0.14f)
                                        } else {
                                            colors.glassSurface
                                        },
                                    )
                                    .border(0.6.dp, rimBrush, CircleShape)
                                    .clickable(enabled = !isCurrent && !isAboveRoot) {
                                        currentPath = crumbPath
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (isCurrent) colors.accent else colors.label,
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

                    // Current Path Glass Section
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
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 18.dp,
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

                    // Subdirectories Glass Section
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
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 18.dp,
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
                                                .padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(
                                                        (if (blocked) colors.tertiaryLabel else colors.accent)
                                                            .copy(alpha = 0.14f),
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Folder,
                                                    contentDescription = null,
                                                    tint = if (blocked) colors.tertiaryLabel else colors.accent,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Text(
                                                text = dirName,
                                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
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
                                            IosHairlineDivider(startIndent = 58.dp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }

    // Verified password prompt for password-protected folders inside picker
    passwordPromptPath?.let { targetPath ->
        AlertDialog(
            onDismissRequest = {
                if (!isVerifyingPassword) passwordPromptPath = null
            },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = colors.accent,
                )
            },
            title = { Text("输入目录密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = targetPath,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.secondaryLabel,
                    )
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
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isVerifyingPassword,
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
                    Text(if (isVerifyingPassword) "验证中…" else "确认", color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isVerifyingPassword,
                    onClick = { passwordPromptPath = null },
                ) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }
}
