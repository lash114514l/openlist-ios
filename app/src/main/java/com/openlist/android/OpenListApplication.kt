package com.openlist.android

import android.app.Application
import android.content.ComponentCallbacks2
import com.openlist.android.core.util.AppLogger
import com.openlist.android.service.AppContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class OpenListApplication : Application() {
    @Volatile
    private var containerCreated: Boolean = false

    val container: AppContainer by lazy {
        AppContainer(this).also { containerCreated = true }
    }

    override fun onCreate() {
        super.onCreate()
        AppLogger.i("App", "OpenListApplication onCreate")
        ensureInitialized()
    }

    /**
     * Triggers idempotent cold-start hydration of [AppContainer] with one bounded retry
     * so transient I/O errors cannot strand the UI on an infinite loading spinner.
     */
    fun ensureInitialized() {
        if (containerCreated && container.isInitialized) return
        container.appScope.launch {
            var attempt = 0
            while (!container.isInitialized && attempt < 2) {
                attempt++
                runCatching {
                    container.initialize()
                }.onFailure { err ->
                    AppLogger.e("App", "AppContainer initialization failed (attempt $attempt): ${err.message}")
                    if (attempt < 2) {
                        delay(300L)
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!containerCreated) return
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            container.appScope.launch {
                runCatching {
                    container.blockStore.pruneIfNeeded()
                }.onFailure { err ->
                    AppLogger.w("App", "Background ciphertext prune on trimMemory failed: ${err.message}")
                }
            }
        }
    }

    override fun onTerminate() {
        super.onTerminate()
        if (containerCreated) {
            container.shutdown()
        }
    }
}
