package com.example

import android.app.Application
import com.example.ad.AdvertisementManager

class CosmoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeManager.applySavedTheme(this)
        DownloadNotificationHelper.ensureChannels(this)
        AdvertisementManager.getInstance(this)
    }
}
