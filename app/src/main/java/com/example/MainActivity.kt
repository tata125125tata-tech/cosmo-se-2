package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.ad.AdvertisementManager
import com.example.databinding.ActivityMainBinding
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadStatus
import com.example.ui.ImagesActivity
import com.example.version.VersionControlManager
import com.example.version.VersionGateBinder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var downloadHelper: DownloadManagerHelper
    private var activeStoreUrl: String = CosmoWebViewHelper.ITCH_STORE_URL

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            NewGamePushManager.initializeAndSync(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        downloadHelper = DownloadManagerHelper.getInstance(this)
        DownloadNotificationHelper.ensureChannels(this)

        applyWindowInsets()
        setupStoreTopBar()
        setupStoreWebView()
        setupBottomNavigation()
        setupBackNavigation()
        observeDownloadsBadge()

        val initialDeepLinkUrl = resolveDeepLinkUrl(intent, showFeedbackOnInvalid = true)
        if (initialDeepLinkUrl != null) {
            activeStoreUrl = resolveStoreRootForUrl(initialDeepLinkUrl)
            updateStoreHeader()
            binding.storeWebView.loadUrl(initialDeepLinkUrl)
        } else if (savedInstanceState != null) {
            activeStoreUrl = savedInstanceState.getString(KEY_ACTIVE_STORE_URL)
                ?.takeIf { UrlClassifier.isSafeHttpsUrl(it) }
                ?: CosmoWebViewHelper.ITCH_STORE_URL
            updateStoreHeader()
            binding.storeWebView.restoreState(savedInstanceState)
        } else {
            activeStoreUrl = CosmoWebViewHelper.ITCH_STORE_URL
            updateStoreHeader()
            binding.storeWebView.loadUrl(activeStoreUrl)
        }

        if (ThemeManager.isNewGameNotificationsEnabled(this) &&
            !ThemeManager.hasPromptedNotificationPermission(this)
        ) {
            ThemeManager.setPromptedNotificationPermission(this, true)
            requestNotificationPermissionIfNeeded()
        }
        NewGamePushManager.initializeAndSync(this)

        VersionGateBinder.bind(this) { blocked ->
            if (blocked) {
                binding.storeWebView.onPause()
            } else {
                binding.storeWebView.onResume()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val targetUrl = resolveDeepLinkUrl(intent, showFeedbackOnInvalid = true)
        if (targetUrl != null) {
            (supportFragmentManager.findFragmentByTag(AdBrowserDialog.TAG) as? AdBrowserDialog)
                ?.dismissAllowingStateLoss()
            binding.storeErrorLayout.visibility = View.GONE
            activeStoreUrl = resolveStoreRootForUrl(targetUrl)
            updateStoreHeader()
            if (targetUrl != binding.storeWebView.url) {
                binding.storeWebView.loadUrl(targetUrl)
            }
        }
    }

    private fun resolveDeepLinkUrl(intent: Intent?, showFeedbackOnInvalid: Boolean): String? {
        val explicitAppUrl = DeepLinkHandler.resolveSafeAppUrl(
            intent?.extras?.getString(DeepLinkHandler.EXTRA_APP_URL)
        )
        if (explicitAppUrl != null) {
            return explicitAppUrl
        }
        return when (val resolution = DeepLinkHandler.resolveFromIntent(intent)) {
            is DeepLinkHandler.DeepLinkResolution.GameDetail -> resolution.targetUrl
            is DeepLinkHandler.DeepLinkResolution.StoreHome -> resolution.targetUrl
            is DeepLinkHandler.DeepLinkResolution.InvalidGameId -> {
                if (showFeedbackOnInvalid) {
                    Snackbar.make(
                        binding.mainRoot,
                        R.string.deep_link_invalid_game_id,
                        Snackbar.LENGTH_SHORT
                    ).setAnchorView(binding.bottomNavigation).show()
                }
                resolution.fallbackUrl
            }
            DeepLinkHandler.DeepLinkResolution.Ignored ->
                DeepLinkHandler.resolveNotificationTargetUrl(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!VersionControlManager.getInstance(this).isVersionBlocked()) {
            binding.storeWebView.onResume()
        }
        downloadHelper.refreshDownloads()
        if (binding.bottomNavigation.selectedItemId != R.id.nav_store) {
            binding.bottomNavigation.selectedItemId = R.id.nav_store
        }
        val prefs = getSharedPreferences(PREFS_CACHE_SYNC, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_CLEAR_WEBVIEW_CACHE, false)) {
            binding.storeWebView.clearCache(true)
            prefs.edit().putBoolean(KEY_CLEAR_WEBVIEW_CACHE, false).apply()
        }
    }

    override fun onPause() {
        binding.storeWebView.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_ACTIVE_STORE_URL, activeStoreUrl)
        binding.storeWebView.saveState(outState)
    }

    override fun onDestroy() {
        binding.storeWebView.destroy()
        super.onDestroy()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val params = binding.topInsetSpacer.layoutParams
            params.height = systemBars.top
            binding.topInsetSpacer.layoutParams = params

            binding.bottomNavigation.updatePadding(bottom = systemBars.bottom)
            insets
        }
    }

    private fun setupStoreWebView() {
        binding.storeSwipeRefresh.setColorSchemeResources(R.color.cosmo_primary)
        binding.storeSwipeRefresh.setOnRefreshListener {
            binding.storeErrorLayout.visibility = View.GONE
            binding.storeWebView.reload()
        }
        binding.storeSwipeRefresh.setOnChildScrollUpCallback { _, _ ->
            binding.storeWebView.scrollY > 0
        }

        binding.storeRetryButton.setOnClickListener {
            binding.storeErrorLayout.visibility = View.GONE
            if (binding.storeWebView.url.isNullOrBlank()) {
                binding.storeWebView.loadUrl(activeStoreUrl)
            } else {
                binding.storeWebView.reload()
            }
        }

        CosmoWebViewHelper.configureWebView(
            webView = binding.storeWebView,
            restrictToTrustedStoreDomain = true,
            callbacks = object : CosmoWebViewHelper.Callbacks {
                override fun onProgressChanged(progress: Int) {
                    if (progress in 1..99) {
                        binding.storeProgressBar.visibility = View.VISIBLE
                        binding.storeProgressBar.setProgressCompat(progress, true)
                    } else {
                        binding.storeProgressBar.visibility = View.GONE
                        binding.storeSwipeRefresh.isRefreshing = false
                    }
                }

                override fun onPageTitleOrUrlChanged(title: String?, url: String?) {
                    if (!url.isNullOrBlank() && UrlClassifier.isSafeHttpsUrl(url)) {
                        activeStoreUrl = resolveStoreRootForUrl(url)
                        updateStoreHeader(url)
                    }
                }

                override fun onPageLoadStarted(url: String?) {
                    binding.storeErrorLayout.visibility = View.GONE
                }

                override fun onPageLoadFinished(url: String?) {
                    binding.storeSwipeRefresh.isRefreshing = false
                    binding.storeProgressBar.visibility = View.GONE
                    if (!url.isNullOrBlank() && UrlClassifier.isSafeHttpsUrl(url)) {
                        activeStoreUrl = resolveStoreRootForUrl(url)
                        updateStoreHeader(url)
                    }
                }

                override fun onNetworkError(errorMessage: String?) {
                    binding.storeSwipeRefresh.isRefreshing = false
                    binding.storeProgressBar.visibility = View.GONE
                    val baseMessage = getString(R.string.error_network_message_format, activeStoreUrl)
                    binding.storeErrorMessage.text = if (!errorMessage.isNullOrBlank()) {
                        "$baseMessage\n($errorMessage)"
                    } else {
                        baseMessage
                    }
                    binding.storeErrorLayout.visibility = View.VISIBLE
                }

                override fun onExternalNavigationRequested(url: String) {
                    openBrowserActivity(url, isDownloadHostingFlow = false)
                }

                override fun onDownloadHostingPageRequested(url: String) {
                    openBrowserActivity(url, isDownloadHostingFlow = true)
                }

                override fun onAdvertisementRequested(url: String) {
                    openFloatingAdBrowser(url)
                }

                override fun onBlockedInsecureUrl(url: String) {
                    Snackbar.make(
                        binding.mainRoot,
                        R.string.blocked_insecure_url,
                        Snackbar.LENGTH_SHORT
                    ).setAnchorView(binding.bottomNavigation).show()
                }

                override fun onDownloadRequested(payload: CosmoWebViewHelper.DownloadRequestPayload) {
                    handleWebViewDownload(payload)
                }
            }
        )
    }

    private fun openFloatingAdBrowser(url: String) {
        if (supportFragmentManager.findFragmentByTag(AdBrowserDialog.TAG) != null) return
        AdBrowserDialog.newInstance(url).show(supportFragmentManager, AdBrowserDialog.TAG)
    }

    private fun handleWebViewDownload(payload: CosmoWebViewHelper.DownloadRequestPayload) {
        AdvertisementManager.getInstance(this).runWithDownloadAd(this) {
            proceedWithWebViewDownload(payload)
        }
    }

    private fun proceedWithWebViewDownload(payload: CosmoWebViewHelper.DownloadRequestPayload) {
        requestNotificationPermissionIfNeeded()
        Snackbar.make(
            binding.mainRoot,
            R.string.download_checking_link,
            Snackbar.LENGTH_SHORT
        ).setAnchorView(binding.bottomNavigation).show()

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
                        binding.mainRoot,
                        getString(R.string.download_started_toast, result.item.displayGameName),
                        Snackbar.LENGTH_LONG
                    ).setAnchorView(binding.bottomNavigation)
                        .setAction(R.string.download_open_manager) {
                            openDownloadsActivity()
                        }.show()
                }
                is DownloadManagerHelper.EnqueueResult.HostingPage -> {
                    openBrowserActivity(result.url, isDownloadHostingFlow = true)
                }
                is DownloadManagerHelper.EnqueueResult.Unsupported -> {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(R.string.unsupported_download_title)
                        .setMessage(getString(R.string.unsupported_download_message, result.reason))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun setupBottomNavigation() {
        binding.bottomNavigation.selectedItemId = R.id.nav_store
        binding.bottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_store -> true
                R.id.nav_downloads -> {
                    openDownloadsActivity()
                    false
                }
                R.id.nav_images -> {
                    openImagesActivity()
                    false
                }
                R.id.nav_settings -> {
                    openSettingsActivity()
                    false
                }
                else -> false
            }
        }
    }

    private fun openDownloadsActivity() {
        val intent = Intent(this, DownloadActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        startActivity(intent)
    }

    private fun openBrowserActivity(url: String, isDownloadHostingFlow: Boolean = false) {
        val intent = Intent(this, WebViewActivity::class.java).apply {
            if (!isDownloadHostingFlow) {
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            putExtra(WebViewActivity.EXTRA_URL, url)
            putExtra(WebViewActivity.EXTRA_IS_DOWNLOAD_HOSTING_FLOW, isDownloadHostingFlow)
        }
        startActivity(intent)
    }

    private fun openImagesActivity() {
        val intent = Intent(this, ImagesActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        startActivity(intent)
    }

    private fun openSettingsActivity() {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        startActivity(intent)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (binding.storeWebView.canGoBack()) {
                        binding.storeWebView.goBack()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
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
                    val badge = binding.bottomNavigation.getOrCreateBadge(R.id.nav_downloads)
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

    private fun setupStoreTopBar() {
        updateStoreHeader()
        binding.btnStoreRefresh.setOnClickListener {
            binding.storeErrorLayout.visibility = View.GONE
            if (binding.storeWebView.url.isNullOrBlank()) {
                binding.storeWebView.loadUrl(activeStoreUrl)
            } else {
                binding.storeWebView.reload()
            }
        }
        binding.btnStoreMenu.setOnClickListener { anchor ->
            showStoreSwitcherMenu(anchor)
        }
    }

    internal fun showStoreSwitcherMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.store_switcher_menu, popup.menu)
        val isCosmoActive = activeStoreUrl == CosmoWebViewHelper.COSMO_STORE_URL
        popup.menu.findItem(R.id.store_menu_itch)?.isChecked = !isCosmoActive
        popup.menu.findItem(R.id.store_menu_cosmo)?.isChecked = isCosmoActive
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.store_menu_itch -> {
                    switchStore(CosmoWebViewHelper.ITCH_STORE_URL)
                    true
                }
                R.id.store_menu_cosmo -> {
                    switchStore(CosmoWebViewHelper.COSMO_STORE_URL)
                    true
                }
                R.id.store_menu_reload -> {
                    binding.storeErrorLayout.visibility = View.GONE
                    binding.storeWebView.reload()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    internal fun switchStore(storeUrl: String) {
        activeStoreUrl = storeUrl
        binding.storeErrorLayout.visibility = View.GONE
        updateStoreHeader(storeUrl)
        binding.storeWebView.loadUrl(storeUrl)
        val storeLabel = if (storeUrl == CosmoWebViewHelper.COSMO_STORE_URL) {
            getString(R.string.store_name_cosmo)
        } else {
            getString(R.string.store_name_itch)
        }
        Toast.makeText(this, getString(R.string.store_switched_toast, storeLabel), Toast.LENGTH_SHORT).show()
    }

    private fun resolveStoreRootForUrl(url: String?): String {
        val host = runCatching { android.net.Uri.parse(url).host.orEmpty() }.getOrDefault("")
        return if (host.equals(UrlClassifier.COSMO_STORE_HOST, ignoreCase = true) ||
            host.endsWith(".${UrlClassifier.COSMO_STORE_HOST}", ignoreCase = true)
        ) {
            CosmoWebViewHelper.COSMO_STORE_URL
        } else {
            CosmoWebViewHelper.ITCH_STORE_URL
        }
    }

    private fun updateStoreHeader(currentUrl: String? = null) {
        val isCosmo = activeStoreUrl == CosmoWebViewHelper.COSMO_STORE_URL
        binding.storeTitleText.text = if (isCosmo) {
            getString(R.string.store_name_cosmo)
        } else {
            getString(R.string.store_name_itch)
        }
        val subtitleUrl = (currentUrl ?: activeStoreUrl)
            .removePrefix("https://")
            .removePrefix("http://")
            .trimEnd('/')
        binding.storeSubtitleText.text = subtitleUrl
    }

    internal fun getActiveStoreUrl(): String = activeStoreUrl

    companion object {
        const val PREFS_CACHE_SYNC = "cosmo_webview_sync"
        const val KEY_CLEAR_WEBVIEW_CACHE = "clear_webview_cache"
        private const val KEY_ACTIVE_STORE_URL = "active_store_url"
    }
}
