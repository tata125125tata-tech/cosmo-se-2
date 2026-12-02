package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    // Test Case 1: Website normal navigation & Store URL preservation
    @Test
    fun `test 1 website normal navigation stays in Main WebView`() {
        val home = UrlClassifier.classify("https://cosmo-game.pages.dev/")
        val gamePage = UrlClassifier.classify("https://cosmo-game.pages.dev/app?id=132")
        val categoryPage = UrlClassifier.classify("https://cosmo-game.pages.dev/category/action")
        val unknownExternal = UrlClassifier.classify("https://example.org/blog/review")

        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, home.category)
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, gamePage.category)
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, categoryPage.category)
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, unknownExternal.category)
        assertFalse(UrlClassifier.isDesignatedAdUrl("https://example.org/blog/review"))
        assertTrue(UrlClassifier.isTrustedStoreHost("cosmo-game.pages.dev"))
        assertFalse(UrlClassifier.isTrustedStoreHost("evil-cosmo-game.pages.dev"))
    }

    // Test Case 2: Advertisement links -> Floating Ad Browser (5s countdown, Close disabled until 5s)
    @Test
    fun `test 2 advertisement links classify as ADVERTISEMENT`() {
        val networkAd = UrlClassifier.classify("https://doubleclick.net/promo")
        val pathAd = UrlClassifier.classify("https://cosmo-game.pages.dev/ads/banner")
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
        val storeDownloadRoute = UrlClassifier.classify("https://cosmo-game.pages.dev/download/132")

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
        val directApk = UrlClassifier.classify("https://cosmo-game.pages.dev/files/space-runner.apk")
        val apkInsideAdsPath = UrlClassifier.classify("https://cdn.example.com/ads/space-runner.apk")
        val mimeApk = UrlClassifier.classify(
            url = "https://cosmo-game.pages.dev/download/132",
            mimeType = "application/vnd.android.package-archive",
            contentDisposition = "attachment; filename=\"SpaceRunner_v1.2.apk\""
        )
        val rfc5987Apk = UrlClassifier.classify(
            url = "https://cosmo-game.pages.dev/download/132",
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
        val validDetail = DeepLinkHandler.parseStoreDeepLink("https://cosmo-game.pages.dev/app?id=132")
        assertTrue(validDetail is DeepLinkHandler.DeepLinkResolution.GameDetail)
        val detail = validDetail as DeepLinkHandler.DeepLinkResolution.GameDetail
        assertEquals("132", detail.gameId)
        assertEquals("https://cosmo-game.pages.dev/app?id=132", detail.targetUrl)

        val validPathDetail = DeepLinkHandler.parseStoreDeepLink("https://cosmo-game.pages.dev/app/cyber-drift_2")
        assertTrue(validPathDetail is DeepLinkHandler.DeepLinkResolution.GameDetail)
        assertEquals(
            "https://cosmo-game.pages.dev/app?id=cyber-drift_2",
            (validPathDetail as DeepLinkHandler.DeepLinkResolution.GameDetail).targetUrl
        )

        val missingId = DeepLinkHandler.parseStoreDeepLink("https://cosmo-game.pages.dev/app")
        assertTrue(missingId is DeepLinkHandler.DeepLinkResolution.InvalidGameId)
        assertEquals(
            DeepLinkHandler.STORE_URL,
            (missingId as DeepLinkHandler.DeepLinkResolution.InvalidGameId).fallbackUrl
        )

        val invalidId = DeepLinkHandler.parseStoreDeepLink("https://cosmo-game.pages.dev/app?id=../../etc/passwd")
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
                "deep_link" to "https://cosmo-game.pages.dev/app?id=132"
            )
        )
        assertNotNull(payload)
        assertEquals("COSMO GAME STORE", payload!!.title)
        assertEquals("New Game Available: Cyber Drift", payload.body)
        assertEquals("132", payload.gameId)
        assertEquals("Cyber Drift", payload.gameName)
        assertEquals("https://cosmo-game.pages.dev/app?id=132", payload.deepLink)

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
            extraDeepLink = "https://cosmo-game.pages.dev/app?id=132",
            extraGameId = "132",
            extraGameName = "Cyber Drift"
        )
        assertTrue(resolvedFromNotification is DeepLinkHandler.DeepLinkResolution.GameDetail)
        assertEquals(
            "https://cosmo-game.pages.dev/app?id=132",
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
            "https://cosmo-game.pages.dev/app?id=405",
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
}
