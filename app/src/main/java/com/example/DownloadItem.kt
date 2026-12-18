package com.example

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import java.io.File
import java.util.Locale

enum class DownloadStatus {
    PENDING,
    RUNNING,
    PAUSED,
    SUCCESSFUL,
    FAILED,
    CANCELLED
}

enum class DownloadFormat {
    APK,
    XAPK,
    OBB,
    OTHER;

    companion object {
        fun detect(fileName: String?, mimeType: String?): DownloadFormat {
            val lowerName = fileName?.lowercase(Locale.US).orEmpty()
            val lowerMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                lowerName.endsWith(".xapk") -> XAPK
                lowerName.endsWith(".obb") -> OBB
                lowerName.endsWith(".apk") ||
                    lowerMime == "application/vnd.android.package-archive" ||
                    lowerMime == "application/x-android-package-archive" -> APK
                else -> OTHER
            }
        }
    }
}

enum class DownloadEngine {
    DOWNLOAD_MANAGER,
    RESUMABLE_HTTP
}

data class DownloadItem(
    val id: Long,
    val systemDownloadId: Long = -1L,
    val url: String,
    val gameName: String,
    val gameIconUrl: String? = null,
    val fileName: String,
    val format: DownloadFormat = DownloadFormat.APK,
    val engine: DownloadEngine = DownloadEngine.RESUMABLE_HTTP,
    val mimeType: String? = null,
    val userAgent: String? = null,
    val contentDisposition: String? = null,
    val cookies: String? = null,
    val status: DownloadStatus,
    val bytesDownloaded: Long,
    val bytesTotal: Long,
    val progressPercent: Int,
    val localFilePath: String? = null,
    val partFilePath: String? = null,
    val contentUriString: String? = null,
    val reasonCode: Int = 0,
    val reasonMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val isVerifiedPackage: Boolean = false,
    val resolvedPackageName: String? = null,
    val resolvedAppLabel: String? = null,
    val supportsRangeResume: Boolean = false
) {
    val hostName: String
        get() = runCatching { Uri.parse(url).host.orEmpty() }
            .getOrDefault("")
            .ifBlank { UrlClassifier.TRUSTED_STORE_HOST }

    val displayGameName: String
        get() = when {
            !resolvedAppLabel.isNullOrBlank() && isVerifiedPackage -> resolvedAppLabel
            gameName.isNotBlank() -> gameName
            else -> fileName.substringBeforeLast('.')
        }

    val isFileAvailableOffline: Boolean
        get() = status == DownloadStatus.SUCCESSFUL &&
            !localFilePath.isNullOrBlank() &&
            File(localFilePath).let { it.exists() && it.isFile && it.length() > 0L }

    val isMissingCompletedFile: Boolean
        get() = status == DownloadStatus.SUCCESSFUL && !isFileAvailableOffline

    val canPause: Boolean
        get() = engine == DownloadEngine.RESUMABLE_HTTP &&
            (status == DownloadStatus.RUNNING || status == DownloadStatus.PENDING)

    val canResume: Boolean
        get() = engine == DownloadEngine.RESUMABLE_HTTP && status == DownloadStatus.PAUSED

    fun formattedSizeProgress(context: Context): String {
        val downloadedStr = Formatter.formatShortFileSize(context, bytesDownloaded.coerceAtLeast(0L))
        return when {
            bytesTotal > 0L -> {
                val totalStr = Formatter.formatShortFileSize(context, bytesTotal)
                context.getString(R.string.size_progress_format, downloadedStr, totalStr)
            }
            bytesDownloaded > 0L -> {
                context.getString(R.string.size_downloaded_only, downloadedStr)
            }
            else -> context.getString(R.string.size_unknown)
        }
    }
}
