package com.example

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

object CosmoWebViewHelper {

    const val STORE_URL = UrlClassifier.STORE_URL
    const val TRUSTED_STORE_HOST = UrlClassifier.TRUSTED_STORE_HOST

    private val probeExecutor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    data class DownloadRequestPayload(
        val url: String,
        val userAgent: String,
        val contentDisposition: String?,
        val mimeType: String?,
        val cookies: String?,
        val gameName: String? = null,
        val gameIconUrl: String? = null
    )

    interface Callbacks {
        fun onProgressChanged(progress: Int)
        fun onPageTitleOrUrlChanged(title: String?, url: String?)
        fun onPageLoadStarted(url: String?)
        fun onPageLoadFinished(url: String?)
        fun onNetworkError(errorMessage: String?)
        fun onExternalNavigationRequested(url: String)
        fun onAdvertisementRequested(url: String)
        fun onBlockedInsecureUrl(url: String)
        fun onDownloadRequested(payload: DownloadRequestPayload)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebView(
        webView: WebView,
        restrictToTrustedStoreDomain: Boolean,
        callbacks: Callbacks
    ) {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                callbacks.onProgressChanged(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                callbacks.onPageTitleOrUrlChanged(title, view?.url)
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val context = view?.context ?: return false
                val tempWebView = WebView(context)
                var dispatched = false
                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        innerView: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val url = request?.url?.toString().orEmpty()
                        if (!dispatched && url.isNotBlank()) {
                            dispatched = true
                            handlePopupUrl(view, url, restrictToTrustedStoreDomain, callbacks)
                        }
                        tempWebView.destroy()
                        return true
                    }

                    override fun onPageStarted(innerView: WebView?, url: String?, favicon: Bitmap?) {
                        if (!dispatched && !url.isNullOrBlank()) {
                            dispatched = true
                            handlePopupUrl(view, url, restrictToTrustedStoreDomain, callbacks)
                        }
                        tempWebView.stopLoading()
                        tempWebView.destroy()
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        webView.webViewClient = object : WebViewClient() {
            private var mainFrameFailed = false

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUri = request?.url ?: return false
                val targetUrl = targetUri.toString()
                val classification = UrlClassifier.classify(targetUrl)

                if (classification.category == UrlClassifier.Category.BLOCKED_INSECURE) {
                    callbacks.onBlockedInsecureUrl(targetUrl)
                    return true
                }

                // Priority 1: DOWNLOAD > ADVERTISEMENT > NORMAL NAVIGATION
                if (classification.category == UrlClassifier.Category.DOWNLOAD) {
                    val ua = view?.settings?.userAgentString.orEmpty()
                    val cookies = CookieManager.getInstance().getCookie(targetUrl)
                    val guessedMime = guessMimeForFormat(classification.packageFormat)
                    extractMetadataAndDispatchDownload(
                        webView = view,
                        url = targetUrl,
                        userAgent = ua,
                        contentDisposition = null,
                        mimeType = guessedMime,
                        cookies = cookies,
                        callbacks = callbacks
                    )
                    return true
                }

                // Priority 2: Designated advertisement link
                if (request.isForMainFrame &&
                    classification.category == UrlClassifier.Category.ADVERTISEMENT
                ) {
                    inspectAnchorAndRoute(
                        webView = view,
                        targetUrl = targetUrl,
                        initialClassification = classification,
                        restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                        callbacks = callbacks
                    )
                    return true
                }

                // Priority 3: External links or potential CDN downloads from Store WebView
                val isTrusted = isTrustedStoreHost(targetUri.host)
                if (request.isForMainFrame && restrictToTrustedStoreDomain && !isTrusted) {
                    inspectAnchorAndRoute(
                        webView = view,
                        targetUrl = targetUrl,
                        initialClassification = classification,
                        restrictToTrustedStoreDomain = true,
                        callbacks = callbacks
                    )
                    return true
                }

                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                mainFrameFailed = false
                callbacks.onPageLoadStarted(url)
                callbacks.onPageTitleOrUrlChanged(view?.title, url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                CookieManager.getInstance().flush()
                if (!mainFrameFailed) {
                    callbacks.onPageLoadFinished(url)
                }
                callbacks.onPageTitleOrUrlChanged(view?.title, url)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    mainFrameFailed = true
                    val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        error?.description?.toString()
                    } else null
                    callbacks.onNetworkError(desc)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 500) {
                    mainFrameFailed = true
                    callbacks.onNetworkError("Server error (${errorResponse?.statusCode})")
                }
            }
        }

