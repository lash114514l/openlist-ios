package com.openlist.android.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ArchiveContentNode(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("is_dir") val isDir: Boolean = false,
    val modified: String = "",
    val created: String = "",
    val sign: String = "",
    val thumb: String = "",
    val type: Int = 0,
    val children: List<ArchiveContentNode>? = emptyList(),
) {
    val id: String
        get() = "${if (isDir) "D" else "F"}|$name"

    val safeChildren: List<ArchiveContentNode>
        get() = children.orEmpty()

    fun toObject(): OpenListObject = OpenListObject(
        name = name,
        size = size,
        isDir = isDir,
        modified = modified,
        created = created,
        sign = sign,
        thumb = thumb,
        type = type,
    )
}

@Serializable
data class ArchiveMetaResponse(
    val comment: String = "",
    val encrypted: Boolean = false,
    val content: List<ArchiveContentNode>? = emptyList(),
    @SerialName("raw_url") val rawUrl: String = "",
    val sign: String = "",
) {
    val safeContent: List<ArchiveContentNode>
        get() = content.orEmpty()
}

@Serializable
data class ArchiveListResponse(
    val content: List<OpenListObject>? = emptyList(),
    val total: Long = 0L,
) {
    val safeContent: List<OpenListObject>
        get() = content.orEmpty()
}
