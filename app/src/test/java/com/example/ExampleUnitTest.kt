package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun trustedStoreHostValidation() {
        assertTrue(CosmoWebViewHelper.isTrustedStoreHost("cosmo-game.pages.dev"))
        assertTrue(CosmoWebViewHelper.isTrustedStoreHost("cdn.cosmo-game.pages.dev"))
        assertFalse(CosmoWebViewHelper.isTrustedStoreHost("evil-cosmo-game.pages.dev"))
        assertFalse(CosmoWebViewHelper.isTrustedStoreHost("example.com"))
    }

    @Test
    fun adDetectionNeverInterceptsApkOrXapkDownloads() {
        assertTrue(CosmoWebViewHelper.isDesignatedAdUrl("https://doubleclick.net/promo"))
        assertTrue(CosmoWebViewHelper.isDesignatedAdUrl("https://example.com/ads/banner"))
        assertTrue(CosmoWebViewHelper.isDesignatedAdUrl("https://example.com/offer?utm_source=cosmo_ad"))

        // Never treat APK / XAPK / OBB package URLs as ads
        assertFalse(CosmoWebViewHelper.isDesignatedAdUrl("https://cdn.example.com/ads/game.apk"))
        assertFalse(CosmoWebViewHelper.isDesignatedAdUrl("https://cdn.example.com/game-bundle.xapk"))
        assertFalse(CosmoWebViewHelper.isDesignatedAdUrl("https://cosmo-game.pages.dev/game/space-runner"))
    }

    @Test
    fun downloadFormatAndMimeDetection() {
        assertEquals(DownloadFormat.APK, DownloadFormat.detect("space.apk", null))
        assertEquals(DownloadFormat.XAPK, DownloadFormat.detect("space.xapk", "application/octet-stream"))
        assertEquals(DownloadFormat.OBB, DownloadFormat.detect("main.1.com.game.obb", null))
        assertTrue(DownloadManagerHelper.isApkMime("application/vnd.android.package-archive"))
        assertTrue(DownloadManagerHelper.isHtmlMime("text/html"))
        assertTrue(DownloadManagerHelper.isWebPageExtension("download_page.html"))
        assertFalse(DownloadManagerHelper.isWebPageExtension("space-game-v1.xapk"))
        assertEquals("game_v1.2.apk", DownloadManagerHelper.sanitizeFileName("https://example.com/game v1.2.apk"))
    }

    @Test
    fun zipPathTraversalPrevention() {
        assertTrue(XapkInstaller.isSafeZipEntryName("manifest.json"))
        assertTrue(XapkInstaller.isSafeZipEntryName("base.apk"))
        assertTrue(XapkInstaller.isSafeZipEntryName("Android/obb/com.example.game/main.1.obb"))

        assertFalse(XapkInstaller.isSafeZipEntryName("../evil.apk"))
        assertFalse(XapkInstaller.isSafeZipEntryName("foo/../../evil.apk"))
        assertFalse(XapkInstaller.isSafeZipEntryName("/etc/passwd"))
        assertFalse(XapkInstaller.isSafeZipEntryName("..\\evil.apk"))
    }
}
