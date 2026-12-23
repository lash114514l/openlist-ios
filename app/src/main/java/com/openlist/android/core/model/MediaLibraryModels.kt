package com.openlist.android.core.model

import com.openlist.android.core.util.PathUtils
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Decodes JSON strings, booleans, numbers, arrays, objects, or nulls into a String
 * so schema variations across OpenList/AList forks (e.g. `proxied` or `episodes`)
 * never abort response decoding.
 */
object LenientStringSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("LenientString", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: String) {
        encoder.encodeString(value)
    }

    override fun deserialize(decoder: Decoder): String {
        if (decoder !is JsonDecoder) {
            return decoder.decodeString()
        }
        return when (val element = decoder.decodeJsonElement()) {
            is JsonNull -> ""
            is JsonPrimitive -> element.content
            else -> element.toString()
        }
    }
}

@Serializable
data class MediaLibraryStatus(
    val enabled: Boolean = false,
    val types: List<String>? = emptyList(),
    @SerialName("thumb_path") val thumbPath: String = "/imgs",
    @SerialName("proxy_cover") val proxyCover: Boolean = false,
) {
    val safeTypes: List<String>
        get() = types.orEmpty()
}

@Serializable
data class MediaEpisodeInfo(
    @SerialName("file_name") val fileName: String = "",
    val index: Int = 0,
    val title: String = "",
    val season: Int? = null,
) {
    val id: String
        get() = "${season ?: 1}-$index-$fileName"
}

@Serializable
data class MediaLibraryItem(
    val id: Long = 0L,
    @SerialName("media_type") val mediaType: String = "video",
    @SerialName("file_name") val fileName: String = "",
    @SerialName("file_size") val fileSize: Long = 0L,
    @SerialName("scraped_name") val scrapedName: String = "",
    val description: String = "",
    val cover: String = "",
    @SerialName("release_date") val releaseDate: String = "",
    val rating: Double = 0.0,
    val genre: String = "",
    val plot: String = "",
    @SerialName("video_type") val videoType: String = "",
    @SerialName("is_folder") val isFolder: Boolean = false,
    @SerialName("folder_path") val folderPath: String = "/",
    @SerialName("episodes")
    @Serializable(with = LenientStringSerializer::class)
    val episodesRaw: String = "",
) {
    val displayTitle: String
        get() = scrapedName.ifEmpty { fileName }

    val displayYear: String
        get() = releaseDate.take(4)

    val fullPath: String
        get() = PathUtils.join(folderPath, fileName)

    fun parsedEpisodes(): List<MediaEpisodeInfo> {
        if (episodesRaw.isBlank()) return emptyList()
        return runCatching {
            episodeJson.decodeFromString(
                ListSerializer(MediaEpisodeInfo.serializer()),
                episodesRaw,
            )
        }.getOrDefault(emptyList())
    }

    companion object {
        @OptIn(ExperimentalSerializationApi::class)
        private val episodeJson = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            isLenient = true
            explicitNulls = false
        }
    }
}

@Serializable
data class MediaListPageResponse(
    val content: List<MediaLibraryItem>? = emptyList(),
    val total: Long = 0L,
) {
    val safeContent: List<MediaLibraryItem>
        get() = content.orEmpty()
}

@Serializable
data class MediaStreamUrlResponse(
    val url: String = "",
    val path: String = "",
    val name: String = "",
    @Serializable(with = LenientStringSerializer::class)
    val proxied: String = "",
)

@Serializable
data class MediaProgressResponse(
    @SerialName("is_favorite") val isFavorite: Boolean = false,
)
