package com.openlist.android.service

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.openlist.android.core.model.ExternalPlayerApp
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import java.io.File
import java.net.URI
import java.util.Locale

/**
 * Launches external Android video players via explicit package intents while blocking
 * local loopback proxy URLs and converting local files to [FileProvider] `content://` URIs
 * with [Intent.FLAG_GRANT_READ_URI_PERMISSION] (never exposing raw `file://` URIs).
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

    fun launchFile(
        context: Context,
        app: ExternalPlayerApp,
        file: File,
        title: String = file.name,
    ): Result<Unit> {
        val allowedFile = validateAllowedLocalFile(context, file)
            ?: return Result.failure(IllegalArgumentException(LOOPBACK_OR_PRIVATE_ERROR))
        val contentUri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", allowedFile)
        }.getOrElse { ex ->
            return Result.failure(IllegalArgumentException(LOOPBACK_OR_PRIVATE_ERROR, ex))
        }
        return launchUri(
            context = context,
            app = app,
            uri = contentUri,
            title = title.ifBlank { allowedFile.name },
            grantReadUriPermission = true,
            logLabel = "content://${allowedFile.name}",
        )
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

        if (!isAllowedRemoteHttpUrl(trimmedUrl) || isLoopbackUrl(trimmedUrl)) {
            return Result.failure(IllegalArgumentException(LOOPBACK_OR_PRIVATE_ERROR))
        }

        val uri = runCatching { Uri.parse(trimmedUrl) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("无效的播放地址"))
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            return Result.failure(IllegalArgumentException(LOOPBACK_OR_PRIVATE_ERROR))
        }

        return launchUri(
            context = context,
            app = app,
            uri = uri,
            title = title,
            grantReadUriPermission = false,
            logLabel = AppLogger.safeUrlString(trimmedUrl),
        )
    }

    private fun launchUri(
        context: Context,
        app: ExternalPlayerApp,
        uri: Uri,
        title: String,
        grantReadUriPermission: Boolean,
        logLabel: String,
    ): Result<Unit> {
        if (app != ExternalPlayerApp.SYSTEM && !isInstalled(context, app)) {
            return Result.failure(IllegalStateException("未安装 ${app.displayName}"))
        }

        val mimeType = resolveMimeType(title, uri)
        val baseIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (grantReadUriPermission) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri(title.ifBlank { "media" }, uri)
            }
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
                if (grantReadUriPermission) {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }

        return try {
            context.startActivity(launchIntent)
            AppLogger.i(
                "ExternalPlayer",
                "Launched ${app.displayName} url=$logLabel",
            )
            Result.success(Unit)
        } catch (ex: ActivityNotFoundException) {
            val msg = if (app == ExternalPlayerApp.SYSTEM) {
                "未找到可用的外部播放器应用"
            } else {
                "无法打开 ${app.displayName}，请确认已安装且支持该媒体格式"
            }
            Result.failure(IllegalStateException(msg, ex))
        } catch (ex: SecurityException) {
            Result.failure(IllegalStateException("无法授予外部播放器访问权限: ${ex.message}", ex))
        } catch (ex: Exception) {
            Result.failure(ex)
        }
    }

    private fun resolveMimeType(title: String, uri: Uri): String {
        val candidate = title.ifBlank { uri.lastPathSegment.orEmpty() }
        val detected = if (candidate.isNotBlank()) PathUtils.mimeTypeForName(candidate) else ""
        return when {
            detected.startsWith("video/") -> detected
            detected.startsWith("audio/") -> detected
            else -> "video/*"
        }
    }

    internal fun allowedShareDirectories(context: Context): List<File> {
        val appCtx = context.applicationContext
        val dirs = ArrayList<File>(6)
        dirs.add(File(appCtx.filesDir, "openlist_offline"))
        dirs.add(File(appCtx.cacheDir, "openlist_preview_cache"))
        dirs.add(File(appCtx.cacheDir, "openlist_exports"))
        dirs.add(File(appCtx.cacheDir, "openlist_logs"))
        return dirs
    }

    internal fun isPathWithinAllowedDirectories(file: File, allowedRoots: List<File>): Boolean {
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return false
        if (!canonicalFile.exists() || !canonicalFile.isFile) return false
        val canonicalPath = canonicalFile.path
        for (root in allowedRoots) {
            val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: continue
            val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separatorChar
            if (canonicalPath.startsWith(rootPrefix)) {
                return true
            }
        }
        return false
    }

    private fun validateAllowedLocalFile(context: Context, file: File): File? {
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return null
        return if (isPathWithinAllowedDirectories(canonicalFile, allowedShareDirectories(context))) {
            canonicalFile
        } else {
            null
        }
    }

    internal fun resolveLocalFile(context: Context, rawUrl: String): File? {
        val fromUri = runCatching { File(URI(rawUrl)) }.getOrNull()
        if (fromUri != null) {
            validateAllowedLocalFile(context, fromUri)?.let { return it }
        }
        val path = runCatching { Uri.parse(rawUrl).path }.getOrNull()
        val fromPath = path?.takeIf { it.isNotBlank() }?.let { File(it) }
        return fromPath?.let { validateAllowedLocalFile(context, it) }
    }

    internal fun isAllowedRemoteHttpUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        return !parsed.host.isNullOrBlank()
    }

    private fun isLoopbackUrl(rawUrl: String): Boolean {
        val lowered = rawUrl.trim().lowercase(Locale.ROOT)
        val parsed = runCatching { URI(rawUrl.trim()) }.getOrNull()
        val host = parsed?.host?.lowercase(Locale.ROOT).orEmpty()
        if (host.isNotEmpty() && PathUtils.isLoopbackHost(host)) {
            return true
        }
        return lowered.contains("://127.0.0.1") ||
            lowered.contains("://localhost") ||
            lowered.contains("://[::1]") ||
            lowered.contains("://0.0.0.0")
    }

    internal fun isBlockedLocalOrLoopbackUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!isAllowedRemoteHttpUrl(trimmed)) {
            return true
        }
        return isLoopbackUrl(trimmed)
    }
}
