package com.example.download

import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import com.example.DownloadActivity
import com.example.DownloadNotificationHelper
import com.example.R
import com.example.model.Video
import com.example.model.VideoUrlUtils
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

class VideoDownloadManager private constructor(context: Context) {

    sealed class EnqueueResult {
        data class Started(val record: VideoDownloadRecord) : EnqueueResult()
        data class AlreadyExists(val record: VideoDownloadRecord) : EnqueueResult()
        data class Unavailable(val reason: String) : EnqueueResult()
    }

    private data class VerifiedMediaHeader(
        val finalUrl: String,
        val mimeType: String,
        val contentLength: Long,
        val suggestedFileName: String
    )

    private val appContext = context.applicationContext
    private val systemDownloadManager =
        appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val recordsLock = Any()
    private val inFlightGallerySaveIds = HashSet<String>()
    private val notifiedCompletionIds = HashSet<String>()
    private var recordsList: MutableList<VideoDownloadRecord> = loadPersistedRecords().toMutableList()

    private val _downloads = MutableStateFlow(recordsList.toList())
    val downloads: StateFlow<List<VideoDownloadRecord>> = _downloads.asStateFlow()

    @Volatile
    private var pollingJob: Job? = null

    init {
        refreshDownloads()
    }

    fun getVideoDownloadsDirectory(): File {
        val base = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir
        return File(base, VIDEO_SUBFOLDER).apply { if (!exists()) mkdirs() }
    }

