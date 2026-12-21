package com.example

import com.example.ad.AdWebView
import com.example.ad.AdvertisementManager
import com.example.download.VideoDownloadManager
import com.example.model.Video
import com.example.model.VideoCategory
import com.example.model.VideoCategoryDto
import com.example.model.VideoDto
import com.example.network.VideoApiClient
import com.example.network.VideoApiLogger
import com.example.network.VideoApiService
import com.example.repository.VideoContentSafetyFilter
import com.example.repository.VideoRepository
import com.example.repository.VideoResult
import com.example.repository.VideoSortOrder
import com.example.model.Comic
import com.example.model.ComicChapter
import com.example.model.XvcomicUtils
import com.example.network.ComicApiJsonParser
import com.example.repository.ComicRepository
import com.example.repository.ComicResult
import com.example.version.VersionControlEvaluator
import com.example.version.VersionDisplayMode
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import retrofit2.http.GET
import java.io.File
import kotlin.io.path.createTempDirectory

class ExampleUnitTest {

    // Test Case 1: Website normal navigation & Store URL preservation
    @Test
    fun `test 1 website normal navigation stays in Main WebView`() {
        val home = UrlClassifier.classify("https://cosmo-game-store-adult.pages.dev/")
        val gamePage = UrlClassifier.classify("https://cosmo-game-store-adult.pages.dev/app?id=132")
        val categoryPage = UrlClassifier.classify("https://cosmo-game-store-adult.pages.dev/category/action")
        val unknownExternal = UrlClassifier.classify("https://example.org/blog/review")

        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, home.category)
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, gamePage.category)
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, categoryPage.category)
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, unknownExternal.category)
        assertFalse(UrlClassifier.isDesignatedAdUrl("https://example.org/blog/review"))
        assertTrue(UrlClassifier.isTrustedStoreHost("cosmo-game-store-adult.pages.dev"))
        assertFalse(UrlClassifier.isTrustedStoreHost("evil-cosmo-game-store-adult.pages.dev"))
    }

    // Test Case 2: Advertisement links -> Floating Ad Browser (5s countdown, Close disabled until 5s)
    @Test
    fun `test 2 advertisement links classify as ADVERTISEMENT`() {
        val networkAd = UrlClassifier.classify("https://doubleclick.net/promo")
        val pathAd = UrlClassifier.classify("https://cosmo-game-store-adult.pages.dev/ads/banner")
        val queryAd = UrlClassifier.classify("https://partner.example.com/offer?utm_source=cosmo_ad")
        val sponsoredAnchor = UrlClassifier.classify(
            url = "https://partner.example.com/promo",
            anchorHint = UrlClassifier.AnchorDownloadHint(hasDownloadAttribute = false, rel = "sponsored")
        )

        assertEquals(UrlClassifier.Category.ADVERTISEMENT, networkAd.category)
        assertEquals(UrlClassifier.Category.ADVERTISEMENT, pathAd.category)
        assertEquals(UrlClassifier.Category.ADVERTISEMENT, queryAd.category)
        assertEquals(UrlClassifier.Category.ADVERTISEMENT, sponsoredAnchor.category)

        // Subframe/iframe ad rendering (isForMainFrame = false) must never be intercepted as navigation
        assertTrue(CosmoWebViewHelper.shouldAllowSubframeInWebView(isForMainFrame = false))
        assertFalse(CosmoWebViewHelper.shouldAllowSubframeInWebView(isForMainFrame = true))
    }

    // Test Case 3: Game download buttons & hosting pages -> Full-page Browser (never AdBrowserDialog)
    @Test
    fun `test 3 download hosting pages classify as DOWNLOAD_HOSTING_PAGE and never ADVERTISEMENT`() {
        val mediafirePage = UrlClassifier.classify("https://www.mediafire.com/file/abc123/SpaceRunner.apk/file")
        val mediafireLandingWithApkExt = UrlClassifier.classify("https://www.mediafire.com/file/abc123/SpaceRunner.apk")
        val mediafireDirectCdn = UrlClassifier.classify("https://download1584.mediafire.com/abc123/SpaceRunner.apk")
        val pixeldrainPage = UrlClassifier.classify("https://pixeldrain.com/u/xyz987")
        val githubRelease = UrlClassifier.classify("https://github.com/cosmo/game/releases/tag/v1.2")
        val downloadButtonHint = UrlClassifier.classify(
            url = "https://mirror.example.com/get/space-runner",
            anchorHint = UrlClassifier.AnchorDownloadHint(
                hasDownloadAttribute = false,
                anchorText = "Download APK",
                cssHint = "btn-download primary"
            )
        )
        val sponsoredDownloadOverride = UrlClassifier.classify(
            url = "https://mirror.example.com/offer",
            anchorHint = UrlClassifier.AnchorDownloadHint(
                hasDownloadAttribute = true,
                anchorText = "Download XAPK",
                rel = "sponsored"
            )
        )
        val storeDownloadRoute = UrlClassifier.classify("https://cosmo-game-store-adult.pages.dev/download/132")

        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, mediafirePage.category)
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, mediafireLandingWithApkExt.category)
        assertTrue(mediafireLandingWithApkExt.shouldProbeHeaders)
        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, mediafireDirectCdn.category)
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, pixeldrainPage.category)
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, githubRelease.category)
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, downloadButtonHint.category)
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, sponsoredDownloadOverride.category)
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, storeDownloadRoute.category)
        assertTrue(storeDownloadRoute.shouldProbeHeaders)
        assertFalse(UrlClassifier.isDesignatedAdUrl("https://www.mediafire.com/file/abc123/SpaceRunner.apk/file"))

        // Routing behavior verification: Store WebView vs Full-page Browser vs Floating Ad Browser
        assertEquals(
            CosmoWebViewHelper.RouteAction.FLOATING_AD_BROWSER,
            CosmoWebViewHelper.decideRoute(
                classification = UrlClassifier.classify("https://doubleclick.net/promo"),
                targetUrl = "https://doubleclick.net/promo",
                restrictToTrustedStoreDomain = true
            )
        )
        assertEquals(
            CosmoWebViewHelper.RouteAction.FULL_PAGE_BROWSER,
            CosmoWebViewHelper.decideRoute(
                classification = mediafirePage,
                targetUrl = "https://www.mediafire.com/file/abc123/SpaceRunner.apk/file",
                restrictToTrustedStoreDomain = true
            )
        )
        assertEquals(
            CosmoWebViewHelper.RouteAction.IN_WEBVIEW,
            CosmoWebViewHelper.decideRoute(
                classification = mediafirePage,
                targetUrl = "https://www.mediafire.com/file/abc123/SpaceRunner.apk/file",
                restrictToTrustedStoreDomain = false
            )
        )
        assertEquals(
            CosmoWebViewHelper.RouteAction.NATIVE_DOWNLOAD,
            CosmoWebViewHelper.decideRoute(
                classification = mediafireDirectCdn,
                targetUrl = "https://download1584.mediafire.com/abc123/SpaceRunner.apk",
                restrictToTrustedStoreDomain = false
            )
        )
        // Unidentified external popup probes headers safely and never falls back to floating ad browser when inside WebViewActivity
        assertEquals(
            CosmoWebViewHelper.RouteAction.IN_WEBVIEW,
            CosmoWebViewHelper.decideRoute(
                classification = UrlClassifier.classify("https://example.org/help", mimeType = "text/html"),
                targetUrl = "https://example.org/help",
                restrictToTrustedStoreDomain = false,
                afterHeaderProbe = true
            )
        )
    }

    @Test
    fun `test 3b ad container signals, rotated ad hosts, and removal of external prompt`() {
        // Rotated ad network domains open inside live Floating Ad Browser
        val rotatedAd = UrlClassifier.classify("https://www.effectivegatecpm.com/k9x2p?zone=12")
        assertEquals(UrlClassifier.Category.ADVERTISEMENT, rotatedAd.category)
        assertEquals(
            CosmoWebViewHelper.RouteAction.FLOATING_AD_BROWSER,
            CosmoWebViewHelper.decideRoute(
                classification = rotatedAd,
                targetUrl = "https://www.effectivegatecpm.com/k9x2p?zone=12",
                restrictToTrustedStoreDomain = true
            )
        )

        // Unknown domain inside an <ins>/ad container opens in Floating Ad Browser
        val adContainerClick = UrlClassifier.classify(
            url = "https://tracker.unknown-promo.example/click",
            anchorHint = UrlClassifier.AnchorDownloadHint(
                hasDownloadAttribute = false,
                anchorText = "Claim Bonus",
                inAdContainer = true
            )
        )
        assertEquals(UrlClassifier.Category.ADVERTISEMENT, adContainerClick.category)
        assertEquals(
            CosmoWebViewHelper.RouteAction.FLOATING_AD_BROWSER,
            CosmoWebViewHelper.decideRoute(
                classification = adContainerClick,
                targetUrl = "https://tracker.unknown-promo.example/click",
                restrictToTrustedStoreDomain = true
            )
        )

        // Download button must still win even if placed near/inside an ad-styled container
        val downloadInsideAdContainer = UrlClassifier.classify(
            url = "https://mirror.example.com/get/game-build",
            anchorHint = UrlClassifier.AnchorDownloadHint(
                hasDownloadAttribute = false,
                anchorText = "Download APK",
                inAdContainer = true
            )
        )
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, downloadInsideAdContainer.category)
        assertEquals(
            CosmoWebViewHelper.RouteAction.FULL_PAGE_BROWSER,
            CosmoWebViewHelper.decideRoute(
                classification = downloadInsideAdContainer,
                targetUrl = "https://mirror.example.com/get/game-build",
                restrictToTrustedStoreDomain = true,
                afterHeaderProbe = true
            )
        )

        // Store popup that is not a download/hosting page routes to Floating Ad Browser (not external browser prompt)
        val nonDownloadStorePopup = UrlClassifier.classify("https://unknown-promo-redirect.example/offer", mimeType = "text/html")
        assertEquals(
            CosmoWebViewHelper.RouteAction.FLOATING_AD_BROWSER,
            CosmoWebViewHelper.decideRoute(
                classification = nonDownloadStorePopup,
                targetUrl = "https://unknown-promo-redirect.example/offer",
                restrictToTrustedStoreDomain = true,
                isPopupWindow = true,
                afterHeaderProbe = true
            )
        )

        // Normal external store click routes to Full-Page Browser (no EXTERNAL_PROMPT dialog)
        val normalExternal = UrlClassifier.classify("https://example.org/guide")
        assertEquals(
            CosmoWebViewHelper.RouteAction.FULL_PAGE_BROWSER,
            CosmoWebViewHelper.decideRoute(
                classification = normalExternal,
                targetUrl = "https://example.org/guide",
                restrictToTrustedStoreDomain = true,
                isPopupWindow = false
            )
        )
    }

    // Test Case 4: Direct APK/XAPK/OBB download links -> Native Download Engine (Priority 1 > Hosting & Ads)
    @Test
    fun `test 4 direct apk xapk and obb links classify as DIRECT_DOWNLOAD`() {
        val directApk = UrlClassifier.classify("https://cosmo-game-store-adult.pages.dev/files/space-runner.apk")
        val apkInsideAdsPath = UrlClassifier.classify("https://cdn.example.com/ads/space-runner.apk")
        val mimeApk = UrlClassifier.classify(
            url = "https://cosmo-game-store-adult.pages.dev/download/132",
            mimeType = "application/vnd.android.package-archive",
            contentDisposition = "attachment; filename=\"SpaceRunner_v1.2.apk\""
        )
        val rfc5987Apk = UrlClassifier.classify(
            url = "https://cosmo-game-store-adult.pages.dev/download/132",
            contentDisposition = "attachment; filename*=UTF-8''Space%20Runner%20v2.apk"
        )
        val xapkUrl = UrlClassifier.classify("https://cdn.example.com/game-bundle.xapk")
        val xapkMime = UrlClassifier.classify(
            url = "https://dl.example.com/release/132",
            mimeType = "application/vnd.android.xapk",
            contentDisposition = "attachment; filename=cyber_drift.xapk"
        )
        val obbUrl = UrlClassifier.classify("https://cdn.example.com/main.102.com.cosmo.game.obb")

        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, directApk.category)
        assertEquals(DownloadFormat.APK, directApk.packageFormat)

        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, apkInsideAdsPath.category)
        assertFalse(UrlClassifier.isDesignatedAdUrl("https://cdn.example.com/ads/space-runner.apk"))

        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, mimeApk.category)
        assertEquals("SpaceRunner_v1.2.apk", mimeApk.suggestedFileName)

        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, rfc5987Apk.category)
        assertEquals("Space Runner v2.apk", rfc5987Apk.suggestedFileName)

        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, xapkUrl.category)
        assertEquals(DownloadFormat.XAPK, xapkUrl.packageFormat)

        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, xapkMime.category)
        assertEquals(DownloadFormat.XAPK, xapkMime.packageFormat)

        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, obbUrl.category)
        assertEquals(DownloadFormat.OBB, obbUrl.packageFormat)
    }

    // Test Case 5: External CDN signed URLs preserved & HTML hosting pages never downloaded as APK
    @Test
    fun `test 5 external CDN signed URLs preserved and HTML pages never downloaded as APK`() {
        val signedS3Apk = "https://bucket.s3.amazonaws.com/releases/132?response-content-disposition=attachment%3Bfilename%3Dgame.apk&X-Amz-Signature=deadbeef1234"
        val s3Result = UrlClassifier.classify(signedS3Apk)
        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, s3Result.category)
        assertEquals(DownloadFormat.APK, s3Result.packageFormat)
        assertTrue(DownloadManagerHelper.isValidHttpsDownloadUrl(signedS3Apk))

        // Signed CDN without extension in URL classifies as DOWNLOAD_HOSTING_PAGE with header probing, NOT an ad
        val opaqueR2 = UrlClassifier.classify(
            url = "https://pub-12345.r2.dev/assets/98765?token=abc",
            anchorHint = UrlClassifier.AnchorDownloadHint(hasDownloadAttribute = true, anchorText = "Download APK")
        )
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, opaqueR2.category)
        assertTrue(opaqueR2.shouldProbeHeaders)

        // HTML hosting page with .apk in URL must remain DOWNLOAD_HOSTING_PAGE (never DIRECT_DOWNLOAD)
        val htmlHostingPage = UrlClassifier.classify(
            url = "https://www.mediafire.com/file/game.apk",
            mimeType = "text/html; charset=utf-8"
        )
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, htmlHostingPage.category)

        // Unmarked HTML page must remain NORMAL_NAVIGATION (never DIRECT_DOWNLOAD)
        val htmlPage = UrlClassifier.classify(
            url = "https://mirror.example.com/file/game.apk",
            mimeType = "text/html; charset=utf-8"
        )
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, htmlPage.category)

        // Non-HTTPS URLs must be blocked
        assertEquals(
            UrlClassifier.Category.BLOCKED_INSECURE,
            UrlClassifier.classify("http://cdn.example.com/game.apk").category
        )
        assertEquals(
            UrlClassifier.Category.BLOCKED_INSECURE,
            UrlClassifier.classify("javascript:alert(1)").category
        )
    }

    // Test Case 6 & 7: Deep links (app open & app closed) + invalid/missing game IDs
    @Test
    fun `test 6 and 7 android app links resolve valid game IDs and handle invalid IDs safely`() {
        val validDetail = DeepLinkHandler.parseStoreDeepLink("https://cosmo-game-store-adult.pages.dev/app?id=132")
        assertTrue(validDetail is DeepLinkHandler.DeepLinkResolution.GameDetail)
        val detail = validDetail as DeepLinkHandler.DeepLinkResolution.GameDetail
        assertEquals("132", detail.gameId)
        assertEquals("https://cosmo-game-store-adult.pages.dev/app?id=132", detail.targetUrl)

        val validPathDetail = DeepLinkHandler.parseStoreDeepLink("https://cosmo-game-store-adult.pages.dev/app/cyber-drift_2")
        assertTrue(validPathDetail is DeepLinkHandler.DeepLinkResolution.GameDetail)
        assertEquals(
            "https://cosmo-game-store-adult.pages.dev/app?id=cyber-drift_2",
            (validPathDetail as DeepLinkHandler.DeepLinkResolution.GameDetail).targetUrl
        )

        val missingId = DeepLinkHandler.parseStoreDeepLink("https://cosmo-game-store-adult.pages.dev/app")
        assertTrue(missingId is DeepLinkHandler.DeepLinkResolution.InvalidGameId)
        assertEquals(
            DeepLinkHandler.STORE_URL,
            (missingId as DeepLinkHandler.DeepLinkResolution.InvalidGameId).fallbackUrl
        )

        val invalidId = DeepLinkHandler.parseStoreDeepLink("https://cosmo-game-store-adult.pages.dev/app?id=../../etc/passwd")
        assertTrue(invalidId is DeepLinkHandler.DeepLinkResolution.InvalidGameId)
        assertEquals(
            DeepLinkHandler.STORE_URL,
            (invalidId as DeepLinkHandler.DeepLinkResolution.InvalidGameId).fallbackUrl
        )

        val untrustedDomain = DeepLinkHandler.parseStoreDeepLink("https://evil.example.com/app?id=132")
        assertEquals(DeepLinkHandler.DeepLinkResolution.Ignored, untrustedDomain)
    }

    // Test Case 8: New game push notification payload parsing & duplicate prevention
    @Test
    fun `test 8 fcm payload parsing and duplicate notification prevention`() {
        val payload = NotificationDeduplicator.parsePayload(
            data = mapOf(
                "title" to "COSMO GAME STORE",
                "body" to "New Game Available: Cyber Drift",
                "game_id" to "132",
                "game_name" to "Cyber Drift",
                "deep_link" to "https://cosmo-game-store-adult.pages.dev/app?id=132"
            )
        )
        assertNotNull(payload)
        assertEquals("COSMO GAME STORE", payload!!.title)
        assertEquals("New Game Available: Cyber Drift", payload.body)
        assertEquals("132", payload.gameId)
        assertEquals("Cyber Drift", payload.gameName)
        assertEquals("https://cosmo-game-store-adult.pages.dev/app?id=132", payload.deepLink)

        // Invalid game ID in push payload is rejected safely
        assertNull(
            NotificationDeduplicator.parsePayload(
                data = mapOf("game_id" to "../bad", "game_name" to "Bad")
            )
        )

        // Duplicate prevention
        val recent = LinkedHashMap<String, Long>()
        val dedupKey = NotificationDeduplicator.buildDedupKey("fcm-msg-1", "132")
        assertFalse(NotificationDeduplicator.isDuplicateAndRecord(recent, dedupKey, "132", nowMs = 1_000L))
        assertTrue(NotificationDeduplicator.isDuplicateAndRecord(recent, dedupKey, "132", nowMs = 2_000L))
        assertTrue(
            NotificationDeduplicator.isDuplicateAndRecord(
                recent,
                NotificationDeduplicator.buildDedupKey("fcm-msg-2", "132"),
                "132",
                nowMs = 3_000L
            )
        )
    }

    // Test Case 9: Notification click opens the exact game detail page (cold & warm)
    @Test
    fun `test 9 notification click values resolve to exact game detail url`() {
        val resolvedFromNotification = DeepLinkHandler.resolveFromValues(
            dataUriString = null,
            extraDeepLink = "https://cosmo-game-store-adult.pages.dev/app?id=132",
            extraGameId = "132",
            extraGameName = "Cyber Drift"
        )
        assertTrue(resolvedFromNotification is DeepLinkHandler.DeepLinkResolution.GameDetail)
        assertEquals(
            "https://cosmo-game-store-adult.pages.dev/app?id=132",
            (resolvedFromNotification as DeepLinkHandler.DeepLinkResolution.GameDetail).targetUrl
        )

        val resolvedFromGameIdOnly = DeepLinkHandler.resolveFromValues(
            dataUriString = null,
            extraDeepLink = null,
            extraGameId = "405",
            extraGameName = "Nova Arena"
        )
        assertTrue(resolvedFromGameIdOnly is DeepLinkHandler.DeepLinkResolution.GameDetail)
        assertEquals(
            "https://cosmo-game-store-adult.pages.dev/app?id=405",
            (resolvedFromGameIdOnly as DeepLinkHandler.DeepLinkResolution.GameDetail).targetUrl
        )
    }

    // Test Case 10: Notification permission denied & user preference disabled
    @Test
    fun `test 10 notification suppressed when permission denied or disabled by user`() {
        assertTrue(NotificationDeduplicator.shouldShowNotification(permissionGranted = true, userEnabled = true))
        assertFalse(NotificationDeduplicator.shouldShowNotification(permissionGranted = false, userEnabled = true))
        assertFalse(NotificationDeduplicator.shouldShowNotification(permissionGranted = true, userEnabled = false))
        assertFalse(NotificationDeduplicator.shouldShowNotification(permissionGranted = false, userEnabled = false))
    }

    // Existing security & file helper checks
    @Test
    fun zipPathTraversalAndFileSanitization() {
        assertTrue(XapkInstaller.isSafeZipEntryName("manifest.json"))
        assertTrue(XapkInstaller.isSafeZipEntryName("Android/obb/com.example.game/main.1.obb"))
        assertFalse(XapkInstaller.isSafeZipEntryName("../evil.apk"))
        assertFalse(XapkInstaller.isSafeZipEntryName("/etc/passwd"))
        assertEquals("game_v1.2.apk", DownloadManagerHelper.sanitizeFileName("https://example.com/game v1.2.apk"))
    }

    // Test Case 11: Cosmo Videos content safety filtering (general-audience only)
    @Test
    fun `test 11 cosmo videos filters out adult hidden inactive and unavailable content`() {
        val safeCategory = VideoCategoryDto(id = JsonPrimitive(4L), name = "Gameplay Trailers").toCategory()
        val adultCategory = VideoCategoryDto(id = JsonPrimitive(5L), name = "Special Clips", isAdult = JsonPrimitive(true)).toCategory()
        val hiddenCategory = VideoCategoryDto(id = JsonPrimitive(6L), name = "Drafts", isHidden = JsonPrimitive(true)).toCategory()
        val inactiveCategory = VideoCategoryDto(id = JsonPrimitive(7L), name = "Archived", isActive = JsonPrimitive(false)).toCategory()

        val categories = listOf(safeCategory, adultCategory, hiddenCategory, inactiveCategory)
        val filteredCats = VideoContentSafetyFilter.filterSafeCategories(categories)
        assertEquals(listOf(safeCategory), filteredCats)

        val safeVideo = VideoDto(
            id = JsonPrimitive(101L),
            categoryId = JsonPrimitive(4L),
            categoryName = "Gameplay Trailers",
            title = "Cosmo Arena Official Gameplay",
            description = "Full walkthrough of level 1.",
            videoUrl = "https://cdn.example.com/videos/cosmo_arena.mp4",
            views = JsonPrimitive(500L),
            likes = JsonPrimitive(40L),
            createdAt = "2026-12-03 07:39:14"
        ).toVideo()

        val adultFlagVideo = safeVideo.copy(id = 102L, isAdult = true)
        val hiddenCatVideo = safeVideo.copy(id = 103L, categoryId = 6L)
        val adultCatVideo = safeVideo.copy(id = 104L, categoryId = 5L)
        val unavailableVideo = safeVideo.copy(id = 105L, isAvailable = false)
        val keywordAdultVideo = safeVideo.copy(id = 106L, title = "Uncensored 18+ clip")

        val safeList = VideoContentSafetyFilter.filterSafeVideos(
            videos = listOf(
                safeVideo,
                adultFlagVideo,
                hiddenCatVideo,
                adultCatVideo,
                unavailableVideo,
                keywordAdultVideo
            ),
            allCategories = categories
        )
        assertEquals(listOf(safeVideo), safeList)
    }

    // Test Case 12: Authorized direct download URL validation (rejects embed/html/hls/disabled)
    @Test
    fun `test 12 video download authorization rejects embed html hls and unauthorized items`() {
        val directMp4 = Video(
            id = 1L,
            categoryId = 1L,
            categoryName = "Trailers",
            title = "Trailer",
            description = "",
            coverUrl = "https://cdn.example.com/thumb.jpg",
            videoUrl = "https://cdn.example.com/media/trailer.mp4",
            embedUrl = null,
            explicitDownloadUrl = null,
            isDownloadAllowed = true,
            durationSeconds = 95L,
            durationText = "01:35",
            tagsRaw = "trailer",
            views = 100L,
            likes = 10L,
            createdAt = "2026-12-01 10:00:00"
        )
        assertEquals("https://cdn.example.com/media/trailer.mp4", directMp4.resolveAuthorizedDownloadUrl())

        val disabled = directMp4.copy(isDownloadAllowed = false)
        assertNull(disabled.resolveAuthorizedDownloadUrl())

        val embedOnly = directMp4.copy(
            videoUrl = null,
            embedUrl = "https://player.example.com/embed/123"
        )
        assertTrue(embedOnly.isEmbedOnly())
        assertNull(embedOnly.resolveAuthorizedDownloadUrl())

        val hlsManifest = directMp4.copy(
            videoUrl = "https://cdn.example.com/stream/master.m3u8"
        )
        assertNull(hlsManifest.resolveAuthorizedDownloadUrl())

        val httpInsecure = directMp4.copy(
            videoUrl = "http://cdn.example.com/media/trailer.mp4"
        )
        assertNull(httpInsecure.resolveAuthorizedDownloadUrl())

        val htmlPage = directMp4.copy(
            videoUrl = "https://example.com/watch.html"
        )
        assertNull(htmlPage.resolveAuthorizedDownloadUrl())
    }

    // Test Case 13: Video filename sanitization & duplicate naming
    @Test
    fun `test 13 video download filename parsing and deduplication`() {
        val parsed = VideoDownloadManager.buildSafeVideoFileName(
            finalUrl = "https://cdn.example.com/v/abc",
            contentDisposition = "attachment; filename*=UTF-8''Cosmo%20Gameplay%20HD.mp4",
            mimeType = "video/mp4",
            fallbackTitle = "Fallback"
        )
        assertEquals("Cosmo_Gameplay_HD.mp4", parsed)

        val tempDir = createTempDirectory("cosmo_vid_test").toFile()
        try {
            File(tempDir, "trailer.mp4").writeText("occupied")
            File(tempDir, "trailer_1.mp4").writeText("occupied")
            assertEquals("trailer_2.mp4", VideoDownloadManager.resolveUniqueFileName(tempDir, "trailer.mp4"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // Test Case 14: Video catalog local search, category filter, and Recent/Popular sort
    @Test
    fun `test 14 video catalog filters by category search and sorts recent vs popular`() {
        val olderPopular = Video(
            id = 10L,
            categoryId = 2L,
            categoryName = "Guides",
            title = "Boss Strategy Guide",
            description = "Complete walkthrough",
            coverUrl = null,
            videoUrl = "https://cdn.example.com/boss.mp4",
            embedUrl = null,
            explicitDownloadUrl = null,
            isDownloadAllowed = true,
            durationSeconds = 120L,
            durationText = "02:00",
            tagsRaw = "boss,guide",
            views = 5000L,
            likes = 320L,
            createdAt = "2026-11-20 08:00:00"
        )
        val newerSmaller = olderPopular.copy(
            id = 11L,
            categoryId = 3L,
            categoryName = "News",
            title = "Cosmo Update Notes",
            views = 120L,
            likes = 15L,
            createdAt = "2026-12-04 09:00:00"
        )

        val recent = VideoRepository.applyLocalFilterAndSort(
            videos = listOf(olderPopular, newerSmaller),
            categoryId = null,
            searchQuery = null,
            sortOrder = VideoSortOrder.RECENT
        )
        assertEquals(listOf(11L, 10L), recent.map { it.id })

        val popular = VideoRepository.applyLocalFilterAndSort(
            videos = listOf(olderPopular, newerSmaller),
            categoryId = null,
            searchQuery = null,
            sortOrder = VideoSortOrder.POPULAR
        )
        assertEquals(listOf(10L, 11L), popular.map { it.id })

        val searchFiltered = VideoRepository.applyLocalFilterAndSort(
            videos = listOf(olderPopular, newerSmaller),
            categoryId = 2L,
            searchQuery = "strategy",
            sortOrder = VideoSortOrder.RECENT
        )
        assertEquals(listOf(10L), searchFiltered.map { it.id })
    }

    // Test Case 15: Verify Retrofit BASE_URL, endpoints, raw HTTP inspection, logging, and resilient parsing
    @Test
    fun `test 15 video api base url endpoints logging and resilient json parsing`() = runBlocking {
        assertEquals("https://square-firefly-1b55.mb125mb.workers.dev/", VideoApiClient.BASE_URL)
        assertTrue(VideoApiClient.BASE_URL.endsWith("/"))

        val getVideosMethod = VideoApiService::class.java.methods.first { it.name == "getVideos" }
        val getCategoriesMethod = VideoApiService::class.java.methods.first { it.name == "getCategories" }
        val getTagsMethod = VideoApiService::class.java.methods.first { it.name == "getTags" }
        assertEquals("api/videos", getVideosMethod.getAnnotation(GET::class.java)?.value)
        assertEquals("api/categories", getCategoriesMethod.getAnnotation(GET::class.java)?.value)
        assertEquals("api/tags", getTagsMethod.getAnnotation(GET::class.java)?.value)

        val capturedLogs = ArrayList<String>()
        VideoApiLogger.testListener = { level, message -> capturedLogs.add("$level:$message") }
        try {
            val jsonMedia = "application/json".toMediaType()
            val fakeService = object : VideoApiService {
                override suspend fun getVideos(
                    categoryId: Long?,
                    search: String?,
                    sort: String?,
                    page: Int?,
                    limit: Int?
                ): Response<ResponseBody> {
                    val body = """
                        {
                          "success": true,
                          "videos": [
                            {
                              "id": "201",
                              "category_id": 10,
                              "category_name": "Gameplay",
                              "title": "Cosmo Speedrun",
                              "cover_url": "/poster/201.jpg",
                              "video_url": "/video/speedrun.mp4",
                              "tags": ["speedrun", "gameplay"],
                              "views": "450",
                              "likes": 25,
                              "created_at": "2026-12-05 10:00:00"
                            },
                            {
                              "id": 202,
                              "category_id": 10,
                              "category_name": "Gameplay",
                              "title": "",
                              "cover_url": "https://cdn.example.com/202.jpg",
                              "video_url": "https://cdn.example.com/202.mp4",
                              "tags": "gameplay",
                              "views": 120,
                              "likes": 10,
                              "created_at": "2026-12-04 08:00:00"
                            },
                            {
                              "id": 203,
                              "category_id": 2,
                              "category_name": "Babies",
                              "title": "",
                              "video_url": "https://cdn.example.com/blocked.mp4",
                              "tags": "Babies"
                            },
                            "malformed_string_row"
                          ]
                        }
                    """.trimIndent()
                    return Response.success(body.toResponseBody(jsonMedia))
                }

                override suspend fun getCategories(): Response<ResponseBody> {
                    val body = """
                        {
                          "success": true,
                          "categories": [
                            {"id": 10, "name": "Gameplay"},
                            {"id": 2, "name": "Babies"}
                          ]
                        }
                    """.trimIndent()
                    return Response.success(body.toResponseBody(jsonMedia))
                }

                override suspend fun getTags(): Response<ResponseBody> {
                    return Response.error(
                        404,
                        """{"success":false,"error":"Not Found"}""".toResponseBody(jsonMedia)
                    )
                }

                override suspend fun recordView(videoId: Long): Response<ResponseBody> {
                    return Response.success("""{"success":true,"views":451}""".toResponseBody(jsonMedia))
                }

                override suspend fun likeVideo(videoId: Long): Response<ResponseBody> {
                    return Response.success("""{"success":true,"likes":26}""".toResponseBody(jsonMedia))
                }
            }

            val repo = VideoRepository(fakeService)
            val cats = repo.getSafeCategories(forceRefresh = true)
            assertTrue(cats is VideoResult.Success)
            assertEquals(listOf(10L), (cats as VideoResult.Success).data.map { it.id })

            val tags = repo.getSafeTags()
            assertTrue(tags.isEmpty())

            val catalogFeed = repo.getCatalogVideos()
            assertTrue(catalogFeed is VideoResult.Success)
            val catalogPage = (catalogFeed as VideoResult.Success).data
            assertEquals(3, catalogPage.rawCount)
            assertEquals(3, catalogPage.videos.size)

            val normalTitled = catalogPage.videos.first { it.id == 201L }
            val normalUntitled = catalogPage.videos.first { it.id == 202L }
            val restrictedItem = catalogPage.videos.first { it.id == 203L }

            assertFalse(normalTitled.requiresAgeVerification)
            assertTrue(normalTitled.hasValidTitle())
            assertEquals(
                "https://square-firefly-1b55.mb125mb.workers.dev/video/speedrun.mp4",
                normalTitled.videoUrl
            )
            assertEquals(normalTitled.videoUrl, normalTitled.resolveAuthorizedDownloadUrl())

            assertFalse(normalUntitled.requiresAgeVerification)
            assertEquals("", normalUntitled.title)
            assertFalse(normalUntitled.hasValidTitle())

            assertTrue(restrictedItem.requiresAgeVerification)
            assertFalse(restrictedItem.hasValidTitle())
            assertNull(restrictedItem.resolveAuthorizedDownloadUrl())

            // Title-only search matches valid titles and excludes tag/category matches
            val titleSearchPage = repo.getCatalogVideos(searchQuery = "Speedrun") as VideoResult.Success
            assertEquals(listOf(201L), titleSearchPage.data.videos.map { it.id })
            val tagOnlySearchPage = repo.getCatalogVideos(searchQuery = "Babies") as VideoResult.Success
            assertTrue(tagOnlySearchPage.data.videos.isEmpty())

            // Strict safe feed excludes restricted & untitled items cleanly
            val safeFeed = repo.getSafeVideos()
            assertTrue(safeFeed is VideoResult.Success)
            assertEquals(listOf(201L), (safeFeed as VideoResult.Success).data.videos.map { it.id })

            assertTrue(capturedLogs.any { it.contains("[api/videos] HTTP 200 structure") })
            assertTrue(capturedLogs.any { it.contains("[api/tags] HTTP 404") })
            assertTrue(capturedLogs.any { it.contains("Video item[3] is not a JSON object") })
            assertTrue(capturedLogs.any { it.contains("Catalog pipeline summary: http=200") })
        } finally {
            VideoApiLogger.testListener = null
        }
    }

    // Test Case 16: Live workers.dev schema classifies restricted videos with Age Verify & blocks playback/download
    @Test
    fun `test 16 adult-only api payload shows age verify badges without playback or download and excludes hidden items`() = runBlocking {
        val jsonMedia = "application/json".toMediaType()
        val fakeService = object : VideoApiService {
            override suspend fun getVideos(
                categoryId: Long?,
                search: String?,
                sort: String?,
                page: Int?,
                limit: Int?
            ): Response<ResponseBody> {
                val liveLikePayload = """
                    {
                      "success": true,
                      "videos": [
                        {"id":16,"category_id":4,"tags":"Myanmar","title":"ဆယ်ကျော်သက်လေးတွေ","video_url":"https://cdn.example.com/16.mp4","category_name":"Myanmar"},
                        {"id":15,"category_id":4,"tags":"Myanmar","title":"ချိန်းတွေ့ရင်းဘု ( ကိုယ်တိုင်ရိုက် )","video_url":"https://cdn.example.com/15.mp4","category_name":"Myanmar"},
                        {"id":14,"category_id":3,"tags":"Myanmar","title":"မြန်မာမလေး အမုန်းဆွဲ","video_url":"https://cdn.example.com/14.mp4","category_name":"homemade"},
                        {"id":13,"category_id":1,"tags":"","title":"","video_url":"https://cdn.example.com/13.mp4","category_name":"Solo"},
                        {"id":12,"category_id":2,"tags":"Inscet","title":"‌မောင်နှမအင်းဆက်","video_url":"https://cdn.example.com/12.mp4","category_name":"Babies"},
                        {"id":11,"category_id":4,"tags":"Myanmar","title":"Hidden Item","video_url":"https://cdn.example.com/11.mp4","is_hidden":true}
                      ]
                    }
                """.trimIndent()
                return Response.success(liveLikePayload.toResponseBody(jsonMedia))
            }

            override suspend fun getCategories(): Response<ResponseBody> {
                val cats = """
                    {"success":true,"categories":[{"id":4,"name":"Myanmar"},{"id":3,"name":"homemade"},{"id":2,"name":"Babies"},{"id":1,"name":"Solo"}]}
                """.trimIndent()
                return Response.success(cats.toResponseBody(jsonMedia))
            }

            override suspend fun getTags(): Response<ResponseBody> =
                Response.error(404, """{"success":false,"error":"Not Found"}""".toResponseBody(jsonMedia))

            override suspend fun recordView(videoId: Long): Response<ResponseBody> =
                Response.success("""{"success":true}""".toResponseBody(jsonMedia))

            override suspend fun likeVideo(videoId: Long): Response<ResponseBody> =
                Response.success("""{"success":true}""".toResponseBody(jsonMedia))
        }

        val repo = VideoRepository(fakeService)
        val cats = repo.getSafeCategories(forceRefresh = true) as VideoResult.Success
        assertEquals(listOf("Myanmar"), cats.data.map { it.name })

        // Catalog keeps active restricted items labeled with Age Verify and blocks unverified/underage download & playback
        val catalog = repo.getCatalogVideos() as VideoResult.Success
        assertEquals(6, catalog.data.rawCount)
        assertEquals(5, catalog.data.videos.size)
        assertTrue(catalog.data.videos.all { it.requiresAgeVerification })
        assertTrue(catalog.data.videos.all { it.resolveAuthorizedDownloadUrl() == null })
        assertTrue(catalog.data.videos.all { it.resolveAuthorizedDownloadUrl(ageVerified = false) == null })
        assertFalse(catalog.data.videos.first { it.id == 13L }.hasValidTitle())
        assertTrue(catalog.data.videos.first { it.id == 16L }.hasValidTitle())

        // Explicit 18+ confirmation authorizes direct media URL only when explicitly confirmed
        val item16 = catalog.data.videos.first { it.id == 16L }
        assertEquals("https://cdn.example.com/16.mp4", item16.resolveAuthorizedDownloadUrl(ageVerified = true))

        // Strict safe feed remains empty (zero bypasses)
        val safeResult = repo.getSafeVideos() as VideoResult.Success
        assertTrue(safeResult.data.videos.isEmpty())
    }

    @Test
    fun `test 17 recommended videos exclude current video, restricted content, and duplicates`() = runBlocking {
        val jsonMedia = "application/json".toMediaType()
        val fakeService = object : VideoApiService {
            override suspend fun getVideos(
                categoryId: Long?,
                search: String?,
                sort: String?,
                page: Int?,
                limit: Int?
            ): Response<ResponseBody> {
                val payload = """
                    {
                      "success": true,
                      "videos": [
                        {"id":301,"category_id":10,"category_name":"Gameplay","title":"Current Video","video_url":"https://cdn.example.com/301.mp4","views":900},
                        {"id":302,"category_id":10,"category_name":"Gameplay","title":"Recommended One","video_url":"https://cdn.example.com/302.mp4","views":500},
                        {"id":302,"category_id":10,"category_name":"Gameplay","title":"Recommended One","video_url":"https://cdn.example.com/302.mp4","views":500},
                        {"id":303,"category_id":10,"category_name":"Gameplay","title":"","video_url":"https://cdn.example.com/303.mp4","views":250},
                        {"id":304,"category_id":5,"category_name":"18+ Adult","title":"Restricted Clip","video_url":"https://cdn.example.com/304.mp4","is_adult":true,"views":1200}
                      ]
                    }
                """.trimIndent()
                return Response.success(payload.toResponseBody(jsonMedia))
            }

            override suspend fun getCategories(): Response<ResponseBody> {
                val cats = """{"success":true,"categories":[{"id":10,"name":"Gameplay"},{"id":5,"name":"18+ Adult","is_adult":true}]}"""
                return Response.success(cats.toResponseBody(jsonMedia))
            }

            override suspend fun getTags(): Response<ResponseBody> =
                Response.error(404, """{"success":false}""".toResponseBody(jsonMedia))

            override suspend fun recordView(videoId: Long): Response<ResponseBody> =
                Response.success("""{"success":true}""".toResponseBody(jsonMedia))

            override suspend fun likeVideo(videoId: Long): Response<ResponseBody> =
                Response.success("""{"success":true}""".toResponseBody(jsonMedia))
        }

        val repo = VideoRepository(fakeService)
        repo.getCatalogVideos(forceRefreshCategories = true)
        val current = Video(
            id = 301L,
            categoryId = 10L,
            categoryName = "Gameplay",
            title = "Current Video",
            description = "",
            coverUrl = null,
            videoUrl = "https://cdn.example.com/301.mp4",
            embedUrl = null,
            explicitDownloadUrl = null,
            isDownloadAllowed = true,
            durationSeconds = 60L,
            durationText = "01:00",
            tagsRaw = "",
            views = 900L,
            likes = 10L,
            createdAt = ""
        )

        val recommended = repo.getRelatedVideos(current)
        assertEquals(listOf(302L, 303L), recommended.map { it.id })
        assertTrue(recommended.none { it.id == 301L || it.id == 304L || it.requiresAgeVerification })
    }

    @Test
    fun `test 18 smart link ad webview configures auctionr destination allows https redirects and blocks direct downloads`() {
        assertEquals(
            "https://auctionr.org/4/ef835144ea37b26d6785ff65a079c7b1",
            AdWebView.SMART_LINK_URL
        )
        assertEquals(180_000L, AdvertisementManager.AUTO_AD_INTERVAL_MS)
        assertEquals(10, AdvertisementManager.AD_COUNTDOWN_SECONDS)

        assertTrue(AdWebView.isPermittedAdNavigationUrl(AdWebView.SMART_LINK_URL))
        assertTrue(AdWebView.isPermittedAdNavigationUrl("https://redirect.example.com/offer?id=99"))
        assertTrue(AdWebView.isPermittedAdNavigationUrl("about:blank"))

        assertFalse(AdWebView.isPermittedAdNavigationUrl("https://cdn.example.com/promo/fake-installer.apk"))
        assertFalse(AdWebView.isPermittedAdNavigationUrl("https://cdn.example.com/promo/bundle.xapk"))
        assertFalse(AdWebView.isPermittedAdNavigationUrl("http://insecure.example.com/ad"))
        assertFalse(AdWebView.isPermittedAdNavigationUrl("intent://open#Intent;end"))
        assertFalse(AdWebView.isPermittedAdNavigationUrl("javascript:alert(1)"))
    }

    @Test
    fun `test 19 fcm cosmo_users payload parses type title message game_name app_url and image_url safely`() {
        val payload = NotificationDeduplicator.parsePayload(
            data = mapOf(
                "type" to "new_release",
                "title" to "New Release: Cyber Drift",
                "message" to "Version 2.1 is now live on COSMO.",
                "game_name" to "Cyber Drift",
                "app_url" to "https://cosmo-game-store-adult.pages.dev/app?id=cyber-drift",
                "image_url" to "https://cdn.example.com/banners/cyber.jpg"
            )
        )
        assertNotNull(payload)
        assertEquals("new_release", payload!!.type)
        assertEquals("New Release: Cyber Drift", payload.title)
        assertEquals("Version 2.1 is now live on COSMO.", payload.body)
        assertEquals("Cyber Drift", payload.gameName)
        assertEquals("https://cosmo-game-store-adult.pages.dev/app?id=cyber-drift", payload.appUrl)
        assertEquals("https://cdn.example.com/banners/cyber.jpg", payload.imageUrl)

        // General announcement without image_url still parses cleanly with external HTTPS app_url
        val announcement = NotificationDeduplicator.parsePayload(
            data = mapOf(
                "type" to "announcement",
                "title" to "COSMO Update",
                "message" to "Weekend event started!",
                "app_url" to "https://cosmo-game-store-adult.pages.dev/category/action",
                "image_url" to "http://insecure.example.com/banner.jpg"
            )
        )
        assertNotNull(announcement)
        assertEquals("announcement", announcement!!.type)
        assertEquals("https://cosmo-game-store-adult.pages.dev/category/action", announcement.appUrl)
        assertNull(announcement.imageUrl)
        assertEquals("cosmo_users", NewGamePushManager.TOPIC_COSMO_USERS)
    }

    @Test
    fun `test 20 firestore version control blocks only exact matches when enabled and fails open on null config`() {
        val disabledConfig = VersionControlEvaluator.parseConfig(
            mapOf(
                "version_control" to false,
                "blocked_versions" to listOf("1.0.0", "1.0"),
                "latest_version" to "1.0.1",
                "download_url" to "https://example.com/cosmo.apk",
                "display_mode" to "fullscreen"
            )
        )
        val disabledState = VersionControlEvaluator.evaluate("1.0.0", disabledConfig)
        assertFalse(disabledState.isBlocked)

        val dialogConfig = VersionControlEvaluator.parseConfig(
            mapOf(
                "version_control" to true,
                "blocked_versions" to listOf("1.0"),
                "latest_version" to "1.0.1",
                "download_url" to "https://example.com/cosmo.apk",
                "display_mode" to "dialog"
            )
        )
        // Must NOT block 1.0.0 or 1.0.1 when only exact "1.0" is listed
        assertFalse(VersionControlEvaluator.evaluate("1.0.0", dialogConfig).isBlocked)
        assertFalse(VersionControlEvaluator.evaluate("1.0.1", dialogConfig).isBlocked)

        // Must block exact match "1.0" in dialog mode
        val exactMatchDialog = VersionControlEvaluator.evaluate("1.0", dialogConfig)
        assertTrue(exactMatchDialog.isBlocked)
        assertEquals(VersionDisplayMode.DIALOG, exactMatchDialog.displayMode)
        assertEquals("1.0.1", exactMatchDialog.latestVersion)
        assertEquals("https://example.com/cosmo.apk", exactMatchDialog.downloadUrl)

        // Fullscreen mode check
        val fullscreenConfig = VersionControlEvaluator.parseConfig(
            mapOf(
                "version_control" to true,
                "blocked_versions" to listOf("1.0.0"),
                "latest_version" to "1.0.2",
                "download_url" to "https://example.com/cosmo-1.0.2.apk",
                "display_mode" to "fullscreen"
            )
        )
        val exactMatchFullscreen = VersionControlEvaluator.evaluate("1.0.0", fullscreenConfig)
        assertTrue(exactMatchFullscreen.isBlocked)
        assertEquals(VersionDisplayMode.FULLSCREEN, exactMatchFullscreen.displayMode)

        // Null / malformed config must never block users
        assertFalse(VersionControlEvaluator.evaluate("1.0.0", VersionControlEvaluator.parseConfig(null)).isBlocked)
        assertFalse(VersionControlEvaluator.isSafeDownloadUrl("http://example.com/cosmo.apk"))
        assertTrue(VersionControlEvaluator.isSafeDownloadUrl("https://example.com/cosmo.apk"))
    }

    // Test Case 22: Xvcomic parser normalization and exact ordering preservation
    @Test
    fun `test 22 xvcomic parser normalizes fields, filters empty chapters, falls back to images, and preserves exact order`() {
        val rawJson = """
            [
              {
                "id": "101",
                "title": "Ordered Tale",
                "cover_url": "https://cdn.example.com/cover101.jpg",
                "tags": ["Fantasy", "", 42, "Drama"],
                "created_at": 1700000100,
                "chapters": [
                  { "name": "Prologue", "images": ["https://cdn.example.com/p3.jpg", "", "https://cdn.example.com/p1.jpg", "https://cdn.example.com/p2.jpg"] },
                  { "name": "Empty Chapter", "images": ["", null] },
                  { "name": "", "images": ["https://cdn.example.com/c2_b.jpg", "https://cdn.example.com/c2_a.jpg"] }
                ]
              },
              {
                "id": null,
                "title": 999,
                "cover_url": null,
                "tags": "invalid-not-array",
                "created_at": 1700000200,
                "chapters": [],
                "images": ["https://cdn.example.com/single_9.jpg", "https://cdn.example.com/single_1.jpg"]
              },
              {
                "id": 3,
                "title": "No Pages",
                "created_at": "invalid"
              }
            ]
        """.trimIndent()

        val comics = ComicApiJsonParser.parseComicsArray(rawJson)
        assertEquals(3, comics.size)

        // Sorted descending by created_at: 1700000200, 1700000100, 0
        assertEquals(0L, comics[0].id)
        assertEquals("Untitled", comics[0].title)
        assertEquals("", comics[0].coverUrl)
        assertTrue(comics[0].tags.isEmpty())
        assertEquals(1, comics[0].chapters.size)
        assertEquals("Chapter 1", comics[0].chapters[0].name)
        assertEquals(
            listOf("https://cdn.example.com/single_9.jpg", "https://cdn.example.com/single_1.jpg"),
            comics[0].chapters[0].images
        )

        val ordered = comics[1]
        assertEquals(101L, ordered.id)
        assertEquals("Ordered Tale", ordered.title)
        assertEquals(listOf("Fantasy", "Drama"), ordered.tags)
        assertEquals(2, ordered.chapters.size)
        assertEquals("Prologue", ordered.chapters[0].name)
        // Exact non-alphabetical order must be preserved
        assertEquals(
            listOf(
                "https://cdn.example.com/p3.jpg",
                "https://cdn.example.com/p1.jpg",
                "https://cdn.example.com/p2.jpg"
            ),
            ordered.chapters[0].images
        )
        // Third original element (index 2) gets fallback name "Chapter 3"
        assertEquals("Chapter 3", ordered.chapters[1].name)
        assertEquals(
            listOf("https://cdn.example.com/c2_b.jpg", "https://cdn.example.com/c2_a.jpg"),
            ordered.chapters[1].images
        )

        assertEquals(3L, comics[2].id)
        assertEquals(0L, comics[2].createdAt)
        assertTrue(comics[2].chapters.isEmpty())
    }

    // Test Case 23: Non-array rejection and fileType matching
    @Test
    fun `test 23 xvcomic parser rejects non-array json and fileType matches archive extensions`() {
        var threwForObject = false
        try {
            ComicApiJsonParser.parseComicsArray("""{"comics":[]}""")
        } catch (e: IllegalStateException) {
            threwForObject = e.message == "Unexpected response"
        }
        assertTrue(threwForObject)

        var threwForMalformed = false
        try {
            ComicApiJsonParser.parseComicsArray("{not json")
        } catch (e: IllegalStateException) {
            threwForMalformed = e.message == "Unexpected response"
        }
        assertTrue(threwForMalformed)

        assertEquals("PDF", XvcomicUtils.fileType("https://cdn.example.com/book.pdf?token=1#page=2"))
        assertEquals("CBZ", XvcomicUtils.fileType("https://cdn.example.com/vol1.CBZ"))
        assertEquals("CBR", XvcomicUtils.fileType("https://cdn.example.com/vol2.cbr?dl=1"))
        assertEquals("ZIP", XvcomicUtils.fileType("https://cdn.example.com/pack.zip"))
        assertEquals("RAR", XvcomicUtils.fileType("https://cdn.example.com/pack.rar"))
        assertEquals("7Z", XvcomicUtils.fileType("https://cdn.example.com/pack.7z"))
        assertEquals("File", XvcomicUtils.fileType("https://cdn.example.com/image.jpg"))
        assertEquals("File", XvcomicUtils.fileType(""))
    }

    // Test Case 24: ComicRepository cache, clear-on-failure, refresh, and search
    @Test
    fun `test 24 comic repository caches success, clears on failure, refreshes, and searches title and tags`(): Unit = runBlocking {
        var callCount = 0
        var shouldFail = false
        val sampleComics = listOf(
            Comic(1L, "Starlight Odyssey", "https://cdn.example.com/1.jpg", listOf("Sci-Fi", "Action"), listOf(ComicChapter("Ch 1", listOf("https://cdn.example.com/p1.jpg"))), 200L),
            Comic(2L, "Quiet Harbor", "https://cdn.example.com/2.jpg", listOf("Slice of Life", "Mystery"), listOf(ComicChapter("Ch 1", listOf("https://cdn.example.com/p2.jpg"))), 100L)
        )
        val repo = ComicRepository {
            callCount++
            if (shouldFail) throw IllegalStateException("Request failed")
            sampleComics
        }

        val first = repo.fetchComics()
        assertTrue(first is ComicResult.Success)
        assertEquals(1, callCount)

        // Second call uses cache
        val second = repo.fetchComics()
        assertTrue(second is ComicResult.Success)
        assertEquals(1, callCount)

        // Search filters by title and tags
        assertEquals(listOf(1L), repo.filterAndSearch(sampleComics, "starlight").map { it.id })
        assertEquals(listOf(2L), repo.filterAndSearch(sampleComics, "mystery").map { it.id })
        assertEquals(listOf(1L, 2L), repo.filterAndSearch(sampleComics, " ").map { it.id })

        // Force refresh failure clears cache
        shouldFail = true
        val failed = repo.fetchComics(forceRefresh = true)
        assertTrue(failed is ComicResult.Error)
        assertEquals(2, callCount)

        // Next call retries instead of returning stale cache
        shouldFail = false
        val recovered = repo.fetchComics(forceRefresh = false)
        assertTrue(recovered is ComicResult.Success)
        assertEquals(3, callCount)
    }

    // Test Case 25: Itch.io main store, Cosmo store trust, and all-file native download classification
    @Test
    fun `test 25 itch io main store, cosmo store trust, and all file types allowed for native download`() {
        assertEquals("https://itch.io/games/platform-android/tag-adult", UrlClassifier.ITCH_STORE_URL)
        assertEquals("https://itch.io/games/platform-android/tag-adult", UrlClassifier.STORE_URL)
        assertEquals("https://cosmo-game-store-adult.pages.dev/", UrlClassifier.COSMO_STORE_URL)

        // Both stores and their subdomains are trusted in-store hosts
        assertTrue(UrlClassifier.isTrustedStoreHost("itch.io"))
        assertTrue(UrlClassifier.isTrustedStoreHost("creator.itch.io"))
        assertTrue(UrlClassifier.isTrustedStoreHost("cosmo-game-store-adult.pages.dev"))
        assertFalse(UrlClassifier.isTrustedStoreHost("evil-itch.io"))
        assertFalse(UrlClassifier.isTrustedStoreHost("evil-cosmo-game-store-adult.pages.dev"))

        // Deep link fallback stays on Cosmo Game Store
        assertEquals(UrlClassifier.COSMO_STORE_URL, DeepLinkHandler.STORE_URL)

        // Itch.io file routes probe headers; CDN and non-APK archives classify as direct native downloads
        val itchFileRoute = UrlClassifier.classify("https://creator.itch.io/sample-game/file/12345")
        assertEquals(UrlClassifier.Category.DOWNLOAD_HOSTING_PAGE, itchFileRoute.category)
        assertTrue(itchFileRoute.shouldProbeHeaders)

        val zipDownload = UrlClassifier.classify("https://v6p9d9t4.ssl.hwcdn.net/files/game-build.zip")
        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, zipDownload.category)

        val rarDownload = UrlClassifier.classify(
            url = "https://cdn.example.com/files/archive",
            mimeType = "application/vnd.rar"
        )
        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, rarDownload.category)

        val sevenZDownload = UrlClassifier.classify("https://cdn.example.com/files/pack.7z")
        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, sevenZDownload.category)

        val pdfDownload = UrlClassifier.classify("https://cdn.example.com/docs/manual.pdf")
        assertEquals(UrlClassifier.Category.DIRECT_DOWNLOAD, pdfDownload.category)

        // HTML stays navigation / never treated as a downloadable MIME
        assertFalse(UrlClassifier.isAnyDownloadMime("text/html"))
        assertFalse(UrlClassifier.isAnyDownloadMime("application/xhtml+xml"))
        assertTrue(UrlClassifier.isAnyDownloadMime("application/x-rar-compressed"))
        assertTrue(UrlClassifier.isAnyDownloadMime("application/x-7z-compressed"))
        assertTrue(UrlClassifier.isAnyDownloadMime("video/mp4"))
    }
}
