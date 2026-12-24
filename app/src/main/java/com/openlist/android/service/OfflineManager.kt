package com.openlist.android.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.openlist.android.core.crypt.CiphertextBlockStore
import com.openlist.android.core.crypt.RcloneCryptEngine
import com.openlist.android.core.model.ActiveDownloadTask
import com.openlist.android.core.model.CryptDirectContext
import com.openlist.android.core.model.OfflineFileRecord
import com.openlist.android.core.model.OpenListObject
import com.openlist.android.core.model.PausedDownloadRecord
import com.openlist.android.core.model.ServerConfig
import com.openlist.android.core.util.AppLogger
import com.openlist.android.core.util.Formatters
import com.openlist.android.core.util.PathUtils
import com.openlist.android.data.network.OpenListApi
import com.openlist.android.data.network.OpenListApiError
import com.openlist.android.data.storage.AppState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Manages offline media downloads, pause/resume persistence, HTTP Range resumption,
 * zero-bandwidth Stream-to-Offline Crypt promotion, disk-to-disk Rclone decryption,
 * [FileProvider] content URI generation, and MediaStore gallery export.
 */
class OfflineManager(
    private val context: Context,
    private val rootDir: File,
    private val blockStore: CiphertextBlockStore,
    private val appState: AppState,
    private val scope: CoroutineScope,
    private val httpClient: OkHttpClient = OpenListApi.transferClient,
) {
    private val appContext: Context = context.applicationContext
    private val partDir = File(rootDir, ".part")
    private val encTempDir = File(rootDir, ".enc_tmp")
    private val indexFile = File(rootDir, "index.json")
    private val pausedFile = File(rootDir, "paused.json")

    private val stateLock = Any()
    private val persistLock = Any()
    private val fastPathMap = ConcurrentHashMap<String, File>()

    private data class RunningJobEntry(
        val job: Job,
        val jobId: String,
        val server: ServerConfig,
        val path: String,
        val name: String,
        val fileExtension: String,
        val isVideo: Boolean,
        val isImage: Boolean,
        val expectedSize: Long,
        val cryptProfileId: String?,
        val folderPassword: String,
        val sign: String,
        @Volatile var isLocalDecrypt: Boolean = false,
        @Volatile var pausedByUser: Boolean = false,
        @Volatile var cancelledByUser: Boolean = false,
    )

    private val activeJobs = ConcurrentHashMap<String, RunningJobEntry>()
    private val notificationIdCounter = AtomicInteger(4000)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val _records = MutableStateFlow<List<OfflineFileRecord>>(emptyList())
    val records: StateFlow<List<OfflineFileRecord>> = _records.asStateFlow()

    private val _activeTasks = MutableStateFlow<List<ActiveDownloadTask>>(emptyList())
    val activeTasks: StateFlow<List<ActiveDownloadTask>> = _activeTasks.asStateFlow()

    private val _pausedTasks = MutableStateFlow<List<PausedDownloadRecord>>(emptyList())
    val pausedTasks: StateFlow<List<PausedDownloadRecord>> = _pausedTasks.asStateFlow()

    private val _lastErrorMessage = MutableStateFlow<String?>(null)
    val lastErrorMessage: StateFlow<String?> = _lastErrorMessage.asStateFlow()

    init {
        ensureDirectories()
    }

    suspend fun load() = withContext(Dispatchers.IO) {
        ensureDirectories()

        val loadedRecords = if (indexFile.exists()) {
            runCatching {
                json.decodeFromString(
                    ListSerializer(OfflineFileRecord.serializer()),
                    indexFile.readText(Charsets.UTF_8),
                )
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val validRecords = loadedRecords.filter { rec ->
            val file = File(rootDir, rec.localFileName)
            file.exists() && file.isFile
        }

        val loadedPaused = if (pausedFile.exists()) {
            runCatching {
                json.decodeFromString(
                    ListSerializer(PausedDownloadRecord.serializer()),
                    pausedFile.readText(Charsets.UTF_8),
                )
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        synchronized(stateLock) {
            _records.value = validRecords
            rebuildFastPathMapLocked(validRecords)
            _pausedTasks.value = loadedPaused
        }

        if (validRecords.size != loadedRecords.size) {
            persistCurrentRecords()
        }
        AppLogger.i(
            "Offline",
            "Loaded ${validRecords.size} offline files and ${loadedPaused.size} paused tasks",
        )
    }

    /**
     * Lock-free O(1) local file lookup for smooth scrolling and thumbnail generation.
     */
    fun localFileFast(serverId: String, path: String): File? {
        val key = OfflineFileRecord.makeId(serverId, PathUtils.normalizePath(path))
        return fastPathMap[key]
    }

    fun localFile(serverId: String, path: String): File? {
        val file = localFileFast(serverId, path) ?: return null
        return if (file.exists() && file.isFile) file else null
    }

    fun localFile(record: OfflineFileRecord): File = File(rootDir, record.localFileName)

    fun contentUri(file: File): Uri =
        FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)

    fun contentUri(record: OfflineFileRecord): Uri = contentUri(localFile(record))

    fun isDownloaded(serverId: String, path: String): Boolean =
        localFile(serverId, path) != null

    fun isDownloading(serverId: String, path: String): Boolean {
        val key = OfflineFileRecord.makeId(serverId, PathUtils.normalizePath(path))
        return activeJobs.containsKey(key)
    }

    fun enqueue(
        server: ServerConfig,
        path: String,
        item: OpenListObject,
        folderPassword: String = "",
    ) {
        val normalizedPath = PathUtils.normalizePath(path)
        val id = OfflineFileRecord.makeId(server.id, normalizedPath)

        if (isDownloaded(server.id, normalizedPath) || activeJobs.containsKey(id)) {
            return
        }

        val cryptContext = appState.cryptContext(server, normalizedPath)
        if (cryptContext != null) {
            enqueueCryptDirect(cryptContext, normalizedPath, item)
            return
        }

        val existingPaused = _pausedTasks.value.firstOrNull { it.id == id }
        val jobId = existingPaused?.jobId ?: UUID.randomUUID().toString()
        val ext = resolveExtension(item.name, item.isVideo)

        val effectivePassword = folderPassword.ifEmpty {
            appState.folderPassword(server.id, normalizedPath)
        }

        val entryRef = AtomicReference<RunningJobEntry?>()
        val job = scope.launch(context = Dispatchers.IO, start = CoroutineStart.LAZY) {
            val entry = entryRef.get() ?: return@launch
            runPlaintextDownload(id = id, entry = entry)
        }

        val entry = RunningJobEntry(
            job = job,
            jobId = jobId,
            server = server,
            path = normalizedPath,
            name = item.name,
            fileExtension = ext,
            isVideo = item.isVideo,
            isImage = item.isImage,
            expectedSize = item.size,
            cryptProfileId = null,
            folderPassword = effectivePassword,
            sign = item.sign,
        )
        entryRef.set(entry)
        if (activeJobs.putIfAbsent(id, entry) != null) {
            job.cancel()
            return
        }

        removePausedRecord(id)

        val initialTask = ActiveDownloadTask(
            id = id,
            jobId = jobId,
            name = item.name,
            isVideo = item.isVideo,
            progress = computeProgress(existingPaused?.bytesWritten ?: 0L, item.size),
            bytesWritten = existingPaused?.bytesWritten ?: 0L,
            totalBytes = maxOf(item.size, existingPaused?.totalBytes ?: 0L),
        )
        upsertActiveTask(initialTask)
        job.start()

        AppLogger.i("Offline", "Enqueued download name=${item.name} path=$normalizedPath")
    }

    fun enqueueCryptDirect(
        cryptContext: CryptDirectContext,
        path: String,
        item: OpenListObject,
    ) {
        val normalizedPath = PathUtils.normalizePath(path)
        val server = cryptContext.server
        val id = OfflineFileRecord.makeId(server.id, normalizedPath)

        if (isDownloaded(server.id, normalizedPath) || activeJobs.containsKey(id)) {
            return
        }

        val existingPaused = _pausedTasks.value.firstOrNull { it.id == id }
        val jobId = existingPaused?.jobId ?: UUID.randomUUID().toString()
        val ext = resolveExtension(item.name, item.isVideo)
        val resumeLocalDecrypt = existingPaused?.isLocalDecrypt == true

        val entryRef = AtomicReference<RunningJobEntry?>()
        val job = scope.launch(context = Dispatchers.IO, start = CoroutineStart.LAZY) {
            val entry = entryRef.get() ?: return@launch
            runCryptDirectDownload(
                id = id,
                entry = entry,
                cryptContext = cryptContext,
                resumeLocalDecrypt = resumeLocalDecrypt,
            )
        }

        val entry = RunningJobEntry(
            job = job,
            jobId = jobId,
            server = server,
            path = normalizedPath,
            name = item.name,
            fileExtension = ext,
            isVideo = item.isVideo,
            isImage = item.isImage,
            expectedSize = item.size,
            cryptProfileId = cryptContext.profile.id,
            folderPassword = "",
            sign = item.sign,
            isLocalDecrypt = resumeLocalDecrypt,
        )
        entryRef.set(entry)
        if (activeJobs.putIfAbsent(id, entry) != null) {
            job.cancel()
            return
        }

        removePausedRecord(id)

        val initialTask = ActiveDownloadTask(
            id = id,
            jobId = jobId,
            name = item.name,
            isVideo = item.isVideo,
            progress = computeProgress(existingPaused?.bytesWritten ?: 0L, item.size),
            bytesWritten = existingPaused?.bytesWritten ?: 0L,
            totalBytes = maxOf(item.size, existingPaused?.totalBytes ?: 0L),
            isDecrypting = resumeLocalDecrypt,
        )
        upsertActiveTask(initialTask)
        job.start()

        AppLogger.i("Offline", "Enqueued Crypt direct download name=${item.name} path=$normalizedPath")
    }

    fun pauseDownload(id: String) {
        val entry = activeJobs[id] ?: return
        entry.pausedByUser = true

        val currentTask = _activeTasks.value.firstOrNull { it.id == id }
        val pausedRec = PausedDownloadRecord(
            id = id,
            jobId = entry.jobId,
            serverId = entry.server.id,
            serverName = entry.server.displayName,
            path = entry.path,
            name = entry.name,
            fileExtension = entry.fileExtension,
            isVideo = entry.isVideo,
            isImage = entry.isImage,
            expectedSize = entry.expectedSize,
            cryptProfileId = entry.cryptProfileId,
            bytesWritten = currentTask?.bytesWritten ?: 0L,
            totalBytes = currentTask?.totalBytes ?: entry.expectedSize,
            isLocalDecrypt = entry.isLocalDecrypt,
            failedMessage = null,
        )

        entry.job.cancel(CancellationException("Paused by user"))
        activeJobs.remove(id, entry)
        removeActiveTask(id)
        upsertPausedRecord(pausedRec)
        AppLogger.i("Offline", "Paused download id=$id name=${entry.name}")
    }

    fun resumeDownload(id: String) {
        if (activeJobs.containsKey(id)) return
        val paused = _pausedTasks.value.firstOrNull { it.id == id } ?: return
        val server = appState.servers.value.firstOrNull { it.id == paused.serverId }
        if (server == null) {
            _lastErrorMessage.value = "未找到对应的服务器配置，无法继续下载 ${paused.name}"
            return
        }

        val item = OpenListObject(
            name = paused.name,
            size = paused.expectedSize,
            isDir = false,
            type = when {
                paused.isVideo -> 2
                paused.isImage -> 5
                else -> 0
            },
        )

        if (paused.cryptProfileId != null) {
            val ctx = appState.cryptContext(server, paused.path)
            if (ctx == null) {
                _lastErrorMessage.value = "未找到对应的加密配置，无法继续下载 ${paused.name}"
                return
            }
            enqueueCryptDirect(ctx, paused.path, item)
        } else {
            enqueue(server, paused.path, item)
        }
    }

    fun pauseAll() {
        val ids = activeJobs.keys.toList()
        for (id in ids) {
            pauseDownload(id)
        }
    }

    fun resumeAll() {
        val ids = _pausedTasks.value.map { it.id }
        for (id in ids) {
            resumeDownload(id)
        }
    }

    fun cancelDownload(id: String) {
        val entry = activeJobs.remove(id)
        val paused = _pausedTasks.value.firstOrNull { it.id == id }
        val jobId = entry?.jobId ?: paused?.jobId

        if (entry != null) {
            entry.cancelledByUser = true
            entry.job.cancel(CancellationException("Cancelled by user"))
        }

        removeActiveTask(id)
        removePausedRecord(id)

        if (entry == null && jobId != null) {
            scope.launch(Dispatchers.IO) {
                cleanupTempFiles(jobId)
            }
        }
        AppLogger.i("Offline", "Cancelled download id=$id")
    }

    fun deleteRecord(id: String) {
        var fileToDelete: File? = null
        synchronized(stateLock) {
            val existing = _records.value.firstOrNull { it.id == id }
            if (existing != null) {
                fileToDelete = File(rootDir, existing.localFileName)
            }
            val updated = _records.value.filterNot { it.id == id }
            _records.value = updated
            rebuildFastPathMapLocked(updated)
        }
        scope.launch(Dispatchers.IO) {
            runCatching { fileToDelete?.takeIf { it.exists() }?.delete() }
            persistCurrentRecords()
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        val entries = activeJobs.values.toList()
        activeJobs.clear()
        for (entry in entries) {
            entry.cancelledByUser = true
            entry.job.cancel(CancellationException("Clear all"))
        }

        synchronized(stateLock) {
            _activeTasks.value = emptyList()
            _pausedTasks.value = emptyList()
            _records.value = emptyList()
            fastPathMap.clear()
        }

        rootDir.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
        ensureDirectories()
        persistCurrentRecords()
        persistCurrentPaused()
        AppLogger.i("Offline", "Cleared all offline files and pending tasks")
    }

    suspend fun totalDiskBytes(): Long = withContext(Dispatchers.IO) {
        var total = 0L
        fun accumulate(dir: File) {
            val files = dir.listFiles() ?: return
            for (file in files) {
                if (file.isDirectory) {
                    accumulate(file)
                } else if (file.isFile && file.name != "index.json" && file.name != "paused.json") {
                    total += maxOf(0L, file.length())
                }
            }
        }
        accumulate(rootDir)
        total
    }

    fun clearLastError() {
        _lastErrorMessage.value = null
    }

    suspend fun saveFileToGallery(
        file: File,
        displayName: String,
        isVideo: Boolean,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            if (!file.exists() || !file.isFile) {
                throw IOException("源文件不存在: ${file.name}")
            }

            val cleanName = sanitizeGalleryFileName(displayName, file.name)
            val mimeType = PathUtils.mimeTypeForName(cleanName).let { detected ->
                if (detected == "application/octet-stream") {
                    if (isVideo) "video/mp4" else "image/jpeg"
                } else {
                    detected
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = appContext.contentResolver
                val collection = if (isVideo) {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                }
                val relativePath = if (isVideo) {
                    "${Environment.DIRECTORY_MOVIES}/OpenList"
                } else {
                    "${Environment.DIRECTORY_PICTURES}/OpenList"
                }

                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }

                val insertedUri = resolver.insert(collection, values)
                    ?: throw IOException("无法创建相册条目")

                try {
                    val outputStream = resolver.openOutputStream(insertedUri)
                        ?: throw IOException("无法写入相册媒体流")
                    outputStream.use { out ->
                        FileInputStream(file).use { input ->
                            input.copyTo(out, STREAM_BUFFER_SIZE)
                        }
                        out.flush()
                    }
                    val finishValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    resolver.update(insertedUri, finishValues, null, null)
                    insertedUri
                } catch (ex: Exception) {
                    runCatching { resolver.delete(insertedUri, null, null) }
                    throw ex
                }
            } else {
                @Suppress("DEPRECATION")
                val basePublic = Environment.getExternalStoragePublicDirectory(
                    if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES,
                )
                val targetDir = File(basePublic, "OpenList").apply { mkdirs() }
                val canonicalTargetDir = targetDir.canonicalFile
                var dest = File(canonicalTargetDir, cleanName)
                if (dest.exists()) {
                    val stem = PathUtils.fileStem(cleanName)
                    val ext = PathUtils.fileExtension(cleanName)
                    val suffix = System.currentTimeMillis()
                    dest = if (ext.isNotEmpty()) {
                        File(canonicalTargetDir, "${stem}_$suffix.$ext")
                    } else {
                        File(canonicalTargetDir, "${stem}_$suffix")
                    }
                }
                val canonicalDest = dest.canonicalFile
                if (canonicalDest.parentFile != canonicalTargetDir) {
                    throw SecurityException("非法的相册导出文件名: $cleanName")
                }
                FileInputStream(file).use { input ->
                    FileOutputStream(canonicalDest).use { out ->
                        input.copyTo(out, STREAM_BUFFER_SIZE)
                        out.flush()
                    }
                }
                MediaScannerConnection.scanFile(
                    appContext,
                    arrayOf(canonicalDest.absolutePath),
                    arrayOf(mimeType),
                    null,
                )
                Uri.fromFile(canonicalDest)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Plaintext Download Pipeline (with HTTP Range Resume)
    // -------------------------------------------------------------------------

    private suspend fun runPlaintextDownload(
        id: String,
        entry: RunningJobEntry,
    ) {
        val jobId = entry.jobId
        val server = entry.server
        val normalizedPath = entry.path
        val name = entry.name
        val fileExtension = entry.fileExtension
        val isVideo = entry.isVideo
        val isImage = entry.isImage
        val expectedSize = entry.expectedSize
        val sign = entry.sign
        val folderPassword = entry.folderPassword

        val partFile = File(partDir, "$jobId.part")
        val finalFileName = makeLocalFileName(id, fileExtension)
        val finalFile = File(rootDir, finalFileName)

        try {
            ensureDirectories()
            val api = appState.api(server)
            val serverBase = server.normalizedBaseUrl ?: server.baseUrlString

            val info = runCatching { api.getFile(normalizedPath, password = folderPassword) }.getOrNull()
            val effectiveSign = info?.sign?.takeIf { it.isNotEmpty() } ?: sign
            val resolvedUrl = info?.rawUrl
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> PathUtils.resolveMediaUrl(raw, serverBase) }
                ?: PathUtils.directFileUrl(serverBase, normalizedPath, sign = effectiveSign)

            val headers = api.authHeadersForUrl(resolvedUrl)
            val effectiveExpected = maxOf(expectedSize, info?.size ?: 0L)
            val existingPartLen = if (partFile.exists() && partFile.isFile) partFile.length() else 0L
            ensureDiskSpace(maxOf(0L, effectiveExpected - existingPartLen), "下载 $name")

            val downloadedBytes = streamWithRangeResume(
                id = id,
                url = resolvedUrl,
                headers = headers,
                destPartFile = partFile,
                expectedSize = effectiveExpected,
                detectExpiredHtmlJson = false,
            )

            moveAtomically(partFile, finalFile)
            completeOfflineRecord(
                id = id,
                server = server,
                normalizedPath = normalizedPath,
                name = name,
                fileExtension = fileExtension,
                localFileName = finalFileName,
                isVideo = isVideo,
                isImage = isImage,
                sizeBytes = finalFile.length().takeIf { it > 0L } ?: downloadedBytes,
            )
        } catch (ce: CancellationException) {
            handleJobCancellation(id, entry)
            throw ce
        } catch (ex: Exception) {
            if (entry.pausedByUser || entry.cancelledByUser) {
                handleJobCancellation(id, entry)
            } else {
                handleJobFailure(
                    id = id,
                    jobId = jobId,
                    server = server,
                    path = normalizedPath,
                    name = name,
                    fileExtension = fileExtension,
                    isVideo = isVideo,
                    isImage = isImage,
                    expectedSize = expectedSize,
                    cryptProfileId = null,
                    isLocalDecrypt = false,
                    error = ex,
                )
            }
        } finally {
            activeJobs.remove(id, entry)
        }
    }

    // -------------------------------------------------------------------------
    // Crypt Direct Download Pipeline (Stream-to-Offline Promotion + Fallback)
    // -------------------------------------------------------------------------

    private suspend fun runCryptDirectDownload(
        id: String,
        entry: RunningJobEntry,
        cryptContext: CryptDirectContext,
        resumeLocalDecrypt: Boolean,
    ) {
        val jobId = entry.jobId
        val server = cryptContext.server
        val normalizedPath = entry.path
        val name = entry.name
        val fileExtension = entry.fileExtension
        val isVideo = entry.isVideo
        val isImage = entry.isImage
        val expectedSize = entry.expectedSize

        val encFile = File(encTempDir, "$jobId.enc")
        val finalFileName = makeLocalFileName(id, fileExtension)
        val finalFile = File(rootDir, finalFileName)

        try {
            ensureDirectories()
            val engine = RcloneCryptEngine.engine(
                profile = cryptContext.profile,
                password = cryptContext.password,
                salt = cryptContext.salt,
            ) ?: throw IOException("无法派生 Rclone Crypt 密钥")

            val remoteEncryptedPath = engine.resolveEncryptedRemotePath(normalizedPath)
                ?: throw IOException("无法映射加密远端路径: $normalizedPath")

            val serverBase = server.normalizedBaseUrl ?: server.baseUrlString
            val fileKey = CiphertextBlockStore.fileKey(serverBase, remoteEncryptedPath)

            val needCiphertextFetch = !(resumeLocalDecrypt && encFile.exists() && encFile.length() >= 32L)
            var promotedFromCache = false

            if (needCiphertextFetch) {
                val expectedEncryptedSize = if (expectedSize > 0L) {
                    engine.encryptedSize(expectedSize)
                } else {
                    0L
                }
                val existingEncLen = if (encFile.exists() && encFile.isFile) encFile.length() else 0L
                ensureDiskSpace(maxOf(0L, expectedEncryptedSize - existingEncLen), "下载加密文件 $name")

                // Fast-path: Stream-to-Offline Promotion (ZERO network bytes!)
                val cachedMeta = blockStore.loadMeta(fileKey)
                if (cachedMeta?.isComplete == true) {
                    val pinned = blockStore.promoteToPinned(fileKey)
                    try {
                        val completeCt = blockStore.completeCiphertextFile(fileKey)
                        if (pinned && completeCt != null && completeCt.exists()) {
                            ensureDiskSpace(completeCt.length(), "复制加密缓存 $name")
                            copyFileCancellable(completeCt, encFile)
                            promotedFromCache = true
                            AppLogger.i(
                                "Offline",
                                "Stream-to-Offline promotion HIT (0 network bytes) path=$normalizedPath",
                            )
                        }
                    } finally {
                        if (pinned) {
                            blockStore.unpin(fileKey)
                        }
                    }
                }

                if (!promotedFromCache) {
                    downloadCryptCiphertextWithRefresh(
                        id = id,
                        cryptContext = cryptContext,
                        serverBase = serverBase,
                        remoteEncryptedPath = remoteEncryptedPath,
                        destEncFile = encFile,
                        expectedEncryptedSize = expectedEncryptedSize,
                    )
                }
            }

            // Disk-to-disk Rclone Crypt decryption
            entry.isLocalDecrypt = true
            val plaintextExpected = engine.decryptedSize(encFile.length()) ?: expectedSize
            ensureDiskSpace(plaintextExpected, "解密离线文件 $name")

            updateActiveTask(id) { task ->
                task.copy(
                    isDecrypting = true,
                    speedBytesPerSecond = 0.0,
                    bytesWritten = 0L,
                    totalBytes = maxOf(plaintextExpected, 0L),
                    progress = 0.0,
                )
            }

            val jobCtx = currentCoroutineContext()
            var lastProgressMs = 0L
            val decryptedBytes = engine.decryptFile(
                sourceFile = encFile,
                destFile = finalFile,
                shouldStop = {
                    !jobCtx.isActive || entry.pausedByUser || entry.cancelledByUser
                },
                onProgress = { written, total ->
                    val now = System.currentTimeMillis()
                    if (now - lastProgressMs >= PROGRESS_EMIT_INTERVAL_MS ||
                        (total > 0L && written >= total)
                    ) {
                        lastProgressMs = now
                        updateActiveTask(id) { task ->
                            task.copy(
                                isDecrypting = true,
                                bytesWritten = written,
                                totalBytes = total,
                                progress = computeProgress(written, total),
                                speedBytesPerSecond = 0.0,
                            )
                        }
                    }
                },
            )

            runCatching { if (encFile.exists()) encFile.delete() }
            completeOfflineRecord(
                id = id,
                server = server,
                normalizedPath = normalizedPath,
                name = name,
                fileExtension = fileExtension,
                localFileName = finalFileName,
                isVideo = isVideo,
                isImage = isImage,
                sizeBytes = finalFile.length().takeIf { it > 0L } ?: decryptedBytes,
            )
        } catch (ce: CancellationException) {
            handleJobCancellation(id, entry)
            throw ce
        } catch (ex: Exception) {
            if (entry.pausedByUser || entry.cancelledByUser) {
                handleJobCancellation(id, entry)
            } else {
                handleJobFailure(
                    id = id,
                    jobId = jobId,
                    server = server,
                    path = normalizedPath,
                    name = name,
                    fileExtension = fileExtension,
                    isVideo = isVideo,
                    isImage = isImage,
                    expectedSize = expectedSize,
                    cryptProfileId = cryptContext.profile.id,
                    isLocalDecrypt = entry.isLocalDecrypt,
                    error = ex,
                )
            }
        } finally {
            activeJobs.remove(id, entry)
        }
    }

    private suspend fun downloadCryptCiphertextWithRefresh(
        id: String,
        cryptContext: CryptDirectContext,
        serverBase: String,
        remoteEncryptedPath: String,
        destEncFile: File,
        expectedEncryptedSize: Long,
    ) {
        val adminApi = OpenListApi(
            baseUrl = serverBase,
            token = cryptContext.adminToken,
        )

        var lastError: Exception? = null
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            val linkResp = adminApi.getDirectLink(remoteEncryptedPath)
            val resolvedUrl = PathUtils.resolveMediaUrl(linkResp.url, serverBase)
                ?: linkResp.url.trim()
            if (resolvedUrl.isEmpty()) {
                throw IOException("获取加密文件直链失败：返回地址为空")
            }

            val headers = buildMap {
                putAll(linkResp.flatHeaders)
                if (cryptContext.adminToken.isNotEmpty() &&
                    PathUtils.isSameOrigin(resolvedUrl, serverBase) &&
                    keys.none { it.equals("Authorization", ignoreCase = true) }
                ) {
                    put("Authorization", cryptContext.adminToken)
                }
            }

            try {
                streamWithRangeResume(
                    id = id,
                    url = resolvedUrl,
                    headers = headers,
                    destPartFile = destEncFile,
                    expectedSize = expectedEncryptedSize,
                    detectExpiredHtmlJson = true,
                )
                return
            } catch (expired: ExpiredDirectLinkException) {
                lastError = expired
                if (attempt == 0) {
                    AppLogger.w(
                        "Offline",
                        "Crypt direct link expired (${expired.message}), refreshing /api/fs/link once",
                    )
                    continue
                }
                throw expired
            }
        }

        throw lastError ?: IOException("加密文件下载失败")
    }

    private class ExpiredDirectLinkException(message: String) : IOException(message)

    private suspend fun streamWithRangeResume(
        id: String,
        url: String,
        headers: Map<String, String>,
        destPartFile: File,
        expectedSize: Long,
        detectExpiredHtmlJson: Boolean,
    ): Long {
        var resumeOffset = if (destPartFile.exists() && destPartFile.isFile) {
            destPartFile.length().coerceAtLeast(0L)
        } else {
            0L
        }

        if (expectedSize > 0L && resumeOffset > expectedSize) {
            runCatching { destPartFile.delete() }
            resumeOffset = 0L
        }

        var retriedWithoutRange = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val reqBuilder = Request.Builder().url(url).get()
            for ((k, v) in headers) {
                reqBuilder.header(k, v)
            }
            if (resumeOffset > 0L) {
                reqBuilder.header("Range", "bytes=$resumeOffset-")
            }
            val request = reqBuilder.build()

            val result = executeDownloadRequest(
                id = id,
                request = request,
                destPartFile = destPartFile,
                resumeOffset = resumeOffset,
                expectedSize = expectedSize,
                detectExpiredHtmlJson = detectExpiredHtmlJson,
            )

            when (result) {
                is StreamAttemptResult.Completed -> return result.totalWritten
                StreamAttemptResult.RestartWithoutRange -> {
                    if (retriedWithoutRange) {
                        throw OpenListApiError.HttpStatus(416, "断点续传范围无效 (HTTP 416)")
                    }
                    retriedWithoutRange = true
                    runCatching { if (destPartFile.exists()) destPartFile.delete() }
                    resumeOffset = 0L
                }
            }
        }
    }

    private sealed class StreamAttemptResult {
        data class Completed(val totalWritten: Long) : StreamAttemptResult()
        data object RestartWithoutRange : StreamAttemptResult()
    }

    private suspend fun executeDownloadRequest(
        id: String,
        request: Request,
        destPartFile: File,
        resumeOffset: Long,
        expectedSize: Long,
        detectExpiredHtmlJson: Boolean,
    ): StreamAttemptResult = coroutineScope {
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
                val code = response.code

                if (detectExpiredHtmlJson && code in setOf(400, 401, 403, 404)) {
                    throw ExpiredDirectLinkException("HTTP $code")
                }

                if (code == 416 && resumeOffset > 0L) {
                    val contentRange = response.header("Content-Range").orEmpty()
                    val remoteTotal = parseContentRangeTotal(contentRange)
                    if (remoteTotal != null && remoteTotal == resumeOffset) {
                        completedNormally.set(true)
                        return@use StreamAttemptResult.Completed(resumeOffset)
                    }
                    completedNormally.set(true)
                    return@use StreamAttemptResult.RestartWithoutRange
                }

                if (code != 200 && code != 206) {
                    throw OpenListApiError.HttpStatus(code, "下载失败 (HTTP $code)")
                }

                if (detectExpiredHtmlJson && code == 200) {
                    val contentType = response.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                    if (contentType.contains("text/html") || contentType.contains("application/json")) {
                        throw ExpiredDirectLinkException("HTTP 200 $contentType")
                    }
                }

                val body = response.body ?: throw OpenListApiError.NetworkError("下载响应体为空")
                val appendMode = (code == 206 && resumeOffset > 0L)
                val baseOffset = if (appendMode) resumeOffset else 0L
                val bodyLen = body.contentLength()
                val totalFromRange = parseContentRangeTotal(response.header("Content-Range"))
                val totalBytes = when {
                    totalFromRange != null && totalFromRange > 0L -> totalFromRange
                    bodyLen > 0L -> baseOffset + bodyLen
                    expectedSize > 0L -> expectedSize
                    else -> 0L
                }
                val expectedResponseEnd = when {
                    bodyLen > 0L -> baseOffset + bodyLen
                    totalFromRange != null && totalFromRange > 0L -> totalFromRange
                    else -> 0L
                }

                var written = baseOffset
                var lastSampleTimeNs = System.nanoTime()
                var lastSampleBytes = written
                var emaSpeed = 0.0
                val buffer = ByteArray(STREAM_BUFFER_SIZE)

                body.byteStream().use { input ->
                    FileOutputStream(destPartFile, appendMode).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            if (read > 0) {
                                output.write(buffer, 0, read)
                                written += read.toLong()

                                val nowNs = System.nanoTime()
                                val elapsedNs = nowNs - lastSampleTimeNs
                                if (elapsedNs >= PROGRESS_EMIT_INTERVAL_NS ||
                                    (totalBytes > 0L && written >= totalBytes)
                                ) {
                                    val deltaBytes = written - lastSampleBytes
                                    val elapsedSec = elapsedNs.toDouble() / 1_000_000_000.0
                                    if (elapsedSec > 0.0) {
                                        val instantSpeed = deltaBytes.toDouble() / elapsedSec
                                        emaSpeed = if (emaSpeed <= 0.0) {
                                            instantSpeed
                                        } else {
                                            emaSpeed * EMA_PREVIOUS_WEIGHT +
                                                instantSpeed * EMA_CURRENT_WEIGHT
                                        }
                                    }
                                    lastSampleTimeNs = nowNs
                                    lastSampleBytes = written

                                    val finalTotal = maxOf(totalBytes, written)
                                    updateActiveTask(id) { task ->
                                        task.copy(
                                            bytesWritten = written,
                                            totalBytes = finalTotal,
                                            progress = computeProgress(written, finalTotal),
                                            speedBytesPerSecond = emaSpeed,
                                            isDecrypting = false,
                                        )
                                    }
                                }
                            }
                        }
                        output.flush()
                    }
                }

                if (expectedResponseEnd > 0L && written < expectedResponseEnd) {
                    throw IOException(
                        "下载连接提前中断 ($written / $expectedResponseEnd 字节)，请重试继续断点续传",
                    )
                }

                completedNormally.set(true)
                StreamAttemptResult.Completed(written)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            completedNormally.set(true)
            cancelWatcher.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // State & Persistence Helpers
    // -------------------------------------------------------------------------

    private fun completeOfflineRecord(
        id: String,
        server: ServerConfig,
        normalizedPath: String,
        name: String,
        fileExtension: String,
        localFileName: String,
        isVideo: Boolean,
        isImage: Boolean,
        sizeBytes: Long,
    ) {
        val record = OfflineFileRecord(
            id = id,
            serverId = server.id,
            serverName = server.displayName,
            path = normalizedPath,
            name = name,
            fileExtension = fileExtension,
            localFileName = localFileName,
            isVideo = isVideo,
            isImage = isImage,
            sizeBytes = sizeBytes,
            downloadedAtMs = System.currentTimeMillis(),
        )

        val updatedRecords: List<OfflineFileRecord>
        val updatedPaused: List<PausedDownloadRecord>
        synchronized(stateLock) {
            updatedRecords = listOf(record) + _records.value.filterNot { it.id == id }
            _records.value = updatedRecords
            rebuildFastPathMapLocked(updatedRecords)

            _activeTasks.update { list -> list.filterNot { it.id == id } }
            updatedPaused = _pausedTasks.value.filterNot { it.id == id }
            _pausedTasks.value = updatedPaused
        }

        persistCurrentRecords()
        persistCurrentPaused()
        postCompletionNotificationIfEnabled(name, sizeBytes)
        AppLogger.i("Offline", "Completed offline download name=$name size=$sizeBytes")
    }

    private fun handleJobCancellation(id: String, entry: RunningJobEntry) {
        if (entry.cancelledByUser) {
            cleanupTempFiles(entry.jobId)
            removeActiveTask(id)
        } else if (entry.pausedByUser) {
            removeActiveTask(id)
        } else {
            removeActiveTask(id)
        }
    }

    private fun handleJobFailure(
        id: String,
        jobId: String,
        server: ServerConfig,
        path: String,
        name: String,
        fileExtension: String,
        isVideo: Boolean,
        isImage: Boolean,
        expectedSize: Long,
        cryptProfileId: String?,
        isLocalDecrypt: Boolean,
        error: Exception,
    ) {
        val msg = error.message?.takeIf { it.isNotBlank() } ?: "下载失败"
        AppLogger.e("Offline", "Download failed name=$name path=$path: $msg")
        _lastErrorMessage.value = "$name: $msg"

        val currentTask = _activeTasks.value.firstOrNull { it.id == id }
        val failedPaused = PausedDownloadRecord(
            id = id,
            jobId = jobId,
            serverId = server.id,
            serverName = server.displayName,
            path = path,
            name = name,
            fileExtension = fileExtension,
            isVideo = isVideo,
            isImage = isImage,
            expectedSize = expectedSize,
            cryptProfileId = cryptProfileId,
            bytesWritten = currentTask?.bytesWritten ?: 0L,
            totalBytes = currentTask?.totalBytes ?: expectedSize,
            isLocalDecrypt = isLocalDecrypt,
            failedMessage = msg,
        )

        removeActiveTask(id)
        upsertPausedRecord(failedPaused)
    }

    private fun upsertActiveTask(task: ActiveDownloadTask) {
        _activeTasks.update { current ->
            val idx = current.indexOfFirst { it.id == task.id }
            if (idx >= 0) {
                current.toMutableList().apply { this[idx] = task }
            } else {
                current + task
            }
        }
    }

    private fun updateActiveTask(
        id: String,
        transform: (ActiveDownloadTask) -> ActiveDownloadTask,
    ) {
        _activeTasks.update { current ->
            val idx = current.indexOfFirst { it.id == id }
            if (idx < 0) {
                current
            } else {
                current.toMutableList().apply { this[idx] = transform(this[idx]) }
            }
        }
    }

    private fun removeActiveTask(id: String) {
        _activeTasks.update { current -> current.filterNot { it.id == id } }
    }

    private fun upsertPausedRecord(record: PausedDownloadRecord) {
        synchronized(stateLock) {
            val updated = listOf(record) + _pausedTasks.value.filterNot { it.id == record.id }
            _pausedTasks.value = updated
        }
        scope.launch(Dispatchers.IO) { persistCurrentPaused() }
    }

    private fun removePausedRecord(id: String) {
        var changed = false
        synchronized(stateLock) {
            val prev = _pausedTasks.value
            val updated = prev.filterNot { it.id == id }
            if (updated.size != prev.size) {
                _pausedTasks.value = updated
                changed = true
            }
        }
        if (changed) {
            scope.launch(Dispatchers.IO) { persistCurrentPaused() }
        }
    }

    private fun rebuildFastPathMapLocked(list: List<OfflineFileRecord>) {
        fastPathMap.clear()
        for (rec in list) {
            fastPathMap[rec.id] = File(rootDir, rec.localFileName)
        }
    }

    private fun persistCurrentRecords() {
        synchronized(persistLock) {
            val snapshot = synchronized(stateLock) { _records.value }
            persistRecordsLocked(snapshot)
        }
    }

    private fun persistCurrentPaused() {
        synchronized(persistLock) {
            val snapshot = synchronized(stateLock) { _pausedTasks.value }
            persistPausedLocked(snapshot)
        }
    }

    private fun persistRecords(list: List<OfflineFileRecord>) {
        synchronized(persistLock) {
            persistRecordsLocked(list)
        }
    }

    private fun persistPaused(list: List<PausedDownloadRecord>) {
        synchronized(persistLock) {
            persistPausedLocked(list)
        }
    }

    private fun persistRecordsLocked(list: List<OfflineFileRecord>) {
        ensureDirectories()
        writeTextAtomically(
            indexFile,
            json.encodeToString(ListSerializer(OfflineFileRecord.serializer()), list),
        )
    }

    private fun persistPausedLocked(list: List<PausedDownloadRecord>) {
        ensureDirectories()
        writeTextAtomically(
            pausedFile,
            json.encodeToString(ListSerializer(PausedDownloadRecord.serializer()), list),
        )
    }

    private fun ensureDiskSpace(requiredBytes: Long, stageLabel: String) {
        if (requiredBytes <= 0L) return
        val usable = probeUsableDiskBytes()
        checkDiskHeadroom(
            usableBytes = usable,
            requiredBytes = requiredBytes,
            stageLabel = stageLabel,
        )
    }

    /**
     * Probes usable bytes for [rootDir].
     *
     * Returns `-1L` only when the filesystem probe itself is unavailable (uncreatable directory or
     * platform exception). Returns `0L` when the filesystem is genuinely full so [checkDiskHeadroom]
     * rejects the download instead of silently bypassing the headroom check (AND-CORE-15).
     */
    private fun probeUsableDiskBytes(): Long {
        return try {
            val target = when {
                rootDir.exists() -> rootDir
                rootDir.mkdirs() -> rootDir
                rootDir.parentFile?.exists() == true -> rootDir.parentFile!!
                else -> return -1L
            }
            target.usableSpace
        } catch (ex: SecurityException) {
            AppLogger.w("Offline", "Disk space probe unavailable: ${ex.message}")
            -1L
        } catch (ex: Exception) {
            AppLogger.w("Offline", "Disk space probe failed: ${ex.message}")
            -1L
        }
    }

    private fun postCompletionNotificationIfEnabled(name: String, sizeBytes: Long) {
        if (!appState.settings.value.notifyDownloadComplete) return
        try {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "离线下载",
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
                manager.createNotificationChannel(channel)
            }
            val notification = NotificationCompat.Builder(appContext, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("离线下载完成")
                .setContentText("$name（${Formatters.formatBytes(sizeBytes)}）")
                .setAutoCancel(true)
                .build()
            manager.notify(notificationIdCounter.incrementAndGet(), notification)
        } catch (ex: SecurityException) {
            AppLogger.d("Offline", "Notification permission not granted: ${ex.message}")
        } catch (ex: Exception) {
            AppLogger.w("Offline", "Failed to post completion notification: ${ex.message}")
        }
    }

    private suspend fun copyFileCancellable(src: File, dst: File) {
        val parent = dst.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(parent ?: encTempDir, ".${dst.name}.${UUID.randomUUID()}.tmp")
        var moved = false
        try {
            val buf = ByteArray(STREAM_BUFFER_SIZE)
            FileInputStream(src).use { input ->
                FileOutputStream(tmp).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read == -1) break
                        if (read > 0) output.write(buf, 0, read)
                    }
                    output.flush()
                }
            }
            moveAtomically(tmp, dst)
            moved = true
        } finally {
            if (!moved) {
                runCatching { if (tmp.exists()) tmp.delete() }
            }
        }
    }

    private fun cleanupTempFiles(jobId: String) {
        val part = File(partDir, "$jobId.part")
        val enc = File(encTempDir, "$jobId.enc")
        runCatching { if (part.exists()) part.delete() }
        runCatching { if (enc.exists()) enc.delete() }
    }

    private fun ensureDirectories() {
        if (!rootDir.exists()) rootDir.mkdirs()
        if (!partDir.exists()) partDir.mkdirs()
        if (!encTempDir.exists()) encTempDir.mkdirs()
    }

    private fun makeLocalFileName(id: String, fileExtension: String): String {
        val hash = DiskImageCache.sha256Hex(id)
        val cleanExt = fileExtension.trim().trimStart('.').lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]"), "")
            .take(16)
        return if (cleanExt.isEmpty()) hash else "$hash.$cleanExt"
    }

    private fun resolveExtension(name: String, isVideo: Boolean): String {
        val ext = PathUtils.fileExtension(name)
        return if (ext.isNotEmpty()) ext else if (isVideo) "mp4" else "bin"
    }

    private fun computeProgress(written: Long, total: Long): Double {
        if (total <= 0L) return 0.0
        return (written.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)
    }

    private fun parseContentRangeTotal(contentRange: String?): Long? {
        if (contentRange.isNullOrBlank()) return null
        val slash = contentRange.lastIndexOf('/')
        if (slash < 0 || slash == contentRange.lastIndex) return null
        val totalPart = contentRange.substring(slash + 1).trim()
        if (totalPart == "*") return null
        return totalPart.toLongOrNull()
    }

    private fun writeTextAtomically(target: File, content: String) {
        val parent = target.parentFile ?: rootDir
        val tmp = File(parent, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            tmp.writeText(content, Charsets.UTF_8)
            moveAtomically(tmp, target)
        } catch (ex: Exception) {
            AppLogger.w("Offline", "Failed persisting ${target.name}: ${ex.message}")
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            Files.copy(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            source.delete()
        }
    }

    companion object {
        private const val STREAM_BUFFER_SIZE: Int = 64 * 1024
        private const val PROGRESS_EMIT_INTERVAL_MS: Long = 150L
        private const val PROGRESS_EMIT_INTERVAL_NS: Long = 150_000_000L
        private const val EMA_PREVIOUS_WEIGHT: Double = 0.65
        private const val EMA_CURRENT_WEIGHT: Double = 0.35
        internal const val MIN_FREE_DISK_RESERVE_BYTES: Long = 64L * 1024L * 1024L
        private const val MAX_GALLERY_FILENAME_LENGTH: Int = 200
        private const val NOTIFICATION_CHANNEL_ID: String = "openlist_offline_downloads"

        /**
         * Pure disk-headroom guard testable on JVM (AND-CORE-15).
         *
         * - `usableBytes < 0L` means the storage probe was unavailable (skip headroom guard).
         * - `usableBytes == 0L` means the disk is genuinely full and MUST throw [IOException].
         * - Uses overflow-safe addition for `requiredBytes + reserveBytes`.
         */
        internal fun checkDiskHeadroom(
            usableBytes: Long,
            requiredBytes: Long,
            stageLabel: String,
            reserveBytes: Long = MIN_FREE_DISK_RESERVE_BYTES,
        ) {
            if (requiredBytes <= 0L) return
            if (usableBytes < 0L) return
            val needed = if (Long.MAX_VALUE - requiredBytes < reserveBytes) {
                Long.MAX_VALUE
            } else {
                requiredBytes + reserveBytes
            }
            if (usableBytes < needed) {
                throw IOException(
                    "存储空间不足，无法$stageLabel（需要约 ${Formatters.formatBytes(requiredBytes)}，剩余 ${Formatters.formatBytes(usableBytes)}）",
                )
            }
        }

        /**
         * Sanitizes a gallery export name into a strict single-segment leaf filename safe for both
         * MediaStore DISPLAY_NAME and legacy API 26–28 `File(targetDir, name)` writes (AND-CORE-05).
         */
        internal fun sanitizeGalleryFileName(
            displayName: String,
            fallbackName: String = "openlist_media",
        ): String {
            fun cleanLeaf(raw: String): String {
                val strippedControls = buildString(raw.length) {
                    for (ch in raw) {
                        if (ch.code >= 0x20 && ch.code != 0x7F) {
                            append(ch)
                        }
                    }
                }
                val leaf = strippedControls
                    .replace('\\', '/')
                    .substringAfterLast('/')
                    .trim()
                if (leaf.isEmpty() || leaf == "." || leaf == "..") return ""
                var safe = leaf.replace(Regex("[:*?\"<>|/]"), "_")
                while (safe.contains("..")) {
                    safe = safe.replace("..", "_")
                }
                safe = safe.trimStart('.', ' ').trimEnd('.', ' ')
                if (safe.isEmpty() || safe == "." || safe == "..") return ""
                return if (safe.length > MAX_GALLERY_FILENAME_LENGTH) {
                    val ext = PathUtils.fileExtension(safe)
                    if (ext.isNotEmpty() && ext.length <= 16) {
                        val maxStem = (MAX_GALLERY_FILENAME_LENGTH - ext.length - 1).coerceAtLeast(1)
                        "${PathUtils.fileStem(safe).take(maxStem)}.$ext"
                    } else {
                        safe.take(MAX_GALLERY_FILENAME_LENGTH)
                    }
                } else {
                    safe
                }
            }

            return cleanLeaf(displayName)
                .ifEmpty { cleanLeaf(fallbackName) }
                .ifEmpty { "openlist_media" }
        }
    }
}
