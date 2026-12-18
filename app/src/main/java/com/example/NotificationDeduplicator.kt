package com.example

import android.content.Context
import kotlin.math.abs

data class NewGameNotificationPayload(
    val title: String,
    val body: String,
    val gameId: String,
    val gameName: String,
    val deepLink: String,
    val type: String? = null,
    val appUrl: String? = null,
    val imageUrl: String? = null,
    val dedupId: String = gameId
)

object NotificationDeduplicator {

    private const val PREFS_NAME = "cosmo_push_dedup"
    private const val KEY_RECENT_KEYS = "recent_notification_keys"
    private const val MAX_STORED_KEYS = 40
    private const val DUPLICATE_WINDOW_MS = 12L * 60L * 60L * 1000L

    fun parsePayload(
        data: Map<String, String>,
        fallbackTitle: String? = null,
        fallbackBody: String? = null
    ): NewGameNotificationPayload? {
        val rawGameId = data["game_id"]?.trim().orEmpty()
        val rawAppUrl = data["app_url"]?.trim().orEmpty()
        val rawDeepLink = data["deep_link"]?.trim().orEmpty()
        val rawType = data["type"]?.trim()?.takeIf { it.isNotBlank() }
        val rawTitle = data["title"]?.trim()?.takeIf { it.isNotBlank() }
            ?: fallbackTitle?.trim()?.takeIf { it.isNotBlank() }
        val rawMessage = data["message"]?.trim()?.takeIf { it.isNotBlank() }
            ?: data["body"]?.trim()?.takeIf { it.isNotBlank() }
            ?: fallbackBody?.trim()?.takeIf { it.isNotBlank() }
        val rawGameName = data["game_name"]?.trim()?.takeIf { it.isNotBlank() }
        val safeImageUrl = data["image_url"]?.trim()?.takeIf { UrlClassifier.isSafeHttpsUrl(it) }

        val safeAppUrl = DeepLinkHandler.resolveSafeAppUrl(rawAppUrl)
        val effectiveLink = rawDeepLink.ifBlank { safeAppUrl.orEmpty() }

        val resolved = DeepLinkHandler.resolveFromValues(
            dataUriString = effectiveLink.ifBlank { null },
            extraDeepLink = effectiveLink.ifBlank { null },
            extraGameId = rawGameId.ifBlank { null },
            extraGameName = rawGameName
        )

        if (resolved is DeepLinkHandler.DeepLinkResolution.InvalidGameId) {
            return null
        }

        val validGameId: String
        val dedupId: String
        val targetLink: String
        val targetAppUrl: String?
        when (resolved) {
            is DeepLinkHandler.DeepLinkResolution.GameDetail -> {
                validGameId = resolved.gameId
                dedupId = resolved.gameId
                targetLink = resolved.targetUrl
                targetAppUrl = safeAppUrl ?: resolved.targetUrl
            }
            is DeepLinkHandler.DeepLinkResolution.StoreHome -> {
                val urlForKey = safeAppUrl ?: resolved.targetUrl
                validGameId = ""
                dedupId = "url_${abs(urlForKey.hashCode())}"
                targetLink = resolved.targetUrl
                targetAppUrl = safeAppUrl ?: resolved.targetUrl
            }
            else -> {
                if (rawTitle == null && rawMessage == null && rawGameName == null && safeAppUrl == null) {
                    return null
                }
                val contentKey = listOfNotNull(rawType, rawTitle, rawMessage, rawGameName, safeAppUrl)
                    .joinToString("|")
                validGameId = ""
                dedupId = "msg_${abs(contentKey.hashCode())}"
                targetLink = safeAppUrl.orEmpty()
                targetAppUrl = safeAppUrl
            }
        }

        val gameName = rawGameName ?: if (resolved is DeepLinkHandler.DeepLinkResolution.GameDetail) {
            "Game #$validGameId"
        } else {
            "COSMO GAME STORE"
        }
        val title = rawTitle ?: "COSMO GAME STORE"
        val body = rawMessage ?: if (rawGameName != null) {
            "New Game Available: $rawGameName"
        } else {
            "Tap to open COSMO GAME STORE."
        }

        return NewGameNotificationPayload(
            title = title,
            body = body,
            gameId = validGameId,
            gameName = gameName,
            deepLink = targetLink,
            type = rawType,
            appUrl = targetAppUrl,
            imageUrl = safeImageUrl,
            dedupId = dedupId
        )
    }

    fun shouldShowNotification(
        permissionGranted: Boolean,
        userEnabled: Boolean
    ): Boolean {
        return permissionGranted && userEnabled
    }

    fun buildDedupKey(messageId: String?, gameId: String): String {
        val cleanMsgId = messageId?.trim().orEmpty()
        return if (cleanMsgId.isNotBlank()) {
            "msg:$cleanMsgId|game:$gameId"
        } else {
            "game:$gameId"
        }
    }

    fun notificationIdForGame(gameId: String): Int {
        return 20000 + (abs(gameId.hashCode()) % 40000)
    }

    fun isDuplicateAndRecord(
        entries: MutableMap<String, Long>,
        dedupKey: String,
        gameId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        entries.entries.removeAll { (_, ts) -> (nowMs - ts) > DUPLICATE_WINDOW_MS }

        val gameKey = "game:$gameId"
        val lastGameTs = entries[gameKey]
        val lastExactTs = entries[dedupKey]
        if ((lastExactTs != null && (nowMs - lastExactTs) <= DUPLICATE_WINDOW_MS) ||
            (lastGameTs != null && (nowMs - lastGameTs) <= DUPLICATE_WINDOW_MS)
        ) {
            return true
        }

        entries[dedupKey] = nowMs
        entries[gameKey] = nowMs
        if (entries.size > MAX_STORED_KEYS) {
            val sorted = entries.entries.sortedBy { it.value }
            val excess = entries.size - MAX_STORED_KEYS
            for (i in 0 until excess) {
                entries.remove(sorted[i].key)
            }
        }
        return false
    }

    @Synchronized
    fun shouldShowAndMark(
        context: Context,
        messageId: String?,
        gameId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawSet = prefs.getStringSet(KEY_RECENT_KEYS, emptySet()) ?: emptySet()
        val entries = LinkedHashMap<String, Long>()
        for (item in rawSet) {
            val sep = item.lastIndexOf('@')
            if (sep > 0) {
                val key = item.substring(0, sep)
                val ts = item.substring(sep + 1).toLongOrNull() ?: continue
                entries[key] = ts
            }
        }

        val dedupKey = buildDedupKey(messageId, gameId)
        val duplicate = isDuplicateAndRecord(entries, dedupKey, gameId, nowMs)
        if (!duplicate) {
            val serialized = entries.entries.map { "${it.key}@${it.value}" }.toSet()
            prefs.edit().putStringSet(KEY_RECENT_KEYS, serialized).apply()
        }
        return !duplicate
    }
}
