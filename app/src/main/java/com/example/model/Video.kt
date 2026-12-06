package com.example.model

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName
import java.io.Serializable
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class VideoApiResponse(
    @SerializedName("success") val success: Boolean? = null,
    @SerializedName("videos") val videos: List<VideoDto>? = null,
    @SerializedName("data") val data: List<VideoDto>? = null,
    @SerializedName("has_more") val hasMore: Boolean? = null,
    @SerializedName("total") val total: Int? = null,
    @SerializedName("page") val page: Int? = null,
    @SerializedName("error") val error: String? = null
)

data class VideoActionResponse(
    @SerializedName("success") val success: Boolean? = null,
    @SerializedName("views") val views: Long? = null,
    @SerializedName("likes") val likes: Long? = null,
    @SerializedName("video") val video: VideoDto? = null,
    @SerializedName("message") val message: String? = null,
    @SerializedName("error") val error: String? = null
)

data class VideoTagsResponse(
    @SerializedName("success") val success: Boolean? = null,
    @SerializedName("tags") val tags: List<String>? = null,
    @SerializedName("error") val error: String? = null
)

data class VideoDto(
    @SerializedName("id") val id: JsonElement? = null,
    @SerializedName("category_id") val categoryId: JsonElement? = null,
    @SerializedName("category_name") val categoryName: String? = null,
    @SerializedName("title") val title: String? = null,
    @SerializedName("description") val description: String? = null,
    @SerializedName("cover_url") val coverUrl: String? = null,
    @SerializedName("thumbnail_url") val thumbnailUrl: String? = null,
    @SerializedName("poster_url") val posterUrl: String? = null,
    @SerializedName("video_url") val videoUrl: String? = null,
    @SerializedName("stream_url") val streamUrl: String? = null,
    @SerializedName("media_url") val mediaUrl: String? = null,
    @SerializedName("embed_url") val embedUrl: String? = null,
    @SerializedName("iframe_url") val iframeUrl: String? = null,
    @SerializedName("download_url") val downloadUrl: String? = null,
    @SerializedName("direct_download_url") val directDownloadUrl: String? = null,
    @SerializedName("allow_download") val allowDownload: JsonElement? = null,
    @SerializedName("is_downloadable") val isDownloadable: JsonElement? = null,
    @SerializedName("duration") val duration: JsonElement? = null,
    @SerializedName("duration_seconds") val durationSeconds: JsonElement? = null,
    @SerializedName("tags") val tags: JsonElement? = null,
    @SerializedName("views") val views: JsonElement? = null,
    @SerializedName("likes") val likes: JsonElement? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("is_adult") val isAdult: JsonElement? = null,
    @SerializedName("adult") val adult: JsonElement? = null,
    @SerializedName("nsfw") val nsfw: JsonElement? = null,
    @SerializedName("age_restricted") val ageRestricted: JsonElement? = null,
    @SerializedName("is_hidden") val isHidden: JsonElement? = null,
    @SerializedName("hidden") val hidden: JsonElement? = null,
    @SerializedName("is_active") val isActive: JsonElement? = null,
    @SerializedName("active") val active: JsonElement? = null,
    @SerializedName("is_available") val isAvailable: JsonElement? = null,
    @SerializedName("available") val available: JsonElement? = null,
    @SerializedName("status") val status: String? = null
) {
    fun toVideo(apiBaseUrl: String = DEFAULT_API_BASE_URL): Video {
        val resolvedId = id.asLongOrNull() ?: 0L
        val resolvedCategoryId = categoryId.asLongOrNull() ?: 0L
        val rawTitle = title?.trim().orEmpty()
        val rawDesc = description?.trim().orEmpty()
        val rawCatName = categoryName?.trim().orEmpty()
        val rawTags = tags.asTagsString()

        val resolvedCover = listOf(coverUrl, thumbnailUrl, posterUrl)
            .mapNotNull { VideoUrlUtils.resolveHttpsUrl(it, apiBaseUrl) }
            .firstOrNull()
        val resolvedMedia = listOf(videoUrl, streamUrl, mediaUrl)
            .mapNotNull { VideoUrlUtils.resolveHttpsUrl(it, apiBaseUrl) }
            .firstOrNull()
        val resolvedEmbed = listOf(embedUrl, iframeUrl)
            .mapNotNull { VideoUrlUtils.resolveHttpsUrl(it, apiBaseUrl) }
            .firstOrNull()
        val resolvedExplicitDownload = listOf(downloadUrl, directDownloadUrl)
            .mapNotNull { VideoUrlUtils.resolveHttpsUrl(it, apiBaseUrl) }
            .firstOrNull()

        val downloadAllowedFlag = listOf(allowDownload, isDownloadable)
            .mapNotNull { it.asBooleanOrNull() }
            .fold(true) { acc, v -> acc && v }

        val adultFlag = (isAdult.asBooleanOrNull() == true) ||
            (adult.asBooleanOrNull() == true) ||
            (nsfw.asBooleanOrNull() == true) ||
            (ageRestricted.asBooleanOrNull() == true)

        val hiddenFlag = (isHidden.asBooleanOrNull() == true) ||
            (hidden.asBooleanOrNull() == true)

        val activeFlag = (isActive.asBooleanOrNull() ?: active.asBooleanOrNull()) ?: true
        val availableFlag = (isAvailable.asBooleanOrNull() ?: available.asBooleanOrNull()) ?: true

        val parsedSeconds = durationSeconds.asLongOrNull()?.coerceAtLeast(0L)
            ?: parseDurationSeconds(duration)
        val rawDurationLabel = parseDurationLabel(duration, parsedSeconds)

        return Video(
            id = resolvedId,
            categoryId = resolvedCategoryId,
            categoryName = rawCatName,
            title = rawTitle,
            description = rawDesc,
            coverUrl = resolvedCover,
            videoUrl = resolvedMedia,
            embedUrl = resolvedEmbed,
            explicitDownloadUrl = resolvedExplicitDownload,
            isDownloadAllowed = downloadAllowedFlag,
            durationSeconds = parsedSeconds,
            durationText = rawDurationLabel,
            tagsRaw = rawTags,
            views = (views.asLongOrNull() ?: 0L).coerceAtLeast(0L),
            likes = (likes.asLongOrNull() ?: 0L).coerceAtLeast(0L),
            createdAt = createdAt?.trim().orEmpty(),
            isAdult = adultFlag,
            isHidden = hiddenFlag,
            isActive = activeFlag,
            isAvailable = availableFlag,
            status = status?.trim()?.lowercase(Locale.US)
        )
    }

    private fun parseDurationSeconds(element: JsonElement?): Long {
        if (element == null || element.isJsonNull) return 0L
        return runCatching {
            val prim = element.asJsonPrimitive
            if (prim.isNumber) {
                prim.asLong.coerceAtLeast(0L)
            } else {
                val str = prim.asString.trim()
                str.toLongOrNull()?.coerceAtLeast(0L) ?: parseClockStringToSeconds(str)
            }
        }.getOrDefault(0L)
    }

    private fun parseDurationLabel(element: JsonElement?, seconds: Long): String {
        if (seconds > 0L) return Video.formatDuration(seconds)
        if (element != null && !element.isJsonNull && element.isJsonPrimitive) {
            val raw = element.asString.trim()
            if (raw.contains(':') && raw.any { it.isDigit() }) return raw
        }
        return ""
    }

    private fun parseClockStringToSeconds(text: String): Long {
        val parts = text.split(':').mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]).coerceAtLeast(0L)
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]).coerceAtLeast(0L)
            else -> 0L
        }
    }

    companion object {
        private const val DEFAULT_API_BASE_URL = "https://square-firefly-1b55.mb125mb.workers.dev/"
    }
}

