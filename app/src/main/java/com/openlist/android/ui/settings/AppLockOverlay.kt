package com.openlist.android.ui.settings

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openlist.android.core.util.AppLogger
import com.openlist.android.service.AppLockManager
import com.openlist.android.ui.theme.AmbientCyan
import com.openlist.android.ui.theme.AmbientGlassBackground
import com.openlist.android.ui.theme.GlassButton
import com.openlist.android.ui.theme.GlassCard
import com.openlist.android.ui.theme.GlassCircle
import com.openlist.android.ui.theme.LiquidGlassBackdropHost
import com.openlist.android.ui.theme.LocalOpenListColors

/**
 * Safely unwraps any [ContextWrapper] chain (Compose, theming, locale wrappers) to obtain the
 * hosting [FragmentActivity] required by [BiometricPrompt] without ever throwing [ClassCastException].
 */
internal tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext?.findFragmentActivity()
    else -> null
}

private fun queryBiometricEnrolled(context: Context): Boolean {
    val bm = BiometricManager.from(context)
    val strongOrWeak = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK
    } else {
        BiometricManager.Authenticators.BIOMETRIC_WEAK
    }
    return runCatching {
        bm.canAuthenticate(strongOrWeak) == BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)
}

private fun queryDeviceSecure(context: Context): Boolean {
    val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    return km?.isDeviceSecure == true
}

