package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    // Test Case 1: Website normal navigation
    @Test
    fun `test 1 website normal navigation stays in Main WebView`() {
        val home = UrlClassifier.classify("https://cosmo-game.pages.dev/")
        val gamePage = UrlClassifier.classify("https://cosmo-game.pages.dev/app?id=132")
        val categoryPage = UrlClassifier.classify("https://cosmo-game.pages.dev/category/action")

        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, home.category)
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, gamePage.category)
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, categoryPage.category)
        assertTrue(UrlClassifier.isTrustedStoreHost("cosmo-game.pages.dev"))
        assertFalse(UrlClassifier.isTrustedStoreHost("evil-cosmo-game.pages.dev"))
    }

    // Test Case 2: Advertisement links -> Floating Ad Browser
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
    }

    // Test Case 3: APK download buttons -> DownloadManager (priority DOWNLOAD > ADVERTISEMENT)
    @Test
    fun `test 3 apk download buttons never misclassified as advertisements`() {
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

        assertEquals(UrlClassifier.Category.DOWNLOAD, directApk.category)
        assertEquals(DownloadFormat.APK, directApk.packageFormat)

        assertEquals(UrlClassifier.Category.DOWNLOAD, apkInsideAdsPath.category)
        assertFalse(UrlClassifier.isDesignatedAdUrl("https://cdn.example.com/ads/space-runner.apk"))

        assertEquals(UrlClassifier.Category.DOWNLOAD, mimeApk.category)
        assertEquals("SpaceRunner_v1.2.apk", mimeApk.suggestedFileName)

        assertEquals(UrlClassifier.Category.DOWNLOAD, rfc5987Apk.category)
        assertEquals("Space Runner v2.apk", rfc5987Apk.suggestedFileName)
    }

    // Test Case 4: XAPK and OBB download buttons -> DownloadManager
    @Test
    fun `test 4 xapk and obb download buttons classify as DOWNLOAD`() {
        val xapkUrl = UrlClassifier.classify("https://cdn.example.com/game-bundle.xapk")
        val xapkMime = UrlClassifier.classify(
            url = "https://dl.example.com/release/132",
            mimeType = "application/vnd.android.xapk",
            contentDisposition = "attachment; filename=cyber_drift.xapk"
        )
        val obbUrl = UrlClassifier.classify("https://cdn.example.com/main.102.com.cosmo.game.obb")

        assertEquals(UrlClassifier.Category.DOWNLOAD, xapkUrl.category)
        assertEquals(DownloadFormat.XAPK, xapkUrl.packageFormat)

        assertEquals(UrlClassifier.Category.DOWNLOAD, xapkMime.category)
        assertEquals(DownloadFormat.XAPK, xapkMime.packageFormat)

        assertEquals(UrlClassifier.Category.DOWNLOAD, obbUrl.category)
        assertEquals(DownloadFormat.OBB, obbUrl.packageFormat)
    }

    // Test Case 5: External CDN downloads, signed URL preservation, and HTML hosting page protection
    @Test
    fun `test 5 external CDN signed URLs preserved and HTML pages never downloaded as APK`() {
        val signedS3Apk = "https://bucket.s3.amazonaws.com/releases/132?response-content-disposition=attachment%3Bfilename%3Dgame.apk&X-Amz-Signature=deadbeef1234"
        val s3Result = UrlClassifier.classify(signedS3Apk)
        assertEquals(UrlClassifier.Category.DOWNLOAD, s3Result.category)
        assertEquals(DownloadFormat.APK, s3Result.packageFormat)
        assertTrue(DownloadManagerHelper.isValidHttpsDownloadUrl(signedS3Apk))

        // Signed CDN without extension in URL should be flagged for header probing, NOT treated as an ad
        val opaqueR2 = UrlClassifier.classify(
            url = "https://pub-12345.r2.dev/assets/98765?token=abc",
            anchorHint = UrlClassifier.AnchorDownloadHint(hasDownloadAttribute = true, anchorText = "Download APK")
        )
        assertEquals(UrlClassifier.Category.NORMAL_NAVIGATION, opaqueR2.category)
        assertTrue(opaqueR2.isPotentialDownloadOrCdn)

        // HTML hosting page must remain NORMAL_NAVIGATION (never DOWNLOAD)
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