        webView.setDownloadListener(
            DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                if (url.isNullOrBlank()) return@DownloadListener
                val classification = UrlClassifier.classify(
                    url = url,
                    mimeType = mimeType,
                    contentDisposition = contentDisposition
                )
                if (classification.category == UrlClassifier.Category.BLOCKED_INSECURE) {
                    callbacks.onBlockedInsecureUrl(url)
                    return@DownloadListener
                }
                val cookies = CookieManager.getInstance().getCookie(url)
                val ua = userAgent.orEmpty().ifBlank { webView.settings.userAgentString.orEmpty() }
                extractMetadataAndDispatchDownload(
                    webView = webView,
                    url = url,
                    userAgent = ua,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                    cookies = cookies,
                    callbacks = callbacks
                )
            }
        )
    }

    private fun handlePopupUrl(
        sourceWebView: WebView,
        url: String,
        restrictToTrustedStoreDomain: Boolean,
        callbacks: Callbacks
    ) {
        val classification = UrlClassifier.classify(url)
        if (classification.category == UrlClassifier.Category.BLOCKED_INSECURE) {
            callbacks.onBlockedInsecureUrl(url)
            return
        }

        if (classification.category == UrlClassifier.Category.DOWNLOAD) {
            val ua = sourceWebView.settings.userAgentString.orEmpty()
            val cookies = CookieManager.getInstance().getCookie(url)
            extractMetadataAndDispatchDownload(
                webView = sourceWebView,
                url = url,
                userAgent = ua,
                contentDisposition = null,
                mimeType = guessMimeForFormat(classification.packageFormat),
                cookies = cookies,
                callbacks = callbacks
            )
            return
        }

        inspectAnchorAndRoute(
            webView = sourceWebView,
            targetUrl = url,
            initialClassification = classification,
            restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
            isPopupWindow = true,
            callbacks = callbacks
        )
    }

    private fun inspectAnchorAndRoute(
        webView: WebView?,
        targetUrl: String,
        initialClassification: UrlClassifier.ClassificationResult,
        restrictToTrustedStoreDomain: Boolean,
        isPopupWindow: Boolean = false,
        callbacks: Callbacks
    ) {
        if (webView == null) {
            routeAfterClassification(
                webView = null,
                targetUrl = targetUrl,
                classification = initialClassification,
                restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                isPopupWindow = isPopupWindow,
                callbacks = callbacks
            )
            return
        }

        val escapedUrl = JSONObject.quote(targetUrl)
        val script = """
            (function() {
                try {
                    var targetUrl = $escapedUrl;
                    var hasDownload = false;
                    var anchorText = '';
                    var rel = '';
                    var links = document.querySelectorAll('a[href]');
                    for (var i = 0; i < links.length; i++) {
                        if (links[i].href === targetUrl) {
                            hasDownload = links[i].hasAttribute('download');
                            anchorText = (links[i].innerText || links[i].getAttribute('aria-label') || '').trim();
                            rel = (links[i].getAttribute('rel') || '').trim();
                            break;
                        }
                    }
                    return JSON.stringify({ hasDownload: hasDownload, text: anchorText, rel: rel });
                } catch (e) {
                    return '{}';
                }
            })();
        """.trimIndent()

        webView.evaluateJavascript(script) { raw ->
            val hint = parseAnchorHint(raw)
            val refined = UrlClassifier.classify(url = targetUrl, anchorHint = hint)
            routeAfterClassification(
                webView = webView,
                targetUrl = targetUrl,
                classification = refined,
                anchorHint = hint,
                restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                isPopupWindow = isPopupWindow,
                callbacks = callbacks
            )
        }
    }

    private fun routeAfterClassification(
        webView: WebView?,
        targetUrl: String,
        classification: UrlClassifier.ClassificationResult,
        anchorHint: UrlClassifier.AnchorDownloadHint? = null,
        restrictToTrustedStoreDomain: Boolean,
        isPopupWindow: Boolean,
        callbacks: Callbacks
    ) {
        val ua = webView?.settings?.userAgentString.orEmpty()
        val cookies = CookieManager.getInstance().getCookie(targetUrl)

        when (classification.category) {
            UrlClassifier.Category.BLOCKED_INSECURE -> {
                callbacks.onBlockedInsecureUrl(targetUrl)
            }
            UrlClassifier.Category.DOWNLOAD -> {
                extractMetadataAndDispatchDownload(
                    webView = webView,
                    url = targetUrl,
                    userAgent = ua,
                    contentDisposition = null,
                    mimeType = guessMimeForFormat(classification.packageFormat),
                    cookies = cookies,
                    callbacks = callbacks
                )
            }
            UrlClassifier.Category.ADVERTISEMENT -> {
                callbacks.onAdvertisementRequested(targetUrl)
            }
            UrlClassifier.Category.NORMAL_NAVIGATION -> {
                val host = runCatching { URI(targetUrl).host }.getOrNull()
                val isTrusted = isTrustedStoreHost(host)

                if (classification.isPotentialDownloadOrCdn || (!isTrusted && isPopupWindow)) {
                    probeRemoteUrlAndRoute(
                        webView = webView,
                        originalUrl = targetUrl,
                        userAgent = ua,
                        cookies = cookies,
                        anchorHint = anchorHint,
                        restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                        callbacks = callbacks
                    )
                } else if (isTrusted || !restrictToTrustedStoreDomain) {
                    webView?.loadUrl(targetUrl)
                } else {
                    callbacks.onExternalNavigationRequested(targetUrl)
                }
            }
        }
    }

    private fun probeRemoteUrlAndRoute(
        webView: WebView?,
        originalUrl: String,
        userAgent: String,
        cookies: String?,
        anchorHint: UrlClassifier.AnchorDownloadHint?,
        restrictToTrustedStoreDomain: Boolean,
        callbacks: Callbacks
    ) {
        probeExecutor.execute {
            val probe = probeHeadWithRedirects(originalUrl, userAgent, cookies)
            val effectiveUrl = probe.finalUrl ?: originalUrl
            val finalClassification = UrlClassifier.classify(
                url = effectiveUrl,
                mimeType = probe.contentType,
                contentDisposition = probe.contentDisposition,
                anchorHint = anchorHint
            )

            mainHandler.post {
                when (finalClassification.category) {
                    UrlClassifier.Category.BLOCKED_INSECURE -> {
                        callbacks.onBlockedInsecureUrl(originalUrl)
                    }
                    UrlClassifier.Category.DOWNLOAD -> {
                        // Never mutate signed URLs: pass originalUrl (or exact redirect target if unchanged)
                        extractMetadataAndDispatchDownload(
                            webView = webView,
                            url = originalUrl,
                            userAgent = userAgent,
                            contentDisposition = probe.contentDisposition,
                            mimeType = probe.contentType ?: guessMimeForFormat(finalClassification.packageFormat),
                            cookies = cookies,
                            callbacks = callbacks
                        )
                    }
                    UrlClassifier.Category.ADVERTISEMENT -> {
                        callbacks.onAdvertisementRequested(originalUrl)
                    }
                    UrlClassifier.Category.NORMAL_NAVIGATION -> {
                        val host = runCatching { URI(effectiveUrl).host }.getOrNull()
                        val isTrusted = isTrustedStoreHost(host)
                        if (isTrusted || !restrictToTrustedStoreDomain) {
                            webView?.loadUrl(originalUrl)
                        } else {
                            callbacks.onExternalNavigationRequested(originalUrl)
                        }
                    }
                }
            }
        }
    }

    private data class ProbeSnapshot(
        val finalUrl: String?,
        val contentType: String?,
        val contentDisposition: String?
    )

    private fun probeHeadWithRedirects(
        urlString: String,
        userAgent: String,
        cookies: String?
    ): ProbeSnapshot {
        var currentUrl = urlString
        var redirects = 0
        while (redirects < 5) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    instanceFollowRedirects = false
                    connectTimeout = 5000
                    readTimeout = 5000
                    if (userAgent.isNotBlank()) setRequestProperty("User-Agent", userAgent)
                    if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    if (!location.isNullOrBlank()) {
                        val nextUrl = URL(URL(currentUrl), location).toString()
                        if (!isSafeHttpsUrl(nextUrl)) {
                            return ProbeSnapshot(nextUrl, null, null)
                        }
                        currentUrl = nextUrl
                        redirects++
                        continue
                    }
                }
                if (code == HttpURLConnection.HTTP_BAD_METHOD || code == HttpURLConnection.HTTP_FORBIDDEN) {
                    return ProbeSnapshot(currentUrl, null, null)
                }
                val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
                val disposition = conn.getHeaderField("Content-Disposition")
                return ProbeSnapshot(currentUrl, contentType, disposition)
            } catch (_: Exception) {
                return ProbeSnapshot(currentUrl, null, null)
            } finally {
                conn?.disconnect()
            }
        }
        return ProbeSnapshot(currentUrl, null, null)
    }

    private fun extractMetadataAndDispatchDownload(
        webView: WebView?,
        url: String,
        userAgent: String,
        contentDisposition: String?,
        mimeType: String?,
        cookies: String?,
        callbacks: Callbacks
    ) {
        if (webView == null) {
            callbacks.onDownloadRequested(
                DownloadRequestPayload(url, userAgent, contentDisposition, mimeType, cookies)
            )
            return
        }

        val escapedUrl = JSONObject.quote(url)
        val script = """
            (function() {
                try {
                    var targetUrl = $escapedUrl;
                    var title = '';
                    var icon = '';
                    var links = document.querySelectorAll('a[href]');
                    for (var i = 0; i < links.length; i++) {
                        if (links[i].href === targetUrl) {
                            var card = links[i].closest('[class*="card"], [class*="game"], [class*="app"], article, section, main, div');
                            if (card) {
                                var img = card.querySelector('img[src]');
                                if (img && img.src) icon = img.src;
                                var heading = card.querySelector('h1, h2, h3, [class*="title"], [class*="name"]');
                                if (heading && heading.innerText) title = heading.innerText.trim();
                            }
                            break;
                        }
                    }
                    if (!icon) {
                        var ogImg = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
                        if (ogImg && ogImg.content) icon = ogImg.content;
                    }
                    if (!icon) {
                        var gameImg = document.querySelector('img[alt*="icon" i], img[class*="icon" i], img[class*="logo" i], main img[src]');
                        if (gameImg && gameImg.src) icon = gameImg.src;
                    }
                    if (!icon) {
                        var fav = document.querySelector('link[rel*="icon"]');
                        if (fav && fav.href) icon = fav.href;
                    }
                    if (!title) {
                        var ogTitle = document.querySelector('meta[property="og:title"]');
                        if (ogTitle && ogTitle.content) title = ogTitle.content.trim();
                    }
                    if (!title) {
                        var h1 = document.querySelector('h1');
                        if (h1 && h1.innerText) title = h1.innerText.trim();
                    }
                    if (!title && document.title) title = document.title.trim();
                    return JSON.stringify({ title: title || '', icon: icon || '' });
                } catch (e) {
                    return '{}';
                }
            })();
        """.trimIndent()

        webView.evaluateJavascript(script) { rawResult ->
            var parsedName: String? = null
            var parsedIcon: String? = null
            runCatching {
                val unquoted = unquoteJsResult(rawResult)
                if (unquoted.startsWith("{")) {
                    val json = JSONObject(unquoted)
                    parsedName = json.optString("title").takeIf { it.isNotBlank() }
                    val candidateIcon = json.optString("icon").takeIf { it.isNotBlank() }
                    if (candidateIcon != null && isSafeHttpsUrl(candidateIcon)) {
                        parsedIcon = candidateIcon
                    }
                }
            }
            callbacks.onDownloadRequested(
                DownloadRequestPayload(
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                    cookies = cookies,
                    gameName = parsedName,
                    gameIconUrl = parsedIcon
                )
            )
        }
    }

    private fun parseAnchorHint(rawResult: String?): UrlClassifier.AnchorDownloadHint? {
        return runCatching {
            val unquoted = unquoteJsResult(rawResult)
            if (!unquoted.startsWith("{")) return@runCatching null
            val json = JSONObject(unquoted)
            UrlClassifier.AnchorDownloadHint(
                hasDownloadAttribute = json.optBoolean("hasDownload", false),
                anchorText = json.optString("text").takeIf { it.isNotBlank() },
                rel = json.optString("rel").takeIf { it.isNotBlank() }
            )
        }.getOrNull()
    }

    private fun unquoteJsResult(rawResult: String?): String {
        if (rawResult.isNullOrBlank()) return ""
        return if (rawResult.startsWith("\"")) {
            JSONObject("{\"v\":$rawResult}").getString("v")
        } else {
            rawResult
        }
    }

    private fun guessMimeForFormat(format: DownloadFormat?): String? {
        return when (format) {
            DownloadFormat.APK -> DownloadManagerHelper.APK_MIME_TYPE
            DownloadFormat.XAPK -> DownloadManagerHelper.XAPK_MIME_TYPE
            DownloadFormat.OBB -> "application/octet-stream"
            else -> null
        }
    }

    fun isTrustedStoreHost(host: String?): Boolean {
        return UrlClassifier.isTrustedStoreHost(host)
    }

    fun isSafeHttpsUrl(url: String?): Boolean {
        return UrlClassifier.isSafeHttpsUrl(url)
    }

    fun isDesignatedAdUrl(url: String?): Boolean {
        return UrlClassifier.isDesignatedAdUrl(url)
    }
}
