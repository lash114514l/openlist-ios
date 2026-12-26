package com.openlist.android

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.navigation.OpenListRootApp
import com.openlist.android.ui.theme.OpenListTheme
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val app: OpenListApplication
        get() = application as OpenListApplication

    private val container: AppContainer
        get() = app.container

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        app.ensureInitialized()

        container.setPrivacyFlagListener { secure ->
            applySecureFlag(secure)
        }

        // Observe lock state while RESUMED so cold-start async hydration AND returning from
        // background both trigger BiometricPrompt cleanly without re-prompting in an infinite
        // loop when the user cancels (which sets authError != null).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val lockManager = container.appLockManager
                lockManager.isLocked.collect { locked ->
                    if (locked && !lockManager.isAuthenticating.value && lockManager.authError.value == null) {
                        window.decorView.post {
                            if (!isFinishing &&
                                !isDestroyed &&
                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                lockManager.isLocked.value &&
                                !lockManager.isAuthenticating.value &&
                                lockManager.authError.value == null
                            ) {
                                lockManager.authenticate(this@MainActivity)
                            }
                        }
                    }
                }
            }
        }

        setContent {
            val isDark = isSystemInDarkTheme()

            DisposableEffect(isDark) {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
                onDispose {}
            }

            OpenListTheme(darkTheme = isDark) {
                OpenListRootApp(
                    container = container,
                    onRequestBiometric = {
                        container.appLockManager.authenticate(this)
                    },
                )
            }
        }
    }

    private fun applySecureFlag(secure: Boolean) {
        val apply: () -> Unit = {
            if (!isFinishing && !isDestroyed) {
                val currentFlags = window.attributes?.flags ?: 0
                val isCurrentlySecure = (currentFlags and WindowManager.LayoutParams.FLAG_SECURE) != 0
                if (secure != isCurrentlySecure) {
                    if (secure) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply()
        } else {
            runOnUiThread(apply)
        }
    }

    override fun onResume() {
        super.onResume()
        app.ensureInitialized()
        container.onAppResumed()
    }

    override fun onPause() {
        if (!isChangingConfigurations && !isInPictureInPictureMode) {
            container.onAppPaused()
        }
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations && !isInPictureInPictureMode) {
            container.onAppBackgrounded()
            container.appScope.launch {
                runCatching { container.blockStore.pruneIfNeeded() }
            }
        }
        super.onStop()
    }

    override fun onDestroy() {
        container.setPrivacyFlagListener(null)
        super.onDestroy()
    }
}