data class Video(
    val id: Long,
    val categoryId: Long,
    val categoryName: String,
    val title: String,
    val description: String,
    val coverUrl: String?,
    val videoUrl: String?,
    val embedUrl: String?,
    val explicitDownloadUrl: String?,
    val isDownloadAllowed: Boolean,
    val durationSeconds: Long,
    val durationText: String,
    val tagsRaw: String,
    val views: Long,
    val likes: Long,
    val createdAt: String,
    val isAdult: Boolean = false,
    val isHidden: Boolean = false,
    val isActive: Boolean = true,
    val isAvailable: Boolean = true,
    val status: String? = null,
    val requiresAgeVerification: Boolean = false
) : Serializable {

    fun hasValidTitle(): Boolean {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return false
        return trimmed.lowercase(Locale.US) !in INVALID_TITLE_PLACEHOLDERS
    }

    fun tagList(): List<String> {
        if (tagsRaw.isBlank()) return emptyList()
        return tagsRaw.split(',', ';')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.US) }
    }

    fun isPlayable(): Boolean {
        return VideoUrlUtils.isValidHttpsUrl(videoUrl) || VideoUrlUtils.isValidHttpsUrl(embedUrl)
    }

    fun isEmbedOnly(): Boolean {
        return !VideoUrlUtils.isValidHttpsUrl(videoUrl) && VideoUrlUtils.isValidHttpsUrl(embedUrl)
    }

    /**
     * Only resolves an authorized direct downloadable media URL.
     * Never allows unverified/underage restricted videos, embed_url, HTML pages, or adaptive manifests.
     */
    fun resolveAuthorizedDownloadUrl(ageVerified: Boolean = false): String? {
        if ((requiresAgeVerification || isAdult) && !ageVerified) return null
        if (!isDownloadAllowed) return null

        val explicit = explicitDownloadUrl
        if (VideoUrlUtils.isValidHttpsUrl(explicit) && VideoUrlUtils.isDirectDownloadableMediaUrl(explicit)) {
            return explicit
        }

        val media = videoUrl
        if (VideoUrlUtils.isValidHttpsUrl(media) &&
            media != embedUrl &&
            VideoUrlUtils.isDirectDownloadableMediaUrl(media)
        ) {
            return media
        }
        return null
    }

    fun formattedDuration(): String {
        if (durationText.isNotBlank()) return durationText
        return if (durationSeconds > 0L) formatDuration(durationSeconds) else ""
    }

    fun formattedViews(): String = formatCompactCount(views)

    fun formattedLikes(): String = formatCompactCount(likes)

    fun formattedDate(): String {
        if (createdAt.isBlank()) return ""
        val patterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(createdAt)
            }.getOrNull()
            if (parsed != null) {
                return SimpleDateFormat("MMM d, yyyy", Locale.US).format(parsed)
            }
        }
        return createdAt.substringBefore(' ')
    }

    fun createdAtEpochMillis(): Long {
        if (createdAt.isBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(createdAt)
            }.getOrNull()
            if (parsed != null) return parsed.time
        }
        return 0L
    }

    companion object {
        private val INVALID_TITLE_PLACEHOLDERS = setOf("null", "undefined", "untitled", "n/a", "none")

        fun formatDuration(totalSeconds: Long): String {
            if (totalSeconds <= 0L) return ""
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }

        fun formatCompactCount(value: Long): String {
            val safe = value.coerceAtLeast(0L)
            return when {
                safe >= 1_000_000L -> String.format(Locale.US, "%.1fM", safe / 1_000_000.0).replace(".0M", "M")
                safe >= 1_000L -> String.format(Locale.US, "%.1fK", safe / 1_000.0).replace(".0K", "K")
                else -> safe.toString()
            }
        }
    }
}

