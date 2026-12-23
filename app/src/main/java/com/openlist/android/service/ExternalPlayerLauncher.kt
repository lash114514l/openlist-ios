package com.openlist.android.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.openlist.android.core.model.ExternalPlayerApp
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import java.net.URI
import java.util.Locale

/**
 * Launches external Android video players via explicit package intents while blocking
 * private `file://` paths and local loopback proxy URLs.
 */
object ExternalPlayerLauncher {
    private const val LOOPBACK_OR_PRIVATE_ERROR =
        "外部播放器无法访问本地代理或私有文件，请先关闭加密直链或使用内置播放器"

    fun isInstalled(context: Context, app: ExternalPlayerApp): Boolean {
        val pkg = app.packageName ?: return true
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkg, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun launch(
        context: Context,
        app: ExternalPlayerApp,
        url: String,
        title: String,
    ): Result<Unit> {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isEmpty()) {
            return Result.failure(IllegalArgumentException("播放地址为空"))
        }

        if (isBlockedLocalOrLoopbackUrl(trimmedUrl)) {
            return Result.failure(IllegalArgumentException(LOOPBACK_OR_PRIVATE_ERROR))
        }

        if (app != ExternalPlayerApp.SYSTEM && !isInstalled(context, app)) {
            return Result.failure(IllegalStateException("未安装 ${app.displayName}"))
        }

        val uri = runCatching { Uri.parse(trimmedUrl) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("无效的播放地址"))

        val baseIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (title.isNotBlank()) {
                putExtra("title", title)
            }
        }

        val launchIntent: Intent = when (app) {
            ExternalPlayerApp.MX_PRO,
            ExternalPlayerApp.MX_AD,
            -> baseIntent.apply {
                setPackage(app.packageName)
                putExtra("decode_mode", 1)
            }

            ExternalPlayerApp.VLC -> baseIntent.apply {
                setPackage(app.packageName)
            }

            ExternalPlayerApp.NOVA -> baseIntent.apply {
                setPackage(app.packageName)
            }

            ExternalPlayerApp.MPV -> baseIntent.apply {
                setPackage(app.packageName)
            }

            ExternalPlayerApp.KODI -> baseIntent.apply {
                setPackage(app.packageName)
            }

            ExternalPlayerApp.SYSTEM -> Intent.createChooser(
                baseIntent,
                title.ifBlank { "选择外部播放器" },
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        return runCatching {
            context.startActivity(launchIntent)
            AppLogger.i(
                "ExternalPlayer",
                "Launched ${app.displayName} url=${AppLogger.safeUrlString(trimmedUrl)}",
            )
        }
    }

    internal fun isBlockedLocalOrLoopbackUrl(rawUrl: String): Boolean {
        val lowered = rawUrl.trim().lowercase(Locale.ROOT)
        if (lowered.startsWith("file://") || lowered.startsWith("file:")) {
            return true
        }
        val parsed = runCatching { URI(rawUrl.trim()) }.getOrNull()
        val host = parsed?.host?.lowercase(Locale.ROOT).orEmpty()
        if (host.isNotEmpty() && PathUtils.isLoopbackHost(host)) {
            return true
        }
        if (lowered.contains("://127.0.0.1") ||
            lowered.contains("://localhost") ||
            lowered.contains("://[::1]") ||
            lowered.contains("://0.0.0.0")
        ) {
            return true
        }
        return false
    }
}
