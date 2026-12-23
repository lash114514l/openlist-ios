package com.openlist.android.ui.settings

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.CryptProfile
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApi
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.GlassPill
import com.openlist.android.ui.theme.GlassSectionHeader
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosGroupedSection
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSegmentedControl
import com.openlist.android.ui.theme.IosSettingsRow
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalPadSidebarState
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.PadFloatingToolbar
import com.openlist.android.ui.theme.PadSidebarToggleButton
import com.openlist.android.ui.theme.ReadableContentContainer
import com.openlist.android.ui.theme.SpecularCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.Locale
import java.util.UUID

private data class CryptEditorState(
    val server: ServerConfig,
    val editing: CryptProfile?,
)

@Composable
fun CryptSettingsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    showBackButton: Boolean = true,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val servers by container.appState.servers.collectAsState()
    val activeServer by container.appState.activeServer.collectAsState()
    val settings by container.appState.settings.collectAsState()
    val cryptProfiles by container.appState.cryptProfiles.collectAsState()
    val currentAudioTrack by container.audioPlayerManager.currentTrack.collectAsState()

    var isImporting by remember { mutableStateOf(false) }
    var testingProfileId by remember { mutableStateOf<String?>(null) }
    var alertMessage by remember { mutableStateOf<String?>(null) }
    var editorState by remember { mutableStateOf<CryptEditorState?>(null) }
    var pendingDeleteProfile by remember { mutableStateOf<CryptProfile?>(null) }
    var topBarHeightPx by remember { mutableIntStateOf(0) }

    // UCDP Telemetry state
    var ephemeralBytes by remember { mutableLongStateOf(0L) }
    var ephemeralFiles by remember { mutableIntStateOf(0) }
    var pinnedBytes by remember { mutableLongStateOf(0L) }
    var pinnedFiles by remember { mutableIntStateOf(0) }
    var indexEntryCount by remember { mutableIntStateOf(0) }
    var indexDiskBytes by remember { mutableLongStateOf(0L) }

    BackHandler(enabled = editorState != null) {
        editorState = null
    }

    suspend fun refreshTelemetry() {
        val (storeStats, vaultStats) = withContext(Dispatchers.IO) {
            container.blockStore.telemetry() to container.vaultIndex.telemetry()
        }
        ephemeralBytes = storeStats.ephemeralBytes
        ephemeralFiles = storeStats.ephemeralFileCount
        pinnedBytes = storeStats.pinnedBytes
        pinnedFiles = storeStats.pinnedFileCount
        indexEntryCount = vaultStats.entryCount
        indexDiskBytes = vaultStats.diskBytes
    }

    LaunchedEffect(Unit) {
        refreshTelemetry()
    }

    suspend fun importFromActiveServer() {
        val server = activeServer
        if (server == null) {
            alertMessage = "请先连接一个管理员账号的 OpenList 服务器。"
            return
        }
        isImporting = true
        try {
            val api = container.appState.api(server)
            val storages = api.listAdminStorages()
            val crypts = storages.filter { it.driver.equals("Crypt", ignoreCase = true) && !it.disabled }
            if (crypts.isEmpty()) {
                alertMessage = "未在当前服务器发现已启用的 Crypt 加密存储。"
                return
            }

            var imported = 0
            val warnings = ArrayList<String>()

            for (storage in crypts) {
                val obj = runCatching {
                    Json.parseToJsonElement(storage.addition) as? JsonObject
                }.getOrNull() ?: continue

                val remotePath = (obj["remote_path"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (remotePath.isEmpty()) continue

                val fnEnc = ((obj["filename_encryption"] as? JsonPrimitive)?.contentOrNull ?: "standard")
                    .trim().lowercase(Locale.ROOT)
                val dirEncElem = obj["directory_name_encryption"] as? JsonPrimitive
                val dirEnc = dirEncElem?.booleanOrNull
                    ?: dirEncElem?.contentOrNull?.let { !it.equals("false", ignoreCase = true) }
                    ?: true
                val fnEncoding = ((obj["filename_encoding"] as? JsonPrimitive)?.contentOrNull ?: "base32")
                    .trim().lowercase(Locale.ROOT)
                val suffix = (obj["encrypted_suffix"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ?.ifEmpty { ".bin" } ?: ".bin"
                val rawPw = (obj["password"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val rawSalt = (obj["salt"] as? JsonPrimitive)?.contentOrNull.orEmpty()

                if (fnEnc != "standard" && fnEnc != "off") {
                    warnings.add("${storage.mountPath}：暂不支持 filename_encryption=$fnEnc（仅支持 standard / off）")
                }
                if (fnEncoding != "base32" && fnEncoding != "base64") {
                    warnings.add("${storage.mountPath}：暂不支持 filename_encoding=$fnEncoding（仅支持 base32 / base64）")
                }

                val normalizedMount = PathUtils.normalizePath(storage.mountPath)
                val normalizedRemote = PathUtils.normalizePath(remotePath)
                if (normalizedMount == normalizedRemote) {
                    warnings.add("${storage.mountPath}：挂载路径与底层密文路径相同，已跳过导入")
                    continue
                }

                val existing = container.appState.cryptProfiles.value.firstOrNull {
                    it.serverId == server.id && it.normalizedMountPath() == normalizedMount
                }
                val existingPw = existing?.let { container.appState.cryptPassword(it.id) }.orEmpty()
                val existingSalt = existing?.let { container.appState.cryptSalt(it.id) }.orEmpty()

                val pwMaskedOrMissing = rawPw.isEmpty() || isMaskedSecret(rawPw)
                val saltMaskedOrMissing = rawSalt.isEmpty() || isMaskedSecret(rawSalt)

                val passwordToSave: String? = if (pwMaskedOrMissing) {
                    if (existingPw.isNotEmpty()) {
                        null // Preserve existing local Keystore secret
                    } else {
                        warnings.add("${storage.mountPath}：服务端返回脱敏或空密码，请点击「编辑」手动填写")
                        ""
                    }
                } else {
                    rawPw
                }

                val saltToSave: String? = if (saltMaskedOrMissing) {
                    if (existingSalt.isNotEmpty()) null else ""
                } else {
                    rawSalt
                }

                val profile = CryptProfile(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    serverId = server.id,
                    mountPath = normalizedMount,
                    remotePath = normalizedRemote,
                    filenameEncryption = fnEnc,
                    directoryNameEncryption = dirEnc,
                    filenameEncoding = fnEncoding,
                    encryptedSuffix = suffix,
                    isEnabled = existing?.isEnabled ?: true,
                )
                container.appState.addOrUpdateCryptProfile(
                    profile = profile,
                    password = passwordToSave,
                    salt = saltToSave,
                )
                imported += 1
            }

            AppLogger.i("Crypt", "Imported $imported Crypt profile(s) from ${server.displayName}")
            alertMessage = if (warnings.isEmpty()) {
                "已只读导入 $imported 个加密盘配置到本机加密凭据库（未修改服务端任何参数）。"
            } else {
                "已只读导入 $imported 个加密盘配置。\n\n注意：\n" + warnings.joinToString("\n")
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            AppLogger.e("Crypt", "Import failed: ${ex.message}")
            alertMessage = "导入失败（需要管理员账号）：${ex.message ?: "未知错误"}"
        } finally {
            isImporting = false
        }
    }

    suspend fun testProfile(profile: CryptProfile) {
        val server = servers.firstOrNull { it.id == profile.serverId }
        if (server == null) {
            alertMessage = "找不到该配置关联的服务器。"
            return
        }
        val mode = profile.filenameEncryption.lowercase(Locale.ROOT)
        if (mode != "standard" && mode != "off") {
            alertMessage = "不支持的 filename_encryption 模式「${profile.filenameEncryption}」，仅支持 standard 或 off。"
            return
        }
        val enc = profile.filenameEncoding.lowercase(Locale.ROOT)
        if (mode == "standard" && enc != "base32" && enc != "base64") {
            alertMessage = "不支持的 filename_encoding 编码「${profile.filenameEncoding}」，仅支持 base32 或 base64。"
            return
        }
        if (profile.normalizedMountPath() == profile.normalizedRemotePath()) {
            alertMessage = "挂载路径与底层密文路径相同，请点击「编辑」修正后再测试。"
            return
        }
        val pw = container.appState.cryptPassword(profile.id)
        if (pw.isEmpty()) {
            alertMessage = "该配置尚未填写主密码，请先点击「编辑」补充密码。"
            return
        }
        val salt = container.appState.cryptSalt(profile.id)
        val api = container.appState.api(server)

        testingProfileId = profile.id
        val startNs = System.nanoTime()
        try {
            val samplePath = findSampleFile(
                api = api,
                container = container,
                serverId = server.id,
                dir = profile.normalizedMountPath(),
                depth = 0,
            )
            if (samplePath == null) {
                alertMessage = "在前 5 层目录中未找到可供测试的非空文件。"
                return
            }

            val directCtx = CryptDirectContext(
                server = server,
                adminToken = container.appState.tokenFor(server.id),
                profile = profile,
                password = pw,
                salt = salt,
            )
            val fileName = PathUtils.lastPathComponent(samplePath)
            val session = container.cryptProxyServer.createDirectSession(
                context = directCtx,
                virtualOrRemotePath = samplePath,
                fileName = fileName,
                allowTailPrefetch = false,
            ) ?: throw IllegalStateException("无法初始化 Rclone Crypt 解密引擎，请检查加密模式与编码配置。")

            val (headBytes, plaintextSize) = try {
                val meta = session.ensureMetadata()
                val head = session.fetchDecryptedHeadBytes(64L)
                if (head.isEmpty() && meta.plaintextSize > 0L) {
                    throw IllegalStateException("首块解密返回空数据，请检查密码、盐值或底层路径。")
                }
                head to meta.plaintextSize
            } finally {
                session.invalidate()
            }

            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            refreshTelemetry()
            alertMessage = buildString {
                appendLine("直连解密验证成功！")
                appendLine("测试文件：$fileName")
                appendLine("首块解密：${headBytes.size} B（Poly1305 校验通过）")
                appendLine("明文总大小：${Formatters.formatBytes(plaintextSize)}")
                append("耗时：$elapsedMs ms")
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            AppLogger.e("Crypt", "Test failed mount=${profile.mountPath}: ${ex.message}")
            alertMessage = "测试失败：${ex.message ?: "未知错误"}"
        } finally {
            testingProfileId = null
        }
    }

    val capOptionsMb = listOf(256, 512, 1024)
    val capLabels = listOf("256 MB", "512 MB", "1 GB")
    val selectedCapIdx = capOptionsMb.indexOf(settings.ciphertextCacheCapMb).let { if (it >= 0) it else 1 }

    val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp
    val readableMaxWidth = if (layoutInfo.isTabletOrWide) 840.dp else Dp.Unspecified
    val bottomClearance = if (!showBackButton && currentAudioTrack != null) 96.dp else 32.dp
    val topBarHeightDp = with(density) {
        if (topBarHeightPx > 0) topBarHeightPx.toDp() else 92.dp
    }

    LiquidGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        content = {
            Box(modifier = Modifier.fillMaxSize()) {
                AmbientGlassBackground()

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = horizontalPad,
                        end = horizontalPad,
                        top = topBarHeightDp + 14.dp,
                        bottom = bottomClearance,
                    ),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    // Hero Liquid Glass explanation card
                    item(key = "crypt_intro") {
                        ReadableContentContainer(maxWidth = readableMaxWidth) {
                            val introContent: @Composable () -> Unit = {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.EnhancedEncryption,
                                            contentDescription = null,
                                            tint = colors.brandAccent,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Text(
                                            text = "工作原理（本地零中转解密）",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.label,
                                        )
                                    }
                                    Text(
                                        text = "开启后，视频播放、看图、封面抽帧与离线下载将通过管理员 /api/fs/link 获取底层网盘直链，在手机本地以 Rclone Crypt（XSalsa20-Poly1305 / AES-256-EME）实时解密，几乎不消耗服务器中转流量。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.secondaryLabel,
                                    )
                                    Text(
                                        text = "• 密钥仅保存在本机 Android Keystore，绝不修改服务端任何加密盘配置。\n• 当直连底层网盘不可达时将自动回退服务端流式解密。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.tertiaryLabel,
                                    )
                                }
                            }
                            if (layoutInfo.isTabletOrWide) {
                                SpecularCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 20.dp,
                                ) {
                                    introContent()
                                }
                            } else {
                                GlassCard(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 18.dp,
                                    tint = colors.brandAccent,
                                ) {
                                    introContent()
                                }
                            }
                        }
                    }

                    // Import & Manual Config
                    item(key = "crypt_actions") {
                        ReadableContentContainer(maxWidth = readableMaxWidth) {
                            CryptSpecularSection(title = "配置管理") {
                                IosSettingsRow(
                                    icon = Icons.Rounded.CloudDownload,
                                    iconTint = colors.accent,
                                    title = "从服务端自动导入 Crypt 挂载",
                                    subtitle = activeServer?.let { "只读读取 ${it.displayName} 的加密盘参数" } ?: "请先添加并连接服务器",
                                    trailing = if (isImporting) {
                                        {
                                            CircularProgressIndicator(
                                                strokeWidth = 2.dp,
                                                color = colors.accent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    showChevron = !isImporting && activeServer != null,
                                    onClick = if (!isImporting && activeServer != null) {
                                        { scope.launch { importFromActiveServer() } }
                                    } else {
                                        null
                                    },
                                )
                                IosHairlineDivider()
                                IosSettingsRow(
                                    icon = Icons.Rounded.Add,
                                    iconTint = colors.success,
                                    title = "手动添加加密直连配置",
                                    showChevron = activeServer != null,
                                    onClick = activeServer?.let { srv ->
                                        { editorState = CryptEditorState(server = srv, editing = null) }
                                    },
                                )
                            }
                        }
                    }

                    // UCDP Unified Ciphertext Data Plane Telemetry & Controls
                    item(key = "ucdp_telemetry") {
                        ReadableContentContainer(maxWidth = readableMaxWidth) {
                            CryptSpecularSection(
                                title = "UCDP 统一密文数据面遥测与控制",
                                footer = "浏览和播放加密盘时，已验证的 64 KiB 密文块会持久化在本地稀疏块存储；触发离线下载时可直接零流量复用。文件名索引经本机 AES-256-GCM 加密为 .vidx 文件落盘，锁屏时自动清空内存明文。",
                            ) {
                                SettingsSwitchRow(
                                    icon = Icons.Rounded.Search,
                                    iconTint = colors.teal,
                                    title = "启用本地加密文件名索引",
                                    subtitle = "支持加密盘离线毫秒搜索",
                                    checked = settings.enableEncryptedVaultIndex,
                                    onCheckedChange = { enabled ->
                                        container.appState.updateSettings { it.copy(enableEncryptedVaultIndex = enabled) }
                                    },
                                )
                                IosHairlineDivider()
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = "密文块缓存上限",
                                            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                                            color = colors.label,
                                        )
                                        Text(
                                            text = capLabels[selectedCapIdx],
                                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                            color = colors.accent,
                                        )
                                    }
                                    IosSegmentedControl(
                                        items = capLabels,
                                        selectedIndex = selectedCapIdx,
                                        onSelect = { idx ->
                                            val newCap = capOptionsMb[idx]
                                            container.appState.updateSettings { it.copy(ciphertextCacheCapMb = newCap) }
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    container.blockStore.pruneIfNeeded(newCap.toLong() * 1024L * 1024L)
                                                }
                                                refreshTelemetry()
                                            }
                                        },
                                    )
                                }
                                IosHairlineDivider(startIndent = 16.dp)
                                IosSettingsRow(
                                    icon = Icons.Rounded.Memory,
                                    iconTint = colors.accent,
                                    title = "临时密文块缓存",
                                    subtitle = "$ephemeralFiles 个缓存对象",
                                    value = Formatters.formatBytes(ephemeralBytes),
                                    showChevron = false,
                                )
                                IosHairlineDivider()
                                IosSettingsRow(
                                    icon = Icons.Rounded.Storage,
                                    iconTint = colors.purple,
                                    title = "已固定离线密文块",
                                    subtitle = "$pinnedFiles 个固定对象",
                                    value = Formatters.formatBytes(pinnedBytes),
                                    showChevron = false,
                                )
                                IosHairlineDivider()
                                IosSettingsRow(
                                    icon = Icons.Rounded.EnhancedEncryption,
                                    iconTint = colors.success,
                                    title = "已索引加密条目",
                                    subtitle = ".vidx 密文索引占用 ${Formatters.formatBytes(indexDiskBytes)}",
                                    value = "$indexEntryCount 项",
                                    showChevron = false,
                                )
                                IosHairlineDivider()
                                IosSettingsRow(
                                    icon = Icons.Rounded.Refresh,
                                    iconTint = colors.teal,
                                    title = "清空直链缓存",
                                    subtitle = "强制下次打开时重新向服务端申请底层直链",
                                    showChevron = false,
                                    onClick = {
                                        container.cryptProxyServer.clearDirectLinkCache()
                                        Toast.makeText(context, "已清空直链缓存", Toast.LENGTH_SHORT).show()
                                    },
                                )
                                IosHairlineDivider()
                                IosSettingsRow(
                                    icon = Icons.Rounded.CleaningServices,
                                    iconTint = colors.warning,
                                    title = "清空临时密文缓存",
                                    value = Formatters.formatBytes(ephemeralBytes),
                                    showChevron = false,
                                    onClick = if (ephemeralBytes > 0L) {
                                        {
                                            scope.launch {
                                                withContext(Dispatchers.IO) { container.blockStore.clearEphemeral() }
                                                refreshTelemetry()
                                                Toast.makeText(context, "已清空临时密文缓存", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                )
                                IosHairlineDivider()
                                IosSettingsRow(
                                    icon = Icons.Rounded.Delete,
                                    iconTint = colors.danger,
                                    title = "清空本地加密索引",
                                    value = "$indexEntryCount 项",
                                    showChevron = false,
                                    onClick = if (indexEntryCount > 0 || indexDiskBytes > 0L) {
                                        {
                                            scope.launch {
                                                withContext(Dispatchers.IO) { container.vaultIndex.clearAll() }
                                                refreshTelemetry()
                                                Toast.makeText(context, "已清空本地加密索引", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }

                    // Configured Profiles Header
                    item(key = "profiles_header") {
                        ReadableContentContainer(maxWidth = readableMaxWidth) {
                            Text(
                                text = "已配置的加密挂载点（${cryptProfiles.size}）",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = colors.secondaryLabel,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }

                    if (cryptProfiles.isEmpty()) {
                        item(key = "profiles_empty") {
                            ReadableContentContainer(maxWidth = readableMaxWidth) {
                                if (layoutInfo.isTabletOrWide) {
                                    SpecularCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                                        Text(
                                            text = "尚未配置任何本地解密挂载点。可点击上方「从服务端自动导入」或「手动添加」。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.secondaryLabel,
                                            modifier = Modifier.padding(16.dp),
                                        )
                                    }
                                } else {
                                    GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                                        Text(
                                            text = "尚未配置任何本地解密挂载点。可点击上方「从服务端自动导入」或「手动添加」。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.secondaryLabel,
                                            modifier = Modifier.padding(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        items(cryptProfiles, key = { it.id }) { profile ->
                            val serverName = servers.firstOrNull { it.id == profile.serverId }?.displayName ?: "未知服务器"
                            val hasPassword = container.appState.cryptPassword(profile.id).isNotEmpty()
                            val hasSalt = container.appState.cryptSalt(profile.id).isNotEmpty()
                            val isTesting = testingProfileId == profile.id

                            ReadableContentContainer(maxWidth = readableMaxWidth) {
                                CryptProfileCard(
                                    profile = profile,
                                    serverName = serverName,
                                    hasPassword = hasPassword,
                                    hasSalt = hasSalt,
                                    isTesting = isTesting,
                                    anyTesting = testingProfileId != null,
                                    onToggle = { enabled ->
                                        scope.launch { container.appState.toggleCryptProfile(profile.id, enabled) }
                                    },
                                    onTest = {
                                        scope.launch { testProfile(profile) }
                                    },
                                    onEdit = {
                                        val targetServer = servers.firstOrNull { it.id == profile.serverId } ?: activeServer
                                        if (targetServer != null) {
                                            editorState = CryptEditorState(server = targetServer, editing = profile)
                                        }
                                    },
                                    onDelete = { pendingDeleteProfile = profile },
                                )
                            }
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars))
                    }
                }
            }
        },
        overlay = {
            if (layoutInfo.isTabletOrWide) {
                val sidebarState = LocalPadSidebarState.current
                PadFloatingToolbar(
                    title = if (showBackButton) "加密直连解密 & UCDP" else "Rclone Crypt 加密直链",
                    subtitle = if (cryptProfiles.isNotEmpty()) {
                        "已配置 ${cryptProfiles.size} 个挂载点 · 本地零中转解密"
                    } else {
                        "本地 XSalsa20-Poly1305 / AES-256-EME 解密"
                    },
                    horizontalPadding = layoutInfo.contentHorizontalPadding,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .onSizeChanged { size -> topBarHeightPx = size.height },
                    leading = if (showBackButton) {
                        {
                            if (sidebarState.hasPersistentSidebar && !sidebarState.isSidebarExpanded) {
                                PadSidebarToggleButton()
                            }
                            GlassCircle(
                                size = 36.dp,
                                clear = true,
                                onClick = onBack,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowBackIosNew,
                                    contentDescription = "返回",
                                    tint = colors.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    trailing = {
                        GlassCircle(
                            size = 36.dp,
                            clear = true,
                            onClick = { scope.launch { refreshTelemetry() } },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新遥测",
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                )
            } else {
                GlassTopBar(
                    title = if (showBackButton) "加密直连解密 & UCDP" else "Rclone Crypt 加密直链",
                    centerTitle = showBackButton,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .onSizeChanged { size -> topBarHeightPx = size.height },
                    leading = if (showBackButton) {
                        {
                            GlassCircle(
                                size = 36.dp,
                                clear = true,
                                onClick = onBack,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "返回",
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    trailing = {
                        GlassCircle(
                            size = 34.dp,
                            clear = true,
                            onClick = { scope.launch { refreshTelemetry() } },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新遥测",
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                )
            }
        },
    )

    // Add / Edit Profile Modal Dialog
    editorState?.let { state ->
        CryptProfileEditorDialog(
            server = state.server,
            editing = state.editing,
            existingProfiles = cryptProfiles,
            hasExistingPassword = state.editing?.let { container.appState.cryptPassword(it.id).isNotEmpty() } ?: false,
            hasExistingSalt = state.editing?.let { container.appState.cryptSalt(it.id).isNotEmpty() } ?: false,
            onSave = { profile, pw, salt ->
                editorState = null
                scope.launch {
                    container.appState.addOrUpdateCryptProfile(profile, password = pw, salt = salt)
                    Toast.makeText(context, "已保存加密直连配置", Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = { editorState = null },
        )
    }

    // Delete Confirmation
    pendingDeleteProfile?.let { profile ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            title = { Text("删除加密直连配置") },
            text = { Text("确定要删除挂载点「${profile.normalizedMountPath()}」及其本机保存的密钥吗？此操作不会影响服务端数据。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteProfile = null
                        scope.launch {
                            container.appState.deleteCryptProfile(profile.id)
                            withContext(Dispatchers.IO) { container.vaultIndex.clearProfile(profile.id) }
                            refreshTelemetry()
                        }
                    },
                ) {
                    Text("删除", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProfile = null }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }

    alertMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { alertMessage = null },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            title = { Text("提示") },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { alertMessage = null }) {
                    Text("确定", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }
}

@Composable
private fun CryptSpecularSection(
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val layoutInfo = LocalWindowLayoutInfo.current
    if (layoutInfo.isTabletOrWide) {
        val colors = LocalOpenListColors.current
        Column(modifier = Modifier.fillMaxWidth()) {
            if (!title.isNullOrBlank()) {
                GlassSectionHeader(title = title)
            }
            SpecularCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 20.dp,
                content = content,
            )
            if (!footer.isNullOrBlank()) {
                Text(
                    text = footer,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.tertiaryLabel,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 7.dp),
                )
            }
        }
    } else {
        IosGroupedSection(
            title = title,
            footer = footer,
            content = content,
        )
    }
}

@Composable
private fun CryptProfileCard(
    profile: CryptProfile,
    serverName: String,
    hasPassword: Boolean,
    hasSalt: Boolean,
    isTesting: Boolean,
    anyTesting: Boolean,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val modeUnsupported = profile.filenameEncryption.lowercase(Locale.ROOT) !in setOf("standard", "off") ||
        (profile.filenameEncryption.equals("standard", ignoreCase = true) &&
            profile.filenameEncoding.lowercase(Locale.ROOT) !in setOf("base32", "base64"))

    val cardContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = profile.normalizedMountPath(),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colors.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$serverName → ${profile.normalizedRemotePath()}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.secondaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = buildString {
                            append(profile.filenameEncryption)
                            if (profile.filenameEncryption.equals("off", ignoreCase = true)) {
                                append(" · 后缀:${profile.encryptedSuffix}")
                            } else {
                                append(" · ${profile.filenameEncoding}")
                                append(" · 目录加密:${if (profile.directoryNameEncryption) "开" else "关"}")
                            }
                            if (hasSalt) append(" · 含盐")
                            if (!hasPassword) append(" · 缺密码")
                            if (modeUnsupported) append(" · 不支持的模式")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!hasPassword || modeUnsupported) colors.warning else colors.tertiaryLabel,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = profile.isEnabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = colors.success,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = colors.separator,
                        uncheckedBorderColor = Color.Transparent,
                    ),
                )
            }

            IosHairlineDivider(startIndent = 0.dp)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassPill(
                    tint = colors.accent,
                    onClick = if (!anyTesting) onTest else null,
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Text(
                        text = if (isTesting) "测试中…" else "测试直连解密",
                        color = colors.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                GlassPill(
                    onClick = onEdit,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = colors.secondaryLabel,
                        modifier = Modifier.size(14.dp),
                    )
                    Text("编辑", color = colors.label, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }

                GlassPill(
                    tint = colors.danger,
                    onClick = onDelete,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        tint = colors.danger,
                        modifier = Modifier.size(14.dp),
                    )
                    Text("删除", color = colors.danger, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }

    if (layoutInfo.isTabletOrWide) {
        SpecularCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
        ) {
            cardContent()
        }
    } else {
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 18.dp,
        ) {
            cardContent()
        }
    }
}

@Composable
private fun CryptProfileEditorDialog(
    server: ServerConfig,
    editing: CryptProfile?,
    existingProfiles: List<CryptProfile>,
    hasExistingPassword: Boolean,
    hasExistingSalt: Boolean,
    onSave: (profile: CryptProfile, password: String?, salt: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current

    var mountPath by remember(editing) { mutableStateOf(editing?.mountPath ?: "/crypt") }
    var remotePath by remember(editing) { mutableStateOf(editing?.remotePath ?: "/") }
    var filenameEncryption by remember(editing) {
        mutableStateOf(
            if (editing?.filenameEncryption.equals("off", ignoreCase = true)) "off" else "standard",
        )
    }
    var dirNameEncryption by remember(editing) { mutableStateOf(editing?.directoryNameEncryption ?: true) }
    var filenameEncoding by remember(editing) {
        mutableStateOf(
            if (editing?.filenameEncoding.equals("base64", ignoreCase = true)) "base64" else "base32",
        )
    }
    var encryptedSuffix by remember(editing) { mutableStateOf(editing?.encryptedSuffix ?: ".bin") }
    var isEnabled by remember(editing) { mutableStateOf(editing?.isEnabled ?: true) }
    var password by remember(editing) { mutableStateOf("") }
    var salt by remember(editing) { mutableStateOf("") }
    var clearExistingSalt by remember(editing) { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }

    val trimmedMount = mountPath.trim()
    val trimmedRemote = remotePath.trim()
    val pathsConflict = trimmedMount.isNotEmpty() && trimmedRemote.isNotEmpty() &&
        PathUtils.normalizePath(trimmedMount) == PathUtils.normalizePath(trimmedRemote)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.glassCapsuleSurface,
        titleContentColor = colors.label,
        textContentColor = colors.secondaryLabel,
        shape = RoundedCornerShape(24.dp),
        title = { Text(if (editing == null) "手动添加加密直连" else "编辑加密直连") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "所属服务器：${server.displayName}",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.secondaryLabel,
                )

                OutlinedTextField(
                    value = mountPath,
                    onValueChange = {
                        mountPath = it
                        validationError = null
                    },
                    label = { Text("Crypt 挂载路径（如 /crypt）") },
                    singleLine = true,
                    isError = pathsConflict,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = remotePath,
                    onValueChange = {
                        remotePath = it
                        validationError = null
                    },
                    label = { Text("底层密文路径（remote_path）") },
                    singleLine = true,
                    isError = pathsConflict,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (pathsConflict) {
                    Text(
                        text = "挂载路径与底层密文路径不能相同。",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.danger,
                    )
                }

                Text("文件名加密模式", style = MaterialTheme.typography.labelSmall, color = colors.secondaryLabel)
                IosSegmentedControl(
                    items = listOf("standard", "off"),
                    selectedIndex = if (filenameEncryption == "off") 1 else 0,
                    onSelect = { idx -> filenameEncryption = if (idx == 1) "off" else "standard" },
                )

                if (filenameEncryption == "standard") {
                    Text("文件名编码", style = MaterialTheme.typography.labelSmall, color = colors.secondaryLabel)
                    IosSegmentedControl(
                        items = listOf("base32", "base64"),
                        selectedIndex = if (filenameEncoding == "base64") 1 else 0,
                        onSelect = { idx -> filenameEncoding = if (idx == 1) "base64" else "base32" },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("目录名加密", style = MaterialTheme.typography.bodyMedium, color = colors.label)
                        Switch(
                            checked = dirNameEncryption,
                            onCheckedChange = { dirNameEncryption = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = colors.success,
                                uncheckedThumbColor = Color.White,
                                uncheckedTrackColor = colors.separator,
                                uncheckedBorderColor = Color.Transparent,
                            ),
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = encryptedSuffix,
                        onValueChange = { encryptedSuffix = it },
                        label = { Text("密文后缀（默认 .bin，无后缀填 none）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("启用直连本地解密", style = MaterialTheme.typography.bodyMedium, color = colors.label)
                    Switch(
                        checked = isEnabled,
                        onCheckedChange = { isEnabled = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = colors.success,
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = colors.separator,
                            uncheckedBorderColor = Color.Transparent,
                        ),
                    )
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        validationError = null
                    },
                    label = {
                        Text(if (hasExistingPassword) "主密码（留空则保留已保存密码）" else "主密码（password，必填）")
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = salt,
                    onValueChange = {
                        salt = it
                        if (it.isNotEmpty()) clearExistingSalt = false
                    },
                    enabled = !clearExistingSalt,
                    label = {
                        Text(
                            when {
                                clearExistingSalt -> "将清除已保存盐值（使用 rclone 默认盐）"
                                hasExistingSalt -> "盐值（password2，留空则保留现有）"
                                else -> "盐值（password2，可选）"
                            },
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (hasExistingSalt && salt.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                            .clickable { clearExistingSalt = !clearExistingSalt }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "清除已保存盐值（改用 rclone 默认盐）",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (clearExistingSalt) colors.danger else colors.secondaryLabel,
                        )
                        Switch(
                            checked = clearExistingSalt,
                            onCheckedChange = { clearExistingSalt = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = colors.danger,
                                uncheckedThumbColor = Color.White,
                                uncheckedTrackColor = colors.separator,
                                uncheckedBorderColor = Color.Transparent,
                            ),
                        )
                    }
                }

                if (!validationError.isNullOrBlank()) {
                    Text(
                        text = validationError ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val normMount = PathUtils.normalizePath(trimmedMount)
                    val normRemote = PathUtils.normalizePath(trimmedRemote)
                    if (trimmedMount.isEmpty()) {
                        validationError = "请输入有效的 Crypt 挂载路径"
                        return@TextButton
                    }
                    if (trimmedRemote.isEmpty()) {
                        validationError = "请输入底层密文路径（remote_path）"
                        return@TextButton
                    }
                    if (normMount == normRemote) {
                        validationError = "挂载路径与底层密文路径不能相同。"
                        return@TextButton
                    }
                    if (password.isEmpty() && !hasExistingPassword) {
                        validationError = "请输入主密码"
                        return@TextButton
                    }
                    val conflict = existingProfiles.firstOrNull { other ->
                        other.serverId == server.id &&
                            other.id != editing?.id &&
                            other.normalizedMountPath() == normMount
                    }
                    if (conflict != null) {
                        validationError = "挂载路径「$normMount」已存在冲突配置，请编辑原配置或更改路径。"
                        return@TextButton
                    }

                    val normalizedSuffix = encryptedSuffix.trim().ifEmpty { ".bin" }
                    val profile = CryptProfile(
                        id = editing?.id ?: UUID.randomUUID().toString(),
                        serverId = server.id,
                        mountPath = normMount,
                        remotePath = normRemote,
                        filenameEncryption = filenameEncryption,
                        directoryNameEncryption = dirNameEncryption,
                        filenameEncoding = filenameEncoding,
                        encryptedSuffix = normalizedSuffix,
                        isEnabled = isEnabled,
                    )
                    val pwArg: String? = if (password.isEmpty() && hasExistingPassword) null else password
                    val saltArg: String? = when {
                        clearExistingSalt -> ""
                        salt.isEmpty() && hasExistingSalt -> null
                        else -> salt
                    }
                    onSave(profile, pwArg, saltArg)
                },
            ) {
                Text("保存", color = colors.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.secondaryLabel)
            }
        },
    )
}

private fun isMaskedSecret(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return false
    return trimmed.all { it == '*' || it == '•' || it == '●' }
}

private suspend fun findSampleFile(
    api: OpenListApi,
    container: AppContainer,
    serverId: String,
    dir: String,
    depth: Int,
): String? {
    if (depth > 5) return null
    val folderPassword = container.appState.folderPassword(serverId, dir)
    val resp = api.listDirectory(path = dir, password = folderPassword)
    val content = resp.safeContent
    content.firstOrNull { !it.isFolder && it.size > 0L }?.let { file ->
        return PathUtils.join(dir, file.name)
    }
    for (folder in content.filter { it.isFolder }.take(3)) {
        val childDir = PathUtils.join(dir, folder.name)
        val found = findSampleFile(api, container, serverId, childDir, depth + 1)
        if (found != null) return found
    }
    return null
}
