package com.example

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class DownloadRepository(context: Context) {

    private val dao: DownloadDao = DownloadDatabase.getInstance(context).downloadDao()

    val allDownloads: Flow<List<DownloadItem>> = dao.observeAll().map { entities ->
        entities.map { it.toDomain() }
    }

    suspend fun getAllSnapshot(): List<DownloadItem> {
        return dao.getAllSnapshot().map { it.toDomain() }
    }

    suspend fun getById(id: Long): DownloadItem? {
        return dao.getById(id)?.toDomain()
    }

    suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadItem? {
        return dao.getBySystemDownloadId(systemDownloadId)?.toDomain()
    }

    suspend fun insert(item: DownloadItem): Long {
        return dao.insert(item.toEntity())
    }

    suspend fun update(item: DownloadItem) {
        dao.update(item.copy(updatedAt = System.currentTimeMillis()).toEntity())
    }

    suspend fun deleteById(id: Long) {
        dao.deleteById(id)
    }

    suspend fun clearFinished() {
        dao.clearFinished()
    }

    private fun DownloadEntity.toDomain(): DownloadItem {
        val parsedFormat = runCatching { DownloadFormat.valueOf(format) }
            .getOrDefault(DownloadFormat.detect(fileName, mimeType))
        val parsedEngine = runCatching { DownloadEngine.valueOf(engine) }
            .getOrDefault(DownloadEngine.RESUMABLE_HTTP)
        val parsedStatus = runCatching { DownloadStatus.valueOf(status) }
            .getOrDefault(DownloadStatus.PENDING)

        return DownloadItem(
            id = id,
            systemDownloadId = systemDownloadId,
            url = url,
            gameName = gameName,
            gameIconUrl = gameIconUrl,
            fileName = fileName,
            format = parsedFormat,
            engine = parsedEngine,
            mimeType = mimeType,
            userAgent = userAgent,
            contentDisposition = contentDisposition,
            cookies = cookies,
            status = parsedStatus,
            bytesDownloaded = bytesDownloaded,
            bytesTotal = bytesTotal,
            progressPercent = progressPercent,
            localFilePath = localFilePath,
            partFilePath = partFilePath,
            contentUriString = contentUriString,
            reasonCode = reasonCode,
            reasonMessage = reasonMessage,
            createdAt = createdAt,
            updatedAt = updatedAt,
            isVerifiedPackage = isVerifiedPackage,
            resolvedPackageName = resolvedPackageName,
            resolvedAppLabel = resolvedAppLabel,
            supportsRangeResume = supportsRangeResume
        )
    }

    private fun DownloadItem.toEntity(): DownloadEntity {
        return DownloadEntity(
            id = id,
            systemDownloadId = systemDownloadId,
            url = url,
            gameName = gameName,
            gameIconUrl = gameIconUrl,
            fileName = fileName,
            format = format.name,
            engine = engine.name,
            mimeType = mimeType,
            userAgent = userAgent,
            contentDisposition = contentDisposition,
            cookies = cookies,
            status = status.name,
            bytesDownloaded = bytesDownloaded,
            bytesTotal = bytesTotal,
            progressPercent = progressPercent,
            localFilePath = localFilePath,
            partFilePath = partFilePath,
            contentUriString = contentUriString,
            reasonCode = reasonCode,
            reasonMessage = reasonMessage,
            createdAt = createdAt,
            updatedAt = updatedAt,
            isVerifiedPackage = isVerifiedPackage,
            resolvedPackageName = resolvedPackageName,
            resolvedAppLabel = resolvedAppLabel,
            supportsRangeResume = supportsRangeResume
        )
    }

    companion object {
        @Volatile
        private var instance: DownloadRepository? = null

        fun getInstance(context: Context): DownloadRepository {
            return instance ?: synchronized(this) {
                instance ?: DownloadRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
