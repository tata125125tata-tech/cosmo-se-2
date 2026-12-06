package com.example.ad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.util.AttributeSet
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.BuildConfig
import com.example.UrlClassifier
import java.net.URI
import java.util.Locale

object AdLogger {
    private const val TAG = "CosmoAdDebug"

    @Volatile
    var testListener: ((level: String, message: String) -> Unit)? = null

    fun d(message: String) {
        testListener?.invoke("D", message)
        runCatching { Log.d(TAG, message) }
    }

    fun w(message: String) {
        testListener?.invoke("W", message)
        runCatching { Log.w(TAG, message) }
    }

    fun e(message: String) {
        testListener?.invoke("E", message)
        runCatching { Log.e(TAG, message) }
    }
}

/**
 * Isolated WebView dedicated solely to rendering the native popunder advertisement script
 * and hosting legitimate ad landing pages/redirects.
 * Strictly separated from the Store WebView and blocks all automatic file downloads.
 */
class AdWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    interface AdWebViewListener {
        fun onProgressChanged(progress: Int)
        fun onPageStarted(url: String?, isPopupWindow: Boolean)
        fun onPageFinished(url: String?, isPopupWindow: Boolean)
        fun onCreatePopupWindow(popupWebView: WebView)
        fun onClosePopupWindow(popupWebView: WebView)
        fun onLoadError(message: String?, isPopupWindow: Boolean)
    }

    private var listener: AdWebViewListener? = null
    private var mainFrameFailed: Boolean = false
    private var isReleased: Boolean = false
    private var hasLoadedScriptOnce: Boolean = false

    init {
        if (BuildConfig.DEBUG) {
            runCatching { setWebContentsDebuggingEnabled(true) }
        }
        configureWebViewInstance(targetWebView = this, isPopupWindow = false)
    }

    fun setAdWebViewListener(adListener: AdWebViewListener?) {
        this.listener = adListener
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebViewInstance(
        targetWebView: WebView,
        isPopupWindow: Boolean
    ) {
        runCatching {
            targetWebView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(targetWebView, true)

        targetWebView.settings.apply {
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

        AdLogger.d(
            "[CONFIG] popup=$isPopupWindow js=${targetWebView.settings.javaScriptEnabled} " +
                "dom=${targetWebView.settings.domStorageEnabled} " +
                "thirdPartyCookies=${cookieManager.acceptThirdPartyCookies(targetWebView)} " +
                "multiWindow=${targetWebView.settings.supportMultipleWindows()}"
        )

        // Never automatically download any file triggered by advertisements.
        targetWebView.setDownloadListener(
            DownloadListener { url, _, contentDisposition, mimeType, _ ->
                AdLogger.w(
                    "[DOWNLOAD_BLOCKED] popup=$isPopupWindow url=$url " +
                        "mime=$mimeType disp=$contentDisposition"
                )
            }
        )

        targetWebView.webChromeClient = createChromeClient(isPopupWindow = isPopupWindow)
        targetWebView.webViewClient = createAdWebViewClient(isPopupWindow = isPopupWindow)
    }

    private fun createChromeClient(isPopupWindow: Boolean): WebChromeClient {
        return object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!isReleased) {
                    listener?.onProgressChanged(newProgress)
                }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null) {
                    val level = consoleMessage.messageLevel()
                    val formatted = "[CONSOLE][popup=$isPopupWindow][$level] ${consoleMessage.message()} " +
                        "(${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                    when (level) {
                        ConsoleMessage.MessageLevel.ERROR -> AdLogger.e(formatted)
                        ConsoleMessage.MessageLevel.WARNING -> AdLogger.w(formatted)
                        else -> AdLogger.d(formatted)
                    }
                }
                return super.onConsoleMessage(consoleMessage)
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                AdLogger.d(
                    "[POPUP_CREATE] fromPopup=$isPopupWindow isDialog=$isDialog " +
                        "isUserGesture=$isUserGesture"
                )
                if (isReleased || view == null || resultMsg == null) {
                    return false
                }
                val transport = resultMsg.obj as? WebViewTransport ?: return false

                // Create a real, hardware-accelerated child WebView and attach it live
                // so window.open(), target="_blank", document.write(), and redirects render visibly.
                val popupWebView = WebView(view.context)
                configureWebViewInstance(targetWebView = popupWebView, isPopupWindow = true)
                listener?.onCreatePopupWindow(popupWebView)

                transport.webView = popupWebView
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                AdLogger.d("[POPUP_CLOSE] popup=$isPopupWindow")
                if (window != null && window !== this@AdWebView) {
                    listener?.onClosePopupWindow(window)
                }
            }
        }
    }

    private fun createAdWebViewClient(isPopupWindow: Boolean): WebViewClient {
        return object : WebViewClient() {
            private var popupMainFrameFailed = false

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString().orEmpty()
                val isMainFrame = request?.isForMainFrame != false
                val isRedirect = request?.isRedirect == true

                if (!isMainFrame) {
                    AdLogger.d("[SUBFRAME_NAV] popup=$isPopupWindow url=$url")
                    // Allow legitimate ad iframes and subresources to load natively
                    return false
                }

                if (isRedirect) {
                    AdLogger.d(
                        "[REDIRECT] popup=$isPopupWindow destination=$url " +
                            "gesture=${request?.hasGesture()}"
                    )
                } else {
                    AdLogger.d(
                        "[NAV] popup=$isPopupWindow url=$url " +
                            "gesture=${request?.hasGesture()}"
                    )
                }

                if (url.startsWith("http://", ignoreCase = true)) {
                    AdLogger.w("[HTTP_CLEARTEXT_REDIRECT_ATTEMPT] popup=$isPopupWindow url=$url")
                }

                if (!isPermittedAdNavigationUrl(url)) {
                    AdLogger.w("[NAV_BLOCKED] popup=$isPopupWindow url=$url")
                    return true
                }

                // Return false so Android WebView loads and renders the HTML page/redirect natively
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (isReleased) return
                if (isPopupWindow) {
                    popupMainFrameFailed = false
                } else {
                    mainFrameFailed = false
                }
                AdLogger.d("[PAGE_START] popup=$isPopupWindow url=$url")
                listener?.onPageStarted(url, isPopupWindow)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (isReleased) return
                CookieManager.getInstance().flush()
                val failed = if (isPopupWindow) popupMainFrameFailed else mainFrameFailed
                AdLogger.d("[PAGE_FINISH] popup=$isPopupWindow failed=$failed url=$url")
                if (!failed) {
                    listener?.onPageFinished(url, isPopupWindow)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (isReleased) return
                val isMain = request?.isForMainFrame == true
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error?.errorCode else null
                val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    error?.description?.toString()
                } else null
                AdLogger.w(
                    "[WEB_ERROR] popup=$isPopupWindow mainFrame=$isMain " +
                        "code=$code desc=$desc url=${request?.url}"
                )

                // Ignore transient aborted navigations caused by JS/meta redirects (ERR_ABORTED / ERROR_UNKNOWN)
                val isAbortedRedirect = code == ERROR_UNKNOWN ||
                    desc?.contains("ERR_ABORTED", ignoreCase = true) == true
                if (isMain && !isAbortedRedirect) {
                    if (isPopupWindow) {
                        popupMainFrameFailed = true
                    } else {
                        mainFrameFailed = true
                    }
                    listener?.onLoadError(desc, isPopupWindow)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (isReleased) return
                val isMain = request?.isForMainFrame == true
                val status = errorResponse?.statusCode ?: 0
                AdLogger.w(
                    "[HTTP_ERROR] popup=$isPopupWindow mainFrame=$isMain " +
                        "status=$status url=${request?.url}"
                )
                if (isMain && status >= 500) {
                    if (isPopupWindow) {
                        popupMainFrameFailed = true
                    } else {
                        mainFrameFailed = true
                    }
                    listener?.onLoadError("HTTP $status", isPopupWindow)
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                AdLogger.e(
                    "[SSL_ERROR] popup=$isPopupWindow primaryError=${error?.primaryError} " +
                        "url=${error?.url}"
                )
                handler?.cancel()
                if (!isReleased) {
                    if (isPopupWindow) {
                        popupMainFrameFailed = true
                    } else {
                        mainFrameFailed = true
                    }
                    listener?.onLoadError("SSL certificate error", isPopupWindow)
                }
            }
        }
    }

    fun loadAdScript(forceReload: Boolean = false) {
        if (isReleased) return
        if (hasLoadedScriptOnce && !forceReload) {
            AdLogger.d("[SCRIPT_LOAD] Skipped duplicate loadAdScript()")
            return
        }
        hasLoadedScriptOnce = true
        mainFrameFailed = false
        AdLogger.d("[SCRIPT_LOAD] Loading script src=$AD_SCRIPT_SRC baseUrl=$AD_PUBLISHER_BASE_URL")
        loadDataWithBaseURL(
            AD_PUBLISHER_BASE_URL,
            buildAdHtml(),
            "text/html",
            "UTF-8",
            AD_PUBLISHER_BASE_URL
        )
    }

    fun releaseSafely() {
        if (isReleased) return
        isReleased = true
        listener = null
        runCatching {
            stopLoading()
            setDownloadListener(null)
            webChromeClient = null
            loadUrl("about:blank")
            clearHistory()
            destroy()
        }
    }

    companion object {
        const val AD_SCRIPT_SRC = "https://sufae.com/1/e2cde26559829a434a38854fe801ce79"
        const val AD_SCRIPT_TAG =
            "<script data-cfasync=\"false\" src=\"$AD_SCRIPT_SRC\"></script>"
        const val AD_PUBLISHER_BASE_URL = "https://cosmo-game.pages.dev/"

        fun buildAdHtml(): String {
            return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                    <meta charset="utf-8" />
                    <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                    <style>
                        html, body {
                            margin: 0;
                            padding: 0;
                            width: 100%;
                            height: 100%;
                            min-height: 100vh;
                            background: #FFFFFF;
                            overflow: auto;
                        }
                        #ad-root {
                            width: 100%;
                            min-height: 100vh;
                        }
                    </style>
                </head>
                <body>
                    <div id="ad-root"></div>
                    $AD_SCRIPT_TAG
                    <script>
                        (function() {
                            try {
                                var tag = document.querySelector('script[src*="sufae.com"]');
                                if (tag) {
                                    tag.addEventListener('load', function() {
                                        console.log('[AdScript] Script tag loaded: ' + tag.src);
                                    });
                                    tag.addEventListener('error', function() {
                                        console.error('[AdScript] Script tag failed to load: ' + tag.src);
                                    });
                                }
                                if (typeof MutationObserver !== 'undefined') {
                                    var obs = new MutationObserver(function(mutations) {
                                        var added = 0;
                                        for (var i = 0; i < mutations.length; i++) {
                                            added += mutations[i].addedNodes ? mutations[i].addedNodes.length : 0;
                                        }
                                        if (added > 0) {
                                            console.log('[AdDOM] Injected nodes=' + added);
                                        }
                                    });
                                    obs.observe(document.documentElement, { childList: true, subtree: true });
                                }
                            } catch (e) {}
                        })();
                    </script>
                </body>
                </html>
            """.trimIndent()
        }

        fun isPermittedAdNavigationUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val trimmed = url.trim()
            if (trimmed.equals("about:blank", ignoreCase = true)) return true
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
            if (scheme != "https") return false
            val host = uri.host ?: return false
            if (host.isBlank()) return false

            // Strictly block direct APK/XAPK/OBB download URLs inside the ad WebView
            val classification = UrlClassifier.classify(trimmed)
            return classification.category != UrlClassifier.Category.DIRECT_DOWNLOAD
        }
    }
}
