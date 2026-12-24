package com.openlist.android.data.network

import com.openlist.android.core.model.AdminStorageListResponse
import com.openlist.android.core.model.AdminStorageSummary
import com.openlist.android.core.model.ApiEnvelope
import com.openlist.android.core.model.ArchiveListResponse
import com.openlist.android.core.model.ArchiveMetaResponse
import com.openlist.android.core.model.CurrentUserData
import com.openlist.android.core.model.DirNameItem
import com.openlist.android.core.model.DirectLinkResponse
import com.openlist.android.core.model.FsGetResponse
import com.openlist.android.core.model.FsListResponse
import com.openlist.android.core.model.LoginTokenData
import com.openlist.android.core.model.MediaLibraryItem
import com.openlist.android.core.model.MediaLibraryStatus
import com.openlist.android.core.model.MediaListPageResponse
import com.openlist.android.core.model.MediaProgressResponse
import com.openlist.android.core.model.MediaStreamUrlResponse
import com.openlist.android.core.model.SearchPageResponse
import com.openlist.android.core.model.TranscodePlayResponse
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.PathUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed class OpenListApiError(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class InvalidUrl(msg: String) : OpenListApiError(msg)
    class Unauthorized(msg: String) : OpenListApiError(msg)
    class TwoFactorRequired(msg: String) : OpenListApiError(msg)
    class PasswordRequired(val path: String, msg: String = "需要访问密码") : OpenListApiError(msg)
    class ArchivePasswordRequired(msg: String) : OpenListApiError(msg)
    class HttpStatus(val statusCode: Int, msg: String) : OpenListApiError(msg)
    class ServerError(val code: Int, msg: String) : OpenListApiError(msg)
    class NetworkError(msg: String, cause: Throwable? = null) : OpenListApiError(msg, cause)
}

