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
import com.example.repository.AgeVerifyPreferences
import com.example.ui.VideoWatchActivity
import com.example.version.VersionBlockedDialogFragment
import com.example.version.VersionControlManager
import com.example.version.VersionDisplayMode
import com.example.version.VersionGateState
import androidx.work.Configuration
import androidx.work.WorkManager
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
        AgeVerifyPreferences.clearForTesting(context)
        AdvertisementManager.getInstance(context).resetForTesting()
        VersionControlManager.getInstance(context).resetForTesting()
        VideoDownloadManager.gallerySaver = VideoMediaStoreSaver::saveCompletedVideoToGallery
    }

    @After
    fun tearDown() {
        AgeVerifyPreferences.clearForTesting(context)
        AdvertisementManager.getInstance(context).resetForTesting()
        VersionControlManager.getInstance(context).resetForTesting()
        VideoDownloadManager.gallerySaver = VideoMediaStoreSaver::saveCompletedVideoToGallery
    }

    @Test
    fun `read string from context`() {
        assertEquals("COSMO GAME STORE", context.getString(R.string.app_name))
    }

    @Test
    fun `age 18plus confirmation persists across simulated restart while under-18 remains blocked`(): Unit = runBlocking {
        val restrictedVideo = sampleVideo(
            id = 42L,
            title = "Restricted Clip",
            isAdult = true,
            requiresAgeVerification = true
        )

        // Initially unconfirmed -> unverified launch into VideoWatchActivity must finish() and downloads must be blocked
        assertFalse(AgeVerifyPreferences.isAdultConfirmed(context))
        val unverifiedController = Robolectric.buildActivity(
            VideoWatchActivity::class.java,
            VideoWatchActivity.createIntent(context, restrictedVideo, ageVerified = false)
        ).create()
        assertTrue(unverifiedController.get().isFinishing)

        val manager = VideoDownloadManager.getInstance(context)
        val blockedDl = manager.inspectAndEnqueueVideoDownload(restrictedVideo)
        assertTrue(blockedDl is VideoDownloadManager.EnqueueResult.Unavailable)

        // Declining as Under 18 also keeps restricted content locked
        AgeVerifyPreferences.recordAcknowledgementChoice(context, confirmed18Plus = false, videoId = 42L)
        assertFalse(AgeVerifyPreferences.isAdultConfirmed(context))
        val underageController = Robolectric.buildActivity(
            VideoWatchActivity::class.java,
            VideoWatchActivity.createIntent(context, restrictedVideo, ageVerified = false)
        ).create()
        assertTrue(underageController.get().isFinishing)

        // Confirming 18+ once persists across restarts and unlocks subsequent watches without re-prompting
        AgeVerifyPreferences.markNoticeDisplayed(context, 42L)
        AgeVerifyPreferences.recordAcknowledgementChoice(context, confirmed18Plus = true, videoId = 42L)

        val restored = AgeVerifyPreferences.getSnapshot(context)
        assertTrue(restored.noticeDisplayed)
        assertTrue(restored.noticeAcknowledged)
        assertEquals(AgeVerifyPreferences.NoticeUiState.ADULT_NOTICE_ACKNOWLEDGED, restored.lastUiState)
        assertEquals(42L, restored.lastVideoId)
        assertTrue(restored.canUnlockRestrictedPlayback)
        assertTrue(AgeVerifyPreferences.isAdultConfirmed(context))

        val confirmedController = Robolectric.buildActivity(
            VideoWatchActivity::class.java,
            VideoWatchActivity.createIntent(context, restrictedVideo, ageVerified = false)
        ).create()
        assertFalse(confirmedController.get().isFinishing)
        confirmedController.destroy()
    }

    @Test
    fun `watch page toggles landscape fullscreen, restores portrait, hides empty fields, and gates small download button`() {
        val embedOnlyVideo = sampleVideo(
            id = 501L,
            title = "",
            description = "",
            videoUrl = null,
            embedUrl = "https://player.example.com/embed/501"
        )
        val controller = Robolectric.buildActivity(
            VideoWatchActivity::class.java,
            VideoWatchActivity.createIntent(context, embedOnlyVideo)
        ).create().start().resume()
        val activity = controller.get()

        val titleView = activity.findViewById<TextView>(R.id.watchTitleText)
        val descView = activity.findViewById<TextView>(R.id.watchDescriptionText)
        val downloadBtn = activity.findViewById<MaterialButton>(R.id.watchDownloadButton)
        val fullscreenBtn = activity.findViewById<ImageButton>(R.id.watchFullscreenButton)
        val detailsScroll = activity.findViewById<NestedScrollView>(R.id.watchDetailsScroll)

        // Title and description are hidden when blank; small download button is disabled for embed-only videos
        assertEquals(View.GONE, titleView.visibility)
        assertEquals(View.GONE, descView.visibility)
        assertFalse(downloadBtn.isEnabled)
        assertTrue(downloadBtn.alpha < 0.5f)
        assertEquals(View.VISIBLE, detailsScroll.visibility)

        // Enter fullscreen -> landscape orientation and details hidden
        fullscreenBtn.performClick()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
        assertEquals(View.GONE, detailsScroll.visibility)

        // Exit fullscreen -> portrait orientation restored and details visible again
        fullscreenBtn.performClick()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
        assertEquals(View.VISIBLE, detailsScroll.visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun `watch page enables small download button only for authorized direct media url`() {
        val directVideo = sampleVideo(
            id = 502L,
            title = "Cosmo Gameplay HD",
            description = "Official gameplay showcase.",
            videoUrl = "https://cdn.example.com/media/cosmo_502.mp4",
            embedUrl = null
        )
        val controller = Robolectric.buildActivity(
            VideoWatchActivity::class.java,
            VideoWatchActivity.createIntent(context, directVideo)
        ).create().start().resume()
        val activity = controller.get()

        val titleView = activity.findViewById<TextView>(R.id.watchTitleText)
        val descView = activity.findViewById<TextView>(R.id.watchDescriptionText)
        val downloadBtn = activity.findViewById<MaterialButton>(R.id.watchDownloadButton)

        assertEquals(View.VISIBLE, titleView.visibility)
        assertEquals("Cosmo Gameplay HD", titleView.text.toString())
        assertEquals(View.VISIBLE, descView.visibility)
        assertEquals("Official gameplay showcase.", descView.text.toString())
        assertTrue(downloadBtn.isEnabled)
        assertEquals(1.0f, downloadBtn.alpha, 0.01f)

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
}
