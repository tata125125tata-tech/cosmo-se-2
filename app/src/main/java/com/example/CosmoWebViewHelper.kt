package com.example

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

object CosmoWebViewHelper {

    const val ITCH_STORE_URL = UrlClassifier.ITCH_STORE_URL
    const val COSMO_STORE_URL = UrlClassifier.COSMO_STORE_URL
    const val STORE_URL = UrlClassifier.STORE_URL
    const val TRUSTED_STORE_HOST = UrlClassifier.TRUSTED_STORE_HOST

    private val probeExecutor by lazy { Executors.newCachedThreadPool() }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    data class DownloadRequestPayload(
        val url: String,
        val userAgent: String,
        val contentDisposition: String?,
        val mimeType: String?,
        val cookies: String?,
        val gameName: String? = null,
        val gameIconUrl: String? = null,
        val referer: String? = null,
        val fromDownloadListener: Boolean = false
    )

    enum class RouteAction {
        BLOCK_INSECURE,
        NATIVE_DOWNLOAD,
        PROBE_HEADERS,
        FULL_PAGE_BROWSER,
        FLOATING_AD_BROWSER,
        IN_WEBVIEW,
        EXTERNAL_PROMPT
    }

    fun decideRoute(
        classification: UrlClassifier.ClassificationResult,
        targetUrl: String,
        restrictToTrustedStoreDomain: Boolean,
        isPopupWindow: Boolean = false,
        afterHeaderProbe: Boolean = false,
        fallbackAsHostingPage: Boolean = false
    ): RouteAction {
        return when (classification.category) {
            UrlClassifier.Category.BLOCKED_INSECURE -> RouteAction.BLOCK_INSECURE
            UrlClassifier.Category.DIRECT_DOWNLOAD -> RouteAction.NATIVE_DOWNLOAD
            UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE -> {
                if (!afterHeaderProbe && classification.shouldProbeHeaders) {
                    RouteAction.PROBE_HEADERS
                } else if (restrictToTrustedStoreDomain) {
                    RouteAction.FULL_PAGE_BROWSER
                } else {
                    RouteAction.IN_WEBVIEW
                }
            }
            UrlClassifier.Category.ADVERTISEMENT -> RouteAction.FLOATING_AD_BROWSER
            UrlClassifier.Category.NORMAL_NAVIGATION -> {
                if (afterHeaderProbe && fallbackAsHostingPage) {
                    return if (restrictToTrustedStoreDomain) {
                        RouteAction.FULL_PAGE_BROWSER
                    } else {
                        RouteAction.IN_WEBVIEW
                    }
                }
                val host = runCatching { URI(targetUrl).host }.getOrNull()
                val isTrusted = isTrustedStoreHost(host)
                if (!afterHeaderProbe && !isTrusted && isPopupWindow) {
                    RouteAction.PROBE_HEADERS
                } else if (isTrusted || !restrictToTrustedStoreDomain) {
                    RouteAction.IN_WEBVIEW
                } else if (isPopupWindow) {
                    RouteAction.FLOATING_AD_BROWSER
                } else {
                    RouteAction.FULL_PAGE_BROWSER
                }
            }
        }
    }

    interface Callbacks {
        fun onProgressChanged(progress: Int)
        fun onPageTitleOrUrlChanged(title: String?, url: String?)
        fun onPageLoadStarted(url: String?)
        fun onPageLoadFinished(url: String?)
        fun onNetworkError(errorMessage: String?)
        fun onExternalNavigationRequested(url: String)
        fun onDownloadHostingPageRequested(url: String)
        fun onAdvertisementRequested(url: String)
        fun onBlockedInsecureUrl(url: String)
        fun onDownloadRequested(payload: DownloadRequestPayload)
    }

    private const val DEBUG_TAG = "CosmoWebViewDebug"
    private const val DEBUG_LOGGING = true

    fun shouldAllowSubframeInWebView(isForMainFrame: Boolean): Boolean = !isForMainFrame

    private fun debugLog(message: String) {
        if (DEBUG_LOGGING) {
            runCatching { Log.d(DEBUG_TAG, message) }
        }
    }