class OpenListApi(
    val baseUrl: String,
    token: String = "",
    private val client: OkHttpClient = defaultClient,
    private val transferClient: OkHttpClient = Companion.transferClient,
) {
    val token: String = token.trim()

    private val normalizedBaseUrl: String =
        PathUtils.normalizeServerBaseUrl(baseUrl) ?: baseUrl.trim().trimEnd('/')

    companion object {
        const val STATIC_HASH_SALT: String = "https://github.com/alist-org/alist"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
        private val RETRYABLE_STATUS_CODES = setOf(429, 502, 503, 504)
        private val RETRYABLE_POST_ENDPOINTS = setOf(
            "/api/fs/list",
            "/api/fs/get",
            "/api/fs/link",
            "/api/fs/search",
        )
        private const val RETRY_DELAY_MS: Long = 250L
        private const val UPLOAD_BUFFER_SIZE: Int = 64 * 1024

        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .dispatcher(
                    Dispatcher().apply {
                        maxRequests = 64
                        maxRequestsPerHost = 10
                    },
                )
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        val transferClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .dispatcher(
                    Dispatcher().apply {
                        maxRequests = 32
                        maxRequestsPerHost = 4
                    },
                )
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(3600, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        @OptIn(ExperimentalSerializationApi::class)
        val json: Json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
            isLenient = true
            explicitNulls = false
        }

        fun hashPassword(password: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest("$password-$STATIC_HASH_SALT".toByteArray(Charsets.UTF_8))
            val out = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                out.append(HEX_CHARS[v ushr 4])
                out.append(HEX_CHARS[v and 0x0F])
            }
            return out.toString()
        }

        private val HEX_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
        )
    }

    @Serializable
    private data class LoginHashRequest(
        val username: String,
        val password: String,
        @SerialName("otp_code") val otpCode: String = "",
    )

    @Serializable
    private data class FsListRequest(
        val path: String,
        val password: String = "",
        val page: Int = 1,
        @SerialName("per_page") val perPage: Int = 0,
        val refresh: Boolean = false,
    )

    @Serializable
    private data class FsGetRequest(
        val path: String,
        val password: String = "",
    )

    @Serializable
    private data class FsSearchRequest(
        val parent: String = "/",
        val keywords: String,
        val scope: Int = 0,
        val page: Int = 1,
        @SerialName("per_page") val perPage: Int = 60,
        val password: String = "",
    )

    @Serializable
    private data class PathOnlyRequest(
        val path: String,
    )

    @Serializable
    private data class RenameRequest(
        val path: String,
        val name: String,
    )

    @Serializable
    private data class RemoveRequest(
        val dir: String,
        val names: List<String>,
    )

    @Serializable
    private data class MoveRequest(
        @SerialName("src_dir") val srcDir: String,
        @SerialName("dst_dir") val dstDir: String,
        val names: List<String>,
    )

    @Serializable
    private data class MediaFavoriteRequest(
        @SerialName("item_id") val itemId: Long,
        @SerialName("episode_index") val episodeIndex: Int = 0,
        @SerialName("favorite") val favorite: Boolean,
    )

    @Serializable
    private data class ArchiveMetaRequest(
        val path: String,
        val password: String = "",
        val refresh: Boolean = false,
        @SerialName("archive_pass") val archivePass: String = "",
    )

    @Serializable
    private data class ArchiveListRequest(
        val path: String,
        @SerialName("inner_path") val innerPath: String = "/",
        val password: String = "",
        val page: Int = 1,
        @SerialName("per_page") val perPage: Int = 0,
        val refresh: Boolean = false,
        @SerialName("archive_pass") val archivePass: String = "",
    )

    suspend fun pingLatencyMs(): Long? {
        val url = buildEndpointUrl("/ping")
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        val request = Request.Builder().url(httpUrl).get().build()
        val startNs = System.nanoTime()
        return try {
            executeCancellable(client, request) { response ->
                if (response.isSuccessful) {
                    maxOf(1L, (System.nanoTime() - startNs) / 1_000_000L)
                } else {
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getPublicSettings(): Map<String, String> {
        val obj = requestApi(
            method = "GET",
            endpoint = "/api/public/settings",
            dataSerializer = JsonObject.serializer(),
            allowNullData = true,
            includeAuth = false,
        ) ?: return emptyMap()

        return buildMap(obj.size) {
            for ((k, v) in obj) {
                when (v) {
                    is JsonNull -> continue
                    is JsonPrimitive -> put(k, v.content)
                    else -> put(k, v.toString())
                }
            }
        }
    }

    suspend fun loginHash(
        username: String,
        password: String,
        otpCode: String = "",
    ): String {
        val hashedBody = json.encodeToString(
            LoginHashRequest.serializer(),
            LoginHashRequest(
                username = username,
                password = hashPassword(password),
                otpCode = otpCode,
            ),
        )
        val envelope = try {
            val hashedEnvelope = requestEnvelope(
                method = "POST",
                endpoint = "/api/auth/login/hash",
                jsonBody = hashedBody,
                dataSerializer = LoginTokenData.serializer(),
                includeAuth = false,
            )
            if (hashedEnvelope.code == 404 || hashedEnvelope.code == 405) {
                requestPlainLoginEnvelope(username = username, password = password, otpCode = otpCode)
            } else {
                hashedEnvelope
            }
        } catch (e: OpenListApiError.HttpStatus) {
            if (e.statusCode == 404 || e.statusCode == 405) {
                requestPlainLoginEnvelope(username = username, password = password, otpCode = otpCode)
            } else {
                throw e
            }
        }

        if (envelope.code == 402 || isTwoFactorMessage(envelope.message)) {
            throw OpenListApiError.TwoFactorRequired(
                envelope.message.ifBlank { "需要两步验证码" },
            )
        }
        checkEnvelopeCode(envelope)
        val tokenValue = envelope.data?.token?.trim().orEmpty()
        if (tokenValue.isEmpty()) {
            throw OpenListApiError.ServerError(envelope.code, "登录响应缺少 token")
        }
        return tokenValue
    }

    private suspend fun requestPlainLoginEnvelope(
        username: String,
        password: String,
        otpCode: String,
    ): ApiEnvelope<LoginTokenData> {
        val plainBody = json.encodeToString(
            LoginHashRequest.serializer(),
            LoginHashRequest(
                username = username,
                password = password,
                otpCode = otpCode,
            ),
        )
        return requestEnvelope(
            method = "POST",
            endpoint = "/api/auth/login",
            jsonBody = plainBody,
            dataSerializer = LoginTokenData.serializer(),
            includeAuth = false,
        )
    }

    suspend fun getMe(): CurrentUserData {
        return requestApi(
            method = "GET",
            endpoint = "/api/me",
            dataSerializer = CurrentUserData.serializer(),
            allowNullData = false,
        ) ?: CurrentUserData()
    }

    suspend fun listDirectory(
        path: String,
        password: String = "",
        refresh: Boolean = false,
    ): FsListResponse {
        val normalized = PathUtils.normalizePath(path)
        val envelope = requestEnvelope(
            method = "POST",
            endpoint = "/api/fs/list",
            jsonBody = json.encodeToString(
                FsListRequest.serializer(),
                FsListRequest(
                    path = normalized,
                    password = password,
                    page = 1,
                    perPage = 0,
                    refresh = refresh,
                ),
            ),
            dataSerializer = FsListResponse.serializer(),
        )

        if (envelope.code == 403) {
            if (isPasswordMessage(envelope.message)) {
                throw OpenListApiError.PasswordRequired(
                    path = normalized,
                    msg = envelope.message.ifBlank { "需要访问密码" },
                )
            }
            if (refresh && isRefreshPermissionMessage(envelope.message)) {
                return listDirectory(path = normalized, password = password, refresh = false)
            }
        }

        checkEnvelopeCode(envelope)
        return envelope.data ?: FsListResponse()
    }

    suspend fun getFile(
        path: String,
        password: String = "",
    ): FsGetResponse {
        val normalized = PathUtils.normalizePath(path)
        val envelope = requestEnvelope(
            method = "POST",
            endpoint = "/api/fs/get",
            jsonBody = json.encodeToString(
                FsGetRequest.serializer(),
                FsGetRequest(path = normalized, password = password),
            ),
            dataSerializer = FsGetResponse.serializer(),
        )

        if (envelope.code == 403 && isPasswordMessage(envelope.message)) {
            throw OpenListApiError.PasswordRequired(
                path = normalized,
                msg = envelope.message.ifBlank { "需要访问密码" },
            )
        }

        checkEnvelopeCode(envelope)
        return envelope.data
            ?: throw OpenListApiError.ServerError(envelope.code, "文件信息响应为空")
    }

    suspend fun search(
        parent: String = "/",
        keywords: String,
        scope: Int = 0,
        page: Int = 1,
        perPage: Int = 60,
        password: String = "",
    ): SearchPageResponse {
        val normalized = PathUtils.normalizePath(parent)
        return requestApi(
            method = "POST",
            endpoint = "/api/fs/search",
            jsonBody = json.encodeToString(
                FsSearchRequest.serializer(),
                FsSearchRequest(
                    parent = normalized,
                    keywords = keywords,
                    scope = scope,
                    page = page.coerceAtLeast(1),
                    perPage = perPage.coerceAtLeast(1),
                    password = password,
                ),
            ),
            dataSerializer = SearchPageResponse.serializer(),
            allowNullData = true,
        ) ?: SearchPageResponse()
    }

    suspend fun requestTranscode(path: String): TranscodePlayResponse {
        val normalized = PathUtils.normalizePath(path)
        return requestApi(
            method = "POST",
            endpoint = "/api/fs/transcode/play",
            jsonBody = json.encodeToString(
                PathOnlyRequest.serializer(),
                PathOnlyRequest(path = normalized),
            ),
            dataSerializer = TranscodePlayResponse.serializer(),
            allowNullData = true,
        ) ?: TranscodePlayResponse()
    }

    suspend fun mkdir(path: String) {
        val normalized = PathUtils.normalizePath(path)
        requestApi(
            method = "POST",
            endpoint = "/api/fs/mkdir",
            jsonBody = json.encodeToString(
                PathOnlyRequest.serializer(),
                PathOnlyRequest(path = normalized),
            ),
            dataSerializer = JsonElement.serializer(),
            allowNullData = true,
        )
    }

    suspend fun rename(path: String, newName: String) {
        val normalized = PathUtils.normalizePath(path)
        requestApi(
            method = "POST",
            endpoint = "/api/fs/rename",
            jsonBody = json.encodeToString(
                RenameRequest.serializer(),
                RenameRequest(path = normalized, name = newName),
            ),
            dataSerializer = JsonElement.serializer(),
            allowNullData = true,
        )
    }

    suspend fun remove(dir: String, names: List<String>) {
        val normalized = PathUtils.normalizePath(dir)
        requestApi(
            method = "POST",
            endpoint = "/api/fs/remove",
            jsonBody = json.encodeToString(
                RemoveRequest.serializer(),
                RemoveRequest(dir = normalized, names = names),
            ),
            dataSerializer = JsonElement.serializer(),
            allowNullData = true,
        )
    }

    suspend fun move(srcDir: String, dstDir: String, names: List<String>) {
        requestApi(
            method = "POST",
            endpoint = "/api/fs/move",
            jsonBody = json.encodeToString(
                MoveRequest.serializer(),
                MoveRequest(
                    srcDir = PathUtils.normalizePath(srcDir),
                    dstDir = PathUtils.normalizePath(dstDir),
                    names = names,
                ),
            ),
            dataSerializer = JsonElement.serializer(),
            allowNullData = true,
        )
    }

    suspend fun listDirs(path: String, password: String = ""): List<String> {
        val normalized = PathUtils.normalizePath(path)
        val envelope = requestEnvelope(
            method = "POST",
            endpoint = "/api/fs/dirs",
            jsonBody = json.encodeToString(
                FsGetRequest.serializer(),
                FsGetRequest(path = normalized, password = password),
            ),
            dataSerializer = ListSerializer(DirNameItem.serializer()),
        )
        if (envelope.code == 403 && isPasswordMessage(envelope.message)) {
            throw OpenListApiError.PasswordRequired(
                path = normalized,
                msg = envelope.message.ifBlank { "需要访问密码" },
            )
        }
        checkEnvelopeCode(envelope)
        return envelope.data.orEmpty().map { it.name }
    }

    suspend fun uploadBytes(
        remotePath: String,
        bytes: ByteArray,
        overwrite: Boolean = true,
        asTask: Boolean = false,
    ) {
        val url = buildEndpointUrl("/api/fs/put")
        val httpUrl = url.toHttpUrlOrNull() ?: throw OpenListApiError.InvalidUrl("无效上传地址: $url")
        val encodedFilePath = PathUtils.encodePathSegments(remotePath)

        val requestBuilder = Request.Builder()
            .url(httpUrl)
            .header("Accept", "application/json")
            .header("File-Path", encodedFilePath)
            .header("Overwrite", if (overwrite) "true" else "false")
            .header("As-Task", if (asTask) "true" else "false")
            .header("Content-Length", bytes.size.toString())
            .put(bytes.toRequestBody(OCTET_STREAM_MEDIA_TYPE))

        if (token.isNotEmpty()) {
            requestBuilder.header("Authorization", token)
        }

        executeUploadRequest(requestBuilder.build())
    }

    suspend fun uploadFile(
        remotePath: String,
        file: File,
        overwrite: Boolean = true,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        asTask: Boolean = false,
    ) {
        val url = buildEndpointUrl("/api/fs/put")
        val httpUrl = url.toHttpUrlOrNull() ?: throw OpenListApiError.InvalidUrl("无效上传地址: $url")
        val encodedFilePath = PathUtils.encodePathSegments(remotePath)
        val totalBytes = file.length()
        val coroutineContext = currentCoroutineContext()

        val streamingBody = object : RequestBody() {
            override fun contentType() = OCTET_STREAM_MEDIA_TYPE
            override fun contentLength(): Long = totalBytes
            override fun writeTo(sink: BufferedSink) {
                FileInputStream(file).use { input ->
                    val buffer = ByteArray(UPLOAD_BUFFER_SIZE)
                    var uploaded = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (read > 0) {
                            sink.write(buffer, 0, read)
                            uploaded += read
                            onProgress(uploaded, totalBytes)
                        }
                    }
                    sink.flush()
                }
            }
        }

        val requestBuilder = Request.Builder()
            .url(httpUrl)
            .header("Accept", "application/json")
            .header("File-Path", encodedFilePath)
            .header("Overwrite", if (overwrite) "true" else "false")
            .header("As-Task", if (asTask) "true" else "false")
            .put(streamingBody)

        if (token.isNotEmpty()) {
            requestBuilder.header("Authorization", token)
        }

        executeUploadRequest(requestBuilder.build())
    }

    suspend fun getMediaStatus(): MediaLibraryStatus {
        return requestApi(
            method = "GET",
            endpoint = "/api/public/media_status",
            dataSerializer = MediaLibraryStatus.serializer(),
            allowNullData = true,
            includeAuth = false,
        ) ?: MediaLibraryStatus()
    }

    suspend fun listMedia(
        mediaType: String = "video",
        page: Int = 1,
        pageSize: Int = 40,
        keyword: String = "",
    ): MediaListPageResponse {
        val query = buildMap {
            put("media_type", mediaType)
            put("page", page.coerceAtLeast(1).toString())
            put("page_size", pageSize.coerceAtLeast(1).toString())
            if (keyword.isNotBlank()) {
                put("keyword", keyword)
            }
        }
        return requestApi(
            method = "GET",
            endpoint = "/api/fs/media/list",
            queryParams = query,
            dataSerializer = MediaListPageResponse.serializer(),
            allowNullData = true,
        ) ?: MediaListPageResponse()
    }

    suspend fun getMediaStreamUrl(
        id: Long,
        episode: Int = 0,
    ): MediaStreamUrlResponse {
        return requestApi(
            method = "GET",
            endpoint = "/api/fs/media/stream_url",
            queryParams = mapOf(
                "id" to id.toString(),
                "episode" to episode.toString(),
            ),
            dataSerializer = MediaStreamUrlResponse.serializer(),
            allowNullData = false,
        ) ?: MediaStreamUrlResponse()
    }

    suspend fun setMediaFavorite(
        itemId: Long,
        episodeIndex: Int = 0,
        favorite: Boolean,
    ) {
        requestApi(
            method = "POST",
            endpoint = "/api/fs/media/favorite",
            jsonBody = json.encodeToString(
                MediaFavoriteRequest.serializer(),
                MediaFavoriteRequest(
                    itemId = itemId,
                    episodeIndex = episodeIndex,
                    favorite = favorite,
                ),
            ),
            dataSerializer = JsonElement.serializer(),
            allowNullData = true,
        )
    }

    suspend fun getMediaProgress(
        itemId: Long,
        episodeIndex: Int = 0,
    ): Boolean {
        val data = requestApi(
            method = "GET",
            endpoint = "/api/fs/media/progress",
            queryParams = mapOf(
                "item_id" to itemId.toString(),
                "episode_index" to episodeIndex.toString(),
            ),
            dataSerializer = MediaProgressResponse.serializer(),
            allowNullData = true,
        )
        return data?.isFavorite ?: false
    }

    fun mediaCoverUrl(
        item: MediaLibraryItem,
        status: MediaLibraryStatus?,
    ): String? {
        val cover = item.cover.trim()
        if (cover.isEmpty()) return null

        val isAbsoluteOrProtocolRelative = cover.startsWith("http://", ignoreCase = true) ||
            cover.startsWith("https://", ignoreCase = true) ||
            cover.startsWith("//")
        if (isAbsoluteOrProtocolRelative) {
            val resolvedAbsolute = PathUtils.resolveMediaUrl(cover, normalizedBaseUrl) ?: cover
            return if (status?.proxyCover == true) {
                val base = buildEndpointUrl("/api/public/media/proxy").toHttpUrlOrNull()
                    ?: return resolvedAbsolute
                base.newBuilder()
                    .addQueryParameter("url", resolvedAbsolute)
                    .build()
                    .toString()
            } else {
                resolvedAbsolute
            }
        }

        if (cover.startsWith("/api/")) {
            return PathUtils.resolveMediaUrl(cover, normalizedBaseUrl)
        }

        // OpenList `/api/public/media/thumb` joins `thumb_path` server-side; pass `item.cover` directly
        // to avoid double-prefixing (matching iOS MediaLibraryView.resolvedCoverURL).
        val base = buildEndpointUrl("/api/public/media/thumb").toHttpUrlOrNull() ?: return null
        return base.newBuilder()
            .addQueryParameter("path", cover)
            .build()
            .toString()
    }

    suspend fun listAdminStorages(): List<AdminStorageSummary> {
        val data = requestApi(
            method = "GET",
            endpoint = "/api/admin/storage/list",
            dataSerializer = AdminStorageListResponse.serializer(),
            allowNullData = true,
        )
        return data?.safeContent.orEmpty()
    }

    suspend fun getDirectLink(path: String): DirectLinkResponse {
        val normalized = PathUtils.normalizePath(path)
        return requestApi(
            method = "POST",
            endpoint = "/api/fs/link",
            jsonBody = json.encodeToString(
                PathOnlyRequest.serializer(),
                PathOnlyRequest(path = normalized),
            ),
            dataSerializer = DirectLinkResponse.serializer(),
            allowNullData = false,
        ) ?: DirectLinkResponse()
    }

    suspend fun getArchiveExtensions(): List<String> {
        return requestApi(
            method = "GET",
            endpoint = "/api/public/archive_extensions",
            dataSerializer = ListSerializer(String.serializer()),
            allowNullData = true,
            includeAuth = false,
        ).orEmpty()
    }

    suspend fun fetchArchiveMeta(
        path: String,
        password: String = "",
        refresh: Boolean = false,
        archivePass: String = "",
    ): ArchiveMetaResponse {
        val normalized = PathUtils.normalizePath(path)
        val envelope = requestEnvelope(
            method = "POST",
            endpoint = "/api/fs/archive/meta",
            jsonBody = json.encodeToString(
                ArchiveMetaRequest.serializer(),
                ArchiveMetaRequest(
                    path = normalized,
                    password = password,
                    refresh = refresh,
                    archivePass = archivePass,
                ),
            ),
            dataSerializer = ArchiveMetaResponse.serializer(),
        )
        if (envelope.code == 202) {
            throw OpenListApiError.ArchivePasswordRequired(
                envelope.message.ifBlank { "压缩包需要解压密码" },
            )
        }
        if (envelope.code == 403 && isPasswordMessage(envelope.message)) {
            throw OpenListApiError.PasswordRequired(
                path = normalized,
                msg = envelope.message.ifBlank { "需要访问密码" },
            )
        }
        checkEnvelopeCode(envelope)
        return envelope.data ?: ArchiveMetaResponse()
    }

    suspend fun fetchArchiveList(
        path: String,
        innerPath: String = "/",
        password: String = "",
        refresh: Boolean = false,
        archivePass: String = "",
    ): ArchiveListResponse {
        val normalized = PathUtils.normalizePath(path)
        val normalizedInner = PathUtils.normalizePath(innerPath)
        val envelope = requestEnvelope(
            method = "POST",
            endpoint = "/api/fs/archive/list",
            jsonBody = json.encodeToString(
                ArchiveListRequest.serializer(),
                ArchiveListRequest(
                    path = normalized,
                    innerPath = normalizedInner,
                    password = password,
                    refresh = refresh,
                    archivePass = archivePass,
                ),
            ),
            dataSerializer = ArchiveListResponse.serializer(),
        )
        if (envelope.code == 202) {
            throw OpenListApiError.ArchivePasswordRequired(
                envelope.message.ifBlank { "压缩包需要解压密码" },
            )
        }
        if (envelope.code == 403 && isPasswordMessage(envelope.message)) {
            throw OpenListApiError.PasswordRequired(
                path = normalized,
                msg = envelope.message.ifBlank { "需要访问密码" },
            )
        }
        checkEnvelopeCode(envelope)
        return envelope.data ?: ArchiveListResponse()
    }

    fun archiveExtractUrl(
        archivePath: String,
        innerPath: String,
        archivePass: String = "",
        sign: String = "",
        baseRawUrl: String? = null,
    ): String {
        val normalizedInner = PathUtils.normalizePath(innerPath)
        val resolvedBase = baseRawUrl
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { raw -> PathUtils.resolveMediaUrl(raw, normalizedBaseUrl) }
            ?.toHttpUrlOrNull()

        val urlBuilder = if (resolvedBase != null && resolvedBase.encodedPath.contains("/ae/")) {
            resolvedBase.newBuilder()
        } else {
            val encodedArchivePath = PathUtils.encodePathSegments(archivePath)
            val fallbackUrl = PathUtils.apiUrl(normalizedBaseUrl, "/ae$encodedArchivePath")
            val parsed = fallbackUrl.toHttpUrlOrNull()
                ?: return buildArchiveUrlFallback(fallbackUrl, normalizedInner, archivePass, sign)
            parsed.newBuilder()
        }

        urlBuilder.setQueryParameter("inner", normalizedInner)
        if (archivePass.isNotEmpty()) {
            // Required by OpenList /ae backend for authenticated in-app extraction fetch;
            // callers exposing URLs to clipboard/share MUST use archiveShareUrl or PathUtils.sanitizedShareUrl.
            urlBuilder.setQueryParameter("pass", archivePass)
        }
        if (sign.isNotEmpty()) {
            urlBuilder.setQueryParameter("sign", sign)
        }
        return urlBuilder.build().toString()
    }

    /**
     * Builds a share/copy-safe archive member URL with any `pass` / `archive_pass` query parameters
     * stripped via [PathUtils.sanitizedShareUrl] (V-18a).
     */
    fun archiveShareUrl(
        archivePath: String,
        innerPath: String,
        sign: String = "",
        baseRawUrl: String? = null,
    ): String = PathUtils.sanitizedShareUrl(
        archiveExtractUrl(
            archivePath = archivePath,
            innerPath = innerPath,
            archivePass = "",
            sign = sign,
            baseRawUrl = baseRawUrl,
        ),
    )

    suspend fun downloadData(
        url: String,
        maxBytes: Long = 50L * 1024L * 1024L,
    ): ByteArray {
        val resolvedUrl = resolveTransferUrl(url)
        val headers = authHeadersForUrl(resolvedUrl)
        val result = try {
            BoundedRangeFetcher.fetchBounded(
                client = transferClient,
                url = resolvedUrl,
                headers = headers,
                maxBytes = maxBytes,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw OpenListApiError.NetworkError(e.message ?: "下载失败", e)
        }

        if (result.statusCode !in 200..299) {
            throw OpenListApiError.HttpStatus(
                result.statusCode,
                "下载失败 (HTTP ${result.statusCode})",
            )
        }
        return result.data
    }

    suspend fun fetchRangeBytes(
        url: String,
        maxBytes: Long,
    ): Pair<ByteArray, Boolean> {
        if (maxBytes <= 0L) return ByteArray(0) to false
        val resolvedUrl = resolveTransferUrl(url)
        val headers = buildMap {
            putAll(authHeadersForUrl(resolvedUrl))
            put("Range", "bytes=0-${maxBytes - 1}")
        }
        val result = try {
            BoundedRangeFetcher.fetchBounded(
                client = transferClient,
                url = resolvedUrl,
                headers = headers,
                maxBytes = maxBytes,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: BoundedFetchException) {
            throw OpenListApiError.NetworkError(e.message ?: "范围请求超出限制", e)
        } catch (e: IOException) {
            throw OpenListApiError.NetworkError(e.message ?: "范围请求失败", e)
        }

        if (result.statusCode == 416) {
            val contentRange = result.contentRange?.trim().orEmpty()
            if (contentRange.endsWith("*/0") || contentRange.contains("*/0")) {
                return ByteArray(0) to false
            }
            throw OpenListApiError.HttpStatus(416, "Range Not Satisfiable ($contentRange)")
        }

        if (result.statusCode != 200 && result.statusCode != 206) {
            throw OpenListApiError.HttpStatus(
                result.statusCode,
                "范围请求失败 (HTTP ${result.statusCode})",
            )
        }

        val totalFromContentRange = parseContentRangeTotal(result.contentRange)
        val exceededRequested = result.data.size.toLong() > maxBytes
        val data = if (exceededRequested) result.data.copyOf(maxBytes.toInt()) else result.data
        val unknownTotalPartial = result.statusCode == 206 &&
            totalFromContentRange == null &&
            data.size.toLong() >= maxBytes
        val truncated = result.hitLimit ||
            exceededRequested ||
            unknownTotalPartial ||
            (totalFromContentRange != null && totalFromContentRange > data.size.toLong()) ||
            (result.contentLength != null && result.contentLength > data.size.toLong())

        return data to truncated
    }

    suspend fun warmUpByteRangeIfNeeded(
        url: String,
        maxAttempts: Int = 3,
    ) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        val lowered = trimmed.lowercase(Locale.ROOT)
        if (lowered.startsWith("file://")) return
        val pathWithoutQuery = lowered.substringBefore('?').substringBefore('#')
        if (pathWithoutQuery.endsWith(".m3u8")) return
        val resolvedUrl = resolveTransferUrl(trimmed)
        val httpUrl = resolvedUrl.toHttpUrlOrNull() ?: return

        val headers = authHeadersForUrl(resolvedUrl)
        val attempts = maxAttempts.coerceAtLeast(1)
        for (attempt in 1..attempts) {
            currentCoroutineContext().ensureActive()
            val reqBuilder = Request.Builder()
                .url(httpUrl)
                .get()
                .header("Range", "bytes=0-1")
            for ((k, v) in headers) {
                reqBuilder.header(k, v)
            }
            val statusCode = try {
                executeCancellableWithCall(client, reqBuilder.build()) { response, call ->
                    val code = response.code
                    if (code != 206) {
                        // Cancel immediately so a 200-OK full-file response is not drained.
                        call.cancel()
                    }
                    code
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.d(
                    "Network",
                    "Warmup attempt $attempt failed for ${AppLogger.safeUrlString(resolvedUrl)}: ${e.message}",
                )
                return
            }
            if (statusCode == 206) return
            if (statusCode != 200) {
                AppLogger.d(
                    "Network",
                    "Warmup attempt $attempt got HTTP $statusCode for ${AppLogger.safeUrlString(resolvedUrl)}; stopping",
                )
                return
            }
            AppLogger.d(
                "Network",
                "Warmup attempt $attempt got HTTP 200 for Range:0-1 on ${AppLogger.safeUrlString(resolvedUrl)}; retrying",
            )
            if (attempt < attempts) {
                delay(200L * attempt)
            }
        }
    }

    fun authHeadersForUrl(url: String): Map<String, String> {
        if (token.isEmpty()) return emptyMap()
        return if (PathUtils.isSameOrigin(url, normalizedBaseUrl)) {
            mapOf("Authorization" to token)
        } else {
            emptyMap()
        }
    }

    private fun resolveTransferUrl(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return trimmed
        return if (trimmed.startsWith("/") || trimmed.startsWith("//") || !trimmed.contains("://")) {
            PathUtils.resolveMediaUrl(trimmed, normalizedBaseUrl) ?: trimmed
        } else {
            trimmed
        }
    }

    private suspend fun executeUploadRequest(request: Request) {
        val (statusCode, bodyText) = try {
            executeCancellable(transferClient, request) { response ->
                response.code to (response.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw OpenListApiError.NetworkError(e.message ?: "上传失败", e)
        }

        if (statusCode == 401) {
            val parsedMsg = extractEnvelopeMessage(bodyText)
            throw OpenListApiError.Unauthorized(parsedMsg.ifBlank { "登录已过期，请重新登录" })
        }
        if (statusCode == 402) {
            val parsedMsg = extractEnvelopeMessage(bodyText)
            throw OpenListApiError.TwoFactorRequired(parsedMsg.ifBlank { "需要两步验证" })
        }
        if (statusCode !in 200..299) {
            val envelope = if (bodyText.isNotBlank()) {
                runCatching {
                    json.decodeFromString(ApiEnvelope.serializer(JsonElement.serializer()), bodyText)
                }.getOrNull()
            } else {
                null
            }
            if (envelope != null && envelope.code != 0) {
                checkEnvelopeCode(envelope)
            }
            val parsedMsg = extractEnvelopeMessage(bodyText)
            throw OpenListApiError.HttpStatus(
                statusCode,
                parsedMsg.ifBlank { "上传失败 (HTTP $statusCode)" },
            )
        }
        if (bodyText.isNotBlank()) {
            val envelope = runCatching {
                json.decodeFromString(ApiEnvelope.serializer(JsonElement.serializer()), bodyText)
            }.getOrNull()
            if (envelope != null) {
                checkEnvelopeCode(envelope)
            }
        }
    }

    private suspend fun <T> requestApi(
        method: String,
        endpoint: String,
        queryParams: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        dataSerializer: KSerializer<T>,
        allowNullData: Boolean = true,
        includeAuth: Boolean = true,
    ): T? {
        val envelope = requestEnvelope(
            method = method,
            endpoint = endpoint,
            queryParams = queryParams,
            jsonBody = jsonBody,
            dataSerializer = dataSerializer,
            includeAuth = includeAuth,
        )
        checkEnvelopeCode(envelope)
        if (!allowNullData && envelope.data == null) {
            throw OpenListApiError.ServerError(envelope.code, "服务端返回空数据")
        }
        return envelope.data
    }

    private suspend fun <T> requestEnvelope(
        method: String,
        endpoint: String,
        queryParams: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        dataSerializer: KSerializer<T>,
        includeAuth: Boolean = true,
    ): ApiEnvelope<T> {
        val rawUrl = buildEndpointUrl(endpoint)
        val parsed = rawUrl.toHttpUrlOrNull()
            ?: throw OpenListApiError.InvalidUrl("无效服务端地址: $rawUrl")

        val finalUrl = if (queryParams.isEmpty()) {
            parsed
        } else {
            parsed.newBuilder().apply {
                for ((k, v) in queryParams) {
                    addQueryParameter(k, v)
                }
            }.build()
        }

        val requestBuilder = Request.Builder()
            .url(finalUrl)
            .header("Accept", "application/json")

        if (includeAuth && token.isNotEmpty()) {
            requestBuilder.header("Authorization", token)
        }

        when (method.uppercase(Locale.ROOT)) {
            "GET" -> requestBuilder.get()
            "POST" -> requestBuilder.post((jsonBody ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            "PUT" -> requestBuilder.put((jsonBody ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            "DELETE" -> requestBuilder.delete(jsonBody?.toRequestBody(JSON_MEDIA_TYPE))
            else -> requestBuilder.method(method, jsonBody?.toRequestBody(JSON_MEDIA_TYPE))
        }

        val request = requestBuilder.build()
        val retryable = isRetryableRequest(method, endpoint)
        val maxAttempts = if (retryable) 2 else 1

        var lastIoError: IOException? = null
        for (attempt in 1..maxAttempts) {
            currentCoroutineContext().ensureActive()
            val responsePair = try {
                executeCancellable(client, request) { response ->
                    response.code to (response.body?.string().orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lastIoError = e
                if (attempt < maxAttempts) {
                    AppLogger.w(
                        "Network",
                        "Retry $method $endpoint after IO error: ${e.message}",
                    )
                    delay(RETRY_DELAY_MS)
                    continue
                }
                throw OpenListApiError.NetworkError(e.message ?: "网络请求失败", e)
            }

            val (statusCode, bodyText) = responsePair
            if (statusCode in RETRYABLE_STATUS_CODES && attempt < maxAttempts) {
                AppLogger.w("Network", "Retry $method $endpoint after HTTP $statusCode")
                delay(RETRY_DELAY_MS)
                continue
            }

            if (statusCode == 401) {
                val parsedMsg = extractEnvelopeMessage(bodyText)
                throw OpenListApiError.Unauthorized(parsedMsg.ifBlank { "登录已过期，请重新登录" })
            }

            if (statusCode == 402) {
                val parsedMsg = extractEnvelopeMessage(bodyText)
                throw OpenListApiError.TwoFactorRequired(parsedMsg.ifBlank { "需要两步验证" })
            }

            if (statusCode !in 200..299) {
                val parsedEnvelope = runCatching {
                    json.decodeFromString(ApiEnvelope.serializer(dataSerializer), bodyText)
                }.getOrNull()
                if (parsedEnvelope != null && parsedEnvelope.code != 0) {
                    return parsedEnvelope
                }
                val fallbackEnvelope = runCatching {
                    json.decodeFromString(ApiEnvelope.serializer(JsonElement.serializer()), bodyText)
                }.getOrNull()
                if (fallbackEnvelope != null && fallbackEnvelope.code != 0) {
                    return ApiEnvelope(
                        code = fallbackEnvelope.code,
                        message = fallbackEnvelope.message,
                        data = null,
                    )
                }
                val message = extractEnvelopeMessage(bodyText).ifBlank { "HTTP $statusCode" }
                throw OpenListApiError.HttpStatus(statusCode, message)
            }

            if (bodyText.isBlank()) {
                return ApiEnvelope(code = 200, message = "success", data = null)
            }

            return try {
                json.decodeFromString(ApiEnvelope.serializer(dataSerializer), bodyText)
            } catch (e: Exception) {
                // If the envelope itself has a non-200 error code with incompatible `data` shape
                // (for example `data: null` or `data: ""` when expecting an object), decode header fields first.
                val fallback = runCatching {
                    json.decodeFromString(ApiEnvelope.serializer(JsonElement.serializer()), bodyText)
                }.getOrNull()
                if (fallback != null && fallback.code != 200) {
                    ApiEnvelope(code = fallback.code, message = fallback.message, data = null)
                } else {
                    throw OpenListApiError.ServerError(-1, "解析服务端响应失败: ${e.message}")
                }
            }
        }

        throw OpenListApiError.NetworkError(lastIoError?.message ?: "网络请求失败", lastIoError)
    }

    private fun <T> checkEnvelopeCode(envelope: ApiEnvelope<T>) {
        when (envelope.code) {
            200 -> return
            401 -> throw OpenListApiError.Unauthorized(
                envelope.message.ifBlank { "登录已过期，请重新登录" },
            )
            402 -> throw OpenListApiError.TwoFactorRequired(
                envelope.message.ifBlank { "需要两步验证" },
            )
            else -> throw OpenListApiError.ServerError(
                envelope.code,
                envelope.message.ifBlank { "服务端错误 (${envelope.code})" },
            )
        }
    }

    private fun extractEnvelopeMessage(bodyText: String): String {
        if (bodyText.isBlank()) return ""
        return runCatching {
            json.decodeFromString(ApiEnvelope.serializer(JsonElement.serializer()), bodyText).message
        }.getOrDefault("")
    }

    private fun buildEndpointUrl(endpoint: String): String =
        PathUtils.apiUrl(normalizedBaseUrl, endpoint)

    private fun isRetryableRequest(method: String, endpoint: String): Boolean {
        val m = method.uppercase(Locale.ROOT)
        if (m == "GET") return true
        if (endpoint.startsWith("/api/public/")) return true
        return endpoint in RETRYABLE_POST_ENDPOINTS
    }

    private fun isPasswordMessage(message: String): Boolean {
        val lower = message.lowercase(Locale.ROOT)
        return lower.contains("password") || message.contains("密码")
    }

    private fun isRefreshPermissionMessage(message: String): Boolean {
        val lower = message.lowercase(Locale.ROOT)
        return lower.contains("refresh") || message.contains("刷新")
    }

    private fun isTwoFactorMessage(message: String): Boolean {
        val lower = message.lowercase(Locale.ROOT)
        return lower.contains("2fa") ||
            lower.contains("otp") ||
            lower.contains("two-factor") ||
            message.contains("两步验证")
    }

    private fun parseContentRangeTotal(contentRange: String?): Long? {
        if (contentRange.isNullOrBlank()) return null
        val slashIdx = contentRange.lastIndexOf('/')
        if (slashIdx < 0 || slashIdx == contentRange.lastIndex) return null
        val totalPart = contentRange.substring(slashIdx + 1).trim()
        if (totalPart == "*") return null
        return totalPart.toLongOrNull()
    }

    private fun buildArchiveUrlFallback(
        base: String,
        innerPath: String,
        archivePass: String,
        sign: String,
    ): String {
        val utf8 = Charsets.UTF_8.name()
        val params = mutableListOf(
            "inner=${URLEncoder.encode(innerPath, utf8).replace("+", "%20")}",
        )
        if (archivePass.isNotEmpty()) {
            params.add("pass=${URLEncoder.encode(archivePass, utf8).replace("+", "%20")}")
        }
        if (sign.isNotEmpty()) {
            params.add("sign=${URLEncoder.encode(sign, utf8).replace("+", "%20")}")
        }
        return "$base?${params.joinToString("&")}"
    }

    private suspend fun <T> executeCancellable(
        httpClient: OkHttpClient,
        request: Request,
        block: (okhttp3.Response) -> T,
    ): T = executeCancellableWithCall(httpClient, request) { response, _ ->
        block(response)
    }

    private suspend fun <T> executeCancellableWithCall(
        httpClient: OkHttpClient,
        request: Request,
        block: (okhttp3.Response, okhttp3.Call) -> T,
    ): T = withContext(Dispatchers.IO) {
        coroutineScope {
            val call = httpClient.newCall(request)
            val completedNormally = AtomicBoolean(false)
            val cancelWatcher = launch(
                context = Dispatchers.Unconfined,
                start = CoroutineStart.UNDISPATCHED,
            ) {
                try {
                    awaitCancellation()
                } finally {
                    if (!completedNormally.get()) {
                        call.cancel()
                    }
                }
            }

            try {
                currentCoroutineContext().ensureActive()
                call.execute().use { response ->
                    val result = block(response, call)
                    completedNormally.set(true)
                    result
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw e
            } finally {
                completedNormally.set(true)
                cancelWatcher.cancel()
            }
        }
    }
}
