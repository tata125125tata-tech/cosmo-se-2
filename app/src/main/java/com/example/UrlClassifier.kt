package com.example

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

object UrlClassifier {

    const val STORE_URL = "https://cosmo-game.pages.dev/"
    const val TRUSTED_STORE_HOST = "cosmo-game.pages.dev"

    enum class Category {
        BLOCKED_INSECURE,
        DOWNLOAD,
        ADVERTISEMENT,
        NORMAL_NAVIGATION
    }

    data class AnchorDownloadHint(
        val hasDownloadAttribute: Boolean = false,
        val anchorText: String? = null,
        val rel: String? = null
    )

    data class ClassificationResult(
        val category: Category,
        val packageFormat: DownloadFormat? = null,
        val suggestedFileName: String? = null,
        val isPotentialDownloadOrCdn: Boolean = false,
        val reason: String
    )

    private val AD_HOST_KEYWORDS = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "adsterra",
        "monetag",
        "propellerads",
        "hilltopads",
        "popads",
        "popcash",
        "adclick",
        "adserver",
        "clickadu",
        "exoclick",
        "ad-maven",
        "admaven",
        "trafficstars",
        "juicyads",
        "mgid.com",
        "taboola.com",
        "outbrain.com"
    )

    private val KNOWN_CDN_HOST_MARKERS = listOf(
        ".r2.dev",
        ".r2.cloudflarestorage.com",
        ".s3.amazonaws.com",
        ".s3-",
        "storage.googleapis.com",
        "firebasestorage.googleapis.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "dl.dropboxusercontent.com",
        "drive.usercontent.google.com",
        "cdn.discordapp.com",
        "pixeldrain.com",
        "archive.org"
    )

    private val SIGNED_QUERY_KEYS = listOf(
        "x-amz-signature",
        "x-amz-credential",
        "googleaccessid",
        "response-content-disposition",
        "sig",
        "signature",
        "token",
        "expires"
    )

    private val DOWNLOAD_FILENAME_QUERY_KEYS = listOf(
        "response-content-disposition",
        "filename",
        "file",
        "name",
        "dl",
        "download",
        "asset",
        "package",
        "pkg"
    )

    fun classify(
        url: String?,
        mimeType: String? = null,
        contentDisposition: String? = null,
        anchorHint: AnchorDownloadHint? = null
    ): ClassificationResult {
        if (!isSafeHttpsUrl(url)) {
            return ClassificationResult(
                category = Category.BLOCKED_INSECURE,
                reason = "Non-HTTPS or malformed URL blocked"
            )
        }

        val cleanUrl = url!!.trim()
        val uri = runCatching { URI(cleanUrl) }.getOrNull()
            ?: return ClassificationResult(
                category = Category.BLOCKED_INSECURE,
                reason = "Malformed URI"
            )

        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val path = uri.path?.lowercase(Locale.US).orEmpty()
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        val dispositionFileName = extractFileNameFromContentDisposition(contentDisposition)
        val queryParams = parseQueryParams(uri.rawQuery)
        val queryFileName = extractPackageFileNameFromQuery(queryParams)

        // Priority 1: Explicit HTML page responses must NOT be blindly downloaded as APK
        if (isHtmlMime(normalizedMime)) {
            if (isExplicitAdSignal(host, path, uri.query, anchorHint)) {
                return ClassificationResult(
                    category = Category.ADVERTISEMENT,
                    reason = "HTML response from designated advertisement destination"
                )
            }
            return ClassificationResult(
                category = Category.NORMAL_NAVIGATION,
                reason = "HTML page navigation"
            )
        }

        // Priority 2: DOWNLOAD > ADVERTISEMENT > NORMAL NAVIGATION
        // 2a. Package MIME types (APK / XAPK / OBB)
        if (isPackageMime(normalizedMime)) {
            val fileName = dispositionFileName ?: queryFileName ?: fileNameFromPath(path)
            val format = detectFormat(fileName, normalizedMime)
            return ClassificationResult(
                category = Category.DOWNLOAD,
                packageFormat = format,
                suggestedFileName = fileName,
                isPotentialDownloadOrCdn = true,
                reason = "Package MIME type ($normalizedMime)"
            )
        }

        // 2b. Content-Disposition header with package filename or attachment
        val hasAttachmentDisposition = contentDisposition
            ?.lowercase(Locale.US)
            ?.contains("attachment") == true
        if (dispositionFileName != null && hasPackageExtension(dispositionFileName)) {
            return ClassificationResult(
                category = Category.DOWNLOAD,
                packageFormat = DownloadFormat.detect(dispositionFileName, normalizedMime),
                suggestedFileName = dispositionFileName,
                isPotentialDownloadOrCdn = true,
                reason = "Package filename in Content-Disposition ($dispositionFileName)"
            )
        }
        if (hasAttachmentDisposition && (dispositionFileName == null || !isWebPageExtension(dispositionFileName))) {
            val resolvedName = dispositionFileName ?: queryFileName ?: fileNameFromPath(path)
            return ClassificationResult(
                category = Category.DOWNLOAD,
                packageFormat = detectFormat(resolvedName, normalizedMime),
                suggestedFileName = resolvedName,
                isPotentialDownloadOrCdn = true,
                reason = "Attachment Content-Disposition"
            )
        }

        // 2c. Direct package file extension in URL path
        val pathFileName = fileNameFromPath(path)
        if (pathFileName != null && hasPackageExtension(pathFileName)) {
            return ClassificationResult(
                category = Category.DOWNLOAD,
                packageFormat = DownloadFormat.detect(pathFileName, normalizedMime),
                suggestedFileName = pathFileName,
                isPotentialDownloadOrCdn = true,
                reason = "Direct package extension in URL path"
            )
        }

        // 2d. Signed CDN query parameter specifying package filename or attachment disposition
        if (queryFileName != null && hasPackageExtension(queryFileName)) {
            return ClassificationResult(
                category = Category.DOWNLOAD,
                packageFormat = DownloadFormat.detect(queryFileName, normalizedMime),
                suggestedFileName = queryFileName,
                isPotentialDownloadOrCdn = true,
                reason = "Package filename in query parameter ($queryFileName)"
            )
        }
        val responseDisposition = queryParams["response-content-disposition"]?.lowercase(Locale.US).orEmpty()
        if (responseDisposition.contains("attachment")) {
            return ClassificationResult(
                category = Category.DOWNLOAD,
                packageFormat = detectFormat(queryFileName ?: pathFileName, normalizedMime),
                suggestedFileName = queryFileName ?: pathFileName,
                isPotentialDownloadOrCdn = true,
                reason = "Signed CDN response-content-disposition attachment"
            )
        }

        // 2e. Binary download MIME type (when not HTML)
        if (isBinaryDownloadMime(normalizedMime)) {
            val resolvedName = dispositionFileName ?: queryFileName ?: pathFileName
            return ClassificationResult(
                category = Category.DOWNLOAD,
                packageFormat = detectFormat(resolvedName, normalizedMime),
                suggestedFileName = resolvedName,
                isPotentialDownloadOrCdn = true,
                reason = "Binary MIME type ($normalizedMime)"
            )
        }

        // Check whether this looks like a potential download / external CDN / redirect endpoint
        val potentialCdnOrDownload = isPotentialDownloadOrCdn(host, path, queryParams, anchorHint)

        // Priority 3: ADVERTISEMENT (only when NOT a download or download button)
        if (!potentialCdnOrDownload && isExplicitAdSignal(host, path, uri.query, anchorHint)) {
            return ClassificationResult(
                category = Category.ADVERTISEMENT,
                reason = "Designated advertisement URL"
            )
        }

        // Even if it has an ad-like host or query, a button explicitly marked download / CDN release is NOT an ad
        if (isExplicitAdHost(host) && anchorHint?.hasDownloadAttribute != true) {
            return ClassificationResult(
                category = Category.ADVERTISEMENT,
                reason = "Known advertisement network host"
            )
        }

        // Priority 4: NORMAL NAVIGATION (carrying CDN/probe hint when headers should be inspected)
        return ClassificationResult(
            category = Category.NORMAL_NAVIGATION,
            suggestedFileName = dispositionFileName ?: queryFileName ?: pathFileName,
            isPotentialDownloadOrCdn = potentialCdnOrDownload,
            reason = if (potentialCdnOrDownload) {
                "Potential CDN or redirect download URL; inspect headers before routing"
            } else {
                "Standard HTTPS navigation"
            }
        )
    }

    fun isSafeHttpsUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme?.lowercase(Locale.US) == "https" && !uri.host.isNullOrBlank()
    }

    fun isTrustedStoreHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val lower = host.lowercase(Locale.US)
        return lower == TRUSTED_STORE_HOST || lower.endsWith(".$TRUSTED_STORE_HOST")
    }

    fun isDesignatedAdUrl(url: String?, anchorHint: AnchorDownloadHint? = null): Boolean {
        return classify(url = url, anchorHint = anchorHint).category == Category.ADVERTISEMENT
    }

    fun hasPackageExtension(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".apk") || lower.endsWith(".xapk") || lower.endsWith(".obb")
    }

    fun isPackageMime(mime: String?): Boolean {
        return isApkMime(mime) ||
            mime == "application/vnd.android.xapk" ||
            mime == "application/xapk" ||
            mime == "application/obb"
    }

    fun isApkMime(mime: String?): Boolean {
        return mime == "application/vnd.android.package-archive" ||
            mime == "application/x-android-package-archive"
    }

    fun isBinaryDownloadMime(mime: String?): Boolean {
        return mime == "application/octet-stream" ||
            mime == "binary/octet-stream" ||
            mime == "application/zip" ||
            mime == "application/x-zip-compressed" ||
            mime == "application/java-archive"
    }

    fun isHtmlMime(mime: String?): Boolean {
        return mime == "text/html" ||
            mime == "application/xhtml+xml" ||
            mime == "text/plain"
    }

    fun isWebPageExtension(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return lower.endsWith(".html") ||
            lower.endsWith(".htm") ||
            lower.endsWith(".php") ||
            lower.endsWith(".aspx") ||
            lower.endsWith(".jsp")
    }

    fun extractFileNameFromContentDisposition(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null

        val rfc5987 = Regex("""filename\*\s*=\s*(?:UTF-8''|utf-8'')?([^;\r\n]+)""", RegexOption.IGNORE_CASE)
            .find(contentDisposition)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.trim('"', '\'')
        if (!rfc5987.isNullOrBlank()) {
            return runCatching { URLDecoder.decode(rfc5987, "UTF-8") }.getOrDefault(rfc5987)
        }

        val standard = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)
            .find(contentDisposition)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
        return standard?.takeIf { it.isNotBlank() }
    }

    fun extractPackageFileNameFromQuery(rawUrl: String): String? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        return extractPackageFileNameFromQuery(parseQueryParams(uri.rawQuery))
    }

    private fun extractPackageFileNameFromQuery(queryParams: Map<String, String>): String? {
        for (key in DOWNLOAD_FILENAME_QUERY_KEYS) {
            val value = queryParams[key] ?: continue
            val dispositionName = extractFileNameFromContentDisposition(value)
            if (dispositionName != null && hasPackageExtension(dispositionName)) {
                return dispositionName
            }
            val candidate = value.substringAfterLast('/').trim('"', '\'')
            if (hasPackageExtension(candidate)) {
                return candidate
            }
        }
        return null
    }

    private fun isPotentialDownloadOrCdn(
        host: String,
        path: String,
        queryParams: Map<String, String>,
        anchorHint: AnchorDownloadHint?
    ): Boolean {
        if (isExplicitAdHost(host)) return false
        if (anchorHint?.hasDownloadAttribute == true) return true

        val anchorText = anchorHint?.anchorText?.lowercase(Locale.US).orEmpty()
        val hasDownloadButtonText = anchorText.contains("download") ||
            anchorText.contains(".apk") ||
            anchorText.contains(".xapk") ||
            anchorText.contains(".obb") ||
            anchorText.contains("apk") ||
            anchorText.contains("xapk") ||
            anchorText.contains("obb")

        if (hasDownloadButtonText) return true

        if (KNOWN_CDN_HOST_MARKERS.any { host.contains(it) } ||
            host.startsWith("cdn.") ||
            host.startsWith("dl.") ||
            host.startsWith("download.") ||
            host.startsWith("files.")
        ) {
            return true
        }

        if (host == "github.com" && path.contains("/releases/download/")) {
            return true
        }

        val hasSignedParam = SIGNED_QUERY_KEYS.any { queryParams.containsKey(it) }
        if (hasSignedParam && !isWebPageExtension(path)) {
            return true
        }

        return path.contains("/releases/download/") ||
            path.contains("/download/") ||
            path.endsWith("/download") ||
            path.startsWith("/dl/") ||
            path.contains("/api/download")
    }

    private fun isExplicitAdHost(host: String): Boolean {
        return AD_HOST_KEYWORDS.any { host.contains(it) }
    }

    private fun isExplicitAdSignal(
        host: String,
        path: String,
        query: String?,
        anchorHint: AnchorDownloadHint?
    ): Boolean {
        if (isExplicitAdHost(host)) return true
        if (path.contains("/ads/") ||
            path.contains("/ad/") ||
            path.contains("/sponsor/") ||
            path.contains("/sponsored/") ||
            path.contains("/banner/")
        ) {
            return true
        }
        val lowerQuery = query?.lowercase(Locale.US).orEmpty()
        if (lowerQuery.contains("utm_source=cosmo_ad") ||
            lowerQuery.contains("ad_url=") ||
            lowerQuery.contains("cosmo_ad=1") ||
            lowerQuery.contains("is_ad=1")
        ) {
            return true
        }
        val rel = anchorHint?.rel?.lowercase(Locale.US).orEmpty()
        return rel.contains("sponsored") && anchorHint?.hasDownloadAttribute != true
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val rawVal = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val key = decodeQuietly(rawKey).lowercase(Locale.US)
            val value = decodeQuietly(rawVal)
            if (key.isNotBlank()) {
                result[key] = value
            }
        }
        return result
    }

    private fun decodeQuietly(value: String): String {
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }

    private fun fileNameFromPath(path: String): String? {
        val candidate = path.substringAfterLast('/').trim()
        return candidate.takeIf { it.isNotBlank() && it.contains('.') }
    }

    private fun detectFormat(fileName: String?, mimeType: String?): DownloadFormat {
        return DownloadFormat.detect(fileName.orEmpty(), mimeType)
    }
}
