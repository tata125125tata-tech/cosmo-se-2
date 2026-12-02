package com.example

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream

object InstallHelper {

    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val MIN_VALID_PACKAGE_BYTES = 100L

    sealed class ApkValidationResult {
        data class Valid(
            val file: File,
            val packageName: String,
            val appLabel: String?,
            val iconDrawable: Drawable?,
            val format: DownloadFormat = DownloadFormat.APK
        ) : ApkValidationResult()

        data class Invalid(val reason: String) : ApkValidationResult()
    }

    sealed class InstallLaunchResult {
        data object Launched : InstallLaunchResult()
        data class NeedsUnknownAppPermission(val settingsIntent: Intent) : InstallLaunchResult()
        data class Error(val message: String) : InstallLaunchResult()
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createUnknownAppSourcesIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    fun validatePackageFile(
        context: Context,
        localFilePath: String?,
        format: DownloadFormat
    ): ApkValidationResult {
        return when (format) {
            DownloadFormat.XAPK -> validateXapkFile(context, localFilePath)
            DownloadFormat.APK -> validateApkFile(context, localFilePath)
            else -> {
                if (localFilePath?.endsWith(".xapk", ignoreCase = true) == true) {
                    validateXapkFile(context, localFilePath)
                } else {
                    validateApkFile(context, localFilePath)
                }
            }
        }
    }

    private fun validateXapkFile(context: Context, localFilePath: String?): ApkValidationResult {
        val file = resolveFileFromPathOrUri(localFilePath)
            ?: return ApkValidationResult.Invalid("Downloaded XAPK file is unavailable.")
        if (!file.exists() || !file.isFile || !file.canRead()) {
            return ApkValidationResult.Invalid("XAPK file cannot be read on storage.")
        }
        if (file.length() < MIN_VALID_PACKAGE_BYTES || !hasZipMagicBytes(file)) {
            return ApkValidationResult.Invalid("File is not a valid XAPK archive.")
        }
        val inspection = XapkInstaller.inspectXapkArchive(context, file.absolutePath)
        return if (inspection.isValid) {
            ApkValidationResult.Valid(
                file = file,
                packageName = inspection.packageName ?: file.nameWithoutExtension,
                appLabel = inspection.appLabel,
                iconDrawable = XapkInstaller.extractXapkIcon(context, file.absolutePath),
                format = DownloadFormat.XAPK
            )
        } else {
            ApkValidationResult.Invalid(inspection.errorReason ?: "Invalid XAPK archive.")
        }
    }

    fun validateApkFile(context: Context, localFilePath: String?): ApkValidationResult {
        if (localFilePath.isNullOrBlank()) {
            return ApkValidationResult.Invalid("Missing file path.")
        }
        val file = resolveFileFromPathOrUri(localFilePath)
            ?: return ApkValidationResult.Invalid("Downloaded file is unavailable.")

        if (!file.exists() || !file.isFile || !file.canRead()) {
            return ApkValidationResult.Invalid("APK file cannot be read on storage.")
        }
        if (file.length() < MIN_VALID_PACKAGE_BYTES) {
            return ApkValidationResult.Invalid("Downloaded file is too small to be a valid APK.")
        }
        if (!hasZipMagicBytes(file)) {
            return ApkValidationResult.Invalid("File is not a valid APK archive (possible HTML or corrupted download).")
        }

        val pm = context.packageManager
        val packageInfo = getArchivePackageInfo(pm, file.absolutePath)
            ?: return ApkValidationResult.Invalid("Android could not parse the APK package manifest.")

        val pkgName = packageInfo.packageName
        if (pkgName.isNullOrBlank()) {
            return ApkValidationResult.Invalid("APK package name is missing.")
        }

        val appInfo = packageInfo.applicationInfo?.apply {
            sourceDir = file.absolutePath
            publicSourceDir = file.absolutePath
        }
        val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
        val icon = appInfo?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }

