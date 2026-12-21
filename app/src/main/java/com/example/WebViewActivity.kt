package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.ad.AdvertisementManager
import com.example.databinding.ActivityWebviewBinding
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadStatus
import com.example.ui.ImagesActivity
import com.example.version.VersionGateBinder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class WebViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebviewBinding
    private lateinit var downloadHelper: DownloadManagerHelper

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityWebviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        downloadHelper = DownloadManagerHelper.getInstance(this)

        applyWindowInsets()
        setupToolbarControls()
        setupBrowserWebView()
        setupBottomNavigation()
        setupBackNavigation()
        observeDownloadsBadge()

        val initialUrl = sanitizeInitialUrl(intent.getStringExtra(EXTRA_URL))
        if (savedInstanceState != null) {
            binding.browserWebView.restoreState(savedInstanceState)
        } else {
            binding.browserWebView.loadUrl(initialUrl)
        }

        VersionGateBinder.bind(this) { blocked ->
            if (blocked) {
                binding.browserWebView.onPause()
            } else {
                binding.browserWebView.onResume()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val requestedUrl = intent.getStringExtra(EXTRA_URL)
        if (!requestedUrl.isNullOrBlank() && CosmoWebViewHelper.isSafeHttpsUrl(requestedUrl)) {
            if (requestedUrl != binding.browserWebView.url) {
                binding.browserWebView.loadUrl(requestedUrl)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        binding.browserWebView.onResume()
        updateNavButtonsState()
    }

    override fun onPause() {
        binding.browserWebView.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.browserWebView.saveState(outState)
    }

    override fun onDestroy() {
        binding.browserWebView.destroy()
        super.onDestroy()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.webviewRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.browserToolbar.updatePadding(top = systemBars.top)
            binding.browserBottomNavigation.updatePadding(bottom = systemBars.bottom)
            insets
        }
    }

    private fun setupToolbarControls() {
        binding.browserBackButton.setOnClickListener {
            if (binding.browserWebView.canGoBack()) {
                binding.browserWebView.goBack()
            } else {
                if (isTaskRoot) {
                    navigateToStore()
                }
                finish()
            }
        }
        binding.browserForwardButton.setOnClickListener {
            if (binding.browserWebView.canGoForward()) {
                binding.browserWebView.goForward()
            }
        }
        binding.browserReloadButton.setOnClickListener {
            binding.browserErrorLayout.visibility = View.GONE
            binding.browserWebView.reload()
        }
        binding.browserExternalButton.setOnClickListener {
            val currentUrl = binding.browserWebView.url ?: CosmoWebViewHelper.STORE_URL
            if (CosmoWebViewHelper.isSafeHttpsUrl(currentUrl)) {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl)))
                }
            }
        }
        binding.browserRetryButton.setOnClickListener {
            binding.browserErrorLayout.visibility = View.GONE
            binding.browserWebView.reload()
        }
    }

    private fun setupBrowserWebView() {
        binding.browserSwipeRefresh.setColorSchemeResources(R.color.cosmo_primary)
        binding.browserSwipeRefresh.setOnRefreshListener {
            binding.browserErrorLayout.visibility = View.GONE
            binding.browserWebView.reload()
        }
        binding.browserSwipeRefresh.setOnChildScrollUpCallback { _, _ ->
            binding.browserWebView.scrollY > 0
        }

        CosmoWebViewHelper.configureWebView(
            webView = binding.browserWebView,
            restrictToTrustedStoreDomain = false,
            callbacks = object : CosmoWebViewHelper.Callbacks {
                override fun onProgressChanged(progress: Int) {
                    if (progress in 1..99) {
                        binding.browserProgressBar.visibility = View.VISIBLE
                        binding.browserProgressBar.setProgressCompat(progress, true)
                    } else {
                        binding.browserProgressBar.visibility = View.GONE
                        binding.browserSwipeRefresh.isRefreshing = false
                    }
                }

                override fun onPageTitleOrUrlChanged(title: String?, url: String?) {
                    if (!url.isNullOrBlank()) {
                        binding.browserUrlText.text = url
                        val secure = url.startsWith("https://", ignoreCase = true)
                        binding.browserSecurityIcon.visibility = if (secure) View.VISIBLE else View.GONE
                    }
                    updateNavButtonsState()
                }

                override fun onPageLoadStarted(url: String?) {
                    binding.browserErrorLayout.visibility = View.GONE
                    updateNavButtonsState()
                }

                override fun onPageLoadFinished(url: String?) {
                    binding.browserSwipeRefresh.isRefreshing = false
                    binding.browserProgressBar.visibility = View.GONE
                    updateNavButtonsState()
                }

                override fun onNetworkError(errorMessage: String?) {
                    binding.browserSwipeRefresh.isRefreshing = false
                    binding.browserProgressBar.visibility = View.GONE
                    binding.browserErrorMessage.text = if (!errorMessage.isNullOrBlank()) {
                        "${getString(R.string.error_network_message)}\n($errorMessage)"
                    } else {
                        getString(R.string.error_network_message)
                    }
                    binding.browserErrorLayout.visibility = View.VISIBLE
                }

                override fun onExternalNavigationRequested(url: String) = Unit

                override fun onDownloadHostingPageRequested(url: String) {
                    if (CosmoWebViewHelper.isSafeHttpsUrl(url) && url != binding.browserWebView.url) {
                        binding.browserWebView.loadUrl(url)
                    }
                }

                override fun onAdvertisementRequested(url: String) {
                    if (supportFragmentManager.findFragmentByTag(AdBrowserDialog.TAG) == null) {
                        AdBrowserDialog.newInstance(url).show(supportFragmentManager, AdBrowserDialog.TAG)
                    }
                }

                override fun onBlockedInsecureUrl(url: String) {
                    Snackbar.make(
                        binding.webviewRoot,
                        R.string.blocked_insecure_url,
                        Snackbar.LENGTH_SHORT
                    ).setAnchorView(binding.browserBottomNavigation).show()
                }

                override fun onDownloadRequested(payload: CosmoWebViewHelper.DownloadRequestPayload) {
                    handleBrowserDownload(payload)
                }
            }
        )
    }

    private fun handleBrowserDownload(payload: CosmoWebViewHelper.DownloadRequestPayload) {
        AdvertisementManager.getInstance(this).runWithDownloadAd(this) {
            proceedWithBrowserDownload(payload)
        }
    }

    private fun proceedWithBrowserDownload(payload: CosmoWebViewHelper.DownloadRequestPayload) {
        requestNotificationPermissionIfNeeded()
        Snackbar.make(
            binding.webviewRoot,
            R.string.download_checking_link,
            Snackbar.LENGTH_SHORT
        ).setAnchorView(binding.browserBottomNavigation).show()

        lifecycleScope.launch {
            val result = downloadHelper.inspectAndEnqueueDownload(
                url = payload.url,
                userAgent = payload.userAgent,
                contentDisposition = payload.contentDisposition,
                mimeType = payload.mimeType,
                cookies = payload.cookies,
                gameName = payload.gameName,
                gameIconUrl = payload.gameIconUrl,
                referer = payload.referer,
                fromDownloadListener = payload.fromDownloadListener
            )
            when (result) {
                is DownloadManagerHelper.EnqueueResult.Started -> {
                    Snackbar.make(
                        binding.webviewRoot,
                        getString(R.string.download_started_toast, result.item.displayGameName),
                        Snackbar.LENGTH_LONG
                    ).setAnchorView(binding.browserBottomNavigation)
                        .setAction(R.string.download_open_manager) {
                            openDownloadsActivity()
                        }.show()
                }
                is DownloadManagerHelper.EnqueueResult.HostingPage -> {
                    if (result.url != binding.browserWebView.url &&
                        CosmoWebViewHelper.isSafeHttpsUrl(result.url)
                    ) {
                        binding.browserWebView.loadUrl(result.url)
                    }
                }
                is DownloadManagerHelper.EnqueueResult.Unsupported -> {
                    MaterialAlertDialogBuilder(this@WebViewActivity)
                        .setTitle(R.string.unsupported_download_title)
                        .setMessage(getString(R.string.unsupported_download_message, result.reason))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun updateNavButtonsState() {
        binding.browserBackButton.alpha = 1.0f
        binding.browserForwardButton.alpha = if (binding.browserWebView.canGoForward()) 1.0f else 0.45f
        binding.browserForwardButton.isEnabled = binding.browserWebView.canGoForward()
    }

    private fun setupBottomNavigation() {
        binding.browserBottomNavigation.menu.findItem(R.id.nav_store)?.isCheckable = false
        binding.browserBottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_store -> {
                    navigateToStore()
                    false
                }
                R.id.nav_downloads -> {
                    openDownloadsActivity()
                    false
                }
                R.id.nav_images -> {
                    startActivity(Intent(this, ImagesActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    })
                    false
                }
                R.id.nav_settings -> {
                    navigateToSettings()
                    false
                }
                else -> false
            }
        }
    }

    private fun navigateToStore() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        startActivity(intent)
    }

    private fun navigateToSettings() {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        startActivity(intent)
    }

    private fun openDownloadsActivity() {
        val intent = Intent(this, DownloadActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        startActivity(intent)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (binding.browserWebView.canGoBack()) {
                        binding.browserWebView.goBack()
                    } else {
                        if (isTaskRoot) {
                            navigateToStore()
                        }
                        finish()
                    }
                }
            }
        )
    }

    private fun observeDownloadsBadge() {
        val videoDownloadManager = VideoDownloadManager.getInstance(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(downloadHelper.downloads, videoDownloadManager.downloads) { apps, videos ->
                    val activeApps = apps.count {
                        it.status == DownloadStatus.PENDING ||
                            it.status == DownloadStatus.RUNNING ||
                            it.status == DownloadStatus.PAUSED
                    }
                    val activeVideos = videos.count {
                        it.status == VideoDownloadStatus.PENDING ||
                            it.status == VideoDownloadStatus.RUNNING ||
                            it.status == VideoDownloadStatus.PAUSED
                    }
                    activeApps + activeVideos
                }.collect { activeCount ->
                    val badge = binding.browserBottomNavigation.getOrCreateBadge(R.id.nav_downloads)
                    if (activeCount > 0) {
                        badge.isVisible = true
                        badge.number = activeCount
                    } else {
                        badge.isVisible = false
                    }
                }
            }
        }
    }

    private fun sanitizeInitialUrl(rawUrl: String?): String {
        return if (CosmoWebViewHelper.isSafeHttpsUrl(rawUrl)) {
            rawUrl!!
        } else {
            CosmoWebViewHelper.STORE_URL
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_IS_DOWNLOAD_HOSTING_FLOW = "extra_is_download_hosting_flow"
    }
}
