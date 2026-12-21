package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

object DeepLinkHandler {

    const val STORE_URL = UrlClassifier.COSMO_STORE_URL
    const val TRUSTED_STORE_HOST = UrlClassifier.COSMO_STORE_HOST

    const val EXTRA_GAME_ID = "game_id"
    const val EXTRA_GAME_NAME = "game_name"
    const val EXTRA_DEEP_LINK = "deep_link"
    const val EXTRA_APP_URL = "app_url"
    const val EXTRA_NOTIFICATION_TYPE = "type"

    private val VALID_GAME_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")

    sealed class DeepLinkResolution {
        data class GameDetail(
            val gameId: String,
            val targetUrl: String,
            val gameName: String? = null
        ) : DeepLinkResolution()

        data class StoreHome(val targetUrl: String = STORE_URL) : DeepLinkResolution()

        data class InvalidGameId(
            val fallbackUrl: String = STORE_URL,
            val reason: String
        ) : DeepLinkResolution()

        data object Ignored : DeepLinkResolution()
    }

    fun buildGameDetailUrl(gameId: String): String {
        val cleanId = gameId.trim()
        require(isValidGameId(cleanId)) { "Invalid game ID: $gameId" }
        val encoded = URLEncoder.encode(cleanId, "UTF-8")
        return "https://$TRUSTED_STORE_HOST/app?id=$encoded"
    }

    fun isValidGameId(gameId: String?): Boolean {
        if (gameId.isNullOrBlank()) return false
        return VALID_GAME_ID_REGEX.matches(gameId.trim())
    }

    fun parseStoreDeepLink(rawUrl: String?, gameName: String? = null): DeepLinkResolution {
        if (rawUrl.isNullOrBlank()) return DeepLinkResolution.Ignored
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return DeepLinkResolution.InvalidGameId(
                fallbackUrl = STORE_URL,
                reason = "Malformed store link."
            )

        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        if (scheme != "https" || !UrlClassifier.isTrustedStoreHost(host)) {
            return DeepLinkResolution.Ignored
        }

        val path = uri.path.orEmpty().trimEnd('/')
        val queryId = extractQueryParam(uri.rawQuery, "id") ?: extractQueryParam(uri.rawQuery, "game_id")

        if (queryId != null) {
            return if (isValidGameId(queryId)) {
                val cleanId = queryId.trim()
                DeepLinkResolution.GameDetail(
                    gameId = cleanId,
                    targetUrl = buildGameDetailUrl(cleanId),
                    gameName = gameName
                )
            } else {
                DeepLinkResolution.InvalidGameId(
                    fallbackUrl = STORE_URL,
                    reason = "Invalid game ID."
                )
            }
        }

        val isDetailRoute = path.equals("/app", ignoreCase = true) ||
            path.equals("/game", ignoreCase = true) ||
            path.startsWith("/app/", ignoreCase = true) ||
            path.startsWith("/game/", ignoreCase = true)

        if (isDetailRoute) {
            val segments = path.split('/').filter { it.isNotBlank() }
            if (segments.size >= 2) {
                val candidateId = segments[1]
                return if (isValidGameId(candidateId)) {
                    DeepLinkResolution.GameDetail(
                        gameId = candidateId,
                        targetUrl = buildGameDetailUrl(candidateId),
                        gameName = gameName
                    )
                } else {
                    DeepLinkResolution.InvalidGameId(
                        fallbackUrl = STORE_URL,
                        reason = "Invalid game ID in link path."
                    )
                }
            }
            return DeepLinkResolution.InvalidGameId(
                fallbackUrl = STORE_URL,
                reason = "Missing game ID."
            )
        }

        if (path.isEmpty() || path == "/") {
            return DeepLinkResolution.StoreHome(STORE_URL)
        }

        return DeepLinkResolution.StoreHome(trimmed)
    }

    fun resolveFromValues(
        dataUriString: String?,
        extraDeepLink: String?,
        extraGameId: String?,
        extraGameName: String? = null
    ): DeepLinkResolution {
        if (!extraDeepLink.isNullOrBlank()) {
            val fromExtraLink = parseStoreDeepLink(extraDeepLink, extraGameName)
            if (fromExtraLink is DeepLinkResolution.GameDetail) {
                return fromExtraLink
            }
            if (fromExtraLink is DeepLinkResolution.InvalidGameId && extraGameId.isNullOrBlank()) {
                return fromExtraLink
            }
        }

        if (!extraGameId.isNullOrBlank()) {
            return if (isValidGameId(extraGameId)) {
                val cleanId = extraGameId.trim()
                DeepLinkResolution.GameDetail(
                    gameId = cleanId,
                    targetUrl = buildGameDetailUrl(cleanId),
                    gameName = extraGameName
                )
            } else {
                DeepLinkResolution.InvalidGameId(
                    fallbackUrl = STORE_URL,
                    reason = "Invalid game ID in notification payload."
                )
            }
        }

        if (!dataUriString.isNullOrBlank()) {
            return parseStoreDeepLink(dataUriString, extraGameName)
        }

        return DeepLinkResolution.Ignored
    }

