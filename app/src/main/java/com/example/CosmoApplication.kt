package com.example

import android.app.Application

class CosmoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeManager.applySavedTheme(this)
        DownloadNotificationHelper.ensureChannels(this)
    }
}
