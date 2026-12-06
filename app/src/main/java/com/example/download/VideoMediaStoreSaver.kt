package com.example.download

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale

/**
 * Saves verified, completed video files to Android Gallery under Movies/CosmoVideos/.
 *
 * - Android 10+ (API 29+): uses Scoped Storage MediaStore (RELATIVE_PATH = Movies/CosmoVideos, IS_PENDING).
 * - Android 7.0-9 (API 24-28): saves into public Movies/CosmoVideos/ when permission is present
 *   and indexes with MediaScannerConnection.
 */
object VideoMediaStoreSaver {

    const val RELATIVE_MOVIE_FOLDER = "Movies/CosmoVideos"
    private const val COSMO_VIDEOS_SUBDIR = "CosmoVideos"

    private val SUPPORTED_VIDEO_EXTENSIONS = setOf(
        ".mp4", ".webm", ".mkv", ".mov", ".m4v", ".3gp", ".avi"
    )

    data class SaveResult(
        val success: Boolean,
        val mediaUriString: String? = null,
        val displayPath: String? = null,
        val finalFileName: String? = null,
        val errorMessage: String? = null
    )

    fun isSupportedMediaFile(file: File, mimeType: String?): Boolean {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return false
        val lowerMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        val lowerName = file.name.lowercase(Locale.US)
        val extOk = SUPPORTED_VIDEO_EXTENSIONS.any { lowerName.endsWith(it) }
        if (lowerMime.startsWith("text/") || lowerMime.contains("html")) return false
        return lowerMime.startsWith("video/") || extOk
    }

