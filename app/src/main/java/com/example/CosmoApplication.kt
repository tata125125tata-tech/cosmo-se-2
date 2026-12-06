package com.example

import android.app.Application
import com.example.ad.AdvertisementManager
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadStatus

class CosmoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeManager.applySavedTheme(this)
        DownloadNotificationHelper.ensureChannels(this)
        AdvertisementManager.getInstance(this).setActiveDownloadChecker {
            DownloadManagerHelper.getInstance(this).downloads.value.any {
                it.status == DownloadStatus.PENDING || it.status == DownloadStatus.RUNNING
            } || VideoDownloadManager.getInstance(this).downloads.value.any {
                it.status == VideoDownloadStatus.PENDING || it.status == VideoDownloadStatus.RUNNING
            }
        }
    }
}