    fun resolveSafeAppUrl(rawAppUrl: String?): String? {
        val trimmed = rawAppUrl?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        return if (UrlClassifier.isSafeHttpsUrl(trimmed)) trimmed else null
    }

    fun resolveNotificationTargetUrl(intent: Intent?): String? {
        if (intent == null) return null
        val extras = intent.extras
        val rawAppUrl = extras?.getString(EXTRA_APP_URL)
        val safeAppUrl = resolveSafeAppUrl(rawAppUrl)
        if (safeAppUrl != null) {
            return safeAppUrl
        }
        return when (val resolution = resolveFromIntent(intent)) {
            is DeepLinkResolution.GameDetail -> resolution.targetUrl
            is DeepLinkResolution.StoreHome -> resolution.targetUrl
            is DeepLinkResolution.InvalidGameId -> resolution.fallbackUrl
            DeepLinkResolution.Ignored -> null
        }
    }

    fun resolveFromIntent(intent: Intent?): DeepLinkResolution {
        if (intent == null) return DeepLinkResolution.Ignored
        val extras = intent.extras
        val explicitAppUrl = resolveSafeAppUrl(extras?.getString(EXTRA_APP_URL))
        return resolveFromValues(
            dataUriString = intent.dataString,
            extraDeepLink = extras?.getString(EXTRA_DEEP_LINK) ?: explicitAppUrl,
            extraGameId = extras?.getString(EXTRA_GAME_ID),
            extraGameName = extras?.getString(EXTRA_GAME_NAME)
        )
    }

    fun createNotificationClickIntent(
        context: Context,
        gameId: String,
        gameName: String?,
        deepLink: String?,
        appUrl: String? = null,
        notificationType: String? = null
    ): Intent {
        val safeAppUrl = resolveSafeAppUrl(appUrl)
        val resolved = resolveFromValues(
            dataUriString = safeAppUrl ?: deepLink,
            extraDeepLink = deepLink ?: safeAppUrl,
            extraGameId = if (isValidGameId(gameId)) gameId else null,
            extraGameName = gameName
        )
        val hasExplicitDestination = safeAppUrl != null ||
            !deepLink.isNullOrBlank() ||
            isValidGameId(gameId)
        val targetUrl = if (hasExplicitDestination) {
            safeAppUrl ?: when (resolved) {
                is DeepLinkResolution.GameDetail -> resolved.targetUrl
                is DeepLinkResolution.StoreHome -> resolved.targetUrl
                is DeepLinkResolution.InvalidGameId -> resolved.fallbackUrl
                DeepLinkResolution.Ignored -> resolveSafeAppUrl(deepLink) ?: STORE_URL
            }
        } else {
            null
        }
        return Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            if (targetUrl != null) {
                data = Uri.parse(targetUrl)
            }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (isValidGameId(gameId)) {
                putExtra(EXTRA_GAME_ID, gameId)
            }
            if (!gameName.isNullOrBlank()) {
                putExtra(EXTRA_GAME_NAME, gameName)
            }
            if (targetUrl != null) {
                putExtra(EXTRA_DEEP_LINK, targetUrl)
            }
            if (safeAppUrl != null) {
                putExtra(EXTRA_APP_URL, safeAppUrl)
            }
            if (!notificationType.isNullOrBlank()) {
                putExtra(EXTRA_NOTIFICATION_TYPE, notificationType)
            }
        }
    }

    private fun extractQueryParam(rawQuery: String?, targetKey: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eqIdx = pair.indexOf('=')
            val key = decodeQuietly(if (eqIdx >= 0) pair.substring(0, eqIdx) else pair)
            if (key.equals(targetKey, ignoreCase = true)) {
                return if (eqIdx >= 0) decodeQuietly(pair.substring(eqIdx + 1)) else ""
            }
        }
        return null
    }

    private fun decodeQuietly(value: String): String {
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }
}
