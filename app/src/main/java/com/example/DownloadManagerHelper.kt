package com.example

import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.webkit.URLUtil
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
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
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class DownloadManagerHelper private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val downloadManager =
        appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val workManager = WorkManager.getInstance(appContext)
    private val repository = DownloadRepository.getInstance(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var pollingJob: Job? = null

    private val _downloads = MutableStateFlow<List<DownloadItem>>(emptyList())
    val downloads: StateFlow<List<DownloadItem>> = _downloads.asStateFlow()

    init {
        scope.launch {
            repository.allDownloads.collect { list ->
                _downloads.value = list
                val hasActiveDm = list.any {
                    it.engine == DownloadEngine.DOWNLOAD_MANAGER &&
                        (it.status == DownloadStatus.PENDING ||
                            it.status == DownloadStatus.RUNNING ||
                            it.status == DownloadStatus.PAUSED)
                }
                if (hasActiveDm) {
                    startPollingIfNeeded()
                }
            }
        }
        scope.launch {
            refreshDownloads()
        }
    }

    sealed class EnqueueResult {
        data class Started(val item: DownloadItem) : EnqueueResult()
        data class HostingPage(val url: String) : EnqueueResult()
        data class Unsupported(val url: String, val reason: String) : EnqueueResult()
    }

    suspend fun inspectAndEnqueueDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        cookies: String?,
        gameName: String? = null,
        gameIconUrl: String? = null,
        referer: String? = null,
        fromDownloadListener: Boolean = false
    ): EnqueueResult = withContext(Dispatchers.IO) {
        if (!isValidHttpsDownloadUrl(url)) {
            return@withContext EnqueueResult.Unsupported(
                url = url,
                reason = "Only secure HTTPS download links are supported."
            )
        }

        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        val hasAttachmentDisposition = contentDisposition
            ?.lowercase(Locale.US)
            ?.contains("attachment") == true
        val initialGuess = resolveSafeFileName(url, contentDisposition, normalizedMime)

        if (!hasAttachmentDisposition && (isHtmlMime(normalizedMime) || (!fromDownloadListener && isWebPageExtension(initialGuess)))) {
            return@withContext EnqueueResult.HostingPage(url)
        }

        val hasServerConfirmation = !normalizedMime.isNullOrBlank() || !contentDisposition.isNullOrBlank()
        if (hasServerConfirmation && (
                hasAttachmentDisposition ||
                    isPackageMime(normalizedMime) ||
                    UrlClassifier.isAnyDownloadMime(normalizedMime) ||
                    hasPackageExtension(initialGuess) ||
                    UrlClassifier.isDownloadableFileExtension(initialGuess)
                )
        ) {
            val resolvedName = ensurePackageExtensionIfNeeded(initialGuess, normalizedMime)
            return@withContext enqueueDownload(
                url = url,
                fileName = resolvedName,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = normalizedMime ?: guessMimeForFileName(resolvedName),
                cookies = cookies,
                gameName = cleanGameName(gameName, resolvedName),
                gameIconUrl = gameIconUrl,
                referer = referer
            )
        }

        // Probe headers for pre-navigation clicks, redirects, and signed URLs so HTML pages are never saved as files
        val probe = probeRemoteHeaders(url, userAgent, cookies, referer)
        if (probe.isHtmlPage && !hasAttachmentDisposition) {
            return@withContext EnqueueResult.HostingPage(probe.finalUrl ?: url)
        }

        val effectiveMime = probe.contentType ?: normalizedMime
        val effectiveDisposition = probe.contentDisposition ?: contentDisposition
        val effectiveAttachment = effectiveDisposition
            ?.lowercase(Locale.US)
            ?.contains("attachment") == true
        val effectiveName = resolveSafeFileName(
            url = probe.finalUrl ?: url,
            contentDisposition = effectiveDisposition,
            mimeType = effectiveMime
        )

        if (!effectiveAttachment && (isHtmlMime(effectiveMime) || (!fromDownloadListener && isWebPageExtension(effectiveName)))) {
            return@withContext EnqueueResult.HostingPage(url)
        }

        if (effectiveAttachment ||
            fromDownloadListener ||
            isPackageMime(effectiveMime) ||
            UrlClassifier.isAnyDownloadMime(effectiveMime) ||
            hasPackageExtension(effectiveName) ||
            UrlClassifier.isDownloadableFileExtension(effectiveName) ||
            isBinaryDownloadMime(effectiveMime)
        ) {
            val resolvedName = ensurePackageExtensionIfNeeded(effectiveName, effectiveMime)
            return@withContext enqueueDownload(
                url = probe.finalUrl ?: url,
                fileName = resolvedName,
                userAgent = userAgent,
                contentDisposition = effectiveDisposition,
                mimeType = effectiveMime ?: guessMimeForFileName(resolvedName),
                cookies = cookies,
                gameName = cleanGameName(gameName, resolvedName),
                gameIconUrl = gameIconUrl,
                referer = referer
            )
        }

        EnqueueResult.HostingPage(url)
    }

    private suspend fun enqueueDownload(
        url: String,
        fileName: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        cookies: String?,
        gameName: String,
        gameIconUrl: String?,
        referer: String? = null
    ): EnqueueResult {
        val cleanName = sanitizeFileName(fileName)
        val format = DownloadFormat.detect(cleanName, mimeType)

        return if (ThemeManager.isPreferResumableEngine(appContext)) {
            enqueueResumableWorkerDownload(
                url = url,
                fileName = cleanName,
                format = format,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                cookies = cookies,
                gameName = gameName,
                gameIconUrl = gameIconUrl,
                referer = referer
            )
        } else {
            enqueueSystemDownloadManager(
                url = url,
                fileName = cleanName,
                format = format,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                cookies = cookies,
                gameName = gameName,
                gameIconUrl = gameIconUrl,
                referer = referer
            )
        }
    }

    private suspend fun enqueueResumableWorkerDownload(
        url: String,
        fileName: String,
        format: DownloadFormat,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        cookies: String?,
        gameName: String,
        gameIconUrl: String?,
        referer: String? = null
    ): EnqueueResult {
        return try {
            val item = DownloadItem(
                id = 0L,
                systemDownloadId = -1L,
                url = url,
                gameName = gameName,
                gameIconUrl = gameIconUrl,
                fileName = fileName,
                format = format,
                engine = DownloadEngine.RESUMABLE_HTTP,
                mimeType = mimeType,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                cookies = cookies,
                status = DownloadStatus.PENDING,
                bytesDownloaded = 0L,
                bytesTotal = -1L,
                progressPercent = 0,
                supportsRangeResume = true
            )
            val newId = repository.insert(item)
            val saved = item.copy(id = newId)
            scheduleWorker(newId, referer)
            EnqueueResult.Started(saved)
        } catch (e: Exception) {
            EnqueueResult.Unsupported(url, e.localizedMessage ?: "Failed to queue download.")
        }
    }

    private suspend fun enqueueSystemDownloadManager(
        url: String,
        fileName: String,
        format: DownloadFormat,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        cookies: String?,
        gameName: String,
        gameIconUrl: String?,
        referer: String? = null
    ): EnqueueResult {
        return try {
            val uri = Uri.parse(url)
            val wifiOnly = ThemeManager.isWifiOnlyDownloads(appContext)
            val request = DownloadManager.Request(uri).apply {
                setTitle(gameName)
                setDescription(fileName)
                if (!mimeType.isNullOrBlank()) {
                    setMimeType(mimeType)
                }
                if (!cookies.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookies)
                }
                if (!userAgent.isNullOrBlank()) {
                    addRequestHeader("User-Agent", userAgent)
                }
                if (!referer.isNullOrBlank() && isValidHttpsDownloadUrl(referer)) {
                    addRequestHeader("Referer", referer)
                }
                setAllowedOverMetered(!wifiOnly)
                setAllowedOverRoaming(!wifiOnly)
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                setDestinationInExternalFilesDir(
                    appContext,
                    Environment.DIRECTORY_DOWNLOADS,
                    fileName
                )
            }

            val systemId = downloadManager.enqueue(request)
            val item = DownloadItem(
                id = 0L,
                systemDownloadId = systemId,
                url = url,
                gameName = gameName,
                gameIconUrl = gameIconUrl,
                fileName = fileName,
                format = format,
                engine = DownloadEngine.DOWNLOAD_MANAGER,
                mimeType = mimeType,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                cookies = cookies,
                status = DownloadStatus.PENDING,
                bytesDownloaded = 0L,
                bytesTotal = -1L,
                progressPercent = 0,
                supportsRangeResume = false
            )
            val rowId = repository.insert(item)
            refreshDownloads()
            startPollingIfNeeded()
            EnqueueResult.Started(item.copy(id = rowId))
        } catch (e: Exception) {
            EnqueueResult.Unsupported(
                url = url,
                reason = e.localizedMessage ?: "Failed to enqueue system download."
            )
        }
    }

    private fun scheduleWorker(downloadId: Long, referer: String? = null) {
        val wifiOnly = ThemeManager.isWifiOnlyDownloads(appContext)
        val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .build()

        val inputDataBuilder = Data.Builder()
            .putLong(DownloadWorker.KEY_DOWNLOAD_ID, downloadId)
        if (!referer.isNullOrBlank() && isValidHttpsDownloadUrl(referer)) {
            inputDataBuilder.putString(DownloadWorker.KEY_REFERER, referer)
        }
        val inputData = inputDataBuilder.build()

        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            .setInputData(inputData)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()

        workManager.enqueueUniqueWork(
            DownloadWorker.uniqueWorkName(downloadId),
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun pauseDownload(downloadId: Long) {
        scope.launch {
            val item = repository.getById(downloadId) ?: return@launch
            if (item.engine != DownloadEngine.RESUMABLE_HTTP) return@launch
            workManager.cancelUniqueWork(DownloadWorker.uniqueWorkName(downloadId))
            repository.update(
                item.copy(
                    status = DownloadStatus.PAUSED,
                    reasonMessage = null
                )
            )
            DownloadNotificationHelper.cancelNotification(appContext, downloadId)
        }
    }

    fun resumeDownload(downloadId: Long) {
        scope.launch {
            val item = repository.getById(downloadId) ?: return@launch
            if (item.engine != DownloadEngine.RESUMABLE_HTTP) return@launch
            repository.update(
                item.copy(
                    status = DownloadStatus.PENDING,
                    reasonMessage = null
                )
            )
            scheduleWorker(downloadId)
        }
    }

    fun cancelDownload(downloadId: Long) {
        scope.launch {
            val item = repository.getById(downloadId) ?: return@launch
            repository.update(
                item.copy(
                    status = DownloadStatus.CANCELLED,
                    reasonMessage = null
                )
            )
            if (item.engine == DownloadEngine.RESUMABLE_HTTP) {
                workManager.cancelUniqueWork(DownloadWorker.uniqueWorkName(downloadId))
                item.partFilePath?.let { runCatching { File(it).delete() } }
            } else if (item.systemDownloadId > 0L) {
                runCatching { downloadManager.remove(item.systemDownloadId) }
            }
            DownloadNotificationHelper.cancelNotification(appContext, downloadId)
        }
    }

    suspend fun retryDownload(downloadId: Long): EnqueueResult = withContext(Dispatchers.IO) {
        val item = repository.getById(downloadId)
            ?: return@withContext EnqueueResult.Unsupported("", "Download record unavailable.")

        if (!isValidHttpsDownloadUrl(item.url)) {
            return@withContext EnqueueResult.Unsupported(item.url, "Invalid download URL.")
        }

        if (item.engine == DownloadEngine.DOWNLOAD_MANAGER && item.systemDownloadId > 0L) {
            runCatching { downloadManager.remove(item.systemDownloadId) }
        }
        if (item.status == DownloadStatus.CANCELLED || item.isMissingCompletedFile) {
            item.partFilePath?.let { runCatching { File(it).delete() } }
        }
        DownloadNotificationHelper.cancelNotification(appContext, downloadId)

        if (ThemeManager.isPreferResumableEngine(appContext) || item.engine == DownloadEngine.RESUMABLE_HTTP) {
            val resetItem = item.copy(
                engine = DownloadEngine.RESUMABLE_HTTP,
                status = DownloadStatus.PENDING,
                reasonCode = 0,
                reasonMessage = null,
                isVerifiedPackage = false,
                bytesDownloaded = if (item.status == DownloadStatus.FAILED && item.partFilePath != null && File(item.partFilePath).exists()) {
                    File(item.partFilePath).length()
                } else 0L
            )
            repository.update(resetItem)
            scheduleWorker(item.id)
            EnqueueResult.Started(resetItem)
        } else {
            repository.deleteById(item.id)
            enqueueSystemDownloadManager(
                url = item.url,
                fileName = item.fileName,
                format = item.format,
                userAgent = item.userAgent,
                contentDisposition = item.contentDisposition,
                mimeType = item.mimeType,
                cookies = item.cookies,
                gameName = item.gameName,
                gameIconUrl = item.gameIconUrl
            )
        }
    }

    fun deleteDownload(downloadId: Long, deleteLocalFile: Boolean = true) {
        scope.launch {
            val item = repository.getById(downloadId) ?: return@launch
            if (item.engine == DownloadEngine.RESUMABLE_HTTP) {
                workManager.cancelUniqueWork(DownloadWorker.uniqueWorkName(downloadId))
            } else if (item.systemDownloadId > 0L) {
                runCatching { downloadManager.remove(item.systemDownloadId) }
            }
            if (deleteLocalFile) {
                item.partFilePath?.let { runCatching { File(it).delete() } }
                item.localFilePath?.let { runCatching { File(it).delete() } }
            }
            DownloadNotificationHelper.cancelNotification(appContext, downloadId)
            repository.deleteById(downloadId)
        }
    }

    fun clearCompleted() {
        scope.launch {
            val snapshot = repository.getAllSnapshot()
            snapshot.filter {
                it.status == DownloadStatus.SUCCESSFUL ||
                    it.status == DownloadStatus.FAILED ||
                    it.status == DownloadStatus.CANCELLED
            }.forEach { item ->
                DownloadNotificationHelper.cancelNotification(appContext, item.id)
            }
            repository.clearFinished()
        }
    }

    fun onSystemDownloadCompleted(systemDownloadId: Long) {
        scope.launch {
            refreshDownloads()
            val item = repository.getBySystemDownloadId(systemDownloadId) ?: return@launch
            when (item.status) {
                DownloadStatus.SUCCESSFUL -> DownloadNotificationHelper.showCompleted(appContext, item)
                DownloadStatus.FAILED -> DownloadNotificationHelper.showFailed(appContext, item)
                else -> Unit
            }
        }
    }

    fun refreshDownloads() {
        scope.launch {
            syncSystemDownloadManagerRows()
        }
    }

    private suspend fun syncSystemDownloadManagerRows() {
        val snapshot = repository.getAllSnapshot()
        val dmItems = snapshot.filter { it.engine == DownloadEngine.DOWNLOAD_MANAGER && it.systemDownloadId > 0L }
        if (dmItems.isEmpty()) return

        val ids = dmItems.map { it.systemDownloadId }.toLongArray()
        val dmRows = HashMap<Long, DownloadRowSnapshot>()

        val query = DownloadManager.Query().setFilterById(*ids)
        var cursor: Cursor? = null
        try {
            cursor = downloadManager.query(query)
            if (cursor != null) {
                val idIdx = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
                val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                val downloadedIdx = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val totalIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val reasonIdx = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)
                val localUriIdx = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)

                while (cursor.moveToNext()) {
                    val sysId = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val rawStatus = if (statusIdx >= 0) cursor.getInt(statusIdx) else DownloadManager.STATUS_PENDING
                    val downloaded = if (downloadedIdx >= 0) cursor.getLong(downloadedIdx) else 0L
                    val total = if (totalIdx >= 0) cursor.getLong(totalIdx) else -1L
                    val reason = if (reasonIdx >= 0) cursor.getInt(reasonIdx) else 0
                    val localUri = if (localUriIdx >= 0) cursor.getString(localUriIdx) else null

                    dmRows[sysId] = DownloadRowSnapshot(
                        status = rawStatus,
                        bytesDownloaded = downloaded,
                        bytesTotal = total,
                        reason = reason,
                        localUri = localUri
                    )
                }
            }
        } catch (_: Exception) {
        } finally {
            cursor?.close()
        }

        var hasActive = false
        for (item in dmItems) {
            if (item.status == DownloadStatus.CANCELLED) continue
            val row = dmRows[item.systemDownloadId] ?: continue

            val newStatus = mapStatus(row.status)
            if (newStatus == DownloadStatus.PENDING || newStatus == DownloadStatus.RUNNING || newStatus == DownloadStatus.PAUSED) {
                hasActive = true
            }

            val bytesDownloaded = row.bytesDownloaded
            val bytesTotal = row.bytesTotal
            val percent = when {
                newStatus == DownloadStatus.SUCCESSFUL -> 100
                bytesTotal > 0L -> ((bytesDownloaded * 100L) / bytesTotal).toInt().coerceIn(0, 100)
                else -> 0
            }

            val localPath = row.localUri?.let { uriStr ->
                runCatching { Uri.parse(uriStr).path }.getOrNull()
            } ?: item.localFilePath

            var verified = item.isVerifiedPackage
            var pkgName = item.resolvedPackageName
            var appLabel = item.resolvedAppLabel

            if (newStatus == DownloadStatus.SUCCESSFUL && !verified && localPath != null) {
                val validation = InstallHelper.validatePackageFile(appContext, localPath, item.format)
                if (validation is InstallHelper.ApkValidationResult.Valid) {
                    verified = true
                    pkgName = validation.packageName
                    appLabel = validation.appLabel
                }
            }

            val reasonMsg = if (newStatus == DownloadStatus.FAILED) {
                describeFailureReason(row.reason)
            } else {
                null
            }

            val updated = item.copy(
                status = newStatus,
                bytesDownloaded = bytesDownloaded,
                bytesTotal = bytesTotal,
                progressPercent = percent,
                localFilePath = localPath,
                contentUriString = row.localUri,
                reasonCode = row.reason,
                reasonMessage = reasonMsg,
                isVerifiedPackage = verified,
                resolvedPackageName = pkgName,
                resolvedAppLabel = appLabel
            )
            if (updated != item) {
                repository.update(updated)
            }
            if (newStatus == DownloadStatus.RUNNING) {
                DownloadNotificationHelper.showProgress(appContext, updated)
            }
        }

        if (hasActive) {
            startPollingIfNeeded()
        }
    }

    fun getTotalStorageBytes(): Long {
        val dir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return 0L
        return dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    fun getDownloadDirectoryDisplayPath(): String {
        return appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.absolutePath
            ?: "App Private Downloads"
    }

    private fun startPollingIfNeeded() {
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            while (isActive) {
                delay(750L)
                syncSystemDownloadManagerRows()
                val stillActiveDm = _downloads.value.any {
                    it.engine == DownloadEngine.DOWNLOAD_MANAGER &&
                        (it.status == DownloadStatus.PENDING ||
                            it.status == DownloadStatus.RUNNING ||
                            it.status == DownloadStatus.PAUSED)
                }
                if (!stillActiveDm) break
            }
        }
    }

    private data class DownloadRowSnapshot(
        val status: Int,
        val bytesDownloaded: Long,
        val bytesTotal: Long,
        val reason: Int,
        val localUri: String?
    )

    private data class HeaderProbeResult(
        val finalUrl: String?,
        val contentType: String?,
        val contentDisposition: String?,
        val isHtmlPage: Boolean
    )

    private fun probeRemoteHeaders(
        urlString: String,
        userAgent: String?,
        cookies: String?,
        referer: String? = null
    ): HeaderProbeResult {
        var currentUrl = urlString
        var redirects = 0
        while (redirects < 5) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    instanceFollowRedirects = false
                    connectTimeout = 7000
                    readTimeout = 7000
                    if (!userAgent.isNullOrBlank()) setRequestProperty("User-Agent", userAgent)
                    if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
                    if (!referer.isNullOrBlank() && isValidHttpsDownloadUrl(referer)) {
                        setRequestProperty("Referer", referer)
                    }
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    if (!location.isNullOrBlank()) {
                        val nextUrl = URL(URL(currentUrl), location).toString()
                        if (!isValidHttpsDownloadUrl(nextUrl)) {
                            return HeaderProbeResult(currentUrl, null, null, false)
                        }
                        currentUrl = nextUrl
                        redirects++
                        continue
                    }
                }
                if (code == HttpURLConnection.HTTP_BAD_METHOD || code == HttpURLConnection.HTTP_FORBIDDEN) {
                    return HeaderProbeResult(currentUrl, null, null, false)
                }
                val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
                val disposition = conn.getHeaderField("Content-Disposition")
                return HeaderProbeResult(
                    finalUrl = currentUrl,
                    contentType = contentType,
                    contentDisposition = disposition,
                    isHtmlPage = isHtmlMime(contentType)
                )
            } catch (_: Exception) {
                return HeaderProbeResult(currentUrl, null, null, false)
            } finally {
                conn?.disconnect()
            }
        }
        return HeaderProbeResult(currentUrl, null, null, false)
    }

    private fun mapStatus(dmStatus: Int): DownloadStatus {
        return when (dmStatus) {
            DownloadManager.STATUS_PENDING -> DownloadStatus.PENDING
            DownloadManager.STATUS_RUNNING -> DownloadStatus.RUNNING
            DownloadManager.STATUS_PAUSED -> DownloadStatus.PAUSED
            DownloadManager.STATUS_SUCCESSFUL -> DownloadStatus.SUCCESSFUL
            DownloadManager.STATUS_FAILED -> DownloadStatus.FAILED
            else -> DownloadStatus.PENDING
        }
    }

    private fun describeFailureReason(reason: Int): String {
        return when (reason) {
            DownloadManager.ERROR_CANNOT_RESUME -> "Cannot resume interrupted download."
            DownloadManager.ERROR_DEVICE_NOT_FOUND -> "Storage device unavailable."
            DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "File already exists at destination."
            DownloadManager.ERROR_FILE_ERROR -> "Storage write error."
            DownloadManager.ERROR_HTTP_DATA_ERROR -> "Network data transfer error."
            DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Insufficient storage space."
            DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "Too many HTTP redirects."
            DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "Server returned an unexpected HTTP status."
            DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for network connection."
            DownloadManager.PAUSED_WAITING_TO_RETRY -> "Waiting to retry."
            else -> if (reason in 400..599) "HTTP error $reason" else "Download interrupted (code $reason)."
        }
    }

    companion object {
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        const val XAPK_MIME_TYPE = "application/vnd.android.xapk"

        @Volatile
        private var instance: DownloadManagerHelper? = null

        fun getInstance(context: Context): DownloadManagerHelper {
            return instance ?: synchronized(this) {
                instance ?: DownloadManagerHelper(context).also { instance = it }
            }
        }

        fun isValidHttpsDownloadUrl(url: String?): Boolean {
            return UrlClassifier.isSafeHttpsUrl(url)
        }

        fun resolveSafeFileName(
            url: String,
            contentDisposition: String?,
            mimeType: String?
        ): String {
            val fromDisposition = UrlClassifier.extractFileNameFromContentDisposition(contentDisposition)
            if (!fromDisposition.isNullOrBlank()) {
                return sanitizeFileName(fromDisposition)
            }
            val fromQuery = UrlClassifier.extractPackageFileNameFromQuery(url)
            if (!fromQuery.isNullOrBlank()) {
                return sanitizeFileName(fromQuery)
            }
            val guessed = URLUtil.guessFileName(url, contentDisposition, mimeType)
            return sanitizeFileName(guessed)
        }

        private fun cleanGameName(rawGameName: String?, fallbackFileName: String): String {
            val trimmed = rawGameName?.trim().orEmpty()
            return if (trimmed.isNotBlank() &&
                !trimmed.equals("COSMO GAME STORE", ignoreCase = true)
            ) {
                trimmed.take(80)
            } else {
                fallbackFileName.substringBeforeLast('.')
                    .replace('_', ' ')
                    .replace('-', ' ')
                    .ifBlank { fallbackFileName }
            }
        }

        private fun ensurePackageExtensionIfNeeded(name: String, mimeType: String?): String {
            return when {
                hasPackageExtension(name) -> name
                isApkMime(mimeType) -> "${name.substringBeforeLast('.', name)}.apk"
                mimeType == XAPK_MIME_TYPE || mimeType == "application/xapk" ->
                    "${name.substringBeforeLast('.', name)}.xapk"
                else -> name
            }
        }

        private fun guessMimeForFileName(fileName: String): String {
            return when {
                fileName.endsWith(".xapk", ignoreCase = true) -> "application/octet-stream"
                fileName.endsWith(".obb", ignoreCase = true) -> "application/octet-stream"
                fileName.endsWith(".apk", ignoreCase = true) -> APK_MIME_TYPE
                fileName.endsWith(".zip", ignoreCase = true) -> "application/zip"
                fileName.endsWith(".rar", ignoreCase = true) -> "application/vnd.rar"
                fileName.endsWith(".7z", ignoreCase = true) -> "application/x-7z-compressed"
                fileName.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
                else -> "application/octet-stream"
            }
        }

        fun sanitizeFileName(raw: String): String {
            val cleaned = raw
                .substringAfterLast('/')
                .substringBefore('?')
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trim('.')
            return if (cleaned.isBlank()) {
                "cosmo_game_${System.currentTimeMillis()}.apk"
            } else {
                cleaned.take(120)
            }
        }

        fun hasPackageExtension(fileName: String): Boolean {
            return UrlClassifier.hasPackageExtension(fileName)
        }

        fun isPackageMime(mime: String?): Boolean {
            return UrlClassifier.isPackageMime(mime)
        }

        fun isApkMime(mime: String?): Boolean {
            return UrlClassifier.isApkMime(mime)
        }

        fun isBinaryDownloadMime(mime: String?): Boolean {
            return UrlClassifier.isBinaryDownloadMime(mime)
        }

        fun isHtmlMime(mime: String?): Boolean {
            return UrlClassifier.isHtmlMime(mime)
        }

        fun isWebPageExtension(fileName: String): Boolean {
            return UrlClassifier.isWebPageExtension(fileName)
        }
    }
}