@Composable
fun AppLockOverlay(
    appLockManager: AppLockManager,
    onRequestBiometric: () -> Unit,
) {
    val isLocked by appLockManager.isLocked.collectAsState()
    val isPrivacyShieldActive by appLockManager.isPrivacyShieldActive.collectAsState()
    val isAuthenticating by appLockManager.isAuthenticating.collectAsState()
    val authError by appLockManager.authError.collectAsState()

    val visible = isLocked || isPrivacyShieldActive
    val colors = LocalOpenListColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val fragmentActivity = remember(context) { context.findFragmentActivity() }

    var fallbackError by remember(isLocked) { mutableStateOf<String?>(null) }
    var hasBiometricEnrolled by remember(context) { mutableStateOf(queryBiometricEnrolled(context)) }
    var isDeviceSecure by remember(context) { mutableStateOf(queryDeviceSecure(context)) }

    // Refresh biometric and lock-screen enrollment whenever the activity resumes so changes in
    // system Security settings take effect immediately instead of relying on stale remember cache.
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasBiometricEnrolled = queryBiometricEnrolled(context)
                isDeviceSecure = queryDeviceSecure(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val confirmCredentialLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            fallbackError = null
            appLockManager.markUnlockedFromDeviceCredential()
        } else {
            fallbackError = "已取消设备密码验证，请重试。"
        }
    }

    fun launchPrimaryAuth() {
        fallbackError = null
        appLockManager.clearError()
        val activity = fragmentActivity
        if (activity != null) {
            onRequestBiometric()
        } else {
            fallbackError = "当前窗口上下文不支持生物识别弹窗，请使用设备密码解锁。"
        }
    }

    fun launchDeviceCredentialFallback() {
        fallbackError = null
        appLockManager.clearError()
        val activity = fragmentActivity
        if (activity == null) {
            fallbackError = "无法获取活动窗口，请重启应用后重试。"
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bm = BiometricManager.from(activity)
            val credOnly = BiometricManager.Authenticators.DEVICE_CREDENTIAL
            val strongOrCred = BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
            val allowed = when {
                bm.canAuthenticate(credOnly) == BiometricManager.BIOMETRIC_SUCCESS -> credOnly
                bm.canAuthenticate(strongOrCred) == BiometricManager.BIOMETRIC_SUCCESS -> strongOrCred
                else -> {
                    fallbackError = "此设备未设置锁屏 PIN 或密码。"
                    return
                }
            }
            try {
                val prompt = BiometricPrompt(
                    activity,
                    ContextCompat.getMainExecutor(activity),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            fallbackError = null
                            appLockManager.markUnlockedFromDeviceCredential()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            fallbackError = when (errorCode) {
                                BiometricPrompt.ERROR_USER_CANCELED,
                                BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                                BiometricPrompt.ERROR_CANCELED,
                                -> "已取消设备密码验证，请重试。"
                                else -> errString.toString().ifBlank { "设备密码验证失败，请重试。" }
                            }
                        }

                        override fun onAuthenticationFailed() {
                            fallbackError = "验证未通过，请重试。"
                        }
                    },
                )
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("使用设备密码解锁 OpenList")
                    .setSubtitle("输入设备 PIN、图案或锁屏密码")
                    .setAllowedAuthenticators(allowed)
                    .build()
                prompt.authenticate(info)
            } catch (ex: Exception) {
                AppLogger.w("AppLockOverlay", "Device credential fallback failed: ${ex.message}")
                fallbackError = ex.message?.takeIf { it.isNotBlank() } ?: "无法拉起设备密码验证，请重试。"
            }
        } else {
            @Suppress("DEPRECATION")
            val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            @Suppress("DEPRECATION")
            val intent = km?.createConfirmDeviceCredentialIntent(
                "解锁 OpenList",
                "验证设备密码以访问您的云盘与加密内容",
            )
            if (intent != null) {
                runCatching {
                    confirmCredentialLauncher.launch(intent)
                }.onFailure { ex ->
                    AppLogger.w("AppLockOverlay", "Keyguard confirm intent failed: ${ex.message}")
                    fallbackError = "无法拉起设备锁屏验证，请重试。"
                }
            } else {
                fallbackError = "此设备未设置锁屏密码。"
            }
        }
    }

    // Prevent system back button from dismissing the lock or privacy shield overlay.
    BackHandler(enabled = visible) {
        // Intentionally consumed
    }

    // Mount immediately without entrance fadeIn() so zero frames of underlying private content can
    // leak on lock; render inside a top-level full-screen Dialog above all ModalBottomSheet,
    // AlertDialog, Dialog, and DropdownMenu windows.
    if (visible) {
        Dialog(
            onDismissRequest = { /* Non-dismissible security overlay */ },
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                securePolicy = SecureFlagPolicy.SecureOn,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(dialogWindow) {
                dialogWindow?.let { win ->
                    win.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    win.setDimAmount(0f)
                    win.setBackgroundDrawable(ColorDrawable(0))
                    win.setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        win.attributes = win.attributes.apply {
                            layoutInDisplayCutoutMode =
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        }
                    }
                }
                onDispose {}
            }

            BackHandler(enabled = true) {
                // Intentionally consumed inside Dialog window as well
            }

            LiquidGlassBackdropHost(
                modifier = Modifier.fillMaxSize(),
                content = {
                    AmbientGlassBackground()
                },
                overlay = { dialogBackdrop ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .semantics(mergeDescendants = false) {
                                isTraversalGroup = true
                            }
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        // Full-screen background scrim behind the unlock card: consumes all pointer
                        // events at the Initial pass and clears semantics so touch drags and
                        // TalkBack focus can never reach underlying UI.
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clearAndSetSemantics {}
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            event.changes.forEach { it.consume() }
                                        }
                                    }
                                },
                        )

                        if (isLocked) {
                            val displayedError = fallbackError ?: authError
                            GlassCard(
                                modifier = Modifier
                                    .padding(horizontal = 28.dp)
                                    .widthIn(max = 380.dp)
                                    .fillMaxWidth(),
                                cornerRadius = 28.dp,
                                backdrop = dialogBackdrop,
                                useBackdrop = true,
                                elevated = true,
                                blurRadius = 22.dp,
                                chromaticAberration = true,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 26.dp, vertical = 32.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    GlassCircle(
                                        size = 94.dp,
                                        backdrop = dialogBackdrop,
                                        chromaticAberration = true,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(64.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(
                                                    Brush.linearGradient(
                                                        colors = listOf(colors.accent, AmbientCyan),
                                                    ),
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Lock,
                                                contentDescription = "OpenList 已锁定",
                                                tint = Color.White,
                                                modifier = Modifier.size(34.dp),
                                            )
                                        }
                                    }

                                    Text(
                                        text = "OpenList 已锁定",
                                        style = MaterialTheme.typography.headlineMedium.copy(
                                            fontSize = 22.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = colors.label,
                                        textAlign = TextAlign.Center,
                                    )

                                    Text(
                                        text = "请验证生物识别或设备锁屏密码，以继续访问您的云盘与加密内容。",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontSize = 13.sp,
                                            lineHeight = 19.sp,
                                        ),
                                        color = colors.secondaryLabel,
                                        textAlign = TextAlign.Center,
                                    )

                                    if (!displayedError.isNullOrBlank()) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(
                                                    colors.danger.copy(alpha = if (colors.isDark) 0.22f else 0.12f),
                                                )
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Warning,
                                                contentDescription = null,
                                                tint = colors.danger,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = displayedError,
                                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                                                color = colors.danger,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(2.dp))

                                    GlassButton(
                                        onClick = { launchPrimaryAuth() },
                                        prominent = true,
                                        enabled = !isAuthenticating,
                                        isLoading = isAuthenticating,
                                        backdrop = dialogBackdrop,
                                        chromaticAberration = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(50.dp),
                                    ) {
                                        if (isAuthenticating) {
                                            Text(
                                                text = "正在验证身份…",
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color.White,
                                            )
                                        } else {
                                            Icon(
                                                imageVector = if (hasBiometricEnrolled) {
                                                    Icons.Rounded.Fingerprint
                                                } else {
                                                    Icons.Rounded.LockOpen
                                                },
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(20.dp),
                                            )
                                            Text(
                                                text = when {
                                                    !displayedError.isNullOrBlank() -> "重新验证解锁"
                                                    hasBiometricEnrolled -> "使用生物识别 / 密码解锁"
                                                    else -> "使用设备密码解锁"
                                                },
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color.White,
                                            )
                                        }
                                    }

                                    // Direct PIN / device-credential fallback when biometric fails, is locked out, or unavailable
                                    if (isDeviceSecure && (!displayedError.isNullOrBlank() || !hasBiometricEnrolled)) {
                                        GlassButton(
                                            onClick = { launchDeviceCredentialFallback() },
                                            prominent = false,
                                            enabled = !isAuthenticating,
                                            backdrop = dialogBackdrop,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(46.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Key,
                                                contentDescription = null,
                                                tint = colors.accent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "使用设备 PIN / 锁屏密码",
                                                style = MaterialTheme.typography.labelLarge.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                color = colors.accent,
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (isPrivacyShieldActive) {
                            // Sleek centered Liquid Glass privacy shield emblem for switcher snapshots
                            GlassCircle(
                                size = 104.dp,
                                backdrop = dialogBackdrop,
                                chromaticAberration = true,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Shield,
                                    contentDescription = "隐私保护已启用",
                                    tint = colors.accent,
                                    modifier = Modifier.size(48.dp),
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}
