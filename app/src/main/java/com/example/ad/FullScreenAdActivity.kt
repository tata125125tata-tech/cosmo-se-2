package com.example.ad

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.example.R
import com.example.databinding.ActivityFullscreenAdBinding
import kotlin.math.ceil

/**
 * Full-screen native advertisement window with a mandatory 10-second countdown
 * before enabling Close and continuing any pending download action.
 */
class FullScreenAdActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFullscreenAdBinding
    private lateinit var advertisementManager: AdvertisementManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private val popupWebViews = ArrayList<WebView>()

    private var requestToken: String = ""
    private var countdownTimer: CountDownTimer? = null
    private var remainingMillis: Long = AdvertisementManager.AD_COUNTDOWN_DURATION_MS
    private var countdownCompleted: Boolean = false
    private var closeNotified: Boolean = false

    private val loadingTimeoutRunnable = Runnable {
        if (!isFinishing && !isDestroyed && ::binding.isInitialized) {
            AdLogger.w("[TIMEOUT] Loading indicator hidden after ${LOAD_TIMEOUT_MS}ms timeout")
            hideLoadingIndicators()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityFullscreenAdBinding.inflate(layoutInflater)
        setContentView(binding.root)

        advertisementManager = AdvertisementManager.getInstance(this)
        requestToken = savedInstanceState?.getString(STATE_REQUEST_TOKEN)
            ?: intent.getStringExtra(EXTRA_REQUEST_TOKEN).orEmpty()

        if (requestToken.isBlank()) {
            finish()
            return
        }

        if (savedInstanceState != null) {
            remainingMillis = savedInstanceState.getLong(
                STATE_REMAINING_MILLIS,
                AdvertisementManager.AD_COUNTDOWN_DURATION_MS
            )
            countdownCompleted = savedInstanceState.getBoolean(STATE_COUNTDOWN_COMPLETED, false)
        }

        applyWindowInsets()
        setupControls()
        setupAdWebView()
        setupBackNavigation()

        if (countdownCompleted) {
            onCountdownFinished()
        } else {
            startCountdown(remainingMillis)
        }

        showLoadingIndicators()
        binding.adWebView.loadAdScript(forceReload = false)
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            binding.adWebView.onResume()
            popupWebViews.forEach { it.onResume() }
        }
    }

    override fun onPause() {
        if (::binding.isInitialized) {
            binding.adWebView.onPause()
            popupWebViews.forEach { it.onPause() }
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_REQUEST_TOKEN, requestToken)
        outState.putLong(STATE_REMAINING_MILLIS, remainingMillis)
        outState.putBoolean(STATE_COUNTDOWN_COMPLETED, countdownCompleted)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(loadingTimeoutRunnable)
        countdownTimer?.cancel()
        countdownTimer = null
        notifyManagerClosedIfNeeded()
        releasePopupWebViews()
        if (::binding.isInitialized) {
            binding.adWebView.releaseSafely()
        }
        super.onDestroy()
    }

    override fun finish() {
        notifyManagerClosedIfNeeded()
        super.finish()
    }

    private fun applyWindowInsets() {
        val baseHeaderTop = binding.adHeaderBar.paddingTop
        val baseContainerBottom = binding.adContentContainer.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.fullscreenAdRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.adHeaderBar.updatePadding(top = baseHeaderTop + systemBars.top)
            binding.adContentContainer.updatePadding(bottom = baseContainerBottom + systemBars.bottom)
            insets
        }
    }

    private fun setupControls() {
        updateCloseButtonCountdown(remainingSeconds = ceil(remainingMillis / 1000.0).toInt().coerceAtLeast(1))
        binding.adCloseButton.setOnClickListener {
            if (countdownCompleted) {
                finish()
            }
        }
        binding.adRetryButton.setOnClickListener {
            binding.adErrorLayout.visibility = View.GONE
            showLoadingIndicators()
            releasePopupWebViews()
            binding.adWebView.loadAdScript(forceReload = true)
        }
    }

    private fun setupAdWebView() {
        binding.adWebView.setAdWebViewListener(
            object : AdWebView.AdWebViewListener {
                override fun onProgressChanged(progress: Int) {
                    if (progress in 1..99) {
                        binding.adProgressBar.visibility = View.VISIBLE
                        binding.adProgressBar.setProgressCompat(progress, true)
                    } else {
                        binding.adProgressBar.visibility = View.GONE
                    }
                }

                override fun onPageStarted(url: String?, isPopupWindow: Boolean) {
                    binding.adErrorLayout.visibility = View.GONE
                    showLoadingIndicators()
                }

                override fun onPageFinished(url: String?, isPopupWindow: Boolean) {
                    if (isPopupWindow || url != AdWebView.AD_PUBLISHER_BASE_URL) {
                        hideLoadingIndicators()
                    } else {
                        // Wrapper HTML finished; keep brief loading indicator until external script renders
                        binding.adProgressBar.visibility = View.GONE
                        mainHandler.postDelayed({
                            if (!isFinishing && !isDestroyed && ::binding.isInitialized) {
                                binding.adLoadingSpinner.visibility = View.GONE
                            }
                        }, SCRIPT_SETTLE_DELAY_MS)
                    }
                }

                override fun onCreatePopupWindow(popupWebView: WebView) {
                    attachPopupWebView(popupWebView)
                }

                override fun onClosePopupWindow(popupWebView: WebView) {
                    detachPopupWebView(popupWebView)
                }

                override fun onLoadError(message: String?, isPopupWindow: Boolean) {
                    hideLoadingIndicators()
                    // Never cover an active popup landing page if only the background script wrapper erred
                    if (!isPopupWindow && popupWebViews.isNotEmpty()) {
                        return
                    }
                    binding.adErrorMessage.text = if (!message.isNullOrBlank()) {
                        "${getString(R.string.ad_error_message)}\n($message)"
                    } else {
                        getString(R.string.ad_error_message)
                    }
                    binding.adErrorLayout.visibility = View.VISIBLE
                }
            }
        )
    }

    private fun attachPopupWebView(popupWebView: WebView) {
        binding.adErrorLayout.visibility = View.GONE
        showLoadingIndicators()
        popupWebViews.add(popupWebView)
        binding.adPopupContainer.visibility = View.VISIBLE
        binding.adPopupContainer.addView(
            popupWebView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        AdLogger.d("[POPUP_ATTACH] Active popup count=${popupWebViews.size}")
    }

    private fun detachPopupWebView(popupWebView: WebView) {
        popupWebViews.remove(popupWebView)
        binding.adPopupContainer.removeView(popupWebView)
        if (popupWebViews.isEmpty()) {
            binding.adPopupContainer.visibility = View.GONE
        }
        runCatching {
            popupWebView.stopLoading()
            popupWebView.loadUrl("about:blank")
            popupWebView.destroy()
        }
    }

    private fun releasePopupWebViews() {
        if (!::binding.isInitialized) return
        val copy = popupWebViews.toList()
        popupWebViews.clear()
        binding.adPopupContainer.removeAllViews()
        binding.adPopupContainer.visibility = View.GONE
        copy.forEach { child ->
            runCatching {
                child.stopLoading()
                child.loadUrl("about:blank")
                child.destroy()
            }
        }
    }

    private fun showLoadingIndicators() {
        mainHandler.removeCallbacks(loadingTimeoutRunnable)
        mainHandler.postDelayed(loadingTimeoutRunnable, LOAD_TIMEOUT_MS)
        binding.adLoadingSpinner.visibility = View.VISIBLE
        binding.adProgressBar.visibility = View.VISIBLE
    }

    private fun hideLoadingIndicators() {
        mainHandler.removeCallbacks(loadingTimeoutRunnable)
        binding.adLoadingSpinner.visibility = View.GONE
        binding.adProgressBar.visibility = View.GONE
    }

    private fun startCountdown(durationMs: Long) {
        countdownTimer?.cancel()
        val effectiveDuration = durationMs.coerceAtLeast(250L)
        val initialSeconds = ceil(effectiveDuration / 1000.0).toInt()
            .coerceIn(1, AdvertisementManager.AD_COUNTDOWN_SECONDS)
        updateCloseButtonCountdown(initialSeconds)

        countdownTimer = object : CountDownTimer(effectiveDuration, 250L) {
            override fun onTick(millisUntilFinished: Long) {
                remainingMillis = millisUntilFinished
                val seconds = ceil(millisUntilFinished / 1000.0).toInt()
                    .coerceIn(1, AdvertisementManager.AD_COUNTDOWN_SECONDS)
                updateCloseButtonCountdown(seconds)
            }

            override fun onFinish() {
                remainingMillis = 0L
                onCountdownFinished()
            }
        }.start()
    }

    private fun updateCloseButtonCountdown(remainingSeconds: Int) {
        countdownCompleted = false
        binding.adCloseButton.isEnabled = false
        binding.adCloseButton.alpha = 0.6f
        binding.adCloseButton.text = getString(R.string.ad_close_countdown, remainingSeconds)
    }

    internal fun completeCountdownForTesting() {
        countdownTimer?.cancel()
        countdownTimer = null
        remainingMillis = 0L
        onCountdownFinished()
    }

    private fun onCountdownFinished() {
        countdownCompleted = true
        binding.adCloseButton.isEnabled = true
        binding.adCloseButton.alpha = 1.0f
        binding.adCloseButton.text = getString(R.string.ad_close_ready)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (countdownCompleted) {
                        finish()
                    }
                }
            }
        )
    }

    private fun notifyManagerClosedIfNeeded() {
        if (!closeNotified && requestToken.isNotBlank()) {
            closeNotified = true
            advertisementManager.onAdClosed(
                token = requestToken,
                countdownCompleted = countdownCompleted
            )
        }
    }

    companion object {
        private const val EXTRA_REQUEST_TOKEN = "extra_request_token"
        private const val EXTRA_TRIGGER_SOURCE = "extra_trigger_source"

        private const val STATE_REQUEST_TOKEN = "state_request_token"
        private const val STATE_REMAINING_MILLIS = "state_remaining_millis"
        private const val STATE_COUNTDOWN_COMPLETED = "state_countdown_completed"

        private const val LOAD_TIMEOUT_MS = 8_000L
        private const val SCRIPT_SETTLE_DELAY_MS = 1_500L

        fun createIntent(
            context: Context,
            requestToken: String,
            triggerSource: AdvertisementManager.TriggerSource
        ): Intent {
            return Intent(context, FullScreenAdActivity::class.java).apply {
                putExtra(EXTRA_REQUEST_TOKEN, requestToken)
                putExtra(EXTRA_TRIGGER_SOURCE, triggerSource.name)
            }
        }
    }
}
