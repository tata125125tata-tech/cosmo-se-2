package com.example

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val systemDownloadId: Long = -1L,
    val url: String,
    val gameName: String,
    val gameIconUrl: String? = null,
    val fileName: String,
    val format: String = DownloadFormat.APK.name,
    val engine: String = DownloadEngine.RESUMABLE_HTTP.name,
    val mimeType: String? = null,
    val userAgent: String? = null,
    val contentDisposition: String? = null,
    val cookies: String? = null,
    val status: String = DownloadStatus.PENDING.name,
    val bytesDownloaded: Long = 0L,
    val bytesTotal: Long = -1L,
    val progressPercent: Int = 0,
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
)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    suspend fun getAllSnapshot(): List<DownloadEntity>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE systemDownloadId = :systemDownloadId LIMIT 1")
    suspend fun getBySystemDownloadId(systemDownloadId: Long): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: DownloadEntity): Long

    @Update
    suspend fun update(entity: DownloadEntity)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM downloads WHERE status IN ('SUCCESSFUL', 'FAILED', 'CANCELLED')")
    suspend fun clearFinished()
}

@Database(entities = [DownloadEntity::class], version = 1, exportSchema = false)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var instance: DownloadDatabase? = null

        fun getInstance(context: Context): DownloadDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DownloadDatabase::class.java,
                    "cosmo_downloads.db"
                ).build().also { instance = it }
            }
        }
    }
}
