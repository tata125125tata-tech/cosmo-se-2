package com.example

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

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
            gameId = payload.gameId
        )
        if (!shouldShow) {
            return
        }

        DownloadNotificationHelper.showNewGameNotification(
            context = applicationContext,
            payload = payload
        )
    }
}
