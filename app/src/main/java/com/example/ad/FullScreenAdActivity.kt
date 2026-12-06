package com.example.ad

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CountDownTimer
import android.view.View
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

    private var requestToken: String = ""
    private var countdownTimer: CountDownTimer? = null
    private var remainingMillis: Long = AdvertisementManager.AD_COUNTDOWN_DURATION_MS
    private var countdownCompleted: Boolean = false
    private var closeNotified: Boolean = false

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

        binding.adWebView.loadAdScript()
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            binding.adWebView.onResume()
        }
    }

    override fun onPause() {
        if (::binding.isInitialized) {
            binding.adWebView.onPause()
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
        countdownTimer?.cancel()
        countdownTimer = null
        notifyManagerClosedIfNeeded()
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
            binding.adProgressBar.visibility = View.VISIBLE
            binding.adWebView.loadAdScript()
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

                override fun onPageStarted(url: String?) {
                    binding.adErrorLayout.visibility = View.GONE
                }

                override fun onPageFinished(url: String?) {
                    binding.adProgressBar.visibility = View.GONE
                }

                override fun onLoadError(message: String?) {
                    binding.adProgressBar.visibility = View.GONE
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