object VideoUrlUtils {
    private val HTML_WEB_EXTENSIONS = listOf(".html", ".htm", ".php", ".aspx", ".jsp")
    private val STREAM_MANIFEST_EXTENSIONS = listOf(".m3u8", ".mpd")
    private val DIRECT_VIDEO_EXTENSIONS = listOf(".mp4", ".webm", ".mkv", ".mov", ".m4v", ".3gp", ".avi")

    fun resolveHttpsUrl(rawUrl: String?, apiBaseUrl: String): String? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        if (isValidHttpsUrl(trimmed)) return trimmed
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("javascript:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true)
        ) {
            return null
        }
        val base = if (apiBaseUrl.endsWith("/")) apiBaseUrl else "$apiBaseUrl/"
        val resolved = runCatching { URI(base).resolve(trimmed).toString() }.getOrNull()
        return resolved?.takeIf { isValidHttpsUrl(it) }
    }

    fun isValidHttpsUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme?.lowercase(Locale.US) == "https" && !uri.host.isNullOrBlank()
    }

    fun isHlsOrDashManifest(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val path = runCatching { URI(url.trim()).path?.lowercase(Locale.US) }.getOrNull().orEmpty()
        return STREAM_MANIFEST_EXTENSIONS.any { path.endsWith(it) }
    }

    fun isWebPageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.trim().lowercase(Locale.US)
        if (lower.contains("/embed/") || lower.contains("iframe")) return true
        val path = runCatching { URI(lower).path }.getOrNull().orEmpty()
        return HTML_WEB_EXTENSIONS.any { path.endsWith(it) }
    }

    fun isDirectDownloadableMediaUrl(url: String?): Boolean {
        if (!isValidHttpsUrl(url)) return false
        if (isHlsOrDashManifest(url)) return false
        if (isWebPageUrl(url)) return false
        val path = runCatching { URI(url!!.trim()).path?.lowercase(Locale.US) }.getOrNull().orEmpty()
        if (DIRECT_VIDEO_EXTENSIONS.any { path.endsWith(it) }) return true
        return !path.endsWith("/") && path.isNotBlank()
    }
}

internal fun JsonElement?.asBooleanOrNull(): Boolean? {
    if (this == null || isJsonNull || !isJsonPrimitive) return null
    val prim = asJsonPrimitive
    return when {
        prim.isBoolean -> prim.asBoolean
        prim.isNumber -> prim.asInt != 0
        prim.isString -> {
            when (prim.asString.trim().lowercase(Locale.US)) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
        }
        else -> null
    }
}

internal fun JsonElement?.asLongOrNull(): Long? {
    if (this == null || isJsonNull || !isJsonPrimitive) return null
    val prim = asJsonPrimitive
    return when {
        prim.isNumber -> runCatching { prim.asLong }.getOrNull()
        prim.isString -> prim.asString.trim().toLongOrNull()
        else -> null
    }
}

internal fun JsonElement?.asTagsString(): String {
    if (this == null || isJsonNull) return ""
    return when {
        isJsonPrimitive -> asJsonPrimitive.asString.trim()
        isJsonArray -> asJsonArray.mapNotNull { elem ->
            when {
                elem.isJsonPrimitive -> elem.asString.trim().takeIf { it.isNotBlank() }
                elem.isJsonObject -> elem.asJsonObject.get("name")?.asString?.trim()?.takeIf { it.isNotBlank() }
                else -> null
            }
        }.joinToString(",")
        else -> ""
    }
}
