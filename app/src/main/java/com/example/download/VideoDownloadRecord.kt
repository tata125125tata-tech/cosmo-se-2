package com.example.download

import android.content.Context
import android.text.format.Formatter
import java.io.File
import java.util.UUID

enum class VideoDownloadStatus {
    PENDING,
    RUNNING,
    PAUSED,
    SUCCESSFUL,
    FAILED,
    CANCELLED
}

data class VideoDownloadRecord(
    val id: String = UUID.randomUUID().toString(),
    val videoId: Long,
    val title: String,
    val thumbnailUrl: String?,
    val downloadUrl: String,
    val fileName: String,
    val localFilePath: String,
    val mimeType: String,
    val systemDownloadId: Long = -1L,
    val status: VideoDownloadStatus = VideoDownloadStatus.PENDING,
    val bytesDownloaded: Long = 0L,
    val bytesTotal: Long = -1L,
    val failureReason: String? = null,
    val galleryUri: String? = null,
    val galleryDisplayPath: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
) {
    val progressPercent: Int
        get() = when {
            status == VideoDownloadStatus.SUCCESSFUL -> 100
            bytesTotal > 0L -> ((bytesDownloaded * 100L) / bytesTotal).toInt().coerceIn(0, 100)
            else -> 0
        }

    val isSavedToGallery: Boolean
        get() = !galleryUri.isNullOrBlank() || !galleryDisplayPath.isNullOrBlank()

    val isFileAvailableOffline: Boolean
        get() = status == VideoDownloadStatus.SUCCESSFUL &&
            localFilePath.isNotBlank() &&
            File(localFilePath).let { it.exists() && it.isFile && it.length() > 0L }

    val isMissingCompletedFile: Boolean
        get() = status == VideoDownloadStatus.SUCCESSFUL && !isFileAvailableOffline

    fun formattedSizeProgress(context: Context): String {
        val total = when {
            bytesTotal > 0L -> bytesTotal
            isFileAvailableOffline -> File(localFilePath).length()
            else -> -1L
        }
        return when {
            status == VideoDownloadStatus.SUCCESSFUL && isFileAvailableOffline -> {
                Formatter.formatShortFileSize(context, File(localFilePath).length())
            }
            total > 0L -> {
                "${Formatter.formatShortFileSize(context, bytesDownloaded.coerceAtLeast(0L))} / " +
                    Formatter.formatShortFileSize(context, total)
            }
            bytesDownloaded > 0L -> {
                "${Formatter.formatShortFileSize(context, bytesDownloaded)} downloaded"
            }
            else -> "Preparing…"
        }
    }
}
