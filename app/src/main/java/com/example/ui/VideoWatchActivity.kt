package com.example.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.DownloadActivity
import com.example.R
import com.example.ad.AdvertisementManager
import com.example.adapter.RecommendedVideoAdapter
import com.example.databinding.ActivityVideoWatchBinding
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadRecord
import com.example.download.VideoDownloadStatus
import com.example.model.Video
import com.example.model.VideoUrlUtils
import com.example.player.VideoPlayerManager
import com.example.repository.AgeVerifyPreferences
import com.example.repository.VideoContentSafetyFilter
import com.example.repository.VideoRepository
import com.example.version.VersionGateBinder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import java.util.Locale

class VideoWatchActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVideoWatchBinding
    private lateinit var playerManager: VideoPlayerManager
    private lateinit var videoDownloadManager: VideoDownloadManager
    private val repository by lazy { VideoRepository.getInstance() }
    private lateinit var recommendedAdapter: RecommendedVideoAdapter

    private lateinit var currentVideo: Video
    private var playbackPositionMs: Long = 0L
    private var playWhenReady: Boolean = true
    private var playbackSpeed: Float = 1.0f
    private var isFullscreen: Boolean = false
    private val reportedViewIds = HashSet<Long>()
    private val likedVideoIds = HashSet<Long>()
    private val gallerySavedNotifiedIds = HashSet<String>()
    private var isLikeRequestInFlight: Boolean = false
    private var isDownloadRequestInFlight: Boolean = false
    private var isCurrentVideoAgeVerified: Boolean = false
    private var resolvedDurationSeconds: Long = 0L

    private val speedOptions = floatArrayOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Proceed with VideoDownloadManager enqueue regardless (app-private dir works even if denied;
        // public Movies/CosmoVideos export requires permission on Android 9 and below)
        launchDownloadAfterAd()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityVideoWatchBinding.inflate(layoutInflater)
        setContentView(binding.root)

        @Suppress("DEPRECATION")
        val initialVideo = if (savedInstanceState != null) {
            savedInstanceState.getSerializable(STATE_VIDEO) as? Video
        } else {
            intent.getSerializableExtra(EXTRA_VIDEO) as? Video
        }
        val initialAgeVerified = savedInstanceState?.getBoolean(STATE_AGE_VERIFIED, false)
            ?: intent.getBooleanExtra(EXTRA_AGE_VERIFIED, false)
        val effectiveAgeVerified = initialAgeVerified || AgeVerifyPreferences.isAdultConfirmed(this)

        if (initialVideo == null ||
            ((initialVideo.requiresAgeVerification || VideoContentSafetyFilter.isRestrictedVideo(initialVideo)) && !effectiveAgeVerified)
        ) {
            finish()
            return
        }

        currentVideo = initialVideo
        isCurrentVideoAgeVerified = effectiveAgeVerified
        if (savedInstanceState != null) {
            playbackPositionMs = savedInstanceState.getLong(STATE_POSITION_MS, 0L)
            playWhenReady = savedInstanceState.getBoolean(STATE_PLAY_WHEN_READY, true)
            playbackSpeed = savedInstanceState.getFloat(STATE_SPEED, 1.0f)
            isFullscreen = savedInstanceState.getBoolean(STATE_FULLSCREEN, false)
            savedInstanceState.getLongArray(STATE_REPORTED_VIEWS)?.forEach { reportedViewIds.add(it) }
            savedInstanceState.getLongArray(STATE_LIKED_IDS)?.forEach { likedVideoIds.add(it) }
        }

        playerManager = VideoPlayerManager(this)
        videoDownloadManager = VideoDownloadManager.getInstance(this)

        applyWindowInsets()
        setupControls()
        setupRecommendedRecycler()
        setupBackNavigation()
        observeVideoDownloads()

        bindAndPlayVideo(currentVideo, resetPosition = (savedInstanceState == null))
        if (isFullscreen) {
            applyFullscreenUi(true)
        }
        VersionGateBinder.bind(this) { blocked ->
            if (blocked) {
                playerManager.pause()
                if (currentVideo.isEmbedOnly()) {
                    binding.watchEmbedWebView.onPause()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val mediaUrl = currentVideo.videoUrl
        if (!currentVideo.isEmbedOnly() && VideoUrlUtils.isValidHttpsUrl(mediaUrl)) {
            prepareNativePlayer(mediaUrl!!)
        }
    }

    override fun onResume() {
        super.onResume()
        if (currentVideo.isEmbedOnly()) {
            binding.watchEmbedWebView.onResume()
        }
        videoDownloadManager.refreshDownloads()
    }

    override fun onPause() {
        playbackPositionMs = playerManager.currentPositionMs()
        playWhenReady = playerManager.isPlayWhenReady()
        if (currentVideo.isEmbedOnly()) {
            binding.watchEmbedWebView.onPause()
        }
        super.onPause()
    }

    override fun onStop() {
        playbackPositionMs = playerManager.currentPositionMs()
        playWhenReady = playerManager.isPlayWhenReady()
        playerManager.pause()
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyFullscreenUi(isFullscreen)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::currentVideo.isInitialized) {
            outState.putSerializable(STATE_VIDEO, currentVideo)
        }
        outState.putBoolean(STATE_AGE_VERIFIED, isCurrentVideoAgeVerified)
        outState.putLong(STATE_POSITION_MS, playerManager.currentPositionMs().coerceAtLeast(playbackPositionMs))
        outState.putBoolean(STATE_PLAY_WHEN_READY, playerManager.isPlayWhenReady())
        outState.putFloat(STATE_SPEED, playbackSpeed)
        outState.putBoolean(STATE_FULLSCREEN, isFullscreen)
        outState.putLongArray(STATE_REPORTED_VIEWS, reportedViewIds.toLongArray())
        outState.putLongArray(STATE_LIKED_IDS, likedVideoIds.toLongArray())
    }

    override fun onDestroy() {
        if (::playerManager.isInitialized) {
            playerManager.release()
        }
        if (::binding.isInitialized) {
            binding.watchEmbedWebView.destroy()
        }
        super.onDestroy()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.watchRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val params = binding.watchTopInsetSpacer.layoutParams
            params.height = if (isFullscreen) 0 else systemBars.top
            binding.watchTopInsetSpacer.layoutParams = params

            binding.watchDetailsScroll.updatePadding(bottom = systemBars.bottom)
            insets
        }
    }

    private fun setupControls() {
        binding.watchBackButton.setOnClickListener {
            if (isFullscreen) {
                toggleFullscreen(false)
            } else {
                finish()
            }
        }

        binding.watchFullscreenButton.setOnClickListener {
            toggleFullscreen(!isFullscreen)
        }

        binding.watchSpeedButton.setOnClickListener {
            showSpeedDialog()
        }

        binding.watchPlayerRetryButton.setOnClickListener {
            binding.watchPlayerErrorLayout.visibility = View.GONE
            if (currentVideo.isEmbedOnly()) {
                currentVideo.embedUrl?.let { loadSafeEmbedUrl(it) }
            } else {
                binding.watchPlayerBuffering.visibility = View.VISIBLE
                playerManager.retry()
            }
        }

        binding.watchLikeButton.setOnClickListener {
            handleLikeClick()
        }

        binding.watchDownloadButton.setOnClickListener {
            handleDownloadClick()
        }
    }

    private fun setupRecommendedRecycler() {
        recommendedAdapter = RecommendedVideoAdapter { selectedVideo ->
            if (selectedVideo.id == currentVideo.id) return@RecommendedVideoAdapter
            val isRestricted = selectedVideo.requiresAgeVerification ||
                VideoContentSafetyFilter.isRestrictedVideo(selectedVideo)
            val adultConfirmed = AgeVerifyPreferences.isAdultConfirmed(this)
            if (isRestricted && !adultConfirmed) {
                return@RecommendedVideoAdapter
            }
            startActivity(
                createIntent(
                    context = this,
                    video = selectedVideo,
                    ageVerified = isRestricted && adultConfirmed
                )
            )
        }
        binding.watchRelatedRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.watchRelatedRecyclerView.itemAnimator = null
        binding.watchRelatedRecyclerView.adapter = recommendedAdapter
    }

    private fun bindAndPlayVideo(video: Video, resetPosition: Boolean) {
        if ((video.requiresAgeVerification || VideoContentSafetyFilter.isRestrictedVideo(video)) &&
            !isCurrentVideoAgeVerified
        ) {
            finish()
            return
        }

        currentVideo = video
        resolvedDurationSeconds = video.durationSeconds
        if (resetPosition) {
            playbackPositionMs = 0L
            playWhenReady = true
        }

        if (video.hasValidTitle()) {
            binding.watchTitleText.visibility = View.VISIBLE
            binding.watchTitleText.text = video.title
        } else {
            binding.watchTitleText.visibility = View.GONE
            binding.watchTitleText.text = ""
        }

        binding.watchCategoryBadge.apply {
            if (video.categoryName.isNotBlank()) {
                visibility = View.VISIBLE
                text = video.categoryName
            } else {
                visibility = View.GONE
            }
        }

        if (video.description.isNotBlank()) {
            binding.watchDescriptionDivider.visibility = View.VISIBLE
            binding.watchDescriptionText.visibility = View.VISIBLE
            binding.watchDescriptionText.text = video.description
        } else {
            binding.watchDescriptionDivider.visibility = View.GONE
            binding.watchDescriptionText.visibility = View.GONE
            binding.watchDescriptionText.text = ""
        }

        updateMetaInfoLine()
        updateLikeButtonUi()
        updateSpeedButtonLabel()
        updateDownloadButtonState(videoDownloadManager.downloads.value)

        binding.watchPlayerErrorLayout.visibility = View.GONE
        binding.watchPlayerBuffering.visibility = View.GONE

        if (video.isEmbedOnly()) {
            playerManager.release()
            binding.watchPlayerView.visibility = View.GONE
            binding.watchSpeedButton.visibility = View.GONE
            binding.watchEmbedWebView.visibility = View.VISIBLE
            loadSafeEmbedUrl(video.embedUrl!!)
        } else if (VideoUrlUtils.isValidHttpsUrl(video.videoUrl)) {
            binding.watchEmbedWebView.loadUrl("about:blank")
            binding.watchEmbedWebView.visibility = View.GONE
            binding.watchPlayerView.visibility = View.VISIBLE
            binding.watchSpeedButton.visibility = View.VISIBLE
            prepareNativePlayer(video.videoUrl!!)
        } else {
            binding.watchPlayerView.visibility = View.GONE
            binding.watchEmbedWebView.visibility = View.GONE
            binding.watchPlayerErrorLayout.visibility = View.VISIBLE
        }

        recordViewIfNeeded(video.id)
        loadRecommendedVideos(video)
    }

    private fun prepareNativePlayer(mediaUrl: String) {
        playerManager.attachAndPrepare(
            playerView = binding.watchPlayerView,
            mediaUrl = mediaUrl,
            playWhenReady = playWhenReady,
            seekPositionMs = playbackPositionMs,
            speed = playbackSpeed,
            listener = object : VideoPlayerManager.Callbacks {
                override fun onBufferingChanged(isBuffering: Boolean) {
                    binding.watchPlayerBuffering.visibility =
                        if (isBuffering) View.VISIBLE else View.GONE
                }

                override fun onPlaybackError(message: String) {
                    binding.watchPlayerBuffering.visibility = View.GONE
                    binding.watchPlayerErrorText.text =
                        "${getString(R.string.videos_player_error)}\n($message)"
                    binding.watchPlayerErrorLayout.visibility = View.VISIBLE
                }

                override fun onDurationResolved(durationMs: Long) {
                    val secs = (durationMs / 1000L).coerceAtLeast(0L)
                    if (secs > 0L && resolvedDurationSeconds <= 0L) {
                        resolvedDurationSeconds = secs
                        updateMetaInfoLine()
                    }
                }
            }
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun loadSafeEmbedUrl(embedUrl: String) {
        if (!VideoUrlUtils.isValidHttpsUrl(embedUrl)) {
            binding.watchPlayerErrorLayout.visibility = View.VISIBLE
            return
        }
        val settings = binding.watchEmbedWebView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.setSupportMultipleWindows(false)
        settings.allowFileAccess = false
        settings.allowContentAccess = false

        binding.watchEmbedWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val target = request?.url?.toString().orEmpty()
                return !VideoUrlUtils.isValidHttpsUrl(target)
            }
        }
        binding.watchEmbedWebView.loadUrl(embedUrl)
    }

    private fun showSpeedDialog() {
        val labels = speedOptions.map {
            val formatted = if (it == 1.0f) "1.0" else it.toString()
            getString(R.string.videos_player_speed_value, formatted)
        }.toTypedArray()
        val checkedIdx = speedOptions.indexOfFirst { it == playbackSpeed }.coerceAtLeast(1)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.videos_player_speed)
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                playbackSpeed = speedOptions[which]
                playerManager.setPlaybackSpeed(playbackSpeed)
                updateSpeedButtonLabel()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun updateSpeedButtonLabel() {
        val formatted = if (playbackSpeed == 1.0f) "1.0" else playbackSpeed.toString()
        binding.watchSpeedButton.text = getString(R.string.videos_player_speed_value, formatted)
    }

    private fun toggleFullscreen(enable: Boolean) {
        isFullscreen = enable
        requestedOrientation = if (enable) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        applyFullscreenUi(enable)
    }

    private fun applyFullscreenUi(enable: Boolean) {
        val windowController = WindowCompat.getInsetsController(window, binding.watchRoot)
        windowController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        val constraintSet = ConstraintSet()
        constraintSet.clone(binding.watchRoot)

        if (enable) {
            constraintSet.setVisibility(R.id.watchTopInsetSpacer, View.GONE)
            constraintSet.setVisibility(R.id.watchDetailsScroll, View.GONE)
            constraintSet.setDimensionRatio(R.id.watchPlayerContainer, null)
            constraintSet.connect(R.id.watchPlayerContainer, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            constraintSet.connect(R.id.watchPlayerContainer, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
            constraintSet.connect(R.id.watchPlayerContainer, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            constraintSet.connect(R.id.watchPlayerContainer, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        } else {
            constraintSet.setVisibility(R.id.watchTopInsetSpacer, View.VISIBLE)
            constraintSet.setVisibility(R.id.watchDetailsScroll, View.VISIBLE)
            constraintSet.clear(R.id.watchPlayerContainer, ConstraintSet.BOTTOM)
            constraintSet.connect(R.id.watchPlayerContainer, ConstraintSet.TOP, R.id.watchTopInsetSpacer, ConstraintSet.BOTTOM)
            constraintSet.connect(R.id.watchPlayerContainer, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
            constraintSet.connect(R.id.watchPlayerContainer, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
            constraintSet.setDimensionRatio(R.id.watchPlayerContainer, "16:9")
        }
        constraintSet.applyTo(binding.watchRoot)

        if (enable) {
            windowController.hide(WindowInsetsCompat.Type.systemBars())
            binding.watchTopInsetSpacer.visibility = View.GONE
            binding.watchDetailsScroll.visibility = View.GONE
            binding.watchFullscreenButton.setImageResource(R.drawable.ic_fullscreen_exit)
        } else {
            windowController.show(WindowInsetsCompat.Type.systemBars())
            binding.watchTopInsetSpacer.visibility = View.VISIBLE
            binding.watchDetailsScroll.visibility = View.VISIBLE
            binding.watchFullscreenButton.setImageResource(R.drawable.ic_fullscreen)
        }
    }

    private fun recordViewIfNeeded(videoId: Long) {
        if (videoId <= 0L || !reportedViewIds.add(videoId)) return
        lifecycleScope.launch {
            val updatedViews = repository.recordVideoView(videoId)
            if (updatedViews != null && ::currentVideo.isInitialized && currentVideo.id == videoId) {
                currentVideo = currentVideo.copy(views = updatedViews)
                updateMetaInfoLine()
            }
        }
    }

    private fun handleLikeClick() {
        if (isLikeRequestInFlight) return
        val targetId = currentVideo.id
        isLikeRequestInFlight = true
        binding.watchLikeButton.isEnabled = false

        lifecycleScope.launch {
            val updatedLikes = repository.likeVideo(targetId)
            isLikeRequestInFlight = false
            binding.watchLikeButton.isEnabled = true

            if (updatedLikes != null && currentVideo.id == targetId) {
                likedVideoIds.add(targetId)
                currentVideo = currentVideo.copy(likes = updatedLikes)
                updateLikeButtonUi()
            } else if (currentVideo.id == targetId) {
                likedVideoIds.add(targetId)
                currentVideo = currentVideo.copy(likes = currentVideo.likes + 1L)
                updateLikeButtonUi()
            }
        }
    }

    private fun updateLikeButtonUi() {
        val isLiked = currentVideo.id in likedVideoIds
        binding.watchLikeButton.text = getString(R.string.videos_likes_format, currentVideo.formattedLikes())
        binding.watchLikeButton.setIconResource(
            if (isLiked) R.drawable.ic_thumb_up_filled else R.drawable.ic_thumb_up
        )
    }

    private fun updateMetaInfoLine() {
        val parts = ArrayList<String>(3)
        parts.add(getString(R.string.videos_views_format, currentVideo.formattedViews()))
        val duration = currentVideo.formattedDuration().ifBlank {
            Video.formatDuration(resolvedDurationSeconds)
        }
        if (duration.isNotBlank()) parts.add(duration)
        val date = currentVideo.formattedDate()
        if (date.isNotBlank()) parts.add(date)
        binding.watchMetaInfoText.text = parts.joinToString(" • ")
    }

    private fun loadRecommendedVideos(video: Video) {
        lifecycleScope.launch {
            val recommended = repository.getRelatedVideos(video, limit = 10)
            if (::currentVideo.isInitialized && currentVideo.id == video.id) {
                recommendedAdapter.submitList(recommended)
                val visible = if (recommended.isEmpty()) View.GONE else View.VISIBLE
                binding.watchRelatedHeader.visibility = visible
                binding.watchRelatedRecyclerView.visibility = visible
            }
        }
    }

    private fun observeVideoDownloads() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                videoDownloadManager.downloads.collect { list ->
                    if (::currentVideo.isInitialized) {
                        updateDownloadButtonState(list)
                    }
                }
            }
        }
    }

    private fun updateDownloadButtonState(records: List<VideoDownloadRecord>) {
        val authorizedUrl = currentVideo.resolveAuthorizedDownloadUrl(ageVerified = isCurrentVideoAgeVerified)
        if (authorizedUrl == null) {
            binding.watchDownloadButton.isEnabled = false
            binding.watchDownloadButton.alpha = 0.35f
            binding.watchDownloadButton.setIconResource(R.drawable.ic_download)
            binding.watchDownloadButton.contentDescription = getString(R.string.videos_download_unavailable)
            binding.watchDownloadStatusText.visibility = View.GONE
            return
        }

        val matchingRecord = records.firstOrNull { it.videoId == currentVideo.id }
        binding.watchDownloadButton.isEnabled = !isDownloadRequestInFlight
        binding.watchDownloadButton.alpha = if (isDownloadRequestInFlight) 0.5f else 1.0f
        binding.watchDownloadButton.contentDescription = getString(R.string.videos_download_action)

        when {
            matchingRecord == null -> {
                binding.watchDownloadButton.setIconResource(R.drawable.ic_download)
                binding.watchDownloadStatusText.visibility = View.GONE
            }
            matchingRecord.isFileAvailableOffline -> {
                binding.watchDownloadButton.setIconResource(R.drawable.ic_play_arrow)
                binding.watchDownloadButton.contentDescription = getString(R.string.action_play_video)
                binding.watchDownloadStatusText.visibility = View.VISIBLE
                val galleryPath = matchingRecord.galleryDisplayPath
                binding.watchDownloadStatusText.text = if (!galleryPath.isNullOrBlank()) {
                    getString(R.string.videos_download_saved_gallery, galleryPath)
                } else {
                    String.format(
                        Locale.US,
                        "%s • %s",
                        getString(R.string.status_completed_file),
                        matchingRecord.formattedSizeProgress(this)
                    )
                }
                if (!galleryPath.isNullOrBlank() && gallerySavedNotifiedIds.add(matchingRecord.id)) {
                    Snackbar.make(
                        binding.watchRoot,
                        getString(R.string.videos_download_saved_gallery, galleryPath),
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            }
            matchingRecord.status == VideoDownloadStatus.PENDING ||
                matchingRecord.status == VideoDownloadStatus.RUNNING ||
                matchingRecord.status == VideoDownloadStatus.PAUSED -> {
                binding.watchDownloadButton.isEnabled = false
                binding.watchDownloadButton.alpha = 0.5f
                binding.watchDownloadButton.setIconResource(R.drawable.ic_download)
                binding.watchDownloadStatusText.visibility = View.VISIBLE
                binding.watchDownloadStatusText.text = String.format(
                    Locale.US,
                    "%s (%d%%) • %s",
                    getString(R.string.status_running),
                    matchingRecord.progressPercent,
                    matchingRecord.formattedSizeProgress(this)
                )
            }
            matchingRecord.status == VideoDownloadStatus.FAILED -> {
                binding.watchDownloadButton.setIconResource(R.drawable.ic_retry)
                binding.watchDownloadStatusText.visibility = View.VISIBLE
                binding.watchDownloadStatusText.text = matchingRecord.failureReason
                    ?: getString(R.string.status_failed)
            }
            else -> {
                binding.watchDownloadButton.setIconResource(R.drawable.ic_download)
                binding.watchDownloadStatusText.visibility = View.GONE
            }
        }
    }

    private fun handleDownloadClick() {
        val existingOffline = videoDownloadManager.downloads.value.firstOrNull {
            it.videoId == currentVideo.id && it.isFileAvailableOffline
        }
        if (existingOffline != null) {
            if (!videoDownloadManager.openCompletedVideo(this, existingOffline)) {
                Snackbar.make(binding.watchRoot, R.string.video_open_error, Snackbar.LENGTH_LONG).show()
            }
            return
        }

        if (isDownloadRequestInFlight) return
        if (currentVideo.resolveAuthorizedDownloadUrl(ageVerified = isCurrentVideoAgeVerified) == null) {
            Snackbar.make(
                binding.watchRoot,
                R.string.videos_download_unavailable_reason,
                Snackbar.LENGTH_LONG
            ).show()
            return
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }

        launchDownloadAfterAd()
    }

    private fun launchDownloadAfterAd() {
        AdvertisementManager.getInstance(this).runWithDownloadAd(this) {
            startAuthorizedVideoDownload()
        }
    }

    private fun startAuthorizedVideoDownload() {
        requestNotificationPermissionIfNeeded()
        isDownloadRequestInFlight = true
        binding.watchDownloadButton.isEnabled = false
        binding.watchDownloadButton.alpha = 0.5f
        binding.watchDownloadStatusText.visibility = View.VISIBLE
        binding.watchDownloadStatusText.setText(R.string.videos_download_checking)

        lifecycleScope.launch {
            val result = videoDownloadManager.inspectAndEnqueueVideoDownload(
                video = currentVideo,
                ageVerified = isCurrentVideoAgeVerified
            )
            isDownloadRequestInFlight = false
            updateDownloadButtonState(videoDownloadManager.downloads.value)

            when (result) {
                is VideoDownloadManager.EnqueueResult.Started -> {
                    Snackbar.make(
                        binding.watchRoot,
                        getString(R.string.videos_download_started, result.record.title),
                        Snackbar.LENGTH_LONG
                    ).setAction(R.string.download_open_manager) {
                        startActivity(
                            Intent(this@VideoWatchActivity, DownloadActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                putExtra(DownloadActivity.EXTRA_INITIAL_TAB, DownloadActivity.TAB_VIDEOS)
                            }
                        )
                    }.show()
                }
                is VideoDownloadManager.EnqueueResult.AlreadyExists -> {
                    startActivity(
                        Intent(this@VideoWatchActivity, DownloadActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                            putExtra(DownloadActivity.EXTRA_INITIAL_TAB, DownloadActivity.TAB_VIDEOS)
                        }
                    )
                }
                is VideoDownloadManager.EnqueueResult.Unavailable -> {
                    binding.watchDownloadStatusText.visibility = View.VISIBLE
                    binding.watchDownloadStatusText.text = result.reason
                    Snackbar.make(binding.watchRoot, result.reason, Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isFullscreen) {
                        toggleFullscreen(false)
                    } else {
                        finish()
                    }
                }
            }
        )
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
        const val EXTRA_VIDEO = "extra_video"
        const val EXTRA_AGE_VERIFIED = "extra_age_verified"

        private const val STATE_VIDEO = "state_video"
        private const val STATE_AGE_VERIFIED = "state_age_verified"
        private const val STATE_POSITION_MS = "state_position_ms"
        private const val STATE_PLAY_WHEN_READY = "state_play_when_ready"
        private const val STATE_SPEED = "state_speed"
        private const val STATE_FULLSCREEN = "state_fullscreen"
        private const val STATE_REPORTED_VIEWS = "state_reported_views"
        private const val STATE_LIKED_IDS = "state_liked_ids"

        fun createIntent(context: Context, video: Video, ageVerified: Boolean = false): Intent {
            return Intent(context, VideoWatchActivity::class.java).apply {
                putExtra(EXTRA_VIDEO, video)
                putExtra(EXTRA_AGE_VERIFIED, ageVerified)
            }
        }
    }
}
