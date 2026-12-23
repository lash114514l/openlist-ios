package com.openlist.android.core.model

import com.openlist.android.core.util.PathUtils
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class CryptProfile(
    val id: String = UUID.randomUUID().toString(),
    val serverId: String,
    val mountPath: String,
    val remotePath: String,
    val filenameEncryption: String = "standard",
    val directoryNameEncryption: Boolean = true,
    val filenameEncoding: String = "base32",
    val encryptedSuffix: String = ".bin",
    val isEnabled: Boolean = true,
) {
    fun normalizedMountPath(): String = PathUtils.normalizePath(mountPath)

    fun normalizedRemotePath(): String = PathUtils.normalizePath(remotePath)

    /**
     * Returns the relative path under [mountPath] if [forPath] belongs to this Crypt mount,
     * `""` when [forPath] equals [mountPath], or `null` otherwise (exact prefix boundary match).
     */
    fun relativePath(forPath: String): String? =
        extractRelativePath(basePath = normalizedMountPath(), targetPath = forPath)

    /**
     * Returns the relative path under [remotePath] if [forPath] belongs to the underlying
     * raw encrypted directory, `""` when equal, or `null` otherwise.
     */
    fun remoteRelativePath(forPath: String): String? =
        extractRelativePath(basePath = normalizedRemotePath(), targetPath = forPath)

    private fun extractRelativePath(basePath: String, targetPath: String): String? {
        val target = PathUtils.normalizePath(targetPath)
        if (basePath == "/") {
            return if (target == "/") "" else target.removePrefix("/")
        }
        if (target == basePath) return ""
        val prefix = "$basePath/"
        if (!target.startsWith(prefix)) return null
        return target.removePrefix(prefix)
    }
}

data class CryptDirectContext(
    val server: ServerConfig,
    val adminToken: String,
    val profile: CryptProfile,
    val password: String,
    val salt: String,
)
