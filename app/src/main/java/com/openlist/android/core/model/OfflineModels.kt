package com.openlist.android.core.model

import kotlinx.serialization.Serializable

@Serializable
data class OfflineFileRecord(
    val id: String,
    val serverId: String,
    val serverName: String,
    val path: String,
    val name: String,
    val fileExtension: String,
    val localFileName: String,
    val isVideo: Boolean,
    val isImage: Boolean,
    val sizeBytes: Long,
    val downloadedAtMs: Long = System.currentTimeMillis(),
) {
    companion object {
        fun makeId(serverId: String, path: String): String = "$serverId|$path"
    }
}

data class ActiveDownloadTask(
    val id: String,
    val jobId: String,
    val name: String,
    val isVideo: Boolean,
    val progress: Double = 0.0,
    val bytesWritten: Long = 0L,
    val totalBytes: Long = 0L,
    val isPaused: Boolean = false,
    val isDecrypting: Boolean = false,
    val speedBytesPerSecond: Double = 0.0,
    val failedMessage: String? = null,
) {
    val etaSeconds: Double?
        get() {
            if (isPaused || isDecrypting || failedMessage != null) return null
            if (!speedBytesPerSecond.isFinite() || speedBytesPerSecond <= 1024.0) return null
            if (totalBytes <= bytesWritten) return null
            return (totalBytes - bytesWritten).toDouble() / speedBytesPerSecond
        }
}

@Serializable
data class PausedDownloadRecord(
    val id: String,
    val jobId: String,
    val serverId: String,
    val serverName: String,
    val path: String,
    val name: String,
    val fileExtension: String,
    val isVideo: Boolean,
    val isImage: Boolean,
    val expectedSize: Long,
    val cryptProfileId: String? = null,
    val bytesWritten: Long = 0L,
    val totalBytes: Long = 0L,
    val isLocalDecrypt: Boolean = false,
    val failedMessage: String? = null,
)
