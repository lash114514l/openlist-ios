package com.openlist.android.core.model

import com.openlist.android.core.util.PathUtils
import kotlinx.serialization.Serializable
import java.net.URI
import java.util.UUID

@Serializable
enum class AuthMode {
    GUEST,
    PASSWORD,
    TOKEN;

    val displayName: String
        get() = when (this) {
            GUEST -> "游客模式"
            PASSWORD -> "账号密码"
            TOKEN -> "Token 直连"
        }
}

@Serializable
data class ServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val baseUrlString: String,
    val authMode: AuthMode = AuthMode.GUEST,
    val username: String = "",
    val rootPath: String = "/",
    val siteTitle: String? = null,
    val serverVersion: String? = null,
    val allowMediaLibrary: Boolean = false,
) {
    val normalizedBaseUrl: String?
        get() = PathUtils.normalizeServerBaseUrl(baseUrlString)

    val displayName: String
        get() {
            val trimmed = name.trim()
            if (trimmed.isNotEmpty()) return trimmed
            val title = siteTitle?.trim()
            if (!title.isNullOrEmpty()) return title
            val host = normalizedBaseUrl?.let { url ->
                runCatching { URI(url).host }.getOrNull()
            }
            return if (!host.isNullOrEmpty()) host else baseUrlString
        }
}
