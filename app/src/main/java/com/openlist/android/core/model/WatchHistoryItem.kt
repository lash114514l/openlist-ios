package com.openlist.android.core.model

import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import kotlinx.serialization.Serializable

@Serializable
data class WatchHistoryItem(
    val id: String,
    val serverId: String,
    val serverName: String = "",
    val path: String,
    val name: String,
    val size: Long = 0L,
    val isVideo: Boolean = false,
    val thumb: String = "",
    val sign: String = "",
    val positionSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val lastOpenedAtMs: Long = System.currentTimeMillis(),
) {
    val progressRatio: Double
        get() {
            if (!durationSeconds.isFinite() || durationSeconds <= 1.0) return 0.0
            if (!positionSeconds.isFinite() || positionSeconds <= 0.0) return 0.0
            return (positionSeconds / durationSeconds).coerceIn(0.0, 1.0)
        }

    val shouldOfferResume: Boolean
        get() = isVideo && positionSeconds >= 5.0 && (durationSeconds <= 0.0 || progressRatio < 0.95)

    fun toObject(): OpenListObject {
        val leaf = PathUtils.lastPathComponent(path)
        val raw = if (leaf.isNotEmpty() && leaf != name) leaf else null
        val timestamp = Formatters.formatIsoTimestamp(lastOpenedAtMs)
        return OpenListObject(
            name = name,
            size = size,
            isDir = false,
            modified = timestamp,
            created = timestamp,
            sign = sign,
            thumb = thumb,
            type = if (isVideo) OpenListFileKind.VIDEO.raw else OpenListFileKind.IMAGE.raw,
            rawName = raw,
        )
    }

    companion object {
        fun makeId(serverId: String, path: String): String =
            "$serverId|${PathUtils.normalizePath(path)}"
    }
}

@Serializable
data class FavoriteItem(
    val id: String,
    val serverId: String,
    val serverName: String = "",
    val path: String,
    val name: String,
    val size: Long = 0L,
    val isFolder: Boolean = false,
    val isVideo: Boolean = false,
    val isImage: Boolean = false,
    val thumb: String = "",
    val sign: String = "",
    val addedAtMs: Long = System.currentTimeMillis(),
) {
    fun toObject(): OpenListObject {
        val kind = when {
            isFolder -> OpenListFileKind.FOLDER.raw
            isVideo -> OpenListFileKind.VIDEO.raw
            isImage -> OpenListFileKind.IMAGE.raw
            else -> OpenListFileKind.UNKNOWN.raw
        }
        val leaf = PathUtils.lastPathComponent(path)
        val raw = if (leaf.isNotEmpty() && leaf != name) leaf else null
        val timestamp = Formatters.formatIsoTimestamp(addedAtMs)
        return OpenListObject(
            name = name,
            size = size,
            isDir = isFolder,
            modified = timestamp,
            created = timestamp,
            sign = sign,
            thumb = thumb,
            type = kind,
            rawName = raw,
        )
    }

    companion object {
        fun makeId(serverId: String, isFolder: Boolean, path: String): String =
            "$serverId|${if (isFolder) "D" else "F"}|${PathUtils.normalizePath(path)}"
    }
}