    fun saveCompletedVideoToGallery(
        context: Context,
        sourceFile: File,
        desiredFileName: String,
        mimeType: String
    ): SaveResult {
        if (!isSupportedMediaFile(sourceFile, mimeType)) {
            return SaveResult(
                success = false,
                errorMessage = "Source video file is missing, empty, or unsupported."
            )
        }

        val normalizedMime = VideoDownloadManager.normalizePlayableVideoMime(mimeType, desiredFileName)
        val safeName = ensureSupportedExtension(desiredFileName, normalizedMime)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStoreQPlus(context.applicationContext, sourceFile, safeName, normalizedMime)
        } else {
            saveViaLegacyMoviesFolder(context.applicationContext, sourceFile, safeName, normalizedMime)
        }
    }

    private fun saveViaMediaStoreQPlus(
        context: Context,
        sourceFile: File,
        desiredName: String,
        mimeType: String
    ): SaveResult {
        val resolver = context.contentResolver
        val existingUri = findExistingMediaStoreEntryQPlus(context, desiredName, sourceFile.length())
        if (existingUri != null) {
            return SaveResult(
                success = true,
                mediaUriString = existingUri.toString(),
                displayPath = "$RELATIVE_MOVIE_FOLDER/$desiredName",
                finalFileName = desiredName
            )
        }

        val uniqueName = resolveUniqueMediaStoreDisplayNameQPlus(context, desiredName)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, uniqueName)
            put(MediaStore.Video.Media.MIME_TYPE, mimeType)
            put(MediaStore.Video.Media.SIZE, sourceFile.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/$COSMO_VIDEOS_SUBDIR"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }

        val itemUri: Uri = runCatching {
            resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return SaveResult(
            success = false,
            errorMessage = "Unable to create MediaStore entry in $RELATIVE_MOVIE_FOLDER."
        )

        return try {
            val outStream = resolver.openOutputStream(itemUri)
                ?: throw IllegalStateException("MediaStore OutputStream is unavailable.")
            outStream.use { output ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(output, DEFAULT_BUFFER_SIZE)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publishValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                    put(MediaStore.Video.Media.SIZE, sourceFile.length())
                }
                resolver.update(itemUri, publishValues, null, null)
            }
            SaveResult(
                success = true,
                mediaUriString = itemUri.toString(),
                displayPath = "$RELATIVE_MOVIE_FOLDER/$uniqueName",
                finalFileName = uniqueName
            )
        } catch (e: Exception) {
            // Never leave an incomplete or corrupted entry behind in Gallery
            runCatching { resolver.delete(itemUri, null, null) }
            SaveResult(
                success = false,
                errorMessage = e.localizedMessage ?: "Failed writing video to MediaStore."
            )
        }
    }

    private fun saveViaLegacyMoviesFolder(
        context: Context,
        sourceFile: File,
        desiredName: String,
        mimeType: String
    ): SaveResult {
        val hasLegacyWritePerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasLegacyWritePerm) {
            return SaveResult(
                success = false,
                errorMessage = "Storage permission is required on Android 9 and below to save to $RELATIVE_MOVIE_FOLDER."
            )
        }

        @Suppress("DEPRECATION")
        val moviesRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        val targetDir = File(moviesRoot, COSMO_VIDEOS_SUBDIR).apply {
            if (!exists()) mkdirs()
        }

        // Reuse identical completed file to avoid duplicates
        val sameNamed = File(targetDir, desiredName)
        if (sameNamed.exists() && sameNamed.isFile && sameNamed.length() == sourceFile.length()) {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(sameNamed.absolutePath),
                arrayOf(mimeType),
                null
            )
            return SaveResult(
                success = true,
                mediaUriString = Uri.fromFile(sameNamed).toString(),
                displayPath = "$RELATIVE_MOVIE_FOLDER/$desiredName",
                finalFileName = desiredName
            )
        }

        val uniqueName = VideoDownloadManager.resolveUniqueFileName(targetDir, desiredName)
        val tempFile = File(targetDir, ".$uniqueName.part")
        val finalFile = File(targetDir, uniqueName)

        return try {
            sourceFile.inputStream().use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output, DEFAULT_BUFFER_SIZE)
                }
            }
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            MediaScannerConnection.scanFile(
                context,
                arrayOf(finalFile.absolutePath),
                arrayOf(mimeType),
                null
            )
            SaveResult(
                success = true,
                mediaUriString = Uri.fromFile(finalFile).toString(),
                displayPath = "$RELATIVE_MOVIE_FOLDER/$uniqueName",
                finalFileName = uniqueName
            )
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            runCatching { finalFile.delete() }
            SaveResult(
                success = false,
                errorMessage = e.localizedMessage ?: "Failed writing video to $RELATIVE_MOVIE_FOLDER."
            )
        }
    }

    private fun findExistingMediaStoreEntryQPlus(
        context: Context,
        displayName: String,
        expectedSize: Long
    ): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.IS_PENDING
        )
        val selection = "${MediaStore.Video.Media.DISPLAY_NAME} = ? AND ${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf(displayName, "%$COSMO_VIDEOS_SUBDIR%")

        return runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
                val pendingCol = cursor.getColumnIndex(MediaStore.Video.Media.IS_PENDING)
                while (cursor.moveToNext()) {
                    val isPending = if (pendingCol >= 0) cursor.getInt(pendingCol) == 1 else false
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    if (!isPending && size > 0L && size == expectedSize) {
                        val id = cursor.getLong(idCol)
                        return@use Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id.toString())
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun resolveUniqueMediaStoreDisplayNameQPlus(
        context: Context,
        desiredName: String
    ): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return desiredName
        val existingNames = HashSet<String>()
        val projection = arrayOf(MediaStore.Video.Media.DISPLAY_NAME)
        val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("%$COSMO_VIDEOS_SUBDIR%")

        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                if (nameCol >= 0) {
                    while (cursor.moveToNext()) {
                        cursor.getString(nameCol)?.let { existingNames.add(it.lowercase(Locale.US)) }
                    }
                }
            }
        }

        if (desiredName.lowercase(Locale.US) !in existingNames) return desiredName
        val dotIdx = desiredName.lastIndexOf('.')
        val base = if (dotIdx > 0) desiredName.substring(0, dotIdx) else desiredName
        val ext = if (dotIdx > 0) desiredName.substring(dotIdx) else ""
        var counter = 1
        while ("${base}_$counter$ext".lowercase(Locale.US) in existingNames) {
            counter++
        }
        return "${base}_$counter$ext"
    }

    internal fun ensureSupportedExtension(fileName: String, mimeType: String): String {
        val cleaned = fileName.ifBlank { "cosmo_video_${System.currentTimeMillis()}" }
        val lower = cleaned.lowercase(Locale.US)
        if (SUPPORTED_VIDEO_EXTENSIONS.any { lower.endsWith(it) }) return cleaned
        val ext = when {
            mimeType.contains("webm") -> ".webm"
            mimeType.contains("matroska") || mimeType.contains("mkv") -> ".mkv"
            mimeType.contains("quicktime") -> ".mov"
            mimeType.contains("3gpp") -> ".3gp"
            else -> ".mp4"
        }
        return "$cleaned$ext"
    }
}