        return ApkValidationResult.Valid(
            file = file,
            packageName = pkgName,
            appLabel = label,
            iconDrawable = icon,
            format = DownloadFormat.APK
        )
    }

    fun extractPackageIcon(
        context: Context,
        localFilePath: String?,
        format: DownloadFormat
    ): Drawable? {
        return when (format) {
            DownloadFormat.XAPK -> XapkInstaller.extractXapkIcon(context, localFilePath)
            DownloadFormat.APK -> extractApkIcon(context, localFilePath)
            else -> null
        }
    }

    fun extractApkIcon(context: Context, localFilePath: String?): Drawable? {
        val file = resolveFileFromPathOrUri(localFilePath) ?: return null
        if (!file.exists() || !hasZipMagicBytes(file)) return null
        val pm = context.packageManager
        val info = getArchivePackageInfo(pm, file.absolutePath) ?: return null
        val appInfo = info.applicationInfo ?: return null
        appInfo.sourceDir = file.absolutePath
        appInfo.publicSourceDir = file.absolutePath
        return runCatching { pm.getApplicationIcon(appInfo) }.getOrNull()
    }

    fun launchApkInstaller(context: Context, item: DownloadItem): InstallLaunchResult {
        val validation = validateApkFile(context, item.localFilePath)
        if (validation !is ApkValidationResult.Valid) {
            val reason = (validation as ApkValidationResult.Invalid).reason
            return InstallLaunchResult.Error(reason)
        }

        if (!canRequestPackageInstalls(context)) {
            return InstallLaunchResult.NeedsUnknownAppPermission(createUnknownAppSourcesIntent(context))
        }

        val contentUri = try {
            FileProvider.getUriForFile(
                context,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                validation.file
            )
        } catch (e: IllegalArgumentException) {
            return InstallLaunchResult.Error(
                context.getString(R.string.install_launch_error, e.localizedMessage ?: "FileProvider error")
            )
        }

        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        return try {
            context.startActivity(installIntent)
            InstallLaunchResult.Launched
        } catch (_: ActivityNotFoundException) {
            @Suppress("DEPRECATION")
            val legacyIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = contentUri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            try {
                context.startActivity(legacyIntent)
                InstallLaunchResult.Launched
            } catch (_: ActivityNotFoundException) {
                InstallLaunchResult.Error(
                    context.getString(R.string.install_launch_error, "No package installer found.")
                )
            } catch (e: SecurityException) {
                InstallLaunchResult.Error(
                    context.getString(R.string.install_launch_error, e.localizedMessage ?: "Permission denied.")
                )
            } catch (e: Exception) {
                InstallLaunchResult.Error(
                    context.getString(R.string.install_launch_error, e.localizedMessage ?: "Unknown error.")
                )
            }
        } catch (e: SecurityException) {
            InstallLaunchResult.Error(
                context.getString(R.string.install_launch_error, e.localizedMessage ?: "Permission denied.")
            )
        } catch (e: Exception) {
            InstallLaunchResult.Error(
                context.getString(R.string.install_launch_error, e.localizedMessage ?: "Unknown error.")
            )
        }
    }

    private fun resolveFileFromPathOrUri(pathOrUri: String?): File? {
        if (pathOrUri.isNullOrBlank()) return null
        return if (pathOrUri.startsWith("file://")) {
            Uri.parse(pathOrUri).path?.let { File(it) }
        } else {
            File(pathOrUri)
        }
    }

    private fun hasZipMagicBytes(file: File): Boolean {
        return try {
            FileInputStream(file).use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read == 4 &&
                    header[0] == 0x50.toByte() &&
                    header[1] == 0x4B.toByte() &&
                    header[2] == 0x03.toByte() &&
                    header[3] == 0x04.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, archiveFilePath: String): PackageInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    archiveFilePath,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong())
                )
            } else {
                pm.getPackageArchiveInfo(archiveFilePath, PackageManager.GET_META_DATA)
            }
        } catch (_: Exception) {
            null
        }
    }
}
