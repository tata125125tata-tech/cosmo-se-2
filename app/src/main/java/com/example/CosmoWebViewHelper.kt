package com.example

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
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
import java.util.Locale

object CosmoWebViewHelper {

    const val STORE_URL = "https://cosmo-game.pages.dev/"
    const val TRUSTED_STORE_HOST = "cosmo-game.pages.dev"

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
        "exoclick"
    )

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
                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        innerView: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val url = request?.url?.toString().orEmpty()
                        handlePopupUrl(view, url, callbacks)
                        tempWebView.destroy()
                        return true
                    }

                    override fun onPageStarted(innerView: WebView?, url: String?, favicon: Bitmap?) {
                        if (!url.isNullOrBlank()) {
                            handlePopupUrl(view, url, callbacks)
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
                val scheme = targetUri.scheme?.lowercase(Locale.US).orEmpty()

                if (scheme != "https") {
                    callbacks.onBlockedInsecureUrl(targetUrl)
                    return true
                }

                // Never intercept direct APK/XAPK/OBB downloads as ads
                if (isDirectPackagePath(targetUri)) {
                    val ua = view?.settings?.userAgentString.orEmpty()
                    val cookies = CookieManager.getInstance().getCookie(targetUrl)
                    val guessedMime = if (targetUri.path?.lowercase(Locale.US)?.endsWith(".xapk") == true) {
                        DownloadManagerHelper.XAPK_MIME_TYPE
                    } else {
                        DownloadManagerHelper.APK_MIME_TYPE
                    }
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

                // Designated advertisement link: open in native floating ad browser
                if (request.isForMainFrame && isDesignatedAdUrl(targetUrl)) {
                    callbacks.onAdvertisementRequested(targetUrl)
                    return true
                }

                if (restrictToTrustedStoreDomain && !isTrustedStoreHost(targetUri.host)) {
                    if (request.isForMainFrame) {
                        callbacks.onExternalNavigationRequested(targetUrl)
                        return true
                    }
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

    private fun handlePopupUrl(sourceWebView: WebView, url: String, callbacks: Callbacks) {
        if (!isSafeHttpsUrl(url)) {
            callbacks.onBlockedInsecureUrl(url)
            return
        }
        val uri = Uri.parse(url)
        if (isDirectPackagePath(uri)) {
            val ua = sourceWebView.settings.userAgentString.orEmpty()
            val cookies = CookieManager.getInstance().getCookie(url)
            extractMetadataAndDispatchDownload(
                webView = sourceWebView,
                url = url,
                userAgent = ua,
                contentDisposition = null,
                mimeType = null,
                cookies = cookies,
                callbacks = callbacks
            )
            return
        }
        if (isTrustedStoreHost(uri.host)) {
            sourceWebView.loadUrl(url)
        } else {
            callbacks.onAdvertisementRequested(url)
        }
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
                val unquoted = if (rawResult != null && rawResult.startsWith("\"")) {
                    JSONObject("{\"v\":$rawResult}").getString("v")
                } else {
                    rawResult.orEmpty()
                }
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

    fun isTrustedStoreHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val lower = host.lowercase(Locale.US)
        return lower == TRUSTED_STORE_HOST || lower.endsWith(".$TRUSTED_STORE_HOST")
    }

    fun isSafeHttpsUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme?.lowercase(Locale.US) == "https" && !uri.host.isNullOrBlank()
    }

    fun isDesignatedAdUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        val path = uri.path?.lowercase(Locale.US).orEmpty()
        if (path.endsWith(".apk") || path.endsWith(".xapk") || path.endsWith(".obb")) return false

        val host = uri.host?.lowercase(Locale.US).orEmpty()
        if (AD_HOST_KEYWORDS.any { host.contains(it) }) {
            return true
        }
        if (path.contains("/ads/") || path.contains("/ad/") || path.contains("/sponsor/")) {
            return true
        }
        val query = uri.query?.lowercase(Locale.US).orEmpty()
        return query.contains("utm_source=cosmo_ad") ||
            query.contains("ad_url=") ||
            query.contains("cosmo_ad=1")
    }

    private fun isDirectPackagePath(uri: Uri): Boolean {
        val path = uri.path?.lowercase(Locale.US).orEmpty()
        return path.endsWith(".apk") || path.endsWith(".xapk") || path.endsWith(".obb")
    }
}
