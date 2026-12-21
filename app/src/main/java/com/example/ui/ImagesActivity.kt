package com.example.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.DownloadActivity
import com.example.DownloadManagerHelper
import com.example.DownloadStatus
import com.example.MainActivity
import com.example.R
import com.example.SettingsActivity
import com.example.databinding.ActivityImagesBinding
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadStatus
import com.example.version.VersionGateBinder
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class ImagesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityImagesBinding
    private lateinit var downloadHelper: DownloadManagerHelper
    private lateinit var videoDownloadManager: VideoDownloadManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityImagesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        downloadHelper = DownloadManagerHelper.getInstance(this)
        videoDownloadManager = VideoDownloadManager.getInstance(this)

        applyWindowInsets()
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.imagesFragmentContainer, ImagesFragment())
                .commit()
        }
        setupBottomNavigation()
        setupBackNavigation()
        observeDownloadsBadge()
        VersionGateBinder.bind(this)
    }

    override fun onResume() {
        super.onResume()
        if (binding.imagesBottomNavigation.selectedItemId != R.id.nav_images) {
            binding.imagesBottomNavigation.selectedItemId = R.id.nav_images
        }
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.imagesActivityRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val params = binding.imagesTopInsetSpacer.layoutParams
            params.height = systemBars.top
            binding.imagesTopInsetSpacer.layoutParams = params

            binding.imagesBottomNavigation.updatePadding(bottom = systemBars.bottom)
            insets
        }
    }

    private fun setupBottomNavigation() {
        binding.imagesBottomNavigation.selectedItemId = R.id.nav_images
        binding.imagesBottomNavigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_store -> {
                    navigateToStore()
                    false
                }
                R.id.nav_downloads -> {
                    startActivity(Intent(this, DownloadActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    })
                    false
                }
                R.id.nav_images -> true
                R.id.nav_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    })
                    false
                }
                else -> false
            }
        }
    }

    private fun navigateToStore() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        })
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

    private fun observeDownloadsBadge() {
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
                    val badge = binding.imagesBottomNavigation.getOrCreateBadge(R.id.nav_downloads)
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
}
