package com.example

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL

class CosmoFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        NewGamePushManager.onTokenRefreshed(applicationContext, token)
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)

        if (!ThemeManager.isNewGameNotificationsEnabled(applicationContext)) {
            return
        }
        if (!DownloadNotificationHelper.areNotificationsAllowed(applicationContext)) {
            return
        }

        val payload = NotificationDeduplicator.parsePayload(
            data = remoteMessage.data,
            fallbackTitle = remoteMessage.notification?.title,
            fallbackBody = remoteMessage.notification?.body
        ) ?: return

        val shouldShow = NotificationDeduplicator.shouldShowAndMark(
            context = applicationContext,
            messageId = remoteMessage.messageId,
            gameId = payload.dedupId
        )
        if (!shouldShow) {
            return
        }

        val imageBitmap = payload.imageUrl?.let { fetchOptionalImageBitmap(it) }
        DownloadNotificationHelper.showNewGameNotification(
            context = applicationContext,
            payload = payload,
            imageBitmap = imageBitmap
        )
    }

    private fun fetchOptionalImageBitmap(imageUrl: String): Bitmap? {
        if (!UrlClassifier.isSafeHttpsUrl(imageUrl)) return null

        val coilBitmap = runCatching {
            runBlocking {
                withTimeoutOrNull(4_000L) {
                    val loader = ImageLoader(applicationContext)
                    val request = ImageRequest.Builder(applicationContext)
                        .data(imageUrl)
                        .allowHardware(false)
                        .size(1024, 512)
                        .build()
                    val result = loader.execute(request)
                    if (result is SuccessResult) {
                        (result.drawable as? BitmapDrawable)?.bitmap
                    } else null
                }
            }
        }.getOrNull()
        if (coilBitmap != null) return coilBitmap

        return runCatching {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4_000
                    readTimeout = 4_000
                    instanceFollowRedirects = true
                }
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                } else null
            } finally {
                conn?.disconnect()
            }
        }.getOrNull()
    }
}