    private fun debugWarn(message: String) {
        if (DEBUG_LOGGING) {
            runCatching { Log.w(DEBUG_TAG, message) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebView(
        webView: WebView,
        restrictToTrustedStoreDomain: Boolean,
        callbacks: Callbacks
    ) {
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            loadsImagesAutomatically = true
            blockNetworkImage = false
            blockNetworkLoads = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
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

        debugLog(
            "[CONFIG] storeMode=$restrictToTrustedStoreDomain, " +
                "mixedContent=COMPATIBILITY_MODE, thirdPartyCookies=${cookieManager.acceptThirdPartyCookies(webView)}, " +
                "ua=${webView.settings.userAgentString}"
        )

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                callbacks.onProgressChanged(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                callbacks.onPageTitleOrUrlChanged(title, view?.url)
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null) {
                    val level = consoleMessage.messageLevel()
                    val formatted = "[CONSOLE][$level] ${consoleMessage.message()} " +
                        "(${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                    if (level == ConsoleMessage.MessageLevel.ERROR || level == ConsoleMessage.MessageLevel.WARNING) {
                        debugWarn(formatted)
                    } else {
                        debugLog(formatted)
                    }
                }
                return super.onConsoleMessage(consoleMessage)
            }

            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                val context = view?.context ?: run {
                    result?.cancel()
                    return true
                }
                var resolved = false
                val shown = runCatching {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.app_name)
                        .setMessage(message.orEmpty())
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            if (!resolved) {
                                resolved = true
                                result?.confirm()
                            }
                        }
                        .setOnCancelListener {
                            if (!resolved) {
                                resolved = true
                                result?.cancel()
                            }
                        }
                        .setOnDismissListener {
                            if (!resolved) {
                                resolved = true
                                result?.confirm()
                            }
                        }
                        .show()
                }.isSuccess
                if (!shown && !resolved) {
                    resolved = true
                    result?.cancel()
                }
                return true
            }

            override fun onJsConfirm(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                val context = view?.context ?: run {
                    result?.cancel()
                    return true
                }
                var resolved = false
                val shown = runCatching {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.app_name)
                        .setMessage(message.orEmpty())
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            if (!resolved) {
                                resolved = true
                                result?.confirm()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ ->
                            if (!resolved) {
                                resolved = true
                                result?.cancel()
                            }
                        }
                        .setOnCancelListener {
                            if (!resolved) {
                                resolved = true
                                result?.cancel()
                            }
                        }
                        .setOnDismissListener {
                            if (!resolved) {
                                resolved = true
                                result?.cancel()
                            }
                        }
                        .show()
                }.isSuccess
                if (!shown && !resolved) {
                    resolved = true
                    result?.cancel()
                }
                return true
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?
            ): Boolean {
                val context = view?.context ?: run {
                    result?.cancel()
                    return true
                }
                val input = EditText(context).apply {
                    setText(defaultValue.orEmpty())
                }
                var resolved = false
                val shown = runCatching {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.app_name)
                        .setMessage(message.orEmpty())
                        .setView(input)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            if (!resolved) {
                                resolved = true
                                result?.confirm(input.text?.toString().orEmpty())
                            }
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ ->
                            if (!resolved) {
                                resolved = true
                                result?.cancel()
                            }
                        }
                        .setOnCancelListener {
                            if (!resolved) {
                                resolved = true
                                result?.cancel()
                            }
                        }
                        .setOnDismissListener {
                            if (!resolved) {
                                resolved = true
                                result?.cancel()
                            }
                        }
                        .show()
                }.isSuccess
                if (!shown && !resolved) {
                    resolved = true
                    result?.cancel()
                }
                return true
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                debugLog("[POPUP] onCreateWindow isDialog=$isDialog, isUserGesture=$isUserGesture")
                if (!isUserGesture) {
                    debugLog("[POPUP] Ignored unsolicited script popup without user gesture")
                    return false
                }
                val context = view?.context ?: return false
                val tempWebView = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(tempWebView, true)

                var dispatched = false
                val cleanupRunnable = Runnable {
                    if (!dispatched) {
                        dispatched = true
                        debugLog("[POPUP] Cleanup idle popup WebView")
                        runCatching {
                            tempWebView.stopLoading()
                            tempWebView.destroy()
                        }
                    }
                }
                view.postDelayed(cleanupRunnable, 4000L)

                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        innerView: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val url = request?.url?.toString().orEmpty()
                        debugLog("[POPUP] shouldOverrideUrlLoading url=$url")
                        if (isIntermediatePopupUrl(url)) {
                            return false
                        }
                        if (!dispatched && url.isNotBlank()) {
                            dispatched = true
                            view.removeCallbacks(cleanupRunnable)
                            handlePopupUrl(view, url, restrictToTrustedStoreDomain, callbacks)
                        }
                        view.post { runCatching { tempWebView.destroy() } }
                        return true
                    }

                    override fun onPageStarted(innerView: WebView?, url: String?, favicon: Bitmap?) {
                        debugLog("[POPUP] onPageStarted url=$url")
                        if (isIntermediatePopupUrl(url)) {
                            return
                        }
                        if (!dispatched && !url.isNullOrBlank()) {
                            dispatched = true
                            view.removeCallbacks(cleanupRunnable)
                            handlePopupUrl(view, url, restrictToTrustedStoreDomain, callbacks)
                        }
                        tempWebView.stopLoading()
                        view.post { runCatching { tempWebView.destroy() } }
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: run {
                    view.removeCallbacks(cleanupRunnable)
                    tempWebView.destroy()
                    return false
                }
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

                // Critical: Never intercept iframe/sub-frame loads (about:blank, data:, https:// ad frames)
                if (shouldAllowSubframeInWebView(request.isForMainFrame)) {
                    debugLog("[IFRAME] Allow subframe navigation: $targetUrl")
                    return false
                }

                val classification = UrlClassifier.classify(targetUrl)
                debugLog(
                    "[NAV] url=$targetUrl category=${classification.category} " +
                        "gesture=${request.hasGesture()} redirect=${request.isRedirect}"
                )

                if (classification.category == UrlClassifier.Category.BLOCKED_INSECURE) {
                    debugWarn("[NAV] Blocked insecure main-frame URL: $targetUrl")
                    callbacks.onBlockedInsecureUrl(targetUrl)
                    return true
                }

                // Priority 1: Direct APK / XAPK / OBB download
                if (classification.category == UrlClassifier.Category.DIRECT_DOWNLOAD) {
                    val ua = view?.settings?.userAgentString.orEmpty()
                    val cookies = CookieManager.getInstance().getCookie(targetUrl)
                    extractMetadataAndDispatchDownload(
                        webView = view,
                        url = targetUrl,
                        userAgent = ua,
                        contentDisposition = null,
                        mimeType = null,
                        cookies = cookies,
                        callbacks = callbacks
                    )
                    return true
                }

                val isTrusted = isTrustedStoreHost(targetUri.host)

                // Priority 2: Designated game download hosting page
                if (classification.category == UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE) {
                    if (!restrictToTrustedStoreDomain && !classification.shouldProbeHeaders) {
                        // Already inside the full-page browser: continue navigating normally
                        return false
                    }
                    inspectAnchorAndRoute(
                        webView = view,
                        targetUrl = targetUrl,
                        initialClassification = classification,
                        restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                        isPopupWindow = false,
                        callbacks = callbacks
                    )
                    return true
                }

                // Priority 3: Designated advertisement URL
                if (classification.category == UrlClassifier.Category.ADVERTISEMENT) {
                    inspectAnchorAndRoute(
                        webView = view,
                        targetUrl = targetUrl,
                        initialClassification = classification,
                        restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                        isPopupWindow = false,
                        callbacks = callbacks
                    )
                    return true
                }

                // Priority 4: Normal navigation
                if (restrictToTrustedStoreDomain && !isTrusted) {
                    inspectAnchorAndRoute(
                        webView = view,
                        targetUrl = targetUrl,
                        initialClassification = classification,
                        restrictToTrustedStoreDomain = true,
                        isPopupWindow = false,
                        callbacks = callbacks
                    )
                    return true
                }

                return false
            }

            override fun onLoadResource(view: WebView?, url: String?) {
                if (!url.isNullOrBlank()) {
                    val lower = url.lowercase(Locale.US)
                    if (lower.endsWith(".js") ||
                        lower.contains(".js?") ||
                        lower.contains("ad") ||
                        lower.contains("banner") ||
                        lower.contains("frame")
                    ) {
                        debugLog("[RESOURCE] $url")
                    }
                }
                super.onLoadResource(view, url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                mainFrameFailed = false
                debugLog("[PAGE_START] $url")
                callbacks.onPageLoadStarted(url)
                callbacks.onPageTitleOrUrlChanged(view?.title, url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                CookieManager.getInstance().flush()
                installPassiveClickContextTracker(view)
                debugLog("[PAGE_FINISH] $url mainFrameFailed=$mainFrameFailed")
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
                val isMain = request?.isForMainFrame == true
                val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    error?.description?.toString()
                } else null
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    error?.errorCode
                } else null
                debugWarn("[WEB_ERROR] mainFrame=$isMain code=$code desc=$desc url=${request?.url}")
                if (isMain) {
                    mainFrameFailed = true
                    callbacks.onNetworkError(desc)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                val isMain = request?.isForMainFrame == true
                val status = errorResponse?.statusCode ?: 0
                debugWarn("[HTTP_ERROR] mainFrame=$isMain status=$status url=${request?.url}")
                if (isMain && status >= 500) {
                    mainFrameFailed = true
                    callbacks.onNetworkError("Server error ($status)")
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                debugWarn("[SSL_ERROR] primaryError=${error?.primaryError} url=${error?.url}")
                handler?.cancel()
            }
        }

        webView.setDownloadListener(
            DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                if (url.isNullOrBlank()) return@DownloadListener
                if (!UrlClassifier.isSafeHttpsUrl(url)) {
                    callbacks.onBlockedInsecureUrl(url)
                    return@DownloadListener
                }
                val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
                val isAttachment = contentDisposition?.lowercase(Locale.US)?.contains("attachment") == true
                if (!isAttachment && UrlClassifier.isHtmlMime(normalizedMime)) {
                    callbacks.onDownloadHostingPageRequested(url)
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
                    callbacks = callbacks,
                    referer = webView.url,
                    fromDownloadListener = true
                )
            }
        )
    }

    private fun installPassiveClickContextTracker(webView: WebView?) {
        webView?.evaluateJavascript(
            """
            (function() {
                if (window.__cosmoTrackerInstalled) return;
                window.__cosmoTrackerInstalled = true;
                document.addEventListener('click', function(ev) {
                    try {
                        var el = ev.target && ev.target.closest ? ev.target.closest('a, button, [role="button"]') : null;
                        if (!el) return;
                        var inAd = !!(el.closest && el.closest(
                            'ins, iframe, [id^="ad-"], [id^="ad_"], [id$="-ad"], [id$="_ad"], [id="ad"], [id="ads"], ' +
                            '[class*="ad-banner" i], [class*="ad_banner" i], [class*="ad-slot" i], [class*="ad_slot" i], ' +
                            '[class*="ad-container" i], [class*="ad_container" i], [class*="adsbox" i], [class*="sponsor" i], ' +
                            '[data-ad], [data-ad-slot], [data-zone]'
                        ));
                        window.__cosmoLastClick = {
                            ts: Date.now(),
                            href: el.href || '',
                            hasDownload: el.hasAttribute('download') || el.hasAttribute('data-download'),
                            text: (el.innerText || el.textContent || el.getAttribute('aria-label') || el.getAttribute('title') || '').trim().slice(0, 120),
                            css: ((typeof el.className === 'string' ? el.className : '') + ' ' + (el.id || '')).trim().slice(0, 120),
                            rel: (el.getAttribute('rel') || '').trim(),
                            inAdContainer: inAd
                        };
                    } catch (e) {}
                }, true);
            })();
            """.trimIndent(),
            null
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

        if (classification.category == UrlClassifier.Category.DIRECT_DOWNLOAD) {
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
        isPopupWindow: Boolean,
        callbacks: Callbacks
    ) {
        if (webView == null) {
            routeAfterClassification(
                webView = null,
                targetUrl = targetUrl,
                classification = initialClassification,
                anchorHint = null,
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
                    var cssHint = '';
                    var rel = '';
                    var inAdContainer = false;
                    var adSelector = 'ins, iframe, [id^="ad-"], [id^="ad_"], [id$="-ad"], [id$="_ad"], [id="ad"], [id="ads"], [class*="ad-banner" i], [class*="ad_banner" i], [class*="ad-slot" i], [class*="ad_slot" i], [class*="ad-container" i], [class*="ad_container" i], [class*="adsbox" i], [class*="sponsor" i], [data-ad], [data-ad-slot], [data-zone]';
                    var links = document.querySelectorAll('a[href]');
                    for (var i = 0; i < links.length; i++) {
                        if (links[i].href === targetUrl) {
                            hasDownload = links[i].hasAttribute('download') || links[i].hasAttribute('data-download');
                            anchorText = (links[i].innerText || links[i].textContent || links[i].getAttribute('aria-label') || '').trim();
                            cssHint = ((typeof links[i].className === 'string' ? links[i].className : '') + ' ' + (links[i].id || '')).trim();
                            rel = (links[i].getAttribute('rel') || '').trim();
                            inAdContainer = !!(links[i].closest && links[i].closest(adSelector));
                            break;
                        }
                    }
                    if (!anchorText && !hasDownload && window.__cosmoLastClick && (Date.now() - window.__cosmoLastClick.ts) < 2500) {
                        hasDownload = !!window.__cosmoLastClick.hasDownload;
                        anchorText = window.__cosmoLastClick.text || '';
                        cssHint = window.__cosmoLastClick.css || '';
                        rel = window.__cosmoLastClick.rel || '';
                        inAdContainer = inAdContainer || !!window.__cosmoLastClick.inAdContainer;
                    }
                    return JSON.stringify({ hasDownload: hasDownload, text: anchorText, css: cssHint, rel: rel, inAdContainer: inAdContainer });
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
        anchorHint: UrlClassifier.AnchorDownloadHint?,
        restrictToTrustedStoreDomain: Boolean,
        isPopupWindow: Boolean,
        callbacks: Callbacks
    ) {
        val ua = webView?.settings?.userAgentString.orEmpty()
        val cookies = CookieManager.getInstance().getCookie(targetUrl)
        val fallbackAsHosting = classification.category == UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE

        when (
            decideRoute(
                classification = classification,
                targetUrl = targetUrl,
                restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                isPopupWindow = isPopupWindow
            )
        ) {
            RouteAction.BLOCK_INSECURE -> callbacks.onBlockedInsecureUrl(targetUrl)
            RouteAction.NATIVE_DOWNLOAD -> {
                extractMetadataAndDispatchDownload(
                    webView = webView,
                    url = targetUrl,
                    userAgent = ua,
                    contentDisposition = null,
                    mimeType = null,
                    cookies = cookies,
                    callbacks = callbacks
                )
            }
            RouteAction.PROBE_HEADERS -> {
                probeRemoteUrlAndRoute(
                    webView = webView,
                    originalUrl = targetUrl,
                    userAgent = ua,
                    cookies = cookies,
                    anchorHint = anchorHint,
                    restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                    isPopupWindow = isPopupWindow,
                    fallbackAsHostingPage = fallbackAsHosting,
                    callbacks = callbacks
                )
            }
            RouteAction.FULL_PAGE_BROWSER -> callbacks.onDownloadHostingPageRequested(targetUrl)
            RouteAction.FLOATING_AD_BROWSER -> callbacks.onAdvertisementRequested(targetUrl)
            RouteAction.IN_WEBVIEW -> webView?.loadUrl(targetUrl)
            RouteAction.EXTERNAL_PROMPT -> callbacks.onExternalNavigationRequested(targetUrl)
        }
    }

    private fun probeRemoteUrlAndRoute(
        webView: WebView?,
        originalUrl: String,
        userAgent: String,
        cookies: String?,
        anchorHint: UrlClassifier.AnchorDownloadHint?,
        restrictToTrustedStoreDomain: Boolean,
        isPopupWindow: Boolean,
        fallbackAsHostingPage: Boolean,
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
            val action = decideRoute(
                classification = finalClassification,
                targetUrl = effectiveUrl,
                restrictToTrustedStoreDomain = restrictToTrustedStoreDomain,
                isPopupWindow = isPopupWindow,
                afterHeaderProbe = true,
                fallbackAsHostingPage = fallbackAsHostingPage
            )

            mainHandler.post {
                when (action) {
                    RouteAction.BLOCK_INSECURE -> callbacks.onBlockedInsecureUrl(originalUrl)
                    RouteAction.NATIVE_DOWNLOAD -> {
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
                    RouteAction.PROBE_HEADERS,
                    RouteAction.FULL_PAGE_BROWSER -> callbacks.onDownloadHostingPageRequested(originalUrl)
                    RouteAction.FLOATING_AD_BROWSER -> callbacks.onAdvertisementRequested(originalUrl)
                    RouteAction.IN_WEBVIEW -> webView?.loadUrl(originalUrl)
                    RouteAction.EXTERNAL_PROMPT -> callbacks.onExternalNavigationRequested(originalUrl)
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
        callbacks: Callbacks,
        referer: String? = webView?.url,
        fromDownloadListener: Boolean = false
    ) {
        if (webView == null) {
            callbacks.onDownloadRequested(
                DownloadRequestPayload(
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                    cookies = cookies,
                    referer = referer,
                    fromDownloadListener = fromDownloadListener
                )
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
                    gameIconUrl = parsedIcon,
                    referer = referer,
                    fromDownloadListener = fromDownloadListener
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
                cssHint = json.optString("css").takeIf { it.isNotBlank() },
                rel = json.optString("rel").takeIf { it.isNotBlank() },
                inAdContainer = json.optBoolean("inAdContainer", false)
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

    private fun isIntermediatePopupUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        val lower = url.trim().lowercase(Locale.US)
        return lower == "about:blank" ||
            lower.startsWith("about:") ||
            lower.startsWith("javascript:")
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
