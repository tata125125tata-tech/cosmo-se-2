package com.example

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadId = inputData.getLong(KEY_DOWNLOAD_ID, -1L)
        if (downloadId <= 0L) return@withContext Result.failure()

        val repository = DownloadRepository.getInstance(applicationContext)
        val item = repository.getById(downloadId) ?: return@withContext Result.failure()

        if (!DownloadManagerHelper.isValidHttpsDownloadUrl(item.url)) {
            repository.update(
                item.copy(
                    status = DownloadStatus.FAILED,
                    reasonMessage = "Invalid or non-HTTPS download URL."
                )
            )
            return@withContext Result.failure()
        }

        if (ThemeManager.isWifiOnlyDownloads(applicationContext) && !isOnWifi()) {
            val paused = item.copy(
                status = DownloadStatus.PAUSED,
                reasonMessage = applicationContext.getString(R.string.download_wifi_blocked)
            )
            repository.update(paused)
            return@withContext Result.retry()
        }

        val downloadsDir = applicationContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(applicationContext.filesDir, "Download").apply { mkdirs() }
        if (!downloadsDir.exists()) downloadsDir.mkdirs()

        val targetFile = resolveUniqueTargetFile(downloadsDir, item.fileName, item.localFilePath)
        val partFile = item.partFilePath?.let { File(it) }
            ?: File(downloadsDir, "${targetFile.name}.part")

        var existingBytes = if (partFile.exists() && partFile.isFile) partFile.length() else 0L

        var currentItem = item.copy(
            status = DownloadStatus.RUNNING,
            bytesDownloaded = existingBytes,
            localFilePath = targetFile.absolutePath,
            partFilePath = partFile.absolutePath,
            reasonMessage = null
        )
        repository.update(currentItem)
        promoteForeground(currentItem)

        val referer = inputData.getString(KEY_REFERER)
        var attempt = 0
        val maxAttempts = 3
        while (attempt < maxAttempts) {
            attempt++
            existingBytes = if (partFile.exists() && partFile.isFile) partFile.length() else 0L
            var conn: HttpURLConnection? = null
            try {
                var currentUrl = item.url
                var redirects = 0
                while (true) {
                    conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        connectTimeout = 15000
                        readTimeout = 30000
                        if (!item.userAgent.isNullOrBlank()) setRequestProperty("User-Agent", item.userAgent)
                        if (!item.cookies.isNullOrBlank()) setRequestProperty("Cookie", item.cookies)
                        if (!referer.isNullOrBlank() && UrlClassifier.isSafeHttpsUrl(referer)) {
                            setRequestProperty("Referer", referer)
                        }
                        if (existingBytes > 0L) {
                            setRequestProperty("Range", "bytes=$existingBytes-")
                        }
                    }
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val loc = conn.getHeaderField("Location")
                        conn.disconnect()
                        if (loc.isNullOrBlank() || redirects >= 6) {
                            throw IllegalStateException("Invalid or too many HTTP redirects ($code).")
                        }
                        val nextUrl = URL(URL(currentUrl), loc).toString()
                        if (!DownloadManagerHelper.isValidHttpsDownloadUrl(nextUrl)) {
                            throw SecurityException("Blocked redirect to non-HTTPS destination.")
                        }
                        currentUrl = nextUrl
                        redirects++
                        continue
                    }
                    break
                }

                val responseCode = conn!!.responseCode
                val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
                if (DownloadManagerHelper.isHtmlMime(contentType)) {
                    throw IllegalStateException("Server returned an HTML web page instead of a binary package.")
                }

                // If server returned 416 Range Not Satisfiable, restart cleanly
                if (responseCode == 416) {
                    partFile.delete()
                    existingBytes = 0L
                    conn.disconnect()
                    return@withContext Result.retry()
                }

                if (responseCode != HttpURLConnection.HTTP_OK && responseCode != HttpURLConnection.HTTP_PARTIAL) {
                    throw IllegalStateException("Server returned HTTP $responseCode.")
                }

                val isResumed = responseCode == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
                if (!isResumed && existingBytes > 0L) {
                    // Server ignored Range header and sent full 200 OK; start from 0
                    existingBytes = 0L
                }

                val acceptRanges = conn.getHeaderField("Accept-Ranges")?.lowercase(Locale.US)
                val supportsRange = isResumed || acceptRanges == "bytes"

                val contentLength = conn.contentLengthLongCompat()
                val totalBytes = when {
                    isResumed && contentLength > 0L -> existingBytes + contentLength
                    contentLength > 0L -> contentLength
                    else -> currentItem.bytesTotal
                }

                currentItem = currentItem.copy(
                    bytesDownloaded = existingBytes,
                    bytesTotal = totalBytes,
                    supportsRangeResume = supportsRange,
                    progressPercent = computePercent(existingBytes, totalBytes)
                )
                repository.update(currentItem)
                promoteForeground(currentItem)

                val inputStream: InputStream = conn.inputStream
                FileOutputStream(partFile, isResumed).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var downloaded = existingBytes
                    var lastUpdateMs = System.currentTimeMillis()

                    while (true) {
                        if (isStopped) {
                            output.flush()
                            val latest = repository.getById(downloadId)
                            if (latest != null && latest.status != DownloadStatus.CANCELLED) {
                                repository.update(
                                    latest.copy(
                                        status = DownloadStatus.PAUSED,
                                        bytesDownloaded = downloaded,
                                        bytesTotal = totalBytes,
                                        progressPercent = computePercent(downloaded, totalBytes),
                                        supportsRangeResume = supportsRange
                                    )
                                )
                            }
                            return@withContext Result.success()
                        }

                        val read = inputStream.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastUpdateMs >= 450L) {
                            lastUpdateMs = now
                            val pct = computePercent(downloaded, totalBytes)
                            currentItem = currentItem.copy(
                                bytesDownloaded = downloaded,
                                bytesTotal = totalBytes,
                                progressPercent = pct,
                                supportsRangeResume = supportsRange
                            )
                            repository.update(currentItem)
                            promoteForeground(currentItem)
                        }
                    }
                    output.flush()
                    existingBytes = downloaded
                }

                if (targetFile.exists()) {
                    targetFile.delete()
                }
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }

                val finalBytes = targetFile.length()
                val validation = InstallHelper.validatePackageFile(
                    applicationContext,
                    targetFile.absolutePath,
                    currentItem.format
                )
                val isVerified = validation is InstallHelper.ApkValidationResult.Valid
                val resolvedPkg = (validation as? InstallHelper.ApkValidationResult.Valid)?.packageName
                val resolvedLabel = (validation as? InstallHelper.ApkValidationResult.Valid)?.appLabel

                val completed = currentItem.copy(
                    status = DownloadStatus.SUCCESSFUL,
                    bytesDownloaded = finalBytes,
                    bytesTotal = finalBytes,
                    progressPercent = 100,
                    localFilePath = targetFile.absolutePath,
                    partFilePath = null,
                    isVerifiedPackage = isVerified,
                    resolvedPackageName = resolvedPkg,
                    resolvedAppLabel = resolvedLabel,
                    reasonMessage = if (!isVerified && currentItem.format != DownloadFormat.OBB) {
                        (validation as? InstallHelper.ApkValidationResult.Invalid)?.reason
                    } else null
                )
                repository.update(completed)
                DownloadNotificationHelper.cancelNotification(applicationContext, downloadId)
                DownloadNotificationHelper.showCompleted(applicationContext, completed)
                return@withContext Result.success()
            } catch (ce: CancellationException) {
                val latest = repository.getById(downloadId)
                if (latest != null && latest.status != DownloadStatus.CANCELLED) {
                    val partLen = if (partFile.exists()) partFile.length() else latest.bytesDownloaded
                    repository.update(
                        latest.copy(
                            status = DownloadStatus.PAUSED,
                            bytesDownloaded = partLen,
                            progressPercent = computePercent(partLen, latest.bytesTotal)
                        )
                    )
                }
                DownloadNotificationHelper.cancelNotification(applicationContext, downloadId)
                return@withContext Result.success()
            } catch (ioe: IOException) {
                if (attempt < maxAttempts && !isStopped) {
                    val latest = repository.getById(downloadId)
                    if (latest != null && latest.status != DownloadStatus.CANCELLED && latest.status != DownloadStatus.PAUSED) {
                        delay(1500L)
                        continue
                    }
                }
                val latest = repository.getById(downloadId)
                if (latest != null && latest.status != DownloadStatus.CANCELLED && latest.status != DownloadStatus.PAUSED) {
                    val partLen = if (partFile.exists()) partFile.length() else latest.bytesDownloaded
                    val failed = latest.copy(
                        status = DownloadStatus.FAILED,
                        bytesDownloaded = partLen,
                        progressPercent = computePercent(partLen, latest.bytesTotal),
                        reasonMessage = ioe.localizedMessage ?: "Download interrupted."
                    )
                    repository.update(failed)
                    DownloadNotificationHelper.cancelNotification(applicationContext, downloadId)
                    DownloadNotificationHelper.showFailed(applicationContext, failed)
                }
                return@withContext Result.failure()
            } catch (e: Exception) {
                val latest = repository.getById(downloadId)
                if (latest != null && latest.status != DownloadStatus.CANCELLED && latest.status != DownloadStatus.PAUSED) {
                    val partLen = if (partFile.exists()) partFile.length() else latest.bytesDownloaded
                    val failed = latest.copy(
                        status = DownloadStatus.FAILED,
                        bytesDownloaded = partLen,
                        progressPercent = computePercent(partLen, latest.bytesTotal),
                        reasonMessage = e.localizedMessage ?: "Download interrupted."
                    )
                    repository.update(failed)
                    DownloadNotificationHelper.cancelNotification(applicationContext, downloadId)
                    DownloadNotificationHelper.showFailed(applicationContext, failed)
                }
                return@withContext Result.failure()
            } finally {
                conn?.disconnect()
            }
        }
        return@withContext Result.failure()
    }

    private suspend fun promoteForeground(item: DownloadItem) {
        val notif = DownloadNotificationHelper.buildProgressNotification(applicationContext, item)
        val notifId = DownloadNotificationHelper.notificationIdFor(item.id)
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notif)
        }
        runCatching { setForeground(info) }
    }

    private fun isOnWifi(): Boolean {
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun HttpURLConnection.contentLengthLongCompat(): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            contentLengthLong
        } else {
            getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
        }
    }

    private fun computePercent(downloaded: Long, total: Long): Int {
        return if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
    }

    private fun resolveUniqueTargetFile(dir: File, fileName: String, existingTargetPath: String?): File {
        if (!existingTargetPath.isNullOrBlank()) {
            return File(existingTargetPath)
        }
        val clean = DownloadManagerHelper.sanitizeFileName(fileName)
        var candidate = File(dir, clean)
        if (!candidate.exists()) return candidate

        val base = clean.substringBeforeLast('.')
        val ext = clean.substringAfterLast('.', "")
        var index = 1
        while (candidate.exists() && index < 100) {
            val numbered = if (ext.isNotBlank()) "${base}_$index.$ext" else "${base}_$index"
            candidate = File(dir, numbered)
            index++
        }
        return candidate
    }

    companion object {
        const val KEY_DOWNLOAD_ID = "download_id"
        const val KEY_REFERER = "referer"

        fun uniqueWorkName(downloadId: Long): String = "cosmo_download_$downloadId"
    }
}
