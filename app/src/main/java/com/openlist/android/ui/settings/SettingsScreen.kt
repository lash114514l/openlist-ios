package com.openlist.android.ui.settings

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import com.openlist.android.core.util.AppLogger
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Javascript
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.WrapText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlist.android.BuildConfig
import com.openlist.android.core.model.ExternalPlayerApp
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.Formatters
import com.openlist.android.player.engine.PlayerEngineType
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassBadge
import com.openlist.android.ui.theme.GlassSectionHeader
import com.openlist.android.ui.theme.GlassTopBar
import com.openlist.android.ui.theme.IosGroupedSection
import com.openlist.android.ui.theme.IosHairlineDivider
import com.openlist.android.ui.theme.IosSettingsRow
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors
import com.openlist.android.ui.theme.LocalPadSidebarState
import com.openlist.android.ui.theme.LocalWindowLayoutInfo
import com.openlist.android.ui.theme.PadFloatingToolbar
import com.openlist.android.ui.theme.PadSidebarState
import com.openlist.android.ui.theme.ReadableContentContainer
import com.openlist.android.ui.theme.SpecularCard
import com.openlist.android.ui.theme.WindowWidthTier
import com.openlist.android.ui.theme.rememberGlassRimBrush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SettingsPickerDialog {
    EXTERNAL_PLAYER,
    VIDEO_ENGINE,
    SUBTITLE_SCALE,
    SLIDESHOW_INTERVAL,
    VIDEO_THUMB_FRACTION,
    TEXT_FONT_SIZE,
}

private enum class SettingsCategory(
    val title: String,
    val icon: ImageVector,
) {
    SERVERS("服务器管理", Icons.Rounded.Storage),
    PLAYBACK("播放与画廊", Icons.Rounded.PlayArrow),
    PREVIEW("视频封面与预览", Icons.Rounded.Image),
    PRIVACY("隐私、加密与离线", Icons.Rounded.Shield),
    CRYPT("Rclone Crypt 加密直链", Icons.Rounded.EnhancedEncryption),
    DIAGNOSTICS("诊断、日志与关于", Icons.Rounded.Info),
}

private data class DeviceAuthCheckResult(
    val available: Boolean,
    val message: String? = null,
)