    fun getTotalVideoStorageBytes(): Long {
        val dir = getVideoDownloadsDirectory()
        return dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    fun refreshDownloads() {
        scope.launch {
            syncActiveSystemDownloads()
        }
    }

    suspend fun inspectAndEnqueueVideoDownload(
        video: Video,
        ageVerified: Boolean = false
    ): EnqueueResult =
        withContext(Dispatchers.IO) {
            if ((video.requiresAgeVerification ||
                    com.example.repository.VideoContentSafetyFilter.isRestrictedVideo(video)) &&
                !ageVerified
            ) {
                return@withContext EnqueueResult.Unavailable(
                    appContext.getString(R.string.videos_age_underage_blocked)
                )
            }

            val rawUrl = video.resolveAuthorizedDownloadUrl(ageVerified = ageVerified)
                ?: return@withContext EnqueueResult.Unavailable(
                    appContext.getString(R.string.videos_download_unavailable_reason)
                )

            if (!hasNetworkConnection()) {
                return@withContext EnqueueResult.Unavailable(
                    appContext.getString(R.string.download_no_network)
                )
            }

            // If this video already has an active or completed offline file, avoid duplicate enqueue
            val existing = synchronized(recordsLock) {
                recordsList.firstOrNull {
                    it.videoId == video.id && (
                        it.status == VideoDownloadStatus.PENDING ||
                            it.status == VideoDownloadStatus.RUNNING ||
                            it.status == VideoDownloadStatus.PAUSED ||
                            it.isFileAvailableOffline
                        )
                }
            }
            if (existing != null) {
                return@withContext EnqueueResult.AlreadyExists(existing)
            }

            val inspected = inspectMediaHeaders(rawUrl, video.title)
                ?: return@withContext EnqueueResult.Unavailable(
                    appContext.getString(R.string.videos_download_html_blocked)
                )

            enqueueVerifiedMedia(video, inspected)
        }

    suspend fun retryDownload(recordId: String): EnqueueResult = withContext(Dispatchers.IO) {
        val target = synchronized(recordsLock) {
            recordsList.firstOrNull { it.id == recordId }
        } ?: return@withContext EnqueueResult.Unavailable("Download entry not found.")

        if (!VideoUrlUtils.isValidHttpsUrl(target.downloadUrl)) {
            return@withContext EnqueueResult.Unavailable(
                appContext.getString(R.string.videos_download_unavailable_reason)
            )
        }
        if (!hasNetworkConnection()) {
            return@withContext EnqueueResult.Unavailable(
                appContext.getString(R.string.download_no_network)
            )
        }

        if (target.systemDownloadId > 0L) {
            runCatching { systemDownloadManager.remove(target.systemDownloadId) }
        }
        if (target.localFilePath.isNotBlank()) {
            runCatching { File(target.localFilePath).delete() }
        }

        val inspected = inspectMediaHeaders(target.downloadUrl, target.title)
            ?: return@withContext EnqueueResult.Unavailable(
                appContext.getString(R.string.videos_download_html_blocked)
            )

        val videoPlaceholder = Video(
            id = target.videoId,
            categoryId = 0L,
            categoryName = "",
            title = target.title,
            description = "",
            coverUrl = target.thumbnailUrl,
            videoUrl = inspected.finalUrl,
            embedUrl = null,
            explicitDownloadUrl = inspected.finalUrl,
            isDownloadAllowed = true,
            durationSeconds = 0L,
            durationText = "",
            tagsRaw = "",
            views = 0L,
            likes = 0L,
            createdAt = ""
        )
        enqueueVerifiedMedia(videoPlaceholder, inspected, replacingId = target.id)
    }

    fun cancelDownload(recordId: String) {
        scope.launch {
            var target: VideoDownloadRecord? = null
            synchronized(recordsLock) {
                val idx = recordsList.indexOfFirst { it.id == recordId }
                if (idx >= 0) {
                    val current = recordsList[idx]
                    target = current
                    recordsList[idx] = current.copy(
                        status = VideoDownloadStatus.CANCELLED,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                    persistAndEmitLocked()
                }
            }
            target?.let {
                if (it.systemDownloadId > 0L) {
                    runCatching { systemDownloadManager.remove(it.systemDownloadId) }
                }
                if (it.localFilePath.isNotBlank()) {
                    runCatching { File(it.localFilePath).delete() }
                }
            }
        }
    }

    fun deleteDownload(recordId: String, deleteLocalFile: Boolean = true) {
        scope.launch {
            var target: VideoDownloadRecord? = null
            synchronized(recordsLock) {
                val idx = recordsList.indexOfFirst { it.id == recordId }
                if (idx >= 0) {
                    target = recordsList.removeAt(idx)
                    persistAndEmitLocked()
                }
            }
            target?.let {
                if (it.systemDownloadId > 0L) {
                    runCatching { systemDownloadManager.remove(it.systemDownloadId) }
                }
                if (deleteLocalFile && it.localFilePath.isNotBlank()) {
                    runCatching { File(it.localFilePath).delete() }
                }
            }
        }
    }

    fun clearCompleted() {
        scope.launch {
            val toDeleteFiles = mutableListOf<String>()
            synchronized(recordsLock) {
                val iterator = recordsList.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    if (item.status == VideoDownloadStatus.SUCCESSFUL ||
                        item.status == VideoDownloadStatus.CANCELLED
                    ) {
                        if (item.localFilePath.isNotBlank()) {
                            toDeleteFiles.add(item.localFilePath)
                        }
                        iterator.remove()
                    }
                }
                persistAndEmitLocked()
            }
            toDeleteFiles.forEach { path ->
                runCatching { File(path).delete() }
            }
        }
    }

    fun onSystemDownloadCompleted(systemDownloadId: Long) {
        if (systemDownloadId <= 0L) return
        scope.launch {
            val matched = synchronized(recordsLock) {
                recordsList.firstOrNull { it.systemDownloadId == systemDownloadId }
            } ?: return@launch

            val updated = querySingleSystemDownload(matched)
            val finalized = finalizeRecordTransition(previous = matched, updated = updated)
            synchronized(recordsLock) {
                val idx = recordsList.indexOfFirst { it.id == finalized.id }
                if (idx >= 0) {
                    recordsList[idx] = finalized
                    persistAndEmitLocked()
                }
            }
        }
    }

    internal fun finalizeRecordTransition(
        previous: VideoDownloadRecord,
        updated: VideoDownloadRecord
    ): VideoDownloadRecord {
        if (updated.status == VideoDownloadStatus.FAILED) {
            if (previous.status != VideoDownloadStatus.FAILED && markNotifiedLocked(updated.id)) {
                showVideoDownloadNotification(updated, success = false)
            }
            return updated
        }

        if (updated.status != VideoDownloadStatus.SUCCESSFUL || !updated.isFileAvailableOffline) {
            return updated
        }

        var finalRecord = updated
        val shouldAttemptGallerySave = synchronized(recordsLock) {
            if (!finalRecord.isSavedToGallery && inFlightGallerySaveIds.add(finalRecord.id)) {
                true
            } else {
                false
            }
        }

        if (shouldAttemptGallerySave) {
            try {
                val sourceFile = File(finalRecord.localFilePath)
                val saveRes = gallerySaver(
                    appContext,
                    sourceFile,
                    finalRecord.fileName,
                    finalRecord.mimeType
                )
                if (saveRes.success) {
                    finalRecord = finalRecord.copy(
                        galleryUri = saveRes.mediaUriString,
                        galleryDisplayPath = saveRes.displayPath,
                        updatedAtMillis = System.currentTimeMillis()
                    )
                }
            } finally {
                synchronized(recordsLock) {
                    inFlightGallerySaveIds.remove(finalRecord.id)
                }
            }
        }

        if (markNotifiedLocked(finalRecord.id)) {
            showVideoDownloadNotification(finalRecord, success = true)
        }
        return finalRecord
    }

    private fun markNotifiedLocked(recordId: String): Boolean {
        return synchronized(recordsLock) {
            notifiedCompletionIds.add(recordId)
        }
    }

    fun openCompletedVideo(context: Context, record: VideoDownloadRecord): Boolean {
        val file = File(record.localFilePath)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return false

        val uri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        }.getOrNull() ?: return false

        val mime = normalizePlayableVideoMime(record.mimeType, record.fileName)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context === appContext) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return try {
            context.startActivity(viewIntent)
            true
        } catch (_: ActivityNotFoundException) {
            val fallbackIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context === appContext) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            runCatching {
                context.startActivity(fallbackIntent)
                true
            }.getOrDefault(false)
        }
    }

    private fun enqueueVerifiedMedia(
        video: Video,
        header: VerifiedMediaHeader,
        replacingId: String? = null
    ): EnqueueResult {
        val videoDir = getVideoDownloadsDirectory()
        val uniqueFileName = resolveUniqueFileName(videoDir, header.suggestedFileName)
        val destinationFile = File(videoDir, uniqueFileName)

        val request = DownloadManager.Request(Uri.parse(header.finalUrl)).apply {
            setTitle(video.title.ifBlank { uniqueFileName })
            setDescription(appContext.getString(R.string.videos_title))
            setMimeType(header.mimeType)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
            setDestinationInExternalFilesDir(
                appContext,
                Environment.DIRECTORY_DOWNLOADS,
                "$VIDEO_SUBFOLDER/$uniqueFileName"
            )
        }

        val systemId = try {
            systemDownloadManager.enqueue(request)
        } catch (e: Exception) {
            return EnqueueResult.Unavailable(
                e.localizedMessage ?: appContext.getString(R.string.videos_download_unavailable_reason)
            )
        }

        val now = System.currentTimeMillis()
        val record = VideoDownloadRecord(
            id = replacingId ?: java.util.UUID.randomUUID().toString(),
            videoId = video.id,
            title = video.title.ifBlank { uniqueFileName },
            thumbnailUrl = video.coverUrl,
            downloadUrl = header.finalUrl,
            fileName = uniqueFileName,
            localFilePath = destinationFile.absolutePath,
            mimeType = header.mimeType,
            systemDownloadId = systemId,
            status = VideoDownloadStatus.PENDING,
            bytesDownloaded = 0L,
            bytesTotal = header.contentLength,
            createdAtMillis = now,
            updatedAtMillis = now
        )

        synchronized(recordsLock) {
            if (replacingId != null) {
                recordsList.removeAll { it.id == replacingId }
            }
            recordsList.add(0, record)
            persistAndEmitLocked()
        }

        ensurePollingActive()
        return EnqueueResult.Started(record)
    }

    private fun inspectMediaHeaders(rawUrl: String, fallbackTitle: String): VerifiedMediaHeader? {
        if (!VideoUrlUtils.isValidHttpsUrl(rawUrl)) return null
        if (VideoUrlUtils.isHlsOrDashManifest(rawUrl) || VideoUrlUtils.isWebPageUrl(rawUrl)) {
            return null
        }

        val headResult = runCatching {
            val req = Request.Builder().url(rawUrl).head().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code == 405) {
                    null
                } else if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code}")
                } else {
                    extractHeaderInfo(
                        finalUrl = resp.request.url.toString(),
                        contentType = resp.header("Content-Type"),
                        contentDisposition = resp.header("Content-Disposition"),
                        contentLengthHeader = resp.header("Content-Length"),
                        fallbackTitle = fallbackTitle
                    )
                }
            }
        }

        if (headResult.isSuccess && headResult.getOrNull() != null) {
            return headResult.getOrNull()
        }

        // Some CDNs block HEAD; probe a single-byte GET cleanly before rejecting
        val rangeProbe = runCatching {
            val req = Request.Builder()
                .url(rawUrl)
                .get()
                .addHeader("Range", "bytes=0-0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                extractHeaderInfo(
                    finalUrl = resp.request.url.toString(),
                    contentType = resp.header("Content-Type"),
                    contentDisposition = resp.header("Content-Disposition"),
                    contentLengthHeader = resp.header("Content-Range")
                        ?.substringAfter('/', "")
                        ?.trim()
                        ?: resp.header("Content-Length"),
                    fallbackTitle = fallbackTitle
                )
            }
        }.getOrNull()

        return rangeProbe
    }

    private fun extractHeaderInfo(
        finalUrl: String,
        contentType: String?,
        contentDisposition: String?,
        contentLengthHeader: String?,
        fallbackTitle: String
    ): VerifiedMediaHeader? {
        if (!VideoUrlUtils.isValidHttpsUrl(finalUrl)) return null

        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (BLOCKED_MIMES.any { mime.contains(it) }) {
            return null
        }

        val resolvedFileName = buildSafeVideoFileName(
            finalUrl = finalUrl,
            contentDisposition = contentDisposition,
            mimeType = mime,
            fallbackTitle = fallbackTitle
        )
        val hasKnownVideoExtension = VIDEO_EXTENSIONS.any {
            resolvedFileName.lowercase(Locale.US).endsWith(it)
        }
        val isAllowedMime = mime.startsWith("video/") ||
            (mime == "application/octet-stream" && hasKnownVideoExtension) ||
            (mime.isBlank() && hasKnownVideoExtension)

        if (!isAllowedMime) {
            return null
        }

        val effectiveMime = if (mime.startsWith("video/")) {
            mime
        } else {
            normalizePlayableVideoMime(mime, resolvedFileName)
        }

        return VerifiedMediaHeader(
            finalUrl = finalUrl,
            mimeType = effectiveMime,
            contentLength = contentLengthHeader?.toLongOrNull()?.takeIf { it > 0L } ?: -1L,
            suggestedFileName = resolvedFileName
        )
    }

    private fun ensurePollingActive() {
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            while (isActive) {
                val hasActive = syncActiveSystemDownloads()
                if (!hasActive) break
                delay(700L)
            }
        }
    }

    private fun syncActiveSystemDownloads(): Boolean {
        val activeSnapshot = synchronized(recordsLock) {
            recordsList.filter {
                it.systemDownloadId > 0L && (
                    it.status == VideoDownloadStatus.PENDING ||
                        it.status == VideoDownloadStatus.RUNNING ||
                        it.status == VideoDownloadStatus.PAUSED
                    )
            }
        }
        if (activeSnapshot.isEmpty()) return false

        var anyStillActive = false
        val updatedMap = HashMap<String, VideoDownloadRecord>(activeSnapshot.size)
        for (item in activeSnapshot) {
            val updated = querySingleSystemDownload(item)
            val finalized = finalizeRecordTransition(previous = item, updated = updated)
            updatedMap[finalized.id] = finalized
            if (finalized.status == VideoDownloadStatus.PENDING ||
                finalized.status == VideoDownloadStatus.RUNNING ||
                finalized.status == VideoDownloadStatus.PAUSED
            ) {
                anyStillActive = true
            }
        }

        synchronized(recordsLock) {
            var changed = false
            for (i in recordsList.indices) {
                val replacement = updatedMap[recordsList[i].id]
                if (replacement != null && replacement != recordsList[i]) {
                    recordsList[i] = replacement
                    changed = true
                }
            }
            if (changed) {
                persistAndEmitLocked()
            }
        }
        return anyStillActive
    }

    private fun querySingleSystemDownload(item: VideoDownloadRecord): VideoDownloadRecord {
        if (item.systemDownloadId <= 0L) return item
        val query = DownloadManager.Query().setFilterById(item.systemDownloadId)
        val cursor = runCatching { systemDownloadManager.query(query) }.getOrNull() ?: return item
        cursor.use {
            if (!it.moveToFirst()) return item

            val statusCol = it.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val downloadedCol = it.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val totalCol = it.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val reasonCol = it.getColumnIndex(DownloadManager.COLUMN_REASON)

            val dmStatus = if (statusCol >= 0) it.getInt(statusCol) else DownloadManager.STATUS_RUNNING
            val bytesDown = if (downloadedCol >= 0) it.getLong(downloadedCol).coerceAtLeast(0L) else item.bytesDownloaded
            val bytesTotal = if (totalCol >= 0) {
                val v = it.getLong(totalCol)
                if (v > 0L) v else item.bytesTotal
            } else {
                item.bytesTotal
            }
            val dmReason = if (reasonCol >= 0) it.getInt(reasonCol) else 0

            val mappedStatus = when (dmStatus) {
                DownloadManager.STATUS_PENDING -> VideoDownloadStatus.PENDING
                DownloadManager.STATUS_RUNNING -> VideoDownloadStatus.RUNNING
                DownloadManager.STATUS_PAUSED -> VideoDownloadStatus.PAUSED
                DownloadManager.STATUS_SUCCESSFUL -> VideoDownloadStatus.SUCCESSFUL
                DownloadManager.STATUS_FAILED -> VideoDownloadStatus.FAILED
                else -> item.status
            }

            val failureText = if (mappedStatus == VideoDownloadStatus.FAILED) {
                "Download failed (code $dmReason)"
            } else {
                null
            }

            return item.copy(
                status = mappedStatus,
                bytesDownloaded = if (mappedStatus == VideoDownloadStatus.SUCCESSFUL && bytesTotal > 0L) {
                    bytesTotal
                } else {
                    bytesDown
                },
                bytesTotal = bytesTotal,
                failureReason = failureText,
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    private fun showVideoDownloadNotification(record: VideoDownloadRecord, success: Boolean) {
        if (!DownloadNotificationHelper.hasNotificationPermission(appContext)) return
        ensureVideoNotificationChannel()

        val clickIntent = Intent(appContext, DownloadActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(DownloadActivity.EXTRA_INITIAL_TAB, DownloadActivity.TAB_VIDEOS)
        }
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            (record.videoId and 0x7FFF).toInt() + 20000,
            clickIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = appContext.getString(
            if (success) R.string.notif_completed_title else R.string.notif_failed_title
        )
        val text = when {
            success && !record.galleryDisplayPath.isNullOrBlank() -> {
                appContext.getString(R.string.video_notif_saved_gallery_text, record.galleryDisplayPath)
            }
            success -> {
                appContext.getString(R.string.video_notif_completed_text, record.title)
            }
            else -> {
                appContext.getString(R.string.video_notif_failed_text, record.title)
            }
        }

        val notification = NotificationCompat.Builder(appContext, VIDEO_NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_cosmo)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        NotificationManagerCompat.from(appContext)
            .notify((record.id.hashCode() and 0x7FFFFFFF), notification)
    }

    private fun ensureVideoNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                VIDEO_NOTIF_CHANNEL_ID,
                appContext.getString(R.string.video_notif_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = appContext.getString(R.string.video_notif_channel_desc)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun persistAndEmitLocked() {
        val snapshot = recordsList.toList()
        prefs.edit().putString(KEY_RECORDS_JSON, gson.toJson(snapshot)).apply()
        _downloads.value = snapshot
    }

    private fun loadPersistedRecords(): List<VideoDownloadRecord> {
        val raw = prefs.getString(KEY_RECORDS_JSON, null) ?: return emptyList()
        return runCatching {
            val type = object : TypeToken<List<VideoDownloadRecord>>() {}.type
            gson.fromJson<List<VideoDownloadRecord>>(raw, type).orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun hasNetworkConnection(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        private const val PREFS_NAME = "cosmo_video_downloads_prefs"
        private const val KEY_RECORDS_JSON = "video_download_records_json"
        private const val VIDEO_SUBFOLDER = "videos"
        private const val VIDEO_NOTIF_CHANNEL_ID = "cosmo_video_downloads"

        private val VIDEO_EXTENSIONS = listOf(".mp4", ".webm", ".mkv", ".mov", ".m4v", ".3gp", ".avi")
        private val BLOCKED_MIMES = listOf(
            "text/html",
            "application/xhtml+xml",
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            "audio/mpegurl",
            "application/dash+xml"
        )

        @Volatile
        private var instance: VideoDownloadManager? = null

        @Volatile
        internal var gallerySaver: (Context, File, String, String) -> VideoMediaStoreSaver.SaveResult =
            VideoMediaStoreSaver::saveCompletedVideoToGallery

        fun getInstance(context: Context): VideoDownloadManager {
            return instance ?: synchronized(this) {
                instance ?: VideoDownloadManager(context.applicationContext).also { instance = it }
            }
        }

        internal fun resolveUniqueFileName(directory: File, desiredName: String): String {
            val dotIdx = desiredName.lastIndexOf('.')
            val base = if (dotIdx > 0) desiredName.substring(0, dotIdx) else desiredName
            val ext = if (dotIdx > 0) desiredName.substring(dotIdx) else ""
            var candidate = desiredName
            var counter = 1
            while (File(directory, candidate).exists()) {
                candidate = "${base}_$counter$ext"
                counter++
            }
            return candidate
        }

        internal fun buildSafeVideoFileName(
            finalUrl: String,
            contentDisposition: String?,
            mimeType: String,
            fallbackTitle: String
        ): String {
            val fromDisposition = parseFileNameFromContentDisposition(contentDisposition)
            val fromUrl = runCatching {
                val path = URI(finalUrl).path.orEmpty()
                val seg = path.substringAfterLast('/')
                URLDecoder.decode(seg, StandardCharsets.UTF_8.name())
            }.getOrNull()

            val chosenRaw = when {
                !fromDisposition.isNullOrBlank() -> fromDisposition
                !fromUrl.isNullOrBlank() && fromUrl.contains('.') -> fromUrl
                fallbackTitle.isNotBlank() -> fallbackTitle
                else -> "cosmo_video_${System.currentTimeMillis()}"
            }

            val cleaned = chosenRaw
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .replace(Regex("_+"), "_")
                .trim('_')
                .ifBlank { "cosmo_video_${System.currentTimeMillis()}" }

            val hasExt = VIDEO_EXTENSIONS.any { cleaned.lowercase(Locale.US).endsWith(it) }
            if (hasExt) return cleaned

            val ext = when {
                mimeType.contains("webm") -> ".webm"
                mimeType.contains("matroska") || mimeType.contains("mkv") -> ".mkv"
                mimeType.contains("quicktime") -> ".mov"
                else -> ".mp4"
            }
            return "$cleaned$ext"
        }

        internal fun parseFileNameFromContentDisposition(disposition: String?): String? {
            if (disposition.isNullOrBlank()) return null
            val rfcMatch = Regex("""filename\*\s*=\s*(?:UTF-8''|utf-8'')?([^;]+)""")
                .find(disposition)
            if (rfcMatch != null) {
                val raw = rfcMatch.groupValues[1].trim().trim('"')
                return runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrNull()
            }
            val match = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
                .find(disposition)
            return match?.groupValues?.getOrNull(1)?.trim()
        }

        internal fun normalizePlayableVideoMime(mimeType: String, fileName: String): String {
            val lower = mimeType.lowercase(Locale.US)
            if (lower.startsWith("video/")) return lower
            val lowerName = fileName.lowercase(Locale.US)
            return when {
                lowerName.endsWith(".webm") -> "video/webm"
                lowerName.endsWith(".mkv") -> "video/x-matroska"
                lowerName.endsWith(".mov") -> "video/quicktime"
                lowerName.endsWith(".3gp") -> "video/3gpp"
                else -> "video/mp4"
            }
        }
    }
}
