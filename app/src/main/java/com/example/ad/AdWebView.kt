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
 * Isolated WebView dedicated solely to loading and rendering the Smart Link advertisement page.
 * Strictly separated from the Store WebView and blocks all automatic APK/file downloads.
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
    private var hasStartedLoadOnce: Boolean = false

    init {
        if (BuildConfig.DEBUG) {
            runCatching { setWebContentsDebuggingEnabled(true) }
        }
        configureAdSettings()
    }

    fun setAdWebViewListener(adListener: AdWebViewListener?) {
        this.listener = adListener
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureAdSettings() {
        runCatching {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }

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
            "[CONFIG] smartLink=$SMART_LINK_URL js=${settings.javaScriptEnabled} " +
                "dom=${settings.domStorageEnabled} " +
                "thirdPartyCookies=${cookieManager.acceptThirdPartyCookies(this)}"
        )

        // Never treat advertisement redirects or buttons as automatic APK/file downloads.
        setDownloadListener(
            DownloadListener { url, _, contentDisposition, mimeType, _ ->
                AdLogger.w(
                    "[DOWNLOAD_BLOCKED] Ignored ad download request url=$url " +
                        "mime=$mimeType disp=$contentDisposition"
                )
            }
        )

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!isReleased) {
                    listener?.onProgressChanged(newProgress)
                }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null) {
                    val level = consoleMessage.messageLevel()
                    val formatted = "[CONSOLE][$level] ${consoleMessage.message()} " +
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
                if (isReleased || view == null || resultMsg == null) return false
                val transport = resultMsg.obj as? WebViewTransport ?: return false

                // Route target="_blank" or window.open() links from the Smart Link landing page
                // directly inside this full-screen AdWebView.
                val tempTransportWebView = WebView(view.context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    setDownloadListener { _, _, _, _, _ -> }
                }
                val cleanupRunnable = Runnable {
                    runCatching {
                        tempTransportWebView.stopLoading()
                        tempTransportWebView.destroy()
                    }
                }
                view.postDelayed(cleanupRunnable, 4000L)

                var routed = false
                tempTransportWebView.webViewClient = object : WebViewClient() {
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
                        view.post { runCatching { tempTransportWebView.destroy() } }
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
                        tempTransportWebView.stopLoading()
                        view.post { runCatching { tempTransportWebView.destroy() } }
                    }
                }

                transport.webView = tempTransportWebView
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
                    return false
                }

                if (request?.isRedirect == true) {
                    AdLogger.d("[REDIRECT] destination=$url")
                } else {
                    AdLogger.d("[NAV] url=$url")
                }

                if (!isPermittedAdNavigationUrl(url)) {
                    AdLogger.w("[NAV_BLOCKED] url=$url")
                    return true
                }

                // Let Android WebView follow HTTPS links and redirects natively inside AdWebView
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (isReleased) return
                mainFrameFailed = false
                AdLogger.d("[PAGE_START] url=$url")
                listener?.onPageStarted(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (isReleased) return
                CookieManager.getInstance().flush()
                AdLogger.d("[PAGE_FINISH] failed=$mainFrameFailed url=$url")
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
                val isMain = request?.isForMainFrame == true
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error?.errorCode else null
                val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    error?.description?.toString()
                } else null
                AdLogger.w("[WEB_ERROR] mainFrame=$isMain code=$code desc=$desc url=${request?.url}")

                val isAbortedRedirect = code == ERROR_UNKNOWN ||
                    desc?.contains("ERR_ABORTED", ignoreCase = true) == true
                if (isMain && !isAbortedRedirect) {
                    mainFrameFailed = true
                    listener?.onLoadError(desc)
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
                AdLogger.w("[HTTP_ERROR] mainFrame=$isMain status=$status url=${request?.url}")
                if (isMain && status >= 500) {
                    mainFrameFailed = true
                    listener?.onLoadError("HTTP $status")
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                AdLogger.e("[SSL_ERROR] primaryError=${error?.primaryError} url=${error?.url}")
                handler?.cancel()
                if (!isReleased) {
                    mainFrameFailed = true
                    listener?.onLoadError("SSL certificate error")
                }
            }
        }
    }

    fun loadSmartLink(forceReload: Boolean = false) {
        if (isReleased) return
        if (hasStartedLoadOnce && !forceReload) {
            AdLogger.d("[SMART_LINK_LOAD] Skipped duplicate loadSmartLink()")
            return
        }
        hasStartedLoadOnce = true
        mainFrameFailed = false
        AdLogger.d("[SMART_LINK_LOAD] Navigating to $SMART_LINK_URL")
        loadUrl(SMART_LINK_URL)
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
        const val SMART_LINK_URL = "https://auctionr.org/4/ef835144ea37b26d6785ff65a079c7b1"

        fun isPermittedAdNavigationUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val trimmed = url.trim()
            if (trimmed.equals("about:blank", ignoreCase = true)) return true
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
            if (scheme != "https") return false
            val host = uri.host ?: return false
            if (host.isBlank()) return false

            // Never treat advertisement redirects as APK/XAPK/OBB download links
            val classification = UrlClassifier.classify(trimmed)
            return classification.category != UrlClassifier.Category.DIRECT_DOWNLOAD
        }
    }
}
