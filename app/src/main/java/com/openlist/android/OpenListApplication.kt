package com.openlist.android

import android.app.Application
import com.openlist.android.core.util.AppLogger
import com.openlist.android.service.AppContainer
import kotlinx.coroutines.launch

class OpenListApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        AppLogger.i("App", "OpenListApplication onCreate")
        container.appScope.launch {
            runCatching {
                container.initialize()
            }.onFailure { err ->
                AppLogger.e("App", "AppContainer initialization failed: ${err.message}")
            }
        }
    }

    override fun onTerminate() {
        super.onTerminate()
        container.shutdown()
    }
}
