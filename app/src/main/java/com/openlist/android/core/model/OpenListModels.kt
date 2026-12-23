package com.openlist.android.core.model

import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class ApiEnvelope<T>(
    val code: Int = 0,
    val message: String = "",
    val data: T? = null,
)

enum class OpenListFileKind(val raw: Int) {
    UNKNOWN(0),
    FOLDER(1),
    VIDEO(2),
    AUDIO(3),
    TEXT(4),
    IMAGE(5);

    companion object {
        fun fromRaw(raw: Int): OpenListFileKind =
            entries.firstOrNull { it.raw == raw } ?: UNKNOWN
    }
}

enum class FilePreviewCategory {
    FOLDER,
    VIDEO,
    IMAGE,
    AUDIO,
    PDF,
    OFFICE,
    WEB,
    ARCHIVE,
    CODE,
    TEXT,
    OTHER;

    val isDocumentLike: Boolean
        get() = this in setOf(PDF, OFFICE, TEXT, CODE, WEB)
}

@Serializable
data class OpenListObject(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("is_dir") val isDir: Boolean = false,
    val modified: String = "",
    val created: String = "",
    val sign: String = "",
    val thumb: String = "",
    val type: Int = 0,
    @Transient val rawName: String? = null,
) {
    val wireName: String
        get() = rawName ?: name

    val id: String
        get() = "${if (isDir) "D" else "F"}|$wireName"

    val modifiedEpochMs: Long
        get() = Formatters.parseOpenListDateMs(modified)

    val createdEpochMs: Long
        get() = Formatters.parseOpenListDateMs(created)

    val category: FilePreviewCategory
        get() = PathUtils.detectCategory(name, isDir, type)

    val extension: String
        get() = PathUtils.fileExtension(name)

    val isFolder: Boolean
        get() = category == FilePreviewCategory.FOLDER

    val isVideo: Boolean
        get() = category == FilePreviewCategory.VIDEO

    val isImage: Boolean
        get() = category == FilePreviewCategory.IMAGE

    val isAudio: Boolean
        get() = category == FilePreviewCategory.AUDIO

    val isPdf: Boolean
        get() = category == FilePreviewCategory.PDF

    val isOffice: Boolean
        get() = category == FilePreviewCategory.OFFICE

    val isTextLike: Boolean
        get() = category == FilePreviewCategory.TEXT || category == FilePreviewCategory.CODE

    val isCode: Boolean
        get() = category == FilePreviewCategory.CODE

    val isWeb: Boolean
        get() = category == FilePreviewCategory.WEB

    val isArchive: Boolean
        get() = category == FilePreviewCategory.ARCHIVE

    val isMarkdown: Boolean
        get() = PathUtils.isMarkdown(name)

    val isJson: Boolean
        get() = PathUtils.isJson(name)

    val isDocumentLike: Boolean
        get() = category.isDocumentLike

    val isSubtitle: Boolean
        get() = !isFolder && PathUtils.isSubtitle(name)

    fun withDecryptedName(decrypted: String): OpenListObject =
        if (decrypted == name) this else copy(name = decrypted, rawName = wireName)
}

@Serializable
data class LoginTokenData(
    val token: String = "",
)

@Serializable
data class CurrentUserData(
    val id: Int? = null,
    val username: String? = null,
    @SerialName("base_path") val basePath: String? = null,
    val role: Int? = null,
)

@Serializable
data class FsListResponse(
    val content: List<OpenListObject>? = emptyList(),
    val total: Long = 0L,
    val readme: String = "",
    val header: String = "",
    val write: Boolean = false,
    val provider: String = "",
) {
    val safeContent: List<OpenListObject>
        get() = content.orEmpty()
}

@Serializable
data class FsGetResponse(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("is_dir") val isDir: Boolean = false,
    val modified: String = "",
    val created: String = "",
    val sign: String = "",
    val thumb: String = "",
    val type: Int = 0,
    @SerialName("raw_url") val rawUrl: String = "",
    val readme: String = "",
    val header: String = "",
    val provider: String = "",
    val related: List<OpenListObject>? = emptyList(),
) {
    val safeRelated: List<OpenListObject>
        get() = related.orEmpty()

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
data class SearchResultNode(
    val parent: String = "/",
    val name: String = "",
    @SerialName("is_dir") val isDir: Boolean = false,
    val size: Long = 0L,
    val type: Int = 0,
    @Transient val isFromVaultIndex: Boolean = false,
) {
    val fullPath: String
        get() = PathUtils.join(parent, name)

    val id: String
        get() = "${if (isDir) "D" else "F"}|$fullPath"

    fun toObject(): OpenListObject = OpenListObject(
        name = name,
        size = size,
        isDir = isDir,
        type = type,
    )
}

@Serializable
data class SearchPageResponse(
    val content: List<SearchResultNode>? = emptyList(),
    val total: Long = 0L,
) {
    val safeContent: List<SearchResultNode>
        get() = content.orEmpty()
}

@Serializable
data class TranscodePlayResponse(
    val transcode: Boolean = false,
    @SerialName("job_id") val jobId: String = "",
    @SerialName("master_url") val masterUrl: String = "",
    val profile: String = "",
    val reason: String = "",
)

@Serializable
data class DirNameItem(
    val name: String = "",
)

@Serializable
data class AdminStorageSummary(
    val id: Int = 0,
    @SerialName("mount_path") val mountPath: String = "",
    val driver: String = "",
    val disabled: Boolean = false,
    val addition: String = "{}",
)

@Serializable
data class AdminStorageListResponse(
    val content: List<AdminStorageSummary>? = emptyList(),
) {
    val safeContent: List<AdminStorageSummary>
        get() = content.orEmpty()
}

@Serializable
data class DirectLinkResponse(
    val url: String = "",
    val header: @Serializable(with = FlexibleHeaderMapSerializer::class) Map<String, List<String>>? = null,
) {
    val flatHeaders: Map<String, String>
        get() = buildMap {
            header?.forEach { (key, values) ->
                val first = values.firstOrNull { it.isNotEmpty() }
                if (first != null) {
                    put(key, first)
                }
            }
        }
}

/**
 * Resiliently decodes OpenList `link.header` maps where values may be arrays of strings,
 * single string primitives, or null entries across storage drivers.
 */
object FlexibleHeaderMapSerializer : KSerializer<Map<String, List<String>>> {
    private val delegate = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: Map<String, List<String>>) {
        delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): Map<String, List<String>> {
        if (decoder !is JsonDecoder) {
            return delegate.deserialize(decoder)
        }
        val element = decoder.decodeJsonElement()
        if (element !is JsonObject) return emptyMap()
        return buildMap {
            for ((key, rawVal) in element) {
                when (rawVal) {
                    is JsonArray -> {
                        val list = rawVal.mapNotNull { item ->
                            if (item is JsonPrimitive && item !is JsonNull) item.content else null
                        }
                        if (list.isNotEmpty()) put(key, list)
                    }
                    is JsonPrimitive -> {
                        if (rawVal !is JsonNull) put(key, listOf(rawVal.content))
                    }
                    else -> Unit
                }
            }
        }
    }
}
