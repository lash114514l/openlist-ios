package com.openlist.android.ui.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.PathUtils
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.IosGroupedSection
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.LocalOpenListColors

@OptIn(ExperimentalMaterial3Api::class)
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

    val destinationHint: String? = when {
        crossesCryptBoundary -> "禁止跨越加密远端与明文/其他加密边界移动，请在同一加密远端或通过 Crypt 挂载点操作。"
        isExcludedDestination -> "不能将文件夹移动到自身或其子目录中。"
        isSameDirectory -> "当前已在源目录，请选择其他目标目录。"
        else -> null
    }

    LaunchedEffect(server.id, currentPath, reloadNonce) {
        isLoading = true
        errorMessage = null
        try {
            val api = container.appState.api(server)
            val pwd = container.appState.folderPassword(server.id, currentPath)
            subdirs = api.listDirs(path = currentPath, password = pwd)
        } catch (e: Exception) {
            errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "无法加载子目录"
            subdirs = emptyList()
        } finally {
            isLoading = false
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AmbientGlassBackground()

            Scaffold(
                containerColor = Color.Transparent,
                topBar = {
                    CenterAlignedTopAppBar(
                        title = {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.label,
                            )
                        },
                        navigationIcon = {
                            TextButton(onClick = onDismiss) {
                                Text("取消", color = colors.accent, fontSize = 16.sp)
                            }
                        },
                        actions = {
                            TextButton(
                                onClick = {
                                    onSelect(currentPath)
                                    onDismiss()
                                },
                                enabled = canMoveHere,
                            ) {
                                Text(
                                    text = "移动到此处",
                                    color = if (canMoveHere) colors.accent else colors.tertiaryLabel,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                )
                            }
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                            containerColor = Color.Transparent,
                            scrolledContainerColor = colors.glassSurface,
                        ),
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    IosGroupedSection(
                        title = "当前路径",
                        footer = destinationHint,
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

                        if (currentPath != normalizedRoot && currentPath != "/") {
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

                    IosGroupedSection(title = "子目录") {
                        when {
                            isLoading -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 24.dp),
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
                                    TextButton(onClick = { reloadNonce += 1 }) {
                                        Text("重试", color = colors.accent)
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
                                        Icon(
                                            imageVector = Icons.Rounded.Folder,
                                            contentDescription = null,
                                            tint = if (blocked) colors.tertiaryLabel else colors.accent,
                                            modifier = Modifier.size(22.dp),
                                        )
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
                                        }
                                    }
                                    if (idx < subdirs.lastIndex) {
                                        IosHairlineDivider(startIndent = 50.dp)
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
}
