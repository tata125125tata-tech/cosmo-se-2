package com.example

import android.content.Context
import android.content.pm.ActivityInfo
import android.provider.MediaStore
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.example.ad.AdLogger
import com.example.ad.AdWebView
import com.example.ad.AdvertisementManager
import com.example.ad.FullScreenAdActivity
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadRecord
import com.example.download.VideoDownloadStatus
import com.example.download.VideoMediaStoreSaver
import com.example.model.Video
import com.example.model.Comic
import com.example.model.ComicChapter
import com.example.repository.ComicRepository
import com.example.ui.ComicReaderActivity
import com.example.ui.ImagesActivity
import com.example.ui.ImagesFragment
import com.example.version.VersionBlockedDialogFragment
import com.example.version.VersionControlManager
import com.example.version.VersionDisplayMode
import com.example.version.VersionGateState
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.Configuration
import androidx.work.WorkManager
import com.example.adapter.ComicReaderAdapter
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import android.app.Activity
import android.webkit.CookieManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        AdvertisementManager.getInstance(context).resetForTesting()
        VersionControlManager.getInstance(context).resetForTesting()
        ImagesFragment.repositoryProvider = { ComicRepository.getInstance() }
        VideoDownloadManager.gallerySaver = VideoMediaStoreSaver::saveCompletedVideoToGallery
    }

    @After
    fun tearDown() {
        AdvertisementManager.getInstance(context).resetForTesting()
        VersionControlManager.getInstance(context).resetForTesting()
        ImagesFragment.repositoryProvider = { ComicRepository.getInstance() }
        VideoDownloadManager.gallerySaver = VideoMediaStoreSaver::saveCompletedVideoToGallery
    }

    @Test
    fun `read string from context`() {
        assertEquals("COSMO GAME STORE", context.getString(R.string.app_name))
    }

    @Test
    fun `bottom navigation replaces video tab with image tab in exact third position`() {
        val controller = Robolectric.buildActivity(ImagesActivity::class.java)
            .create()
            .start()
            .resume()
        val activity = controller.get()
        val bottomNav = activity.findViewById<BottomNavigationView>(R.id.imagesBottomNavigation)
        val menu = bottomNav.menu

        assertEquals(4, menu.size())
        assertEquals(R.id.nav_store, menu.getItem(0).itemId)
        assertEquals(R.id.nav_downloads, menu.getItem(1).itemId)
        assertEquals(R.id.nav_images, menu.getItem(2).itemId)
        assertEquals("Image", menu.getItem(2).title.toString())
        assertEquals(R.id.nav_settings, menu.getItem(3).itemId)
        assertEquals(R.id.nav_images, bottomNav.selectedItemId)

        controller.pause().stop().destroy()
    }

    @Test
    fun `images activity displays two column comic grid, empty state, and error state`() {
        val sampleComics = listOf(
            Comic(1L, "Cosmic Runner", "https://cdn.example.com/c1.jpg", listOf("Action"), listOf(ComicChapter("Ch 1", listOf("https://cdn.example.com/1.jpg"))), 300L),
            Comic(2L, "Nebula Garden", "https://cdn.example.com/c2.jpg", listOf("Drama"), listOf(ComicChapter("Ch 1", listOf("https://cdn.example.com/2.jpg"))), 200L)
        )
        ImagesFragment.repositoryProvider = { ComicRepository { sampleComics } }

        val gridController = Robolectric.buildActivity(ImagesActivity::class.java)
            .create()
            .start()
            .resume()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val gridActivity = gridController.get()
        val recycler = gridActivity.findViewById<RecyclerView>(R.id.comicsRecyclerView)
        val lm = recycler.layoutManager as GridLayoutManager
        assertEquals(2, lm.spanCount)
        assertEquals(2, recycler.adapter?.itemCount)
        assertEquals(View.GONE, gridActivity.findViewById<View>(R.id.comicsEmptyLayout).visibility)
        assertEquals(View.GONE, gridActivity.findViewById<View>(R.id.comicsErrorLayout).visibility)
        gridController.pause().stop().destroy()

        ImagesFragment.repositoryProvider = { ComicRepository { emptyList() } }
        val emptyController = Robolectric.buildActivity(ImagesActivity::class.java)
            .create()
            .start()
            .resume()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, emptyController.get().findViewById<View>(R.id.comicsEmptyLayout).visibility)
        emptyController.pause().stop().destroy()

        ImagesFragment.repositoryProvider = { ComicRepository { throw IllegalStateException("Network offline") } }
        val errorController = Robolectric.buildActivity(ImagesActivity::class.java)
            .create()
            .start()
            .resume()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val errorActivity = errorController.get()
        assertEquals(View.VISIBLE, errorActivity.findViewById<View>(R.id.comicsErrorLayout).visibility)
        assertEquals("Network offline", errorActivity.findViewById<TextView>(R.id.comicsErrorMessage).text.toString())
        errorController.pause().stop().destroy()
    }

    @Test
    fun `comic reader preserves exact api image order and navigates previous and next chapters`() {
        val ch1Images = listOf(
            "https://cdn.example.com/z_first.jpg",
            "https://cdn.example.com/a_second.jpg",
            "https://cdn.example.com/m_third.jpg"
        )
        val ch2Images = listOf(
            "https://cdn.example.com/ch2_last.jpg",
            "https://cdn.example.com/ch2_first.jpg"
        )
        val comic = Comic(
            id = 55L,
            title = "Order Test Comic",
            coverUrl = "https://cdn.example.com/cover.jpg",
            tags = listOf("Sci-Fi", "Mystery"),
            chapters = listOf(
                ComicChapter("Opening", ch1Images),
                ComicChapter("Finale", ch2Images)
            ),
            createdAt = 1000L
        )
        val controller = Robolectric.buildActivity(
            ComicReaderActivity::class.java,
            ComicReaderActivity.createIntent(context, comic)
        ).create().start().resume()
        val activity = controller.get()

        val recycler = activity.findViewById<RecyclerView>(R.id.readerRecyclerView)
        val adapter = recycler.adapter as ComicReaderAdapter
        val prevBtn = activity.findViewById<MaterialButton>(R.id.btnPrevChapter)
        val nextBtn = activity.findViewById<MaterialButton>(R.id.btnNextChapter)
        val pickerBtn = activity.findViewById<MaterialButton>(R.id.btnChapterPicker)

        assertEquals(ch1Images, adapter.getCurrentPages())
        assertEquals("Ch 1 / 2", pickerBtn.text.toString())
        assertFalse(prevBtn.isEnabled)
        assertTrue(nextBtn.isEnabled)

        nextBtn.performClick()
        assertEquals(ch2Images, adapter.getCurrentPages())
        assertEquals("Ch 2 / 2", pickerBtn.text.toString())
        assertTrue(prevBtn.isEnabled)
        assertFalse(nextBtn.isEnabled)

        prevBtn.performClick()
        assertEquals(ch1Images, adapter.getCurrentPages())
        assertEquals("Ch 1 / 2", pickerBtn.text.toString())

        controller.pause().stop().destroy()
    }

    @Test
    fun `completed download saves to Movies CosmoVideos via MediaStore without duplicates and skips incomplete files`() {
        val tempDir = createTempDirectory("cosmo_media_save_test").toFile()
        try {
            val emptyFile = File(tempDir, "broken.mp4").apply { createNewFile() }
            val failedSave = VideoMediaStoreSaver.saveCompletedVideoToGallery(
                context = context,
                sourceFile = emptyFile,
                desiredFileName = "broken.mp4",
                mimeType = "video/mp4"
            )
            assertFalse(failedSave.success)

            val validFile = File(tempDir, "cosmo_gameplay.mp4").apply {
                writeBytes(ByteArray(1024) { 7 })
            }
            val firstSave = VideoMediaStoreSaver.saveCompletedVideoToGallery(
                context = context,
                sourceFile = validFile,
                desiredFileName = "cosmo_gameplay.mp4",
                mimeType = "video/mp4"
            )
            assertTrue(firstSave.success)
            assertNotNull(firstSave.mediaUriString)
            assertEquals("Movies/CosmoVideos/cosmo_gameplay.mp4", firstSave.displayPath)

            // Verify incomplete download transitions in VideoDownloadManager never trigger gallery save
            val manager = VideoDownloadManager.getInstance(context)
            val incompleteRecord = VideoDownloadRecord(
                id = "rec-incomplete",
                videoId = 700L,
                title = "Downloading Item",
                thumbnailUrl = null,
                downloadUrl = "https://cdn.example.com/700.mp4",
                fileName = "cosmo_gameplay.mp4",
                localFilePath = validFile.absolutePath,
                mimeType = "video/mp4",
                status = VideoDownloadStatus.FAILED
            )
            val failedFinal = manager.finalizeRecordTransition(
                previous = incompleteRecord.copy(status = VideoDownloadStatus.RUNNING),
                updated = incompleteRecord
            )
            assertFalse(failedFinal.isSavedToGallery)
            assertNull(failedFinal.galleryUri)

            // Verify completed record invokes auto-save once and subsequent calls avoid duplicates
            var saverCallCount = 0
            VideoDownloadManager.gallerySaver = { ctx, file, name, mime ->
                saverCallCount++
                VideoMediaStoreSaver.saveCompletedVideoToGallery(ctx, file, name, mime)
            }

            val completedRecord = incompleteRecord.copy(
                id = "rec-complete",
                status = VideoDownloadStatus.SUCCESSFUL,
                bytesDownloaded = 1024L,
                bytesTotal = 1024L
            )
            val finalizedOnce = manager.finalizeRecordTransition(
                previous = completedRecord.copy(status = VideoDownloadStatus.RUNNING),
                updated = completedRecord
            )
            assertTrue(finalizedOnce.isSavedToGallery)
            assertEquals("Movies/CosmoVideos/cosmo_gameplay.mp4", finalizedOnce.galleryDisplayPath)
            assertEquals(1, saverCallCount)

            // Re-running transition on an already-saved record must not re-insert into MediaStore
            val finalizedTwice = manager.finalizeRecordTransition(
                previous = finalizedOnce,
                updated = finalizedOnce
            )
            assertEquals(finalizedOnce.galleryUri, finalizedTwice.galleryUri)
            assertEquals(1, saverCallCount)

            // Confirm MediaStore only holds one non-pending entry for cosmo_gameplay.mp4
            val countCursor = context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Video.Media._ID),
                "${MediaStore.Video.Media.DISPLAY_NAME} = ?",
                arrayOf("cosmo_gameplay.mp4"),
                null
            )
            countCursor.use { cursor ->
                assertEquals(1, cursor?.count ?: 0)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun sampleVideo(
        id: Long,
        title: String,
        description: String = "",
        videoUrl: String? = "https://cdn.example.com/media/$id.mp4",
        embedUrl: String? = null,
        isAdult: Boolean = false,
        requiresAgeVerification: Boolean = false
    ): Video {
        return Video(
            id = id,
            categoryId = 10L,
            categoryName = "Gameplay",
            title = title,
            description = description,
            coverUrl = "https://cdn.example.com/thumb/$id.jpg",
            videoUrl = videoUrl,
            embedUrl = embedUrl,
            explicitDownloadUrl = null,
            isDownloadAllowed = true,
            durationSeconds = 90L,
            durationText = "01:30",
            tagsRaw = "cosmo,gameplay",
            views = 1200L,
            likes = 55L,
            createdAt = "2026-12-05 12:00:00",
            isAdult = isAdult,
            requiresAgeVerification = requiresAgeVerification
        )
    }

    @Test
    fun `fullscreen ad navigates directly to smart link, enforces 10 second countdown, and closes only after countdown`() {
        val capturedLogs = mutableListOf<String>()
        AdLogger.testListener = { level, msg -> capturedLogs.add("$level:$msg") }
        try {
            val intent = FullScreenAdActivity.createIntent(
                context = context,
                requestToken = "test-token-10s",
                triggerSource = AdvertisementManager.TriggerSource.DOWNLOAD
            )
            val controller = Robolectric.buildActivity(FullScreenAdActivity::class.java, intent)
                .create()
                .start()
                .resume()
            val activity = controller.get()

            val closeBtn = activity.findViewById<MaterialButton>(R.id.adCloseButton)
            val adWebView = activity.findViewById<AdWebView>(R.id.adWebView)

            assertFalse(closeBtn.isEnabled)
            assertTrue(closeBtn.text.toString().contains("10"))
            assertTrue(adWebView.settings.javaScriptEnabled)
            assertTrue(adWebView.settings.domStorageEnabled)
            assertTrue(adWebView.settings.supportMultipleWindows())
            assertTrue(adWebView.settings.javaScriptCanOpenWindowsAutomatically)
            assertEquals(
                android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE,
                adWebView.settings.mixedContentMode
            )
            assertTrue(CookieManager.getInstance().acceptCookie())
            assertTrue(capturedLogs.any { it.contains("[CONFIG]") })
            assertTrue(
                capturedLogs.any {
                    it.contains("[SMART_LINK_LOAD]") &&
                        it.contains("https://auctionr.org/4/ef835144ea37b26d6785ff65a079c7b1")
                }
            )

            // Attempting early close or Back press before 10s must not dismiss the ad
            closeBtn.performClick()
            activity.onBackPressedDispatcher.onBackPressed()
            assertFalse(activity.isFinishing)

            // Complete 10s countdown -> Close becomes enabled
            activity.completeCountdownForTesting()
            assertTrue(closeBtn.isEnabled)
            assertEquals(context.getString(R.string.ad_close_ready), closeBtn.text.toString())

            closeBtn.performClick()
            assertTrue(activity.isFinishing)

            controller.pause().stop().destroy()
        } finally {
            AdLogger.testListener = null
        }
    }

    @Test
    fun `advertisement manager gates downloads once, pauses 3m timer in background, and skips active download and install flows`() {
        var fakeElapsedMs = 1_000L
        var scheduledAction: Runnable? = null
        var scheduledDelayMs = -1L
        var isDownloadActive = false
        val presentedTokens = mutableListOf<Pair<String, AdvertisementManager.TriggerSource>>()

        val fakeTimeSource = object : AdvertisementManager.TimeSource {
            override fun elapsedRealtimeMs(): Long = fakeElapsedMs
        }
        val fakeScheduler = object : AdvertisementManager.TimerScheduler {
            override fun schedule(delayMs: Long, action: Runnable) {
                scheduledDelayMs = delayMs
                scheduledAction = action
            }

            override fun cancel(action: Runnable) {
                if (scheduledAction === action) {
                    scheduledAction = null
                }
            }
        }
        val fakePresenter = AdvertisementManager.AdPresenter { _, token, source ->
            presentedTokens.add(token to source)
            true
        }

        val manager = AdvertisementManager(
            timeSource = fakeTimeSource,
            scheduler = fakeScheduler,
            adPresenter = fakePresenter
        )
        manager.setActiveDownloadChecker { isDownloadActive }

        val hostActivityController = Robolectric.buildActivity(Activity::class.java).create()
        val hostActivity = hostActivityController.get()

        // Move app to foreground -> schedules 3-minute timer (180,000 ms)
        manager.onActivityStarted(hostActivity)
        manager.onActivityResumed(hostActivity)
        assertTrue(manager.isAppForeground())
        assertEquals(180_000L, scheduledDelayMs)
        assertNotNull(scheduledAction)

        // Advance 60 seconds in foreground then move app to background -> pauses timer with 120,000 ms left
        fakeElapsedMs += 60_000L
        manager.onActivityPaused(hostActivity)
        manager.onActivityStopped(hostActivity)
        assertFalse(manager.isAppForeground())
        assertNull(scheduledAction)
        assertEquals(120_000L, manager.getRemainingIntervalMs())

        // Return to foreground -> resumes remaining 120,000 ms
        manager.onActivityStarted(hostActivity)
        manager.onActivityResumed(hostActivity)
        assertEquals(120_000L, scheduledDelayMs)

        // Active download flow prevents automatic ad from interrupting and schedules recheck
        isDownloadActive = true
        fakeElapsedMs += 120_000L
        scheduledAction?.run()
        assertEquals(0, presentedTokens.size)
        assertFalse(manager.isAdCurrentlyShowing())
        assertEquals(AdvertisementManager.BUSY_RECHECK_DELAY_MS, scheduledDelayMs)

        // Active installation flow also prevents automatic ad from interrupting
        isDownloadActive = false
        manager.beginInstallationFlow("apk_install")
        fakeElapsedMs += AdvertisementManager.BUSY_RECHECK_DELAY_MS
        scheduledAction?.run()
        assertEquals(0, presentedTokens.size)
        assertFalse(manager.isAdCurrentlyShowing())

        // Ending installation flow triggers the deferred automatic ad cleanly
        manager.endInstallationFlow("apk_install")
        assertEquals(1, presentedTokens.size)
        assertEquals(AdvertisementManager.TriggerSource.AUTOMATIC_INTERVAL, presentedTokens[0].second)
        assertTrue(manager.isAdCurrentlyShowing())
        manager.onAdClosed(presentedTokens[0].first, countdownCompleted = true)
        assertFalse(manager.isAdCurrentlyShowing())

        // Download trigger opens single ad, blocks duplicate rapid click, and preserves original download URL/headers
        val originalPayload = CosmoWebViewHelper.DownloadRequestPayload(
            url = "https://cdn.example.com/releases/cosmo-game-v2.apk?token=xyz",
            userAgent = "CosmoStore/1.0",
            contentDisposition = "attachment; filename=\"cosmo-game-v2.apk\"",
            mimeType = "application/vnd.android.package-archive",
            cookies = "session=abc123"
        )
        var resumedPayload: CosmoWebViewHelper.DownloadRequestPayload? = null
        var downloadTriggerCount = 0

        manager.runWithDownloadAd(hostActivity) {
            downloadTriggerCount++
            resumedPayload = originalPayload
        }
        // Rapid duplicate tap while ad is active must not open another ad or fire second download
        manager.runWithDownloadAd(hostActivity) {
            downloadTriggerCount++
        }

        assertEquals(2, presentedTokens.size)
        assertEquals(AdvertisementManager.TriggerSource.DOWNLOAD, presentedTokens[1].second)
        assertEquals(0, downloadTriggerCount)

        // Closing after countdown completes resumes exact original payload once
        manager.onAdClosed(presentedTokens[1].first, countdownCompleted = true)
        assertEquals(1, downloadTriggerCount)
        assertEquals(originalPayload, resumedPayload)

        hostActivityController.destroy()
    }

    @Test
    fun `version gate displays non-cancelable blocked UI in fullscreen and dialog modes and dismisses when unblocked`() {
        val versionManager = VersionControlManager.getInstance(context)
        val controller = Robolectric.buildActivity(MainActivity::class.java)
            .create()
            .start()
            .resume()
        val activity = controller.get()

        // Initially unblocked
        assertNull(activity.supportFragmentManager.findFragmentByTag(VersionBlockedDialogFragment.TAG))

        // Trigger blocked state in FULLSCREEN mode
        versionManager.setGateStateForTesting(
            VersionGateState(
                isBlocked = true,
                installedVersion = "1.0.0",
                latestVersion = "1.0.2",
                downloadUrl = "https://example.com/cosmo-1.0.2.apk",
                displayMode = VersionDisplayMode.FULLSCREEN,
                hasServerConfirmation = true
            )
        )
        activity.supportFragmentManager.executePendingTransactions()

        val fullscreenFragment = activity.supportFragmentManager
            .findFragmentByTag(VersionBlockedDialogFragment.TAG) as? VersionBlockedDialogFragment
        assertNotNull(fullscreenFragment)
        assertFalse(fullscreenFragment!!.isCancelable)
        assertEquals(VersionDisplayMode.FULLSCREEN, fullscreenFragment.getCurrentDisplayMode())
        val fullscreenView = fullscreenFragment.requireView()
        assertEquals(
            "This Version Is Closed",
            fullscreenView.findViewById<TextView>(R.id.versionBlockedTitle).text.toString()
        )
        assertEquals(
            "1.0.0",
            fullscreenView.findViewById<TextView>(R.id.versionInstalledValue).text.toString()
        )
        assertEquals(
            "1.0.2",
            fullscreenView.findViewById<TextView>(R.id.versionLatestValue).text.toString()
        )
        val downloadButton = fullscreenView.findViewById<MaterialButton>(R.id.versionDownloadButton)
        assertEquals("Last Version Download", downloadButton.text.toString())
        assertTrue(downloadButton.isEnabled)

        // Switch live to DIALOG mode
        versionManager.setGateStateForTesting(
            VersionGateState(
                isBlocked = true,
                installedVersion = "1.0.0",
                latestVersion = "1.0.3",
                downloadUrl = "https://example.com/cosmo-1.0.3.apk",
                displayMode = VersionDisplayMode.DIALOG,
                hasServerConfirmation = true
            )
        )
        activity.supportFragmentManager.executePendingTransactions()

        val dialogFragment = activity.supportFragmentManager
            .findFragmentByTag(VersionBlockedDialogFragment.TAG) as? VersionBlockedDialogFragment
        assertNotNull(dialogFragment)
        assertEquals(VersionDisplayMode.DIALOG, dialogFragment!!.getCurrentDisplayMode())
        assertEquals(
            "1.0.3",
            dialogFragment.requireView().findViewById<TextView>(R.id.versionLatestValue).text.toString()
        )

        // Unblock in real time -> overlay automatically dismisses
        versionManager.setGateStateForTesting(
            VersionGateState(
                isBlocked = false,
                installedVersion = "1.0.0",
                hasServerConfirmation = true
            )
        )
        activity.supportFragmentManager.executePendingTransactions()
        assertNull(activity.supportFragmentManager.findFragmentByTag(VersionBlockedDialogFragment.TAG))

        controller.pause().stop().destroy()
    }

    @Test
    fun `notification click intent preserves app_url when present and leaves target null for general messages`() {
        val withAppUrlPayload = NotificationDeduplicator.parsePayload(
            data = mapOf(
                "type" to "new_release",
                "title" to "Cyber Drift",
                "message" to "Out now",
                "game_name" to "Cyber Drift",
                "app_url" to "https://cosmo-game-store-adult.pages.dev/app?id=cyber-drift"
            )
        )!!
        val withAppUrlIntent = DeepLinkHandler.createNotificationClickIntent(
            context = context,
            gameId = withAppUrlPayload.gameId,
            gameName = withAppUrlPayload.gameName,
            deepLink = withAppUrlPayload.deepLink,
            appUrl = withAppUrlPayload.appUrl,
            notificationType = withAppUrlPayload.type
        )
        assertEquals(
            "https://cosmo-game-store-adult.pages.dev/app?id=cyber-drift",
            DeepLinkHandler.resolveNotificationTargetUrl(withAppUrlIntent)
        )

        val generalPayload = NotificationDeduplicator.parsePayload(
            data = mapOf(
                "type" to "announcement",
                "title" to "COSMO Announcement",
                "message" to "Maintenance complete."
            )
        )!!
        assertEquals("", generalPayload.gameId)
        assertEquals("", generalPayload.deepLink)
        val generalNotificationIntent = DeepLinkHandler.createNotificationClickIntent(
            context = context,
            gameId = generalPayload.gameId,
            gameName = generalPayload.gameName,
            deepLink = generalPayload.deepLink,
            appUrl = generalPayload.appUrl,
            notificationType = generalPayload.type
        )
        assertNull(generalNotificationIntent.data)
        assertNull(DeepLinkHandler.resolveNotificationTargetUrl(generalNotificationIntent))
    }

    @Test
    fun `main store defaults to itch io and switches to cosmo game store from menu`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
            .create()
            .start()
            .resume()
        val activity = controller.get()

        assertEquals(CosmoWebViewHelper.ITCH_STORE_URL, activity.getActiveStoreUrl())
        assertEquals(
            context.getString(R.string.store_name_itch),
            activity.findViewById<TextView>(R.id.storeTitleText).text.toString()
        )
        assertNotNull(activity.findViewById<ImageButton>(R.id.btnStoreMenu))

        activity.switchStore(CosmoWebViewHelper.COSMO_STORE_URL)
        assertEquals(CosmoWebViewHelper.COSMO_STORE_URL, activity.getActiveStoreUrl())
        assertEquals(
            context.getString(R.string.store_name_cosmo),
            activity.findViewById<TextView>(R.id.storeTitleText).text.toString()
        )

        activity.switchStore(CosmoWebViewHelper.ITCH_STORE_URL)
        assertEquals(CosmoWebViewHelper.ITCH_STORE_URL, activity.getActiveStoreUrl())
        assertEquals(
            context.getString(R.string.store_name_itch),
            activity.findViewById<TextView>(R.id.storeTitleText).text.toString()
        )

        controller.pause().stop().destroy()
    }

    @Test
    fun `settings screen shows version 1_0_1v, package id, segmented theme selector, and toggles`() {
        ThemeManager.setThemeMode(context, ThemeManager.ThemeMode.FOLLOW_SYSTEM)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java)
            .create()
            .start()
            .resume()
        val activity = controller.get()

        val versionText = activity.findViewById<TextView>(R.id.settingsVersionSummary).text.toString()
        val packageText = activity.findViewById<TextView>(R.id.settingsPackageNameText).text.toString()
        assertEquals("v1.0.1v (2)", versionText)
        assertEquals("ID: ${BuildConfig.APPLICATION_ID}", packageText)

        val toggleGroup = activity.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.themeToggleGroup)
        assertEquals(R.id.btnThemeSystem, toggleGroup.checkedButtonId)

        activity.findViewById<MaterialButton>(R.id.btnThemeDark).performClick()
        assertEquals(ThemeManager.ThemeMode.DARK, ThemeManager.getThemeMode(context))

        activity.findViewById<MaterialButton>(R.id.btnThemeLight).performClick()
        assertEquals(ThemeManager.ThemeMode.LIGHT, ThemeManager.getThemeMode(context))

        activity.findViewById<MaterialButton>(R.id.btnThemeSystem).performClick()
        assertEquals(ThemeManager.ThemeMode.FOLLOW_SYSTEM, ThemeManager.getThemeMode(context))

        val wifiSwitch = activity.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.switchWifiOnly)
        val initialWifi = wifiSwitch.isChecked
        activity.findViewById<View>(R.id.settingsWifiOnlyRow).performClick()
        assertEquals(!initialWifi, wifiSwitch.isChecked)

        val androidVal = activity.findViewById<TextView>(R.id.settingsDeviceAndroidText).text.toString()
        assertTrue(androidVal.startsWith("Android "))

        controller.pause().stop().destroy()
    }
}
