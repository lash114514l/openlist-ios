package com.openlist.android

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import com.openlist.android.service.AppContainer
import com.openlist.android.ui.navigation.OpenListRootApp
import com.openlist.android.ui.theme.OpenListTheme

class MainActivity : FragmentActivity() {
    private val container: AppContainer
        get() = (application as OpenListApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        container.setPrivacyFlagListener { secure ->
            runOnUiThread {
                if (secure) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }

        setContent {
            OpenListTheme {
                OpenListRootApp(
                    container = container,
                    onRequestBiometric = {
                        container.appLockManager.authenticate(this)
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        container.onAppResumed()
        val lockManager = container.appLockManager
        if (lockManager.isLocked.value && !lockManager.isAuthenticating.value) {
            window.decorView.post {
                if (!isFinishing && !isDestroyed &&
                    lockManager.isLocked.value &&
                    !lockManager.isAuthenticating.value
                ) {
                    lockManager.authenticate(this)
                }
            }
        }
    }

    override fun onPause() {
        container.onAppPaused()
        super.onPause()
    }

    override fun onStop() {
        container.onAppBackgrounded()
        super.onStop()
    }

    override fun onDestroy() {
        container.setPrivacyFlagListener(null)
        super.onDestroy()
    }
}
