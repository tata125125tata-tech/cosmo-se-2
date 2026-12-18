package com.example

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object DownloadNotificationHelper {

    private const val CHANNEL_PROGRESS_ID = "cosmo_downloads_progress"
    private const val CHANNEL_STATUS_ID = "cosmo_downloads_status"
    const val CHANNEL_NEW_GAMES_ID = "cosmo_new_games"

    @Volatile
    private var cachedLogoBitmap: Bitmap? = null

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val statusChannel = NotificationChannel(
                CHANNEL_STATUS_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_channel_desc)
            }
            val newGamesChannel = NotificationChannel(
                CHANNEL_NEW_GAMES_ID,
                context.getString(R.string.notif_new_games_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_new_games_channel_desc)
            }
            manager.createNotificationChannel(progressChannel)
            manager.createNotificationChannel(statusChannel)
            manager.createNotificationChannel(newGamesChannel)
        }
    }

    fun areNotificationsAllowed(context: Context): Boolean {
        return hasNotificationPermission(context) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun notificationIdFor(downloadId: Long): Int {
        return (10000 + (kotlin.math.abs(downloadId) % 50000)).toInt()
    }

    fun buildProgressNotification(context: Context, item: DownloadItem): Notification {
        ensureChannels(context)
        val indeterminate = item.bytesTotal <= 0L
        return NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.drawable.ic_notification_cosmo)
            .setLargeIcon(getOfficialLogoBitmap(context))
            .setSubText(context.getString(R.string.app_name))
            .setContentTitle(context.getString(R.string.notif_downloading_title, item.displayGameName))
            .setContentText(
                context.getString(
                    R.string.notif_downloading_text,
                    item.progressPercent,
                    item.formattedSizeProgress(context)
                )
            )
            .setProgress(100, item.progressPercent.coerceIn(0, 100), indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(createDownloadsPendingIntent(context, item.id))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    fun showProgress(context: Context, item: DownloadItem) {
        if (!hasNotificationPermission(context)) return
        NotificationManagerCompat.from(context)
            .notify(notificationIdFor(item.id), buildProgressNotification(context, item))
    }

    fun showCompleted(context: Context, item: DownloadItem) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val builder = NotificationCompat.Builder(context, CHANNEL_STATUS_ID)
            .setSmallIcon(R.drawable.ic_notification_cosmo)
            .setLargeIcon(getOfficialLogoBitmap(context))
            .setSubText(context.getString(R.string.app_name))
            .setContentTitle(context.getString(R.string.notif_completed_title))
            .setContentText(context.getString(R.string.notif_completed_text, item.displayGameName))
            .setAutoCancel(true)
            .setContentIntent(createDownloadsPendingIntent(context, item.id))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        NotificationManagerCompat.from(context).notify(notificationIdFor(item.id), builder.build())
    }

    fun showFailed(context: Context, item: DownloadItem) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val builder = NotificationCompat.Builder(context, CHANNEL_STATUS_ID)
            .setSmallIcon(R.drawable.ic_notification_cosmo)
            .setLargeIcon(getOfficialLogoBitmap(context))
            .setSubText(context.getString(R.string.app_name))
            .setContentTitle(context.getString(R.string.notif_failed_title))
            .setContentText(context.getString(R.string.notif_failed_text, item.displayGameName))
            .setAutoCancel(true)
            .setContentIntent(createDownloadsPendingIntent(context, item.id))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        NotificationManagerCompat.from(context).notify(notificationIdFor(item.id), builder.build())
    }

    fun showNewGameNotification(
        context: Context,
        payload: NewGameNotificationPayload,
        imageBitmap: Bitmap? = null
    ): Boolean {
        if (!NotificationDeduplicator.shouldShowNotification(
                permissionGranted = areNotificationsAllowed(context),
                userEnabled = ThemeManager.isNewGameNotificationsEnabled(context)
            )
        ) {
            return false
        }

        ensureChannels(context)
        val notificationId = NotificationDeduplicator.notificationIdForGame(payload.dedupId)
        val clickIntent = DeepLinkHandler.createNotificationClickIntent(
            context = context,
            gameId = payload.gameId,
            gameName = payload.gameName,
            deepLink = payload.deepLink,
            appUrl = payload.appUrl,
            notificationType = payload.type
        )
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            clickIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val largeIcon = imageBitmap ?: getOfficialLogoBitmap(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_NEW_GAMES_ID)
            .setSmallIcon(R.drawable.ic_notification_cosmo)
            .setLargeIcon(largeIcon)
            .setSubText(context.getString(R.string.app_name))
            .setContentTitle(payload.title)
            .setContentText(payload.body)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)

        if (imageBitmap != null) {
            builder.setStyle(
                NotificationCompat.BigPictureStyle()
                    .bigPicture(imageBitmap)
                    .bigLargeIcon(getOfficialLogoBitmap(context))
                    .setSummaryText(payload.body)
            )
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(payload.body))
        }

        NotificationManagerCompat.from(context).notify(notificationId, builder.build())
        return true
    }

    fun cancelNotification(context: Context, downloadId: Long) {
        NotificationManagerCompat.from(context).cancel(notificationIdFor(downloadId))
    }

    private fun getOfficialLogoBitmap(context: Context): Bitmap? {
        val existing = cachedLogoBitmap
        if (existing != null && !existing.isRecycled) return existing
        val decoded = runCatching {
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_cosmo_logo)
        }.getOrNull()
        if (decoded != null) {
            cachedLogoBitmap = decoded
        }
        return decoded
    }

    private fun createDownloadsPendingIntent(context: Context, downloadId: Long): PendingIntent {
        val intent = Intent(context, DownloadActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(DownloadActivity.EXTRA_HIGHLIGHT_DOWNLOAD_ID, downloadId)
        }
        return PendingIntent.getActivity(
            context,
            downloadId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
