package com.openlist.android.service

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.openlist.android.core.model.AppSettings
import com.openlist.android.core.util.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages application biometric/device-credential lock state, recents privacy shield,
 * and active encrypted-content viewer tracking.
 *
 * Designed to remain unit-testable on plain JVM without an Android [Context] in the constructor.
 */
class AppLockManager(
    private val onLockMemoryScrub: () -> Unit = {},
    private val onPrivacyFlagChanged: (Boolean) -> Unit = {},
) {
    private val tokenLock = Any()
    private val activeEncryptedViewTokens = mutableSetOf<String>()

    private val privacyFlagLock = Any()
    private var protectSwitcherInCrypt: Boolean = true
    private var lastNotifiedSecureFlag: Boolean = false

    val isViewingEncryptedContent: Boolean
        get() = synchronized(tokenLock) { activeEncryptedViewTokens.isNotEmpty() }

    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _isPrivacyShieldActive = MutableStateFlow(false)
    val isPrivacyShieldActive: StateFlow<Boolean> = _isPrivacyShieldActive.asStateFlow()

    private val _isAuthenticating = MutableStateFlow(false)
    val isAuthenticating: StateFlow<Boolean> = _isAuthenticating.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    fun setEncryptedContentActive(active: Boolean, token: String) {
        if (token.isEmpty()) return
        synchronized(tokenLock) {
            if (active) {
                activeEncryptedViewTokens.add(token)
            } else {
                activeEncryptedViewTokens.remove(token)
            }
        }
        updatePrivacyFlagIfChanged()
    }

    fun syncInitialEnabled(enabled: Boolean) {
        _isLocked.value = enabled
        if (!enabled) {
            _isPrivacyShieldActive.value = false
            _isAuthenticating.value = false
            _authError.value = null
        }
        updatePrivacyFlagIfChanged()
    }

    fun onAppBackgrounded(settings: AppSettings) {
        synchronized(privacyFlagLock) {
            protectSwitcherInCrypt = settings.protectSwitcherSnapshotInCrypt
        }
        if (settings.appLockEnabled) {
            lockNow()
        } else if (settings.protectSwitcherSnapshotInCrypt && isViewingEncryptedContent) {
            _isPrivacyShieldActive.value = true
            updatePrivacyFlagIfChanged()
        } else {
            _isPrivacyShieldActive.value = false
            updatePrivacyFlagIfChanged()
        }
    }

    fun onAppPaused(settings: AppSettings) {
        synchronized(privacyFlagLock) {
            protectSwitcherInCrypt = settings.protectSwitcherSnapshotInCrypt
        }
        if ((settings.appLockEnabled && !_isLocked.value) ||
            (settings.protectSwitcherSnapshotInCrypt && isViewingEncryptedContent)
        ) {
            _isPrivacyShieldActive.value = true
        }
        updatePrivacyFlagIfChanged()
    }

    fun onAppResumed(settings: AppSettings) {
        synchronized(privacyFlagLock) {
            protectSwitcherInCrypt = settings.protectSwitcherSnapshotInCrypt
        }
        _isPrivacyShieldActive.value = false
        updatePrivacyFlagIfChanged()
    }

    fun lockNow() {
        _isLocked.value = true
        _isPrivacyShieldActive.value = false
        _isAuthenticating.value = false
        _authError.value = null
        updatePrivacyFlagIfChanged()
        try {
            onLockMemoryScrub()
        } catch (ex: Exception) {
            AppLogger.w("AppLock", "Memory scrub callback failed: ${ex.message}")
        }
    }

    fun markUnlockedFromDeviceCredential() {
        _isLocked.value = false
        _isPrivacyShieldActive.value = false
        _isAuthenticating.value = false
        _authError.value = null
        updatePrivacyFlagIfChanged()
    }

    fun unlockForTest() {
        markUnlockedFromDeviceCredential()
    }

    fun clearError() {
        _authError.value = null
    }

    fun authenticate(activity: FragmentActivity, onUnlocked: () -> Unit = {}) {
        if (_isAuthenticating.value) return

        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }

        val biometricManager = BiometricManager.from(activity)
        val canAuth = biometricManager.canAuthenticate(authenticators)
        val keyguardManager = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isDeviceSecure = keyguardManager?.isDeviceSecure == true

        when (canAuth) {
            BiometricManager.BIOMETRIC_SUCCESS -> {
                // Proceed to prompt below.
            }

            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            -> {
                if (!isDeviceSecure) {
                    _isAuthenticating.value = false
                    _isLocked.value = false
                    _isPrivacyShieldActive.value = false
                    _authError.value = "此设备未设置锁屏密码或生物识别，已自动解锁。"
                    updatePrivacyFlagIfChanged()
                    onUnlocked()
                    return
                }
                // Device still has a lock-screen credential enrolled; attempt prompt below.
            }

            else -> {
                // Fail-closed on hardware unavailable, security update required, or unknown errors.
                _isAuthenticating.value = false
                _authError.value = "无法验证设备身份（错误码 $canAuth），请稍后重试。"
                updatePrivacyFlagIfChanged()
                return
            }
        }

        _isAuthenticating.value = true
        _authError.value = null

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                _isAuthenticating.value = false
                _isLocked.value = false
                _isPrivacyShieldActive.value = false
                _authError.value = null
                updatePrivacyFlagIfChanged()
                onUnlocked()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                _isAuthenticating.value = false
                // Fail-closed on all errors including cancellation and lockout.
                val msg = when (errorCode) {
                    BiometricPrompt.ERROR_USER_CANCELED,
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                    BiometricPrompt.ERROR_CANCELED,
                    -> "已取消身份验证，请点击重试。"
                    BiometricPrompt.ERROR_LOCKOUT,
                    BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
                    -> "尝试次数过多，请稍后或使用设备密码重试。"
                    else -> errString.toString().ifBlank { "身份验证失败，请重试。" }
                }
                _authError.value = msg
                updatePrivacyFlagIfChanged()
            }

            override fun onAuthenticationFailed() {
                // Keep prompt open; fail-closed until succeeded.
                _authError.value = "身份验证未通过，请重试。"
            }
        }

        try {
            val promptInfoBuilder = BiometricPrompt.PromptInfo.Builder()
                .setTitle("解锁 OpenList")
                .setSubtitle("验证身份以访问您的云盘与加密内容")
                .setAllowedAuthenticators(authenticators)

            val prompt = BiometricPrompt(activity, executor, callback)
            prompt.authenticate(promptInfoBuilder.build())
        } catch (ex: Exception) {
            AppLogger.w("AppLock", "BiometricPrompt failed to start: ${ex.message}")
            _isAuthenticating.value = false
            _authError.value = ex.message?.takeIf { it.isNotBlank() } ?: "无法拉起系统身份验证，请重试。"
            updatePrivacyFlagIfChanged()
        }
    }

    private fun updatePrivacyFlagIfChanged() {
        val viewingEncrypted = isViewingEncryptedContent
        var changedTo: Boolean? = null
        synchronized(privacyFlagLock) {
            val effectiveSecure = _isLocked.value ||
                _isPrivacyShieldActive.value ||
                (protectSwitcherInCrypt && viewingEncrypted)
            if (effectiveSecure != lastNotifiedSecureFlag) {
                lastNotifiedSecureFlag = effectiveSecure
                changedTo = effectiveSecure
            }
        }
        changedTo?.let { flag ->
            try {
                onPrivacyFlagChanged(flag)
            } catch (ex: Exception) {
                AppLogger.w("AppLock", "Privacy flag callback failed: ${ex.message}")
            }
        }
    }
}
