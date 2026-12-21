package com.example

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

object UrlClassifier {

    const val ITCH_STORE_URL = "https://itch.io/games/platform-android/tag-adult"
    const val ITCH_STORE_HOST = "itch.io"
    const val COSMO_STORE_URL = "https://cosmo-game-store-adult.pages.dev/"
    const val COSMO_STORE_HOST = "cosmo-game-store-adult.pages.dev"
    const val STORE_URL = ITCH_STORE_URL
    const val TRUSTED_STORE_HOST = COSMO_STORE_HOST

    /**
     * Strict link classification priority:
     * 1. DIRECT_DOWNLOAD (Direct APK / XAPK / OBB download)
     * 2. DOWNLOAD_HOSTING_PAGE (Designated game download hosting page)
     * 3. ADVERTISEMENT (Designated advertisement URL)
     * 4. NORMAL_NAVIGATION (Default safe navigation fallback)
     */
    enum class Category {
        BLOCKED_INSECURE,
        DIRECT_DOWNLOAD,
        DOWNLOAD_HOSTING_PAGE,
        ADVERTISEMENT,
        NORMAL_NAVIGATION
    }

    data class AnchorDownloadHint(
        val hasDownloadAttribute: Boolean = false,
        val anchorText: String? = null,
        val cssHint: String? = null,
        val rel: String? = null,
        val inAdContainer: Boolean = false
    ) {
        fun hasDownloadContext(): Boolean {
            if (hasDownloadAttribute) return true
            val text = anchorText?.lowercase(Locale.US).orEmpty()
            val css = cssHint?.lowercase(Locale.US).orEmpty()
            val textIndicatesDownload = text.contains("download") ||
                text.contains(".apk") ||
                text.contains(".xapk") ||
                text.contains(".obb") ||
                text.contains("get apk") ||
                text.contains("get xapk") ||
                text.contains("mirror")
            val cssIndicatesDownload = css.contains("download") ||
                css.contains("btn-dl") ||
                css.contains("dl-btn") ||
                css.contains("apk-btn")
            return textIndicatesDownload || cssIndicatesDownload
        }
    }

    data class ClassificationResult(
        val category: Category,
        val packageFormat: DownloadFormat? = null,
        val suggestedFileName: String? = null,
        val shouldProbeHeaders: Boolean = false,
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
        "outbrain.com",
        "effectivegatecpm",
        "highperformanceformat",
        "profitablecpmrate",
        "topcreativeformat",
        "alwingulla",
        "onclkds",
        "realsrv",
        "tsyndicate",
        "a-ads",
        "coinzilla",
        "bitmedia",
        "acscdn",
        "magsrv",
        "pemsrv",
        "pubfuture",
        "adnxs",
        "criteo",
        "pubmatic",
        "rubiconproject",
        "openx",
        "adcash",
        "bidvertiser",
        "revcontent"
    )

