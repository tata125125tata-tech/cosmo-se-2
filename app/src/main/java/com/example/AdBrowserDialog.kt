package com.example

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.fragment.app.DialogFragment
import com.example.databinding.DialogAdBrowserBinding
import java.util.Locale

class AdBrowserDialog : DialogFragment() {

    private var _binding: DialogAdBrowserBinding? = null
    private val binding get() = _binding!!

    private var countDownTimer: CountDownTimer? = null
    private var canClose = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isCancelable = false
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        return super.onCreateDialog(savedInstanceState).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(false)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogAdBrowserBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val initialUrl = arguments?.getString(ARG_URL).orEmpty()

        setupCountdown()
        setupWebView()

        binding.adCloseButton.setOnClickListener {
            if (canClose) {
                dismissAllowingStateLoss()
            }
        }
        binding.adRetryButton.setOnClickListener {
            binding.adErrorLayout.visibility = View.GONE
            binding.adWebView.reload()
        }

        if (CosmoWebViewHelper.isSafeHttpsUrl(initialUrl)) {
            binding.adTitleText.text = getString(R.string.ad_browser_title)
            binding.adWebView.loadUrl(initialUrl)
        } else {
            binding.adErrorText.text = getString(R.string.blocked_insecure_url)
            binding.adErrorLayout.visibility = View.VISIBLE
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            window.setBackgroundDrawableResource(android.R.color.transparent)
            val width = (resources.displayMetrics.widthPixels * 0.94f).toInt()
            val height = (resources.displayMetrics.heightPixels * 0.80f).toInt()
            window.setLayout(width, height)
        }
    }

    private fun setupCountdown() {
        canClose = false
        isCancelable = false
        binding.adCloseButton.isEnabled = false
        binding.adCloseButton.text = getString(R.string.ad_close_countdown, 5)

        countDownTimer?.cancel()
        countDownTimer = object : CountDownTimer(5000L, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val seconds = ((millisUntilFinished + 999L) / 1000L).toInt().coerceAtLeast(1)
                _binding?.adCloseButton?.text = getString(R.string.ad_close_countdown, seconds)
            }

            override fun onFinish() {
                canClose = true
                isCancelable = true
                _binding?.adCloseButton?.apply {
                    isEnabled = true
                    text = getString(R.string.ad_close_ready)
                }
            }
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(binding.adWebView, true)

        binding.adWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            blockNetworkImage = false
            blockNetworkLoads = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportMultipleWindows(false)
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
        }

        binding.adWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                val b = _binding ?: return
                if (newProgress in 1..99) {
                    b.adProgressBar.visibility = View.VISIBLE
                    b.adProgressBar.setProgressCompat(newProgress, true)
                } else {
                    b.adProgressBar.visibility = View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                val b = _binding ?: return
                val clean = title?.trim().orEmpty()
                if (clean.isNotBlank() &&
                    !clean.startsWith("http://", ignoreCase = true) &&
                    !clean.startsWith("https://", ignoreCase = true)
                ) {
                    b.adTitleText.text = clean
                }
            }
        }

        binding.adWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                if (request?.isForMainFrame == false) return false
                val targetUrl = request?.url?.toString() ?: return false
                val classification = UrlClassifier.classify(targetUrl)
                if (classification.category == UrlClassifier.Category.BLOCKED_INSECURE ||
                    classification.category == UrlClassifier.Category.DIRECT_DOWNLOAD ||
                    classification.category == UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE
                ) {
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                val b = _binding ?: return
                b.adErrorLayout.visibility = View.GONE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                CookieManager.getInstance().flush()
                _binding?.adProgressBar?.visibility = View.GONE
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val b = _binding ?: return
                    b.adProgressBar.visibility = View.GONE
                    val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        error?.description?.toString()
                    } else null
                    b.adErrorText.text = desc ?: getString(R.string.error_network_title)
                    b.adErrorLayout.visibility = View.VISIBLE
                }
            }
        }
    }

    override fun onDestroyView() {
        countDownTimer?.cancel()
        countDownTimer = null
        binding.adWebView.stopLoading()
        binding.adWebView.destroy()
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "AdBrowserDialog"
        private const val ARG_URL = "arg_url"

        fun newInstance(url: String): AdBrowserDialog {
            return AdBrowserDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_URL, url)
                }
            }
        }
    }
}
