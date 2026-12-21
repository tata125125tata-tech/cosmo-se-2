package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.ad.AdvertisementManager
import com.example.databinding.ActivityDownloadsBinding
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadStatus
import com.example.ui.VideoDownloadsFragment
import com.example.ui.ImagesActivity
import com.example.version.VersionGateBinder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DownloadActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDownloadsBinding
    private lateinit var downloadHelper: DownloadManagerHelper
    private lateinit var videoDownloadManager: VideoDownloadManager
    private lateinit var adapter: DownloadAdapter

    private var activeFilter: FilterTab = FilterTab.ALL
    private var activeSection: String = TAB_APPS
    private var latestDownloads: List<DownloadItem> = emptyList()
    private var pendingInstallItem: DownloadItem? = null
    private var pendingExtractedXapk: XapkInstaller.ExtractedXapk? = null
    private var pendingHighlightDownloadId: Long = -1L
    private var isXapkFlowActive: Boolean = false

    private enum class FilterTab {
        ALL, ACTIVE, COMPLETED, FAILED
    }

    private val unknownSourcesPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val pending = pendingInstallItem
        pendingInstallItem = null
        if (pending != null && InstallHelper.canRequestPackageInstalls(this)) {
            triggerInstall(pending)
        } else {
            AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_APK)
            if (!isXapkFlowActive) {
                AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_XAPK)
            }
        }
    }

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val extracted = pendingExtractedXapk
        pendingExtractedXapk = null
        if (extracted != null) {
            if (granted) {
                handleExtractedXapkInstallation(extracted)
            } else {
                proceedWithXapkApksOnly(extracted)
            }
        } else {
            finishXapkInstallFlow()
        }
    }

    private val obbSafFolderLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        val extracted = pendingExtractedXapk
        pendingExtractedXapk = null
        if (uri != null) {
            ObbManager.saveSafTreeUri(this, uri)
        }
        if (extracted != null) {
            handleExtractedXapkInstallation(extracted)
        } else {
            finishXapkInstallFlow()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityDownloadsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        downloadHelper = DownloadManagerHelper.getInstance(this)
        videoDownloadManager = VideoDownloadManager.getInstance(this)
        pendingHighlightDownloadId = intent.getLongExtra(EXTRA_HIGHLIGHT_DOWNLOAD_ID, -1L)
        activeSection = savedInstanceState?.getString(STATE_ACTIVE_SECTION)
            ?: intent.getStringExtra(EXTRA_INITIAL_TAB)
            ?: TAB_APPS

        applyWindowInsets()
        setupSectionTabs()
        setupRecyclerView()
        setupFiltersAndActions()
        setupBottomNavigation()
        setupBackNavigation()
        observeDownloads()

        showSection(activeSection)
        VersionGateBinder.bind(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ACTIVE_SECTION, activeSection)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val requestedTab = intent.getStringExtra(EXTRA_INITIAL_TAB)
        val highlightId = intent.getLongExtra(EXTRA_HIGHLIGHT_DOWNLOAD_ID, -1L)
        if (highlightId > 0L) {
            showSection(TAB_APPS)
            pendingHighlightDownloadId = highlightId
            activeFilter = FilterTab.ALL
            binding.chipAll.isChecked = true
            renderFilteredList()
        } else if (requestedTab == TAB_VIDEOS || requestedTab == TAB_APPS) {
            showSection(requestedTab)
        }
    }

    override fun onResume() {
        super.onResume()
        downloadHelper.refreshDownloads()
        videoDownloadManager.refreshDownloads()
        if (pendingInstallItem == null) {
            AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_APK)
        }
        if (!isXapkFlowActive && pendingExtractedXapk == null) {
            AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_XAPK)
        }
        if (binding.downloadsBottomNavigation.selectedItemId != R.id.nav_downloads) {
            binding.downloadsBottomNavigation.selectedItemId = R.id.nav_downloads
        }
    }

    override fun onDestroy() {
        val adManager = AdvertisementManager.getInstance(this)
        adManager.endInstallationFlow(INSTALL_FLOW_APK)
        adManager.endInstallationFlow(INSTALL_FLOW_XAPK)
        super.onDestroy()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.downloadsRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.downloadsToolbar.updatePadding(top = systemBars.top)
            binding.downloadsBottomNavigation.updatePadding(bottom = systemBars.bottom)
            insets
        }
    }

    private fun setupRecyclerView() {
        adapter = DownloadAdapter(
            onPause = { item ->
                downloadHelper.pauseDownload(item.id)
            },
            onResume = { item ->
                downloadHelper.resumeDownload(item.id)
            },
            onCancel = { item ->
                downloadHelper.cancelDownload(item.id)
            },
            onRetry = { item ->
                AdvertisementManager.getInstance(this).runWithDownloadAd(this) {
                    lifecycleScope.launch {
                        val result = downloadHelper.retryDownload(item.id)
                        if (result is DownloadManagerHelper.EnqueueResult.Unsupported) {
                            Snackbar.make(
                                binding.downloadsRoot,
                                result.reason,
                                Snackbar.LENGTH_LONG
                            ).setAnchorView(binding.downloadsBottomNavigation).show()
                        }
                    }
                }
            },
            onInstall = { item ->
                triggerInstall(item)
            },
            onDelete = { item ->
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.delete_download_title)
                    .setMessage(getString(R.string.delete_download_message, item.displayGameName))
                    .setPositiveButton(R.string.action_delete) { _, _ ->
                        downloadHelper.deleteDownload(item.id, deleteLocalFile = true)
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
        )
        binding.downloadsRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.downloadsRecyclerView.adapter = adapter
        binding.downloadsRecyclerView.itemAnimator = null
    }

    private fun setupFiltersAndActions() {
        binding.downloadsSwipeRefresh.setColorSchemeResources(R.color.cosmo_primary)
        binding.downloadsSwipeRefresh.setOnRefreshListener {
            downloadHelper.refreshDownloads()
            binding.downloadsSwipeRefresh.isRefreshing = false
        }

        binding.clearCompletedButton.setOnClickListener {
            downloadHelper.clearCompleted()
        }

        binding.emptyBrowseStoreButton.setOnClickListener {
            navigateToStore()
        }

        binding.downloadsFilterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.chipAll
            activeFilter = when (checkedId) {
                R.id.chipActive -> FilterTab.ACTIVE
                R.id.chipCompleted -> FilterTab.COMPLETED
                R.id.chipFailed -> FilterTab.FAILED
                else -> FilterTab.ALL
            }
            renderFilteredList()
        }
    }

    private fun setupSectionTabs() {
        binding.downloadsSectionToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val nextTab = if (checkedId == R.id.tabVideosButton) TAB_VIDEOS else TAB_APPS
            if (nextTab != activeSection) {
                showSection(nextTab)
            }
        }
    }

    private fun showSection(section: String) {
        activeSection = if (section == TAB_VIDEOS) TAB_VIDEOS else TAB_APPS
        val showingVideos = activeSection == TAB_VIDEOS

        val expectedButton = if (showingVideos) R.id.tabVideosButton else R.id.tabAppsButton
        if (binding.downloadsSectionToggle.checkedButtonId != expectedButton) {
            binding.downloadsSectionToggle.check(expectedButton)
        }

        binding.clearCompletedButton.visibility = if (showingVideos) View.GONE else View.VISIBLE
        binding.downloadsHeaderPanel.visibility = if (showingVideos) View.GONE else View.VISIBLE
        binding.downloadsSwipeRefresh.visibility = if (showingVideos) View.GONE else View.VISIBLE
        binding.videoDownloadsContainer.visibility = if (showingVideos) View.VISIBLE else View.GONE

        if (showingVideos && supportFragmentManager.findFragmentByTag(TAG_VIDEO_DOWNLOADS) == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.videoDownloadsContainer, VideoDownloadsFragment(), TAG_VIDEO_DOWNLOADS)
                .commit()
        }
    }

    private fun observeDownloads() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(downloadHelper.downloads, videoDownloadManager.downloads) { apps, videos ->
                    apps to videos
                }.collect { (apps, videos) ->
                    latestDownloads = apps
                    updateSummary(apps, videos.count {
                        it.status == VideoDownloadStatus.PENDING ||
                            it.status == VideoDownloadStatus.RUNNING ||
                            it.status == VideoDownloadStatus.PAUSED
                    })
                    renderFilteredList()
                }
            }
        }
    }

    private fun updateSummary(list: List<DownloadItem>, activeVideoDownloads: Int) {
        val activeApps = list.count {
            it.status == DownloadStatus.PENDING ||
                it.status == DownloadStatus.RUNNING ||
                it.status == DownloadStatus.PAUSED
        }
        val completedCount = list.count {
            it.status == DownloadStatus.SUCCESSFUL && it.isFileAvailableOffline
        }
        val totalStorageStr = Formatter.formatShortFileSize(
            this,
            downloadHelper.getTotalStorageBytes()
        )
        binding.downloadsSummaryText.text = getString(
            R.string.downloads_summary_format,
            activeApps,
            completedCount,
            totalStorageStr
        )

        val totalActiveBadge = activeApps + activeVideoDownloads
        val badge = binding.downloadsBottomNavigation.getOrCreateBadge(R.id.nav_downloads)
        if (totalActiveBadge > 0) {
            badge.isVisible = true
            badge.number = totalActiveBadge
        } else {
            badge.isVisible = false
        }
    }

    private fun renderFilteredList() {
        val filtered = when (activeFilter) {
            FilterTab.ALL -> latestDownloads
            FilterTab.ACTIVE -> latestDownloads.filter {
                it.status == DownloadStatus.PENDING ||
                    it.status == DownloadStatus.RUNNING ||
                    it.status == DownloadStatus.PAUSED
            }
            FilterTab.COMPLETED -> latestDownloads.filter {
                it.status == DownloadStatus.SUCCESSFUL
            }
            FilterTab.FAILED -> latestDownloads.filter {
                it.status == DownloadStatus.FAILED ||
                    it.status == DownloadStatus.CANCELLED ||
                    it.isMissingCompletedFile
            }
        }

        adapter.submitList(filtered)
        binding.downloadsEmptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.downloadsRecyclerView.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE

        val targetId = pendingHighlightDownloadId
        if (targetId > 0L) {
            val targetIndex = filtered.indexOfFirst { it.id == targetId }
            if (targetIndex >= 0) {
                pendingHighlightDownloadId = -1L
                binding.downloadsRecyclerView.post {
                    binding.downloadsRecyclerView.smoothScrollToPosition(targetIndex)
                }
            }
        }
    }

    private fun triggerInstall(item: DownloadItem) {
        if (!item.isFileAvailableOffline) {
            AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_APK)
            showErrorDialog(getString(R.string.install_invalid_apk))
            return
        }

        if (item.format == DownloadFormat.XAPK || item.fileName.endsWith(".xapk", ignoreCase = true)) {
            triggerXapkInstall(item)
            return
        }

        val adManager = AdvertisementManager.getInstance(this)
        adManager.beginInstallationFlow(INSTALL_FLOW_APK)
        when (val result = InstallHelper.launchApkInstaller(this, item)) {
            is InstallHelper.InstallLaunchResult.Launched -> Unit
            is InstallHelper.InstallLaunchResult.NeedsUnknownAppPermission -> {
                requestUnknownAppSources(item, result.settingsIntent)
            }
            is InstallHelper.InstallLaunchResult.Error -> {
                adManager.endInstallationFlow(INSTALL_FLOW_APK)
                showErrorDialog(result.message)
            }
        }
    }

    private fun triggerXapkInstall(item: DownloadItem) {
        if (!InstallHelper.canRequestPackageInstalls(this)) {
            AdvertisementManager.getInstance(this).beginInstallationFlow(INSTALL_FLOW_APK)
            requestUnknownAppSources(item, InstallHelper.createUnknownAppSourcesIntent(this))
            return
        }

        isXapkFlowActive = true
        AdvertisementManager.getInstance(this).beginInstallationFlow(INSTALL_FLOW_XAPK)

        val progressBar = Snackbar.make(
            binding.downloadsRoot,
            R.string.install_xapk_preparing,
            Snackbar.LENGTH_SHORT
        ).setAnchorView(binding.downloadsBottomNavigation)
        progressBar.show()

        lifecycleScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                XapkInstaller.extractAndValidate(this@DownloadActivity, item.localFilePath)
            }
            when (prepared) {
                is XapkInstaller.PrepareResult.Ready -> {
                    handleExtractedXapkInstallation(prepared.extracted)
                }
                is XapkInstaller.PrepareResult.Error -> {
                    finishXapkInstallFlow()
                    showErrorDialog(prepared.message)
                }
            }
        }
    }

    private fun handleExtractedXapkInstallation(extracted: XapkInstaller.ExtractedXapk) {
        if (extracted.obbFiles.isEmpty()) {
            proceedWithXapkApksOnly(extracted)
            return
        }

        lifecycleScope.launch {
            val obbResult = withContext(Dispatchers.IO) {
                ObbManager.installObbFiles(
                    this@DownloadActivity,
                    extracted.packageName,
                    extracted.obbFiles
                )
            }
            when (obbResult) {
                is ObbManager.ObbInstallResult.Copied,
                is ObbManager.ObbInstallResult.NotRequired -> {
                    proceedWithXapkApksOnly(extracted)
                }
                is ObbManager.ObbInstallResult.NeedsLegacyStoragePermission -> {
                    pendingExtractedXapk = extracted
                    legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
                is ObbManager.ObbInstallResult.NeedsSafFolderPermission -> {
                    pendingExtractedXapk = extracted
                    val baseMessage = getString(
                        R.string.install_xapk_obb_restricted,
                        obbResult.packageName,
                        Build.VERSION.RELEASE
                    )
                    val fullMessage = if (DeviceCompatibilityHelper.isMiuiOrHyperOs()) {
                        "$baseMessage\n\n${getString(R.string.install_xapk_obb_redmi_note)}"
                    } else {
                        baseMessage
                    }
                    MaterialAlertDialogBuilder(this@DownloadActivity)
                        .setTitle(R.string.settings_obb_support_title)
                        .setMessage(fullMessage)
                        .setPositiveButton(R.string.action_select_obb_folder) { _, _ ->
                            val launched = DeviceCompatibilityHelper.launchSafFolderPicker(
                                obbSafFolderLauncher,
                                ObbManager.createSafObbPickerIntent()
                            )
                            if (!launched) {
                                pendingExtractedXapk = null
                                MaterialAlertDialogBuilder(this@DownloadActivity)
                                    .setTitle(R.string.settings_obb_support_title)
                                    .setMessage(R.string.install_saf_picker_unavailable)
                                    .setPositiveButton(R.string.action_install_apk_only) { _, _ ->
                                        proceedWithXapkApksOnly(extracted)
                                    }
                                    .setNegativeButton(R.string.action_cancel) { _, _ ->
                                        extracted.stagingDir.deleteRecursively()
                                        finishXapkInstallFlow()
                                    }
                                    .setOnCancelListener {
                                        extracted.stagingDir.deleteRecursively()
                                        finishXapkInstallFlow()
                                    }
                                    .show()
                            }
                        }
                        .setNeutralButton(R.string.action_install_apk_only) { _, _ ->
                            pendingExtractedXapk = null
                            proceedWithXapkApksOnly(extracted)
                        }
                        .setNegativeButton(R.string.action_cancel) { _, _ ->
                            pendingExtractedXapk = null
                            extracted.stagingDir.deleteRecursively()
                            finishXapkInstallFlow()
                        }
                        .setOnCancelListener {
                            pendingExtractedXapk = null
                            extracted.stagingDir.deleteRecursively()
                            finishXapkInstallFlow()
                        }
                        .show()
                }
                is ObbManager.ObbInstallResult.Error -> {
                    finishXapkInstallFlow()
                    showErrorDialog(obbResult.message)
                    extracted.stagingDir.deleteRecursively()
                }
            }
        }
    }

    private fun proceedWithXapkApksOnly(extracted: XapkInstaller.ExtractedXapk) {
        val startResult = XapkInstaller.installExtractedApks(
            context = this,
            extracted = extracted
        ) { success, message ->
            runOnUiThread {
                finishXapkInstallFlow()
                if (success) {
                    Snackbar.make(
                        binding.downloadsRoot,
                        message,
                        Snackbar.LENGTH_LONG
                    ).setAnchorView(binding.downloadsBottomNavigation).show()
                } else {
                    showErrorDialog(message)
                }
            }
        }

        when (startResult) {
            is XapkInstaller.SessionStartResult.Started -> Unit
            is XapkInstaller.SessionStartResult.NeedsUnknownAppPermission -> {
                extracted.stagingDir.deleteRecursively()
                if (!DeviceCompatibilityHelper.launchUnknownAppSourcesSettings(
                        this,
                        unknownSourcesPermissionLauncher,
                        startResult.settingsIntent
                    )
                ) {
                    finishXapkInstallFlow()
                    showErrorDialog(getString(R.string.install_launch_error, "Unable to open install permission settings."))
                }
            }
            is XapkInstaller.SessionStartResult.Error -> {
                finishXapkInstallFlow()
                showErrorDialog(startResult.message)
            }
        }
    }

    private fun requestUnknownAppSources(item: DownloadItem, settingsIntent: Intent) {
        pendingInstallItem = item
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.install_permission_title)
            .setMessage(R.string.install_permission_message)
            .setPositiveButton(R.string.action_continue) { _, _ ->
                if (!DeviceCompatibilityHelper.launchUnknownAppSourcesSettings(
                        this,
                        unknownSourcesPermissionLauncher,
                        settingsIntent
                    )
                ) {
                    pendingInstallItem = null
                    AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_APK)
                    showErrorDialog(getString(R.string.install_launch_error, "Unable to open install permission settings."))
                }
            }
            .setNegativeButton(R.string.action_cancel) { _, _ ->
                pendingInstallItem = null
                AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_APK)
            }
            .setOnCancelListener {
                pendingInstallItem = null
                AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_APK)
            }
            .show()
    }

    private fun finishXapkInstallFlow() {
        isXapkFlowActive = false
        AdvertisementManager.getInstance(this).endInstallationFlow(INSTALL_FLOW_XAPK)
    }

    private fun showErrorDialog(message: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.status_failed)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun setupBottomNavigation() {
        binding.downloadsBottomNavigation.selectedItemId = R.id.nav_downloads
        binding.downloadsBottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_store -> {
                    navigateToStore()
                    false
                }
                R.id.nav_downloads -> true
                R.id.nav_images -> {
                    val intent = Intent(this, ImagesActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                    startActivity(intent)
                    false
                }
                R.id.nav_settings -> {
                    val intent = Intent(this, SettingsActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                    startActivity(intent)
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

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isTaskRoot) {
                        navigateToStore()
                    }
                    finish()
                }
            }
        )
    }

    companion object {
        const val EXTRA_HIGHLIGHT_DOWNLOAD_ID = "extra_highlight_download_id"
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
        const val TAB_APPS = "apps"
        const val TAB_VIDEOS = "videos"

        private const val STATE_ACTIVE_SECTION = "state_active_section"
        private const val TAG_VIDEO_DOWNLOADS = "tag_video_downloads"
        private const val INSTALL_FLOW_APK = "install_flow_apk"
        private const val INSTALL_FLOW_XAPK = "install_flow_xapk"
    }
}
