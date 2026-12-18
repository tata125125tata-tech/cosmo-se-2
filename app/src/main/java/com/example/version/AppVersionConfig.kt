package com.example.version

import com.example.UrlClassifier
import java.util.Locale

enum class VersionDisplayMode {
    FULLSCREEN,
    DIALOG
}

data class AppVersionConfig(
    val versionControlEnabled: Boolean = false,
    val blockedVersions: List<String> = emptyList(),
    val latestVersion: String = "",
    val downloadUrl: String = "",
    val displayMode: VersionDisplayMode = VersionDisplayMode.FULLSCREEN
)

data class VersionGateState(
    val isBlocked: Boolean = false,
    val installedVersion: String = "",
    val latestVersion: String = "",
    val downloadUrl: String = "",
    val displayMode: VersionDisplayMode = VersionDisplayMode.FULLSCREEN,
    val hasServerConfirmation: Boolean = false,
    val lastErrorMessage: String? = null
)

object VersionControlEvaluator {

    fun parseConfig(data: Map<String, Any?>?): AppVersionConfig? {
        if (data == null) return null
        val versionControlEnabled = data["version_control"] as? Boolean ?: false
        val blockedVersions = (data["blocked_versions"] as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.takeIf { ver -> ver.isNotEmpty() } }
            ?: emptyList()
        val latestVersion = (data["latest_version"] as? String)?.trim().orEmpty()
        val downloadUrl = (data["download_url"] as? String)?.trim().orEmpty()
        val rawMode = (data["display_mode"] as? String)?.trim()?.lowercase(Locale.US).orEmpty()
        val displayMode = when (rawMode) {
            "dialog", "floating", "floating_dialog" -> VersionDisplayMode.DIALOG
            else -> VersionDisplayMode.FULLSCREEN
        }
        return AppVersionConfig(
            versionControlEnabled = versionControlEnabled,
            blockedVersions = blockedVersions,
            latestVersion = latestVersion,
            downloadUrl = downloadUrl,
            displayMode = displayMode
        )
    }

    fun isExactVersionBlocked(installedVersion: String, config: AppVersionConfig?): Boolean {
        if (config == null || !config.versionControlEnabled) return false
        val cleanInstalled = installedVersion.trim()
        if (cleanInstalled.isEmpty()) return false
        return config.blockedVersions.any { it.trim() == cleanInstalled }
    }

    fun evaluate(
        installedVersion: String,
        config: AppVersionConfig?,
        hasServerConfirmation: Boolean = config != null,
        lastErrorMessage: String? = null
    ): VersionGateState {
        val blocked = isExactVersionBlocked(installedVersion, config)
        return VersionGateState(
            isBlocked = blocked,
            installedVersion = installedVersion.trim(),
            latestVersion = config?.latestVersion.orEmpty(),
            downloadUrl = config?.downloadUrl.orEmpty(),
            displayMode = config?.displayMode ?: VersionDisplayMode.FULLSCREEN,
            hasServerConfirmation = hasServerConfirmation,
            lastErrorMessage = lastErrorMessage
        )
    }

    fun isSafeDownloadUrl(url: String?): Boolean {
        return UrlClassifier.isSafeHttpsUrl(url)
    }
}
