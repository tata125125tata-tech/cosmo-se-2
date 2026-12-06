package com.example

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.download.VideoDownloadManager

class DownloadCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (downloadId <= 0L) return

        val helper = DownloadManagerHelper.getInstance(context)
        helper.onSystemDownloadCompleted(downloadId)

        val videoDownloadManager = VideoDownloadManager.getInstance(context)
        videoDownloadManager.onSystemDownloadCompleted(downloadId)
    }
}