    private val KNOWN_HOSTING_DOMAINS = listOf(
        "mediafire.com",
        "mega.nz",
        "mega.co.nz",
        "pixeldrain.com",
        "drive.google.com",
        "docs.google.com",
        "krakenfiles.com",
        "buzzheavier.com",
        "modsfire.com",
        "sharemods.com",
        "uploadhaven.com",
        "gofile.io",
        "send.cm",
        "workupload.com",
        "1fichier.com",
        "rapidgator.net",
        "dropbox.com",
        "terabox.com",
        "1024terabox.com",
        "sourceforge.net",
        "apkpure.com",
        "apkpure.net",
        "apkmirror.com"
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
        "archive.org",
        "itch.zone",
        "hwcdn.net",
        "ssl.hwcdn.net"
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
        val pathFileName = fileNameFromPath(path)

        val isTrustedStore = isTrustedStoreHost(host)
        val hasDownloadContext = anchorHint?.hasDownloadContext() == true
        val isKnownHosting = isKnownHostingDomain(host, path)
        val isDirectSubdomain = isDirectDownloadSubdomain(host)
        val isDownloadRoute = isKnownDownloadRoute(path)
        val isCdnHost = isCdnHost(host)

        // Explicit HTML response: never blindly download as APK!
        if (isHtmlMime(normalizedMime)) {
            if (isKnownHosting || (!isTrustedStore && hasDownloadContext) || (isDownloadRoute && !isTrustedStore)) {
                return ClassificationResult(
                    category = Category.DOWNLOAD_HOSTING_PAGE,
                    suggestedFileName = dispositionFileName ?: queryFileName ?: pathFileName,
                    reason = "HTML response from designated download hosting page"
                )
            }
            if (!hasDownloadContext && isExplicitAdSignal(host, path, uri.query, anchorHint)) {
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

        // Priority 1: DIRECT_DOWNLOAD (APK / XAPK / OBB)
        if (isPackageMime(normalizedMime)) {
            val fileName = dispositionFileName ?: queryFileName ?: pathFileName
            return ClassificationResult(
                category = Category.DIRECT_DOWNLOAD,
                packageFormat = detectFormat(fileName, normalizedMime),
                suggestedFileName = fileName,
                shouldProbeHeaders = false,
                reason = "Package MIME type ($normalizedMime)"
            )
        }

        val hasAttachmentDisposition = contentDisposition
            ?.lowercase(Locale.US)
            ?.contains("attachment") == true
        if (dispositionFileName != null && hasPackageExtension(dispositionFileName)) {
            return ClassificationResult(
                category = Category.DIRECT_DOWNLOAD,
                packageFormat = DownloadFormat.detect(dispositionFileName, normalizedMime),
                suggestedFileName = dispositionFileName,
                shouldProbeHeaders = false,
                reason = "Package filename in Content-Disposition ($dispositionFileName)"
            )
        }
        if (hasAttachmentDisposition && (dispositionFileName == null || !isWebPageExtension(dispositionFileName))) {
            val resolvedName = dispositionFileName ?: queryFileName ?: pathFileName
            return ClassificationResult(
                category = Category.DIRECT_DOWNLOAD,
                packageFormat = detectFormat(resolvedName, normalizedMime),
                suggestedFileName = resolvedName,
                shouldProbeHeaders = false,
                reason = "Attachment Content-Disposition"
            )
        }

        val responseDisposition = queryParams["response-content-disposition"]?.lowercase(Locale.US).orEmpty()
        val isKnownHostingLandingPage = isKnownHosting &&
            !isDirectSubdomain &&
            !responseDisposition.contains("attachment") &&
            normalizedMime == null &&
            contentDisposition == null

        if (!isKnownHostingLandingPage && pathFileName != null && hasPackageExtension(pathFileName)) {
            return ClassificationResult(
                category = Category.DIRECT_DOWNLOAD,
                packageFormat = DownloadFormat.detect(pathFileName, normalizedMime),
                suggestedFileName = pathFileName,
                shouldProbeHeaders = false,
                reason = "Direct package extension in URL path"
            )
        }

        if (!isKnownHostingLandingPage && queryFileName != null && hasPackageExtension(queryFileName)) {
            return ClassificationResult(
                category = Category.DIRECT_DOWNLOAD,
                packageFormat = DownloadFormat.detect(queryFileName, normalizedMime),
                suggestedFileName = queryFileName,
                shouldProbeHeaders = false,
                reason = "Package filename in query parameter ($queryFileName)"
            )
        }

        if (responseDisposition.contains("attachment")) {
            return ClassificationResult(
                category = Category.DIRECT_DOWNLOAD,
                packageFormat = detectFormat(queryFileName ?: pathFileName, normalizedMime),
                suggestedFileName = queryFileName ?: pathFileName,
                shouldProbeHeaders = false,
                reason = "Signed CDN response-content-disposition attachment"
            )
        }

        if (isBinaryDownloadMime(normalizedMime) || isAnyDownloadMime(normalizedMime)) {
            val resolvedName = dispositionFileName ?: queryFileName ?: pathFileName
            return ClassificationResult(
                category = Category.DIRECT_DOWNLOAD,
                packageFormat = detectFormat(resolvedName, normalizedMime),
                suggestedFileName = resolvedName,
                shouldProbeHeaders = false,
                reason = "Downloadable MIME type ($normalizedMime)"
            )
        }

        if (!isKnownHostingLandingPage && pathFileName != null && isDownloadableFileExtension(pathFileName)) {
            return ClassificationResult(
                category = Category.DIRECT_DOWNLOAD,
                packageFormat = DownloadFormat.detect(pathFileName, normalizedMime),
                suggestedFileName = pathFileName,
                shouldProbeHeaders = false,
                reason = "Downloadable file extension in URL path"
            )
        }

        // Priority 2: DOWNLOAD_HOSTING_PAGE (Designated game download hosting page)
        // Normal store catalog/detail routes like https://cosmo-game-store-adult.pages.dev/app?id=132 stay NORMAL_NAVIGATION
        val hasSignedParam = SIGNED_QUERY_KEYS.any { queryParams.containsKey(it) } && !isWebPageExtension(path)
        val isExternalDownloadFlow = !isTrustedStore &&
            !isExplicitAdHost(host) &&
            (isKnownHosting || hasDownloadContext || isDownloadRoute || isCdnHost || hasSignedParam)

        val isItchFileRoute = isItchHost(host) && (path.contains("/file/") || path.endsWith("/download_url"))
        val isStoreDownloadRedirect = (isTrustedStore && isDownloadRoute) || isItchFileRoute

        if (isExternalDownloadFlow || isStoreDownloadRedirect) {
            val endsWithPackageExt = (pathFileName != null && hasPackageExtension(pathFileName)) ||
                (queryFileName != null && hasPackageExtension(queryFileName))
            return ClassificationResult(
                category = Category.DOWNLOAD_HOSTING_PAGE,
                suggestedFileName = dispositionFileName ?: queryFileName ?: pathFileName,
                shouldProbeHeaders = !isKnownHosting || endsWithPackageExt || isCdnHost || hasSignedParam || isStoreDownloadRedirect,
                reason = when {
                    isKnownHosting -> "Designated download hosting domain ($host)"
                    hasDownloadContext -> "Download button navigation context"
                    isCdnHost || hasSignedParam -> "External CDN / signed download endpoint"
                    else -> "Designated download route"
                }
            )
        }

        // Priority 3: ADVERTISEMENT (Only when NOT a direct download or download hosting page)
        if (!hasDownloadContext && isExplicitAdSignal(host, path, uri.query, anchorHint)) {
            return ClassificationResult(
                category = Category.ADVERTISEMENT,
                reason = "Designated advertisement URL"
            )
        }

        // Priority 4: NORMAL_NAVIGATION
        return ClassificationResult(
            category = Category.NORMAL_NAVIGATION,
            suggestedFileName = dispositionFileName ?: queryFileName ?: pathFileName,
            shouldProbeHeaders = false,
            reason = "Standard HTTPS navigation"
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
        return lower == COSMO_STORE_HOST ||
            lower.endsWith(".$COSMO_STORE_HOST") ||
            isItchHost(lower)
    }

    fun isItchHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val lower = host.lowercase(Locale.US)
        return lower == ITCH_STORE_HOST || lower.endsWith(".$ITCH_STORE_HOST")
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

    fun isAnyDownloadMime(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return false
        val lower = mime.substringBefore(';').trim().lowercase(Locale.US)
        if (isHtmlMime(lower)) return false
        if (lower == "text/css" ||
            lower == "text/javascript" ||
            lower == "application/javascript" ||
            lower == "application/json" ||
            lower == "application/xml" ||
            lower == "text/xml"
        ) {
            return false
        }
        return isPackageMime(lower) ||
            isBinaryDownloadMime(lower) ||
            lower.startsWith("application/") ||
            lower.startsWith("audio/") ||
            lower.startsWith("video/")
    }

    fun isDownloadableFileExtension(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        if (isWebPageExtension(lower)) return false
        return hasPackageExtension(lower) ||
            lower.endsWith(".apks") ||
            lower.endsWith(".zip") ||
            lower.endsWith(".rar") ||
            lower.endsWith(".7z") ||
            lower.endsWith(".tar") ||
            lower.endsWith(".gz") ||
            lower.endsWith(".tgz") ||
            lower.endsWith(".bz2") ||
            lower.endsWith(".xz") ||
            lower.endsWith(".pdf") ||
            lower.endsWith(".cbz") ||
            lower.endsWith(".cbr") ||
            lower.endsWith(".mp4") ||
            lower.endsWith(".mkv") ||
            lower.endsWith(".webm") ||
            lower.endsWith(".mp3") ||
            lower.endsWith(".exe") ||
            lower.endsWith(".dmg") ||
            lower.endsWith(".iso")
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

    private fun isKnownHostingDomain(host: String, path: String): Boolean {
        if (KNOWN_HOSTING_DOMAINS.any { host == it || host.endsWith(".$it") }) {
            return true
        }
        return host == "github.com" && (path.contains("/releases") || path.contains("/archive/"))
    }

    private fun isDirectDownloadSubdomain(host: String): Boolean {
        val firstLabel = host.substringBefore('.')
        return KNOWN_CDN_HOST_MARKERS.any { host.contains(it) } ||
            firstLabel == "dl" ||
            firstLabel == "cdn" ||
            firstLabel == "files" ||
            firstLabel == "storage" ||
            firstLabel.startsWith("download")
    }

    private fun isCdnHost(host: String): Boolean {
        return isDirectDownloadSubdomain(host)
    }

    private fun isKnownDownloadRoute(path: String): Boolean {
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
        if (anchorHint?.inAdContainer == true && anchorHint.hasDownloadContext().not()) {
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
