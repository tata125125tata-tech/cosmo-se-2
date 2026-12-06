package com.example.ad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.util.AttributeSet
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
import com.example.UrlClassifier
import java.net.URI
import java.util.Locale

/**
 * Isolated WebView dedicated solely to rendering the native popunder advertisement script.
 * Strictly separated from the Store WebView and blocks all automatic file downloads.
 */
class AdWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    interface AdWebViewListener {
        fun onProgressChanged(progress: Int)
        fun onPageStarted(url: String?)
        fun onPageFinished(url: String?)
        fun onLoadError(message: String?)
    }

    private var listener: AdWebViewListener? = null
    private var mainFrameFailed: Boolean = false
    private var isReleased: Boolean = false

    init {
        configureAdSettings()
    }

    fun setAdWebViewListener(adListener: AdWebViewListener?) {
        this.listener = adListener
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureAdSettings() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(this, true)

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            loadsImagesAutomatically = true
            blockNetworkImage = false
            blockNetworkLoads = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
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

        // Never automatically download any file triggered by advertisements.
        setDownloadListener(
            DownloadListener { _, _, _, _, _ ->
                // Intentionally blocked: advertisement content must never enqueue app/file downloads.
            }
        )

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!isReleased) {
                    listener?.onProgressChanged(newProgress)
                }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                return true
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (isReleased || view == null || resultMsg == null) return false
                val tempPopupWebView = WebView(view.context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    setDownloadListener { _, _, _, _, _ -> }
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(tempPopupWebView, true)

                var routed = false
                val cleanupRunnable = Runnable {
                    if (!routed) {
                        routed = true
                        runCatching {
                            tempPopupWebView.stopLoading()
                            tempPopupWebView.destroy()
                        }
                    }
                }
                view.postDelayed(cleanupRunnable, 4000L)

                tempPopupWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        innerView: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val targetUrl = request?.url?.toString().orEmpty()
                        if (targetUrl.equals("about:blank", ignoreCase = true)) {
                            return false
                        }
                        if (!routed && isPermittedAdNavigationUrl(targetUrl)) {
                            routed = true
                            view.removeCallbacks(cleanupRunnable)
                            if (!isReleased) {
                                this@AdWebView.loadUrl(targetUrl)
                            }
                        }
                        view.post { runCatching { tempPopupWebView.destroy() } }
                        return true
                    }

                    override fun onPageStarted(innerView: WebView?, url: String?, favicon: Bitmap?) {
                        if (url.isNullOrBlank() || url.equals("about:blank", ignoreCase = true)) {
                            return
                        }
                        if (!routed && isPermittedAdNavigationUrl(url)) {
                            routed = true
                            view.removeCallbacks(cleanupRunnable)
                            if (!isReleased) {
                                this@AdWebView.loadUrl(url)
                            }
                        }
                        tempPopupWebView.stopLoading()
                        view.post { runCatching { tempPopupWebView.destroy() } }
                    }
                }

                val transport = resultMsg.obj as? WebViewTransport ?: run {
                    view.removeCallbacks(cleanupRunnable)
                    tempPopupWebView.destroy()
                    return false
                }
                transport.webView = tempPopupWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString().orEmpty()
                if (request?.isForMainFrame == false) {
                    return !isPermittedAdSubframeUrl(url)
                }
                if (!isPermittedAdNavigationUrl(url)) {
                    // Block non-HTTPS, external app intents, and any direct file download URLs
                    return true
                }
                // Allow HTTPS navigation and redirects inside this isolated AdWebView
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (isReleased) return
                mainFrameFailed = false
                listener?.onPageStarted(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (isReleased) return
                CookieManager.getInstance().flush()
                if (!mainFrameFailed) {
                    listener?.onPageFinished(url)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (isReleased) return
                if (request?.isForMainFrame == true) {
                    mainFrameFailed = true
                    val message = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        error?.description?.toString()
                    } else null
                    listener?.onLoadError(message)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (isReleased) return
                val status = errorResponse?.statusCode ?: 0
                if (request?.isForMainFrame == true && status >= 500) {
                    mainFrameFailed = true
                    listener?.onLoadError("HTTP $status")
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                handler?.cancel()
                if (!isReleased) {
                    mainFrameFailed = true
                    listener?.onLoadError("SSL certificate error")
                }
            }
        }
    }

    fun loadAdScript() {
        if (isReleased) return
        mainFrameFailed = false
        loadDataWithBaseURL(
            AD_BASE_URL,
            buildAdHtml(),
            "text/html",
            "UTF-8",
            null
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
        const val AD_BASE_URL = "https://sufae.com/"

        fun buildAdHtml(): String {
            return """
                <!DOCTYPE html>
                <html>
                <head>
                    <meta charset="utf-8" />
                    <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                    <style>
                        html, body {
                            margin: 0;
                            padding: 0;
                            width: 100%;
                            height: 100%;
                            background: transparent;
                            overflow: auto;
                        }
                    </style>
                </head>
                <body>
                    $AD_SCRIPT_TAG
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

        fun isPermittedAdSubframeUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val lower = url.trim().lowercase(Locale.US)
            if (lower == "about:blank" || lower.startsWith("data:") || lower.startsWith("blob:")) {
                return true
            }
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
            return uri.scheme?.lowercase(Locale.US) == "https" && !uri.host.isNullOrBlank()
        }
    }
}