@Composable
fun SettingsScreen(
    container: AppContainer,
    onOpenServerSetup: (ServerConfig?) -> Unit,
    onOpenCryptSettings: () -> Unit,
    onOpenLogViewer: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val layoutInfo = LocalWindowLayoutInfo.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val servers by container.appState.servers.collectAsState()
    val activeServer by container.appState.activeServer.collectAsState()
    val settings by container.appState.settings.collectAsState()
    val cryptProfiles by container.appState.cryptProfiles.collectAsState()
    val history by container.appState.history.collectAsState()
    val favorites by container.appState.favorites.collectAsState()
    val offlineRecords by container.offlineManager.records.collectAsState()
    val guardrailPolicy by container.guardrailMonitor.policy.collectAsState()
    val currentAudioTrack by container.audioPlayerManager.currentTrack.collectAsState()

    var thumbCacheBytes by remember { mutableLongStateOf(0L) }
    var previewCacheBytes by remember { mutableLongStateOf(0L) }
    var offlineBytes by remember { mutableLongStateOf(0L) }
    var cryptBlockCacheBytes by remember { mutableLongStateOf(0L) }
    var vaultIndexEntries by remember { mutableIntStateOf(0) }
    var vaultIndexDiskBytes by remember { mutableLongStateOf(0L) }

    var serverLatencies by remember { mutableStateOf<Map<String, Long?>>(emptyMap()) }
    var isProbingServers by remember { mutableStateOf(false) }

    var activePicker by remember { mutableStateOf<SettingsPickerDialog?>(null) }
    var pendingDeleteServer by remember { mutableStateOf<ServerConfig?>(null) }
    var showClearOfflineConfirm by remember { mutableStateOf(false) }
    var showClearHistoryConfirm by remember { mutableStateOf(false) }
    var showClearFavoritesConfirm by remember { mutableStateOf(false) }
    var infoAlertMessage by remember { mutableStateOf<String?>(null) }
    var selectedCategory by remember { mutableStateOf(SettingsCategory.SERVERS) }
    var isVerifyingAppLockDisable by remember { mutableStateOf(false) }
    val fragmentActivity = remember(context) { context.findFragmentActivity() }

    fun commitDisableAppLock() {
        isVerifyingAppLockDisable = false
        container.appState.updateSettings { it.copy(appLockEnabled = false) }
        container.appLockManager.syncInitialEnabled(false)
    }

    val confirmDisableAppLockLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            commitDisableAppLock()
        } else {
            isVerifyingAppLockDisable = false
            infoAlertMessage = "已取消身份验证，应用锁保持开启。"
        }
    }

    fun launchLegacyDisableCredentialPrompt(activity: androidx.fragment.app.FragmentActivity) {
        @Suppress("DEPRECATION")
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        @Suppress("DEPRECATION")
        val intent = km?.createConfirmDeviceCredentialIntent(
            "关闭应用锁",
            "请验证设备锁屏密码以关闭应用锁",
        )
        if (intent != null) {
            runCatching {
                confirmDisableAppLockLauncher.launch(intent)
            }.onFailure { ex ->
                AppLogger.w("SettingsScreen", "Keyguard confirm intent for disabling AppLock failed: ${ex.message}")
                isVerifyingAppLockDisable = false
                infoAlertMessage = "无法拉起设备锁屏验证，应用锁保持开启。"
            }
        } else {
            isVerifyingAppLockDisable = false
            infoAlertMessage = "当前设备未启用锁屏密码或生物识别，无法验证身份以关闭应用锁。"
        }
    }

    fun requestDisableAppLock() {
        if (isVerifyingAppLockDisable) return
        val activity = fragmentActivity
        if (activity == null) {
            infoAlertMessage = "无法获取活动窗口，无法验证身份以关闭应用锁，请重启应用后重试。"
            return
        }
        val bm = BiometricManager.from(activity)
        val allowedAuthenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }

        val canUseBiometricPrompt = runCatching {
            bm.canAuthenticate(allowedAuthenticators) == BiometricManager.BIOMETRIC_SUCCESS
        }.getOrDefault(false)

        if (!canUseBiometricPrompt) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                isVerifyingAppLockDisable = true
                launchLegacyDisableCredentialPrompt(activity)
            } else {
                infoAlertMessage = "当前设备未启用生物识别或锁屏密码，无法完成关闭应用锁所需的身份验证。"
            }
            return
        }

        isVerifyingAppLockDisable = true
        try {
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        commitDisableAppLock()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        isVerifyingAppLockDisable = false
                        infoAlertMessage = when (errorCode) {
                            BiometricPrompt.ERROR_USER_CANCELED,
                            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                            BiometricPrompt.ERROR_CANCELED,
                            -> "已取消身份验证，应用锁保持开启。"
                            else -> errString.toString().ifBlank { "身份验证失败，应用锁保持开启。" }
                        }
                    }

                    override fun onAuthenticationFailed() {
                        // System prompt remains visible for retry; keep AppLock enabled.
                    }
                },
            )
            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle("关闭应用锁")
                .setSubtitle("请验证生物识别或设备锁屏密码以关闭应用锁")
                .setAllowedAuthenticators(allowedAuthenticators)
                .build()
            prompt.authenticate(promptInfo)
        } catch (ex: Exception) {
            AppLogger.w("SettingsScreen", "BiometricPrompt for disabling AppLock failed: ${ex.message}")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                launchLegacyDisableCredentialPrompt(activity)
            } else {
                isVerifyingAppLockDisable = false
                infoAlertMessage = ex.message?.takeIf { it.isNotBlank() } ?: "无法拉起身份验证，应用锁保持开启。"
            }
        }
    }

    // Clear COMPACT floating tab bar + optional MiniAudioPlayerBar cleanly
    val bottomBarClearance = when (layoutInfo.widthTier) {
        WindowWidthTier.COMPACT -> if (currentAudioTrack != null) 172.dp else 104.dp
        WindowWidthTier.MEDIUM,
        WindowWidthTier.EXPANDED,
        -> if (currentAudioTrack != null) 96.dp else 32.dp
    }

    suspend fun refreshStorageSizes() {
        val snapshot = withContext(Dispatchers.IO) {
            val thumbs = container.diskImageCache.diskUsageBytes()
            val previews = container.previewFileCache.diskUsageBytes()
            val offline = container.offlineManager.totalDiskBytes()
            val blockTelemetry = container.blockStore.telemetry()
            val vaultTelemetry = container.vaultIndex.telemetry()
            Triple(Triple(thumbs, previews, offline), blockTelemetry.ephemeralBytes, vaultTelemetry)
        }
        thumbCacheBytes = snapshot.first.first
        previewCacheBytes = snapshot.first.second
        offlineBytes = snapshot.first.third
        cryptBlockCacheBytes = snapshot.second
        vaultIndexEntries = snapshot.third.entryCount
        vaultIndexDiskBytes = snapshot.third.diskBytes
    }

    suspend fun probeAllServers() {
        if (servers.isEmpty() || isProbingServers) return
        isProbingServers = true
        try {
            val results = coroutineScope {
                servers.map { srv ->
                    async {
                        val ms = container.appState.api(srv).pingLatencyMs()
                        srv.id to ms
                    }
                }.awaitAll()
            }
            serverLatencies = results.toMap()
        } finally {
            isProbingServers = false
        }
    }

    LaunchedEffect(servers.map { it.id }) {
        container.guardrailMonitor.refreshNow()
        refreshStorageSizes()
        if (servers.isNotEmpty()) {
            probeAllServers()
        }
    }

    // Keep offline disk usage in sync when downloads finish or are deleted
    LaunchedEffect(offlineRecords.size) {
        offlineBytes = withContext(Dispatchers.IO) {
            container.offlineManager.totalDiskBytes()
        }
    }

    val enabledCryptCount = remember(cryptProfiles) { cryptProfiles.count { it.isEnabled } }

    val serversSection: @Composable () -> Unit = {
        SettingsSpecularSection(title = "OPENLIST 服务器") {
            servers.forEach { server ->
                val isActive = server.id == activeServer?.id
                val hasProbeResult = serverLatencies.containsKey(server.id)
                val latencyMs = serverLatencies[server.id]

                ServerRowItem(
                    server = server,
                    isActive = isActive,
                    hasProbeResult = hasProbeResult,
                    latencyMs = latencyMs,
                    onSelect = {
                        scope.launch { container.appState.selectServer(server.id) }
                    },
                    onEdit = { onOpenServerSetup(server) },
                    onDelete = { pendingDeleteServer = server },
                )
                IosHairlineDivider(startIndent = 52.dp)
            }

            IosSettingsRow(
                icon = Icons.Rounded.Add,
                iconTint = colors.accent,
                title = "添加服务器",
                onClick = { onOpenServerSetup(null) },
            )

            if (servers.isNotEmpty()) {
                IosHairlineDivider()
                IosSettingsRow(
                    icon = Icons.Rounded.Speed,
                    iconTint = colors.teal,
                    title = "检测服务器连通性与延迟",
                    trailing = if (isProbingServers) {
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
                    showChevron = !isProbingServers,
                    onClick = {
                        if (!isProbingServers) {
                            scope.launch { probeAllServers() }
                        }
                    },
                )
            }
        }
    }

    val playbackSection: @Composable () -> Unit = {
        SettingsSpecularSection(
            title = "播放与画廊",
            footer = if (BuildConfig.MPV_ENGINE_ENABLED) {
                "内置 Media3（默认）保留低功耗硬解与设备认证杜比视界；libmpv（增强）支持 ASS/SSA 特效字幕、PGS 位图字幕及 AC-3/DTS/TrueHD 全格式音频，两种内核均支持 UCDP 加密盘流式播放。"
            } else {
                "内置 ExoPlayer 支持硬解、软解回退及 UCDP 加密盘直连流式播放；若需调用第三方播放器，可在上方指定默认应用。"
            },
        ) {
            IosSettingsRow(
                icon = Icons.Rounded.PlayArrow,
                iconTint = colors.accent,
                title = "默认播放器",
                value = settings.preferredPlayer.displayName,
                onClick = { activePicker = SettingsPickerDialog.EXTERNAL_PLAYER },
            )
            if (BuildConfig.MPV_ENGINE_ENABLED) {
                val selectedEngine = PlayerEngineType.fromId(settings.preferredVideoEngineId)
                IosHairlineDivider()
                IosSettingsRow(
                    icon = Icons.Rounded.Memory,
                    iconTint = colors.teal,
                    title = "内置视频内核",
                    subtitle = "Media3 低功耗硬解与认证杜比视界；libmpv 支持 ASS/PGS 字幕与 DTS/TrueHD 音轨",
                    value = selectedEngine.displayName,
                    onClick = { activePicker = SettingsPickerDialog.VIDEO_ENGINE },
                )
                if (settings.preferredVideoEngineId == PlayerEngineType.MPV.id) {
                    IosHairlineDivider()
                    SettingsSwitchRow(
                        icon = Icons.Rounded.Speed,
                        iconTint = colors.accent,
                        title = "MediaCodec 硬件解码",
                        subtitle = "关闭后回退软件解码，适用于非杜比视界设备或特殊编码兼容场景",
                        checked = settings.mpvHardwareDecoding,
                        onCheckedChange = { checked ->
                            container.appState.updateSettings { it.copy(mpvHardwareDecoding = checked) }
                        },
                    )
                    IosHairlineDivider()
                    SettingsSwitchRow(
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = colors.purple,
                        title = "实验性 gpu-next 渲染器",
                        subtitle = "使用 libplacebo OpenGL ES 渲染后端",
                        checked = settings.mpvGpuNextEnabled,
                        onCheckedChange = { checked ->
                            container.appState.updateSettings { it.copy(mpvGpuNextEnabled = checked) }
                        },
                    )
                }
            }
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.History,
                iconTint = colors.teal,
                title = "自动续播上次进度",
                checked = settings.autoResumePlayback,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(autoResumePlayback = checked) }
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.SkipNext,
                iconTint = colors.purple,
                title = "自动连播下一集",
                checked = settings.autoPlayNext,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(autoPlayNext = checked) }
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.Movie,
                iconTint = colors.warning,
                title = "播放失败时自动尝试 HLS 转码",
                checked = settings.autoTryTranscode,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(autoTryTranscode = checked) }
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.Subtitles,
                iconTint = colors.success,
                title = "自动加载同目录 SRT / VTT 字幕",
                checked = settings.autoLoadSubtitles,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(autoLoadSubtitles = checked) }
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.TextFields,
                iconTint = colors.accent,
                title = "字幕字号",
                value = subtitleScaleLabel(settings.subtitleFontScale),
                onClick = { activePicker = SettingsPickerDialog.SUBTITLE_SCALE },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Slideshow,
                iconTint = colors.purple,
                title = "幻灯片切换间隔",
                value = "${settings.slideshowIntervalSeconds.toInt()} 秒",
                onClick = { activePicker = SettingsPickerDialog.SLIDESHOW_INTERVAL },
            )
        }
    }

    val previewSection: @Composable () -> Unit = {
        SettingsSpecularSection(
            title = "视频封面与预览",
            footer = "支持 PDF、TXT/代码/JSON/Markdown（含 GB18030 与 512 KB 大文件分片）、HTML/SVG 沙箱预览及压缩包在线浏览、本地 ZIP/CBZ 解析与漫画模式。",
        ) {
            SettingsSwitchRow(
                icon = Icons.Rounded.Image,
                iconTint = colors.success,
                title = "同名图片自动作为视频封面",
                checked = settings.pairSiblingVideoCovers,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(pairSiblingVideoCovers = checked) }
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.VideoLibrary,
                iconTint = colors.accent,
                title = "无封面时客户端自动抽帧",
                checked = settings.autoExtractVideoCover,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(autoExtractVideoCover = checked) }
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Tune,
                iconTint = colors.teal,
                title = "本地抽帧位置",
                value = "${(settings.videoThumbFraction * 100).toInt()}% 处",
                showChevron = settings.autoExtractVideoCover,
                onClick = if (settings.autoExtractVideoCover) {
                    { activePicker = SettingsPickerDialog.VIDEO_THUMB_FRACTION }
                } else {
                    null
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.CleaningServices,
                iconTint = colors.warning,
                title = "清除封面磁盘缓存",
                value = Formatters.formatBytes(thumbCacheBytes),
                showChevron = false,
                onClick = if (thumbCacheBytes > 0L) {
                    {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                container.diskImageCache.clearAll()
                            }
                            thumbCacheBytes = withContext(Dispatchers.IO) {
                                container.diskImageCache.diskUsageBytes()
                            }
                            Toast.makeText(context, "已清除封面缓存", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    null
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Code,
                iconTint = colors.purple,
                title = "文本 / 代码默认字号",
                value = "${settings.textPreviewFontSize.toInt()} sp",
                onClick = { activePicker = SettingsPickerDialog.TEXT_FONT_SIZE },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.WrapText,
                iconTint = colors.accent,
                title = "文本默认自动换行",
                checked = settings.textPreviewWrapLines,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(textPreviewWrapLines = checked) }
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.Javascript,
                iconTint = colors.warning,
                title = "HTML / SVG 预览默认启用 JS",
                checked = settings.allowWebPreviewJs,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(allowWebPreviewJs = checked) }
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Description,
                iconTint = colors.danger,
                title = "清除文档预览缓存",
                value = Formatters.formatBytes(previewCacheBytes),
                showChevron = false,
                onClick = if (previewCacheBytes > 0L) {
                    {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                container.previewFileCache.clearAll()
                            }
                            previewCacheBytes = withContext(Dispatchers.IO) {
                                container.previewFileCache.diskUsageBytes()
                            }
                            Toast.makeText(context, "已清除文档预览缓存", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    null
                },
            )
        }
    }

    val privacySection: @Composable (useInnerTwoPane: Boolean) -> Unit = { useInnerTwoPane ->
        SettingsSpecularSection(title = "隐私、加密盘与离线存储") {
            SettingsSwitchRow(
                icon = Icons.Rounded.Fingerprint,
                iconTint = colors.accent,
                title = "应用锁（生物识别 / 密码）",
                checked = settings.appLockEnabled,
                onCheckedChange = { enable ->
                    if (enable) {
                        val check = checkDeviceAuthentication(context)
                        if (check.available) {
                            container.appState.updateSettings { it.copy(appLockEnabled = true) }
                            container.appLockManager.onAppResumed(
                                container.appState.settings.value.copy(appLockEnabled = true),
                            )
                        } else {
                            container.appState.updateSettings { it.copy(appLockEnabled = false) }
                            container.appLockManager.syncInitialEnabled(false)
                            infoAlertMessage = check.message ?: "当前设备未启用锁屏密码或生物识别，无法开启应用锁。"
                        }
                    } else {
                        requestDisableAppLock()
                    }
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.Shield,
                iconTint = colors.success,
                title = "后台切换防截屏与隐私遮罩",
                subtitle = "浏览加密盘时启用系统 FLAG_SECURE 保护",
                checked = settings.protectSwitcherSnapshotInCrypt,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(protectSwitcherSnapshotInCrypt = checked) }
                    container.appLockManager.onAppResumed(
                        container.appState.settings.value.copy(protectSwitcherSnapshotInCrypt = checked),
                    )
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.MusicNote,
                iconTint = colors.purple,
                title = "锁屏隐藏加密音频标题",
                checked = settings.redactEncryptedNowPlaying,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(redactEncryptedNowPlaying = checked) }
                    container.audioPlayerManager.refreshNowPlayingPrivacy()
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.CellTower,
                iconTint = colors.teal,
                title = "允许蜂窝网络离线下载",
                checked = settings.allowsCellularOfflineDownload,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(allowsCellularOfflineDownload = checked) }
                },
            )
            IosHairlineDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.Notifications,
                iconTint = colors.warning,
                title = "后台下载完成时通知",
                checked = settings.notifyDownloadComplete,
                onCheckedChange = { checked ->
                    container.appState.updateSettings { it.copy(notifyDownloadComplete = checked) }
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.EnhancedEncryption,
                iconTint = colors.brandAccent,
                title = "Rclone Crypt 加密直链配置",
                subtitle = "本地 XSalsa20-Poly1305 解密与 UCDP 数据面",
                trailing = {
                    GlassBadge(
                        text = if (enabledCryptCount > 0) "$enabledCryptCount 个已启用" else "未配置",
                        tint = if (enabledCryptCount > 0) colors.success else null,
                        contentColor = if (enabledCryptCount > 0) colors.success else colors.secondaryLabel,
                    )
                },
                onClick = if (useInnerTwoPane) {
                    { selectedCategory = SettingsCategory.CRYPT }
                } else {
                    onOpenCryptSettings
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Storage,
                iconTint = colors.danger,
                title = "清空全部离线文件",
                value = Formatters.formatBytes(offlineBytes),
                showChevron = false,
                onClick = if (offlineBytes > 0L || offlineRecords.isNotEmpty()) {
                    { showClearOfflineConfirm = true }
                } else {
                    null
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Memory,
                iconTint = colors.warning,
                title = "清除密文块缓存",
                subtitle = "UCDP 稀疏密文块临时缓存",
                value = Formatters.formatBytes(cryptBlockCacheBytes),
                showChevron = false,
                onClick = if (cryptBlockCacheBytes > 0L) {
                    {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                container.blockStore.clearEphemeral()
                            }
                            cryptBlockCacheBytes = withContext(Dispatchers.IO) {
                                container.blockStore.telemetry().ephemeralBytes
                            }
                            Toast.makeText(context, "已清除密文块缓存", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    null
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Search,
                iconTint = colors.purple,
                title = "清空本地加密索引",
                subtitle = if (vaultIndexDiskBytes > 0L) "索引文件 ${Formatters.formatBytes(vaultIndexDiskBytes)}" else null,
                value = if (vaultIndexEntries > 0) "$vaultIndexEntries 项" else "空",
                showChevron = false,
                onClick = if (vaultIndexEntries > 0 || vaultIndexDiskBytes > 0L) {
                    {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                container.vaultIndex.clearAll()
                            }
                            val updated = withContext(Dispatchers.IO) {
                                container.vaultIndex.telemetry()
                            }
                            vaultIndexEntries = updated.entryCount
                            vaultIndexDiskBytes = updated.diskBytes
                            Toast.makeText(context, "已清空本地加密索引", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    null
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.History,
                iconTint = colors.warning,
                title = "清空最近观看记录",
                value = if (history.isNotEmpty()) "${history.size} 条" else "空",
                showChevron = false,
                onClick = if (history.isNotEmpty()) {
                    { showClearHistoryConfirm = true }
                } else {
                    null
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Star,
                iconTint = colors.warning,
                title = "清空全部收藏",
                value = if (favorites.isNotEmpty()) "${favorites.size} 项" else "空",
                showChevron = false,
                onClick = if (favorites.isNotEmpty()) {
                    { showClearFavoritesConfirm = true }
                } else {
                    null
                },
            )
        }
    }

    val aboutSection: @Composable () -> Unit = {
        SettingsSpecularSection(title = "诊断与关于") {
            IosSettingsRow(
                icon = Icons.Rounded.AutoAwesome,
                iconTint = colors.purple,
                title = "界面风格",
                value = "Liquid Glass (iOS 26)",
                showChevron = false,
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Info,
                iconTint = colors.accent,
                title = "版本",
                value = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                showChevron = false,
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.Security,
                iconTint = colors.success,
                title = "节能与网络策略",
                subtitle = guardrailPolicy.summaryLabel,
                trailing = {
                    IconButton(
                        onClick = { container.guardrailMonitor.refreshNow() },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新策略",
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            )
            IosHairlineDivider()
            IosSettingsRow(
                icon = Icons.Rounded.BugReport,
                iconTint = colors.teal,
                title = "运行日志查看器",
                subtitle = "查看脱敏诊断日志并导出反馈",
                onClick = onOpenLogViewer,
            )
        }
    }

    val density = LocalDensity.current

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Avoid 3-column squeeze when PadGlassSidebar (256dp) leaves < 680dp for Settings detail pane
        val useInnerTwoPane = layoutInfo.isTabletOrWide && maxWidth >= 680.dp

        if (useInnerTwoPane) {
            val currentActiveServer = activeServer
            Row(modifier = Modifier.fillMaxSize()) {
                // Left Category List (iPadOS 26 Liquid Glass Settings sidebar)
                var sidebarHeaderHeightPx by remember { mutableIntStateOf(0) }
                val sidebarTopPadding = with(density) { sidebarHeaderHeightPx.toDp() }
                LiquidGlassBackdropHost(
                    modifier = Modifier
                        .width(272.dp)
                        .fillMaxHeight(),
                    content = {
                        Box(modifier = Modifier.fillMaxSize()) {
                            AmbientGlassBackground()
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(colors.glassClearSurface.copy(alpha = if (colors.isDark) 0.28f else 0.34f)),
                            )
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 12.dp,
                                    end = 12.dp,
                                    top = if (sidebarTopPadding > 0.dp) sidebarTopPadding + 8.dp else 88.dp,
                                    bottom = bottomBarClearance,
                                ),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                items(
                                    count = SettingsCategory.entries.size,
                                    key = { SettingsCategory.entries[it].name },
                                ) { idx ->
                                    val category = SettingsCategory.entries[idx]
                                    val iconTint = when (category) {
                                        SettingsCategory.SERVERS -> colors.accent
                                        SettingsCategory.PLAYBACK -> colors.teal
                                        SettingsCategory.PREVIEW -> colors.success
                                        SettingsCategory.PRIVACY -> colors.purple
                                        SettingsCategory.CRYPT -> colors.brandAccent
                                        SettingsCategory.DIAGNOSTICS -> colors.warning
                                    }
                                    val subtitle = when (category) {
                                        SettingsCategory.SERVERS -> when {
                                            currentActiveServer != null && servers.size > 1 ->
                                                "${currentActiveServer.displayName} · ${servers.size} 个"
                                            currentActiveServer != null -> currentActiveServer.displayName
                                            servers.isNotEmpty() -> "${servers.size} 个服务器"
                                            else -> "未配置"
                                        }
                                        else -> null
                                    }
                                    val badge = when (category) {
                                        SettingsCategory.CRYPT -> "$enabledCryptCount"
                                        else -> null
                                    }
                                    val badgeActive = category == SettingsCategory.CRYPT && enabledCryptCount > 0

                                    SettingsCategoryRow(
                                        title = category.title,
                                        subtitle = subtitle,
                                        icon = category.icon,
                                        iconTint = iconTint,
                                        badge = badge,
                                        badgeActive = badgeActive,
                                        selected = selectedCategory == category,
                                        onClick = { selectedCategory = category },
                                    )
                                }

                                item {
                                    Spacer(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars))
                                }
                            }
                        }
                    },
                    overlay = {
                        PadFloatingToolbar(
                            title = "设置",
                            horizontalPadding = 16.dp,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .onSizeChanged { sidebarHeaderHeightPx = it.height },
                        )
                    },
                )

                // Specular glass pane separator
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(0.5.dp)
                        .background(colors.separator.copy(alpha = if (colors.isDark) 0.24f else 0.14f)),
                )

                // Right Detail Pane (clear root sidebar state so toggle renders only once in left Settings header)
                CompositionLocalProvider(
                    LocalPadSidebarState provides PadSidebarState(hasPersistentSidebar = false),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        if (selectedCategory == SettingsCategory.CRYPT) {
                            CryptSettingsScreen(
                                container = container,
                                onBack = {},
                                showBackButton = false,
                            )
                        } else {
                            var detailHeaderHeightPx by remember { mutableIntStateOf(0) }
                            val detailTopPadding = with(density) { detailHeaderHeightPx.toDp() }
                            LiquidGlassBackdropHost(
                                modifier = Modifier.fillMaxSize(),
                                content = {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        AmbientGlassBackground()
                                        LazyColumn(
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(
                                                start = layoutInfo.contentHorizontalPadding,
                                                end = layoutInfo.contentHorizontalPadding,
                                                top = if (detailTopPadding > 0.dp) detailTopPadding + 14.dp else 94.dp,
                                                bottom = bottomBarClearance,
                                            ),
                                            verticalArrangement = Arrangement.spacedBy(20.dp),
                                        ) {
                                            item(key = "detail_${selectedCategory.name}") {
                                                ReadableContentContainer(maxWidth = 680.dp) {
                                                    when (selectedCategory) {
                                                        SettingsCategory.SERVERS -> serversSection()
                                                        SettingsCategory.PLAYBACK -> playbackSection()
                                                        SettingsCategory.PREVIEW -> previewSection()
                                                        SettingsCategory.PRIVACY -> privacySection(true)
                                                        SettingsCategory.DIAGNOSTICS -> aboutSection()
                                                        SettingsCategory.CRYPT -> Unit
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
                                    PadFloatingToolbar(
                                        title = selectedCategory.title,
                                        horizontalPadding = layoutInfo.contentHorizontalPadding,
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .onSizeChanged { detailHeaderHeightPx = it.height },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        } else {
            val horizontalPad = if (layoutInfo.isTabletOrWide) layoutInfo.contentHorizontalPadding else 16.dp
            val sectionMaxWidth = if (layoutInfo.isTabletOrWide) 680.dp else Dp.Unspecified
            var headerHeightPx by remember { mutableIntStateOf(0) }
            val topPadding = with(density) { headerHeightPx.toDp() }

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
                                top = if (topPadding > 0.dp) topPadding + 14.dp else 96.dp,
                                bottom = bottomBarClearance,
                            ),
                            verticalArrangement = Arrangement.spacedBy(if (layoutInfo.isTabletOrWide) 20.dp else 22.dp),
                        ) {
                            // Section 1: 服务器管理
                            item(key = "section_servers") {
                                if (sectionMaxWidth != Dp.Unspecified) {
                                    ReadableContentContainer(maxWidth = sectionMaxWidth) { serversSection() }
                                } else {
                                    serversSection()
                                }
                            }

                            // Section 2: 播放与画廊
                            item(key = "section_playback") {
                                if (sectionMaxWidth != Dp.Unspecified) {
                                    ReadableContentContainer(maxWidth = sectionMaxWidth) { playbackSection() }
                                } else {
                                    playbackSection()
                                }
                            }

                            // Section 3: 视频封面与预览
                            item(key = "section_preview") {
                                if (sectionMaxWidth != Dp.Unspecified) {
                                    ReadableContentContainer(maxWidth = sectionMaxWidth) { previewSection() }
                                } else {
                                    previewSection()
                                }
                            }

                            // Section 4: 隐私、加密盘与离线存储
                            item(key = "section_privacy_crypt_offline") {
                                if (sectionMaxWidth != Dp.Unspecified) {
                                    ReadableContentContainer(maxWidth = sectionMaxWidth) { privacySection(false) }
                                } else {
                                    privacySection(false)
                                }
                            }

                            // Section 5: 诊断与关于
                            item(key = "section_about") {
                                if (sectionMaxWidth != Dp.Unspecified) {
                                    ReadableContentContainer(maxWidth = sectionMaxWidth) { aboutSection() }
                                } else {
                                    aboutSection()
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
                        PadFloatingToolbar(
                            title = "设置",
                            subtitle = activeServer?.displayName,
                            horizontalPadding = layoutInfo.contentHorizontalPadding,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .onSizeChanged { headerHeightPx = it.height },
                        )
                    } else {
                        GlassTopBar(
                            title = "设置",
                            centerTitle = false,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .onSizeChanged { headerHeightPx = it.height },
                        )
                    }
                },
            )
        }
    }

    // Picker Dialogs
    when (activePicker) {
        SettingsPickerDialog.EXTERNAL_PLAYER -> {
            SingleChoiceDialog(
                title = "默认播放器",
                options = ExternalPlayerApp.entries.map { it.displayName },
                selectedIndex = ExternalPlayerApp.entries.indexOf(settings.preferredPlayer).coerceAtLeast(0),
                onSelect = { idx ->
                    val chosen = ExternalPlayerApp.entries[idx]
                    container.appState.updateSettings { it.copy(preferredPlayerId = chosen.id) }
                    activePicker = null
                },
                onDismiss = { activePicker = null },
            )
        }

        SettingsPickerDialog.VIDEO_ENGINE -> {
            val selectedEngine = PlayerEngineType.fromId(settings.preferredVideoEngineId)
            AlertDialog(
                onDismissRequest = { activePicker = null },
                containerColor = colors.glassCapsuleSurface,
                titleContentColor = colors.label,
                textContentColor = colors.secondaryLabel,
                shape = RoundedCornerShape(24.dp),
                title = { Text("内置视频内核") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlayerEngineType.entries.forEach { engine ->
                            val isSelected = engine == selectedEngine
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        container.appState.updateSettings {
                                            it.copy(preferredVideoEngineId = engine.id)
                                        }
                                        activePicker = null
                                    }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = engine.displayName,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = if (isSelected) colors.accent else colors.label,
                                    )
                                    Text(
                                        text = engine.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.secondaryLabel,
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activePicker = null }) {
                        Text("取消", color = colors.secondaryLabel)
                    }
                },
            )
        }

        SettingsPickerDialog.SUBTITLE_SCALE -> {
            val values = listOf(0.85, 1.0, 1.2, 1.4)
            val labels = listOf("小 (0.85x)", "标准 (1.0x)", "大 (1.2x)", "超大 (1.4x)")
            val matchIdx = values.indexOfFirst { kotlin.math.abs(it - settings.subtitleFontScale) < 0.05 }
            SingleChoiceDialog(
                title = "字幕字号",
                options = labels,
                selectedIndex = if (matchIdx >= 0) matchIdx else 1,
                onSelect = { idx ->
                    container.appState.updateSettings { it.copy(subtitleFontScale = values[idx]) }
                    activePicker = null
                },
                onDismiss = { activePicker = null },
            )
        }

        SettingsPickerDialog.SLIDESHOW_INTERVAL -> {
            val values = listOf(3.0, 4.0, 6.0, 8.0)
            val labels = listOf("3 秒", "4 秒", "6 秒", "8 秒")
            val matchIdx = values.indexOfFirst { kotlin.math.abs(it - settings.slideshowIntervalSeconds) < 0.1 }
            SingleChoiceDialog(
                title = "幻灯片切换间隔",
                options = labels,
                selectedIndex = if (matchIdx >= 0) matchIdx else 1,
                onSelect = { idx ->
                    container.appState.updateSettings { it.copy(slideshowIntervalSeconds = values[idx]) }
                    activePicker = null
                },
                onDismiss = { activePicker = null },
            )
        }

        SettingsPickerDialog.VIDEO_THUMB_FRACTION -> {
            val values = listOf(0.1, 0.25, 0.5)
            val labels = listOf("10% 处", "25% 处", "50% 处")
            val matchIdx = values.indexOfFirst { kotlin.math.abs(it - settings.videoThumbFraction) < 0.05 }
            SingleChoiceDialog(
                title = "本地抽帧位置",
                options = labels,
                selectedIndex = if (matchIdx >= 0) matchIdx else 0,
                onSelect = { idx ->
                    container.appState.updateSettings { it.copy(videoThumbFraction = values[idx]) }
                    activePicker = null
                },
                onDismiss = { activePicker = null },
            )
        }

        SettingsPickerDialog.TEXT_FONT_SIZE -> {
            val values = listOf(11.0, 13.0, 15.0, 17.0)
            val labels = listOf("11 sp", "13 sp（标准）", "15 sp", "17 sp")
            val matchIdx = values.indexOfFirst { kotlin.math.abs(it - settings.textPreviewFontSize) < 0.5 }
            SingleChoiceDialog(
                title = "文本 / 代码默认字号",
                options = labels,
                selectedIndex = if (matchIdx >= 0) matchIdx else 1,
                onSelect = { idx ->
                    container.appState.updateSettings { it.copy(textPreviewFontSize = values[idx]) }
                    activePicker = null
                },
                onDismiss = { activePicker = null },
            )
        }

        null -> Unit
    }

    // Delete Server Confirmation
    pendingDeleteServer?.let { srv ->
        AlertDialog(
            onDismissRequest = { pendingDeleteServer = null },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            title = { Text("删除服务器") },
            text = { Text("确定要删除服务器「${srv.displayName}」及其关联凭据和加密盘配置吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteServer = null
                        scope.launch { container.appState.deleteServer(srv.id) }
                    },
                ) {
                    Text("删除", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteServer = null }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }

    if (showClearOfflineConfirm) {
        AlertDialog(
            onDismissRequest = { showClearOfflineConfirm = false },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            title = { Text("清空全部离线文件") },
            text = { Text("将删除所有已下载及暂停中的离线文件并释放本地空间，此操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearOfflineConfirm = false
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                container.offlineManager.clearAll()
                            }
                            offlineBytes = withContext(Dispatchers.IO) {
                                container.offlineManager.totalDiskBytes()
                            }
                            Toast.makeText(context, "已清空全部离线文件", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("清空", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearOfflineConfirm = false }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }

    if (showClearHistoryConfirm) {
        AlertDialog(
            onDismissRequest = { showClearHistoryConfirm = false },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            title = { Text("清空最近观看记录") },
            text = { Text("确定要清空全部观看历史与播放进度记录吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearHistoryConfirm = false
                        scope.launch {
                            container.appState.clearHistory()
                            Toast.makeText(context, "已清空观看记录", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("清空", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryConfirm = false }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }

    if (showClearFavoritesConfirm) {
        AlertDialog(
            onDismissRequest = { showClearFavoritesConfirm = false },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            title = { Text("清空全部收藏") },
            text = { Text("确定要移除全部收藏的文件与文件夹吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearFavoritesConfirm = false
                        scope.launch {
                            container.appState.clearFavorites()
                            Toast.makeText(context, "已清空全部收藏", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("清空", color = colors.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearFavoritesConfirm = false }) {
                    Text("取消", color = colors.secondaryLabel)
                }
            },
        )
    }

    infoAlertMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { infoAlertMessage = null },
            containerColor = colors.glassCapsuleSurface,
            titleContentColor = colors.label,
            textContentColor = colors.secondaryLabel,
            shape = RoundedCornerShape(24.dp),
            title = { Text("提示") },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = { infoAlertMessage = null }) {
                    Text("确定", color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }
}

@Composable
private fun ServerRowItem(
    server: ServerConfig,
    isActive: Boolean,
    hasProbeResult: Boolean,
    latencyMs: Long?,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(start = 14.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (isActive) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = if (isActive) "当前服务器" else "切换服务器",
            tint = if (isActive) colors.accent else colors.tertiaryLabel,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = server.displayName,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = server.baseUrlString,
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondaryLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = server.authMode.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryLabel,
                )
                if (!server.serverVersion.isNullOrBlank()) {
                    Text(
                        text = "· ${server.serverVersion}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.secondaryLabel,
                    )
                }
                if (hasProbeResult) {
                    val (badgeText, badgeColor) = when {
                        latencyMs == null -> "离线" to colors.danger
                        latencyMs < 200L -> "${latencyMs} ms" to colors.success
                        latencyMs < 600L -> "${latencyMs} ms" to colors.warning
                        else -> "${latencyMs} ms" to colors.danger
                    }
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = badgeColor,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(badgeColor.copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }

        IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = "编辑服务器",
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = Icons.Rounded.Delete,
                contentDescription = "删除服务器",
                tint = colors.danger.copy(alpha = 0.85f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun SettingsSwitchRow(
    icon: ImageVector? = null,
    iconTint: Color = LocalOpenListColors.current.accent,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalOpenListColors.current
    IosSettingsRow(
        icon = icon,
        iconTint = iconTint,
        title = title,
        subtitle = subtitle,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = colors.success,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = colors.separator,
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        },
        showChevron = false,
        onClick = { onCheckedChange(!checked) },
    )
}

@Composable
private fun SingleChoiceDialog(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.glassCapsuleSurface,
        titleContentColor = colors.label,
        textContentColor = colors.secondaryLabel,
        shape = RoundedCornerShape(24.dp),
        title = { Text(title) },
        text = {
            Column {
                options.forEachIndexed { idx, label ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(idx) }
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (idx == selectedIndex) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (idx == selectedIndex) colors.accent else colors.label,
                            modifier = Modifier.weight(1f),
                        )
                        if (idx == selectedIndex) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = colors.secondaryLabel)
            }
        },
    )
}

private fun subtitleScaleLabel(scale: Double): String = when {
    scale <= 0.9 -> "小"
    scale <= 1.1 -> "标准"
    scale <= 1.3 -> "大"
    else -> "超大"
}

private fun checkDeviceAuthentication(context: Context): DeviceAuthCheckResult {
    val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    val isDeviceSecure = km?.isDeviceSecure == true

    val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
        BiometricManager.Authenticators.BIOMETRIC_WEAK
    }

    val status = runCatching {
        BiometricManager.from(context).canAuthenticate(authenticators)
    }.getOrDefault(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE)

    if (status == BiometricManager.BIOMETRIC_SUCCESS || isDeviceSecure) {
        return DeviceAuthCheckResult(available = true)
    }

    val reason = when (status) {
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
            "当前设备无生物识别硬件且未设置系统锁屏密码，请先在系统设置中开启锁屏密码。"

        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
            "生物识别硬件暂不可用且未设置系统锁屏密码，请检查系统安全设置。"

        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
            "尚未录入指纹 / 面容或系统锁屏密码，请先在系统设置中配置后再开启应用锁。"

        else ->
            "当前设备未启用锁屏密码或生物识别，无法开启应用锁。"
    }
    return DeviceAuthCheckResult(available = false, message = reason)
}

@Composable
private fun SettingsCategoryRow(
    title: String,
    subtitle: String?,
    icon: ImageVector,
    iconTint: Color,
    badge: String?,
    badgeActive: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalOpenListColors.current
    val rowShape = RoundedCornerShape(14.dp)
    val badgeShape = RoundedCornerShape(8.dp)
    val rimBrush = rememberGlassRimBrush(colors)

    val rowModifier = if (selected) {
        Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 3.dp,
                shape = rowShape,
                clip = false,
                ambientColor = colors.glassShadow,
                spotColor = colors.glassShadow,
            )
            .clip(rowShape)
            .background(
                if (colors.isDark) {
                    Color.White.copy(alpha = 0.13f)
                } else {
                    Color.White.copy(alpha = 0.80f)
                },
            )
            .border(width = 0.65.dp, brush = rimBrush, shape = rowShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    }

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Glossy iOS 26 squircle icon badge
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(badgeShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            iconTint.copy(alpha = 0.96f),
                            iconTint,
                        ),
                    ),
                )
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.24f),
                            Color.Transparent,
                        ),
                    ),
                )
                .border(
                    width = 0.5.dp,
                    color = Color.White.copy(alpha = 0.28f),
                    shape = badgeShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(17.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) colors.accent else colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!badge.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(6.dp))
            GlassBadge(
                text = badge,
                tint = when {
                    badgeActive -> colors.success
                    selected -> colors.accent
                    else -> null
                },
                contentColor = when {
                    badgeActive -> colors.success
                    selected -> colors.accent
                    else -> colors.secondaryLabel
                },
            )
        }
    }
}

@Composable
private fun SettingsSpecularSection(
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
