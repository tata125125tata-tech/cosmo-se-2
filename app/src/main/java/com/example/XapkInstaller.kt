package com.example

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

object XapkInstaller {

    private const val ACTION_XAPK_INSTALL_STATUS = "com.example.ACTION_XAPK_INSTALL_STATUS"
    private const val EXTRA_SESSION_ID = "extra_session_id"

    data class XapkInspectionResult(
        val isValid: Boolean,
        val packageName: String? = null,
        val appLabel: String? = null,
        val apkEntriesCount: Int = 0,
        val obbEntriesCount: Int = 0,
        val errorReason: String? = null
    )

    data class ExtractedXapk(
        val stagingDir: File,
        val packageName: String,
        val appLabel: String?,
        val apkFiles: List<File>,
        val obbFiles: List<File>
    )

    sealed class PrepareResult {
        data class Ready(val extracted: ExtractedXapk) : PrepareResult()
        data class Error(val message: String) : PrepareResult()
    }

    sealed class SessionStartResult {
        data object Started : SessionStartResult()
        data class NeedsUnknownAppPermission(val settingsIntent: Intent) : SessionStartResult()
        data class Error(val message: String) : SessionStartResult()
    }

    fun inspectXapkArchive(context: Context, xapkPath: String?): XapkInspectionResult {
        if (xapkPath.isNullOrBlank()) {
            return XapkInspectionResult(false, errorReason = "Missing XAPK file path.")
        }
        val file = File(xapkPath)
        if (!file.exists() || !file.isFile || file.length() < 100L) {
            return XapkInspectionResult(false, errorReason = "XAPK file is missing or incomplete.")
        }

        return try {
            ZipFile(file).use { zip ->
                var apkCount = 0
                var obbCount = 0
                var manifestPkg: String? = null
                var manifestName: String? = null

                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!isSafeZipEntryName(entry.name)) {
                        return XapkInspectionResult(
                            false,
                            errorReason = "Rejected unsafe archive entry: ${entry.name}"
                        )
                    }
                    if (entry.isDirectory) continue
                    val lower = entry.name.lowercase(Locale.US)
                    when {
                        lower == "manifest.json" -> {
                            zip.getInputStream(entry).bufferedReader().use { reader ->
                                runCatching {
                                    val json = JSONObject(reader.readText())
                                    manifestPkg = json.optString("package_name").takeIf { it.isNotBlank() }
                                    manifestName = json.optString("name").takeIf { it.isNotBlank() }
                                }
                            }
                        }
                        lower.endsWith(".apk") -> apkCount++
                        lower.endsWith(".obb") -> obbCount++
                    }
                }

                if (apkCount == 0) {
                    XapkInspectionResult(
                        false,
                        errorReason = "Archive contains no APK files."
                    )
                } else {
                    XapkInspectionResult(
                        isValid = true,
                        packageName = manifestPkg,
                        appLabel = manifestName,
                        apkEntriesCount = apkCount,
                        obbEntriesCount = obbCount
                    )
                }
            }
        } catch (e: Exception) {
            XapkInspectionResult(
                false,
                errorReason = "Invalid XAPK archive: ${e.localizedMessage ?: "corrupt ZIP"}"
            )
        }
    }

    fun extractXapkIcon(context: Context, xapkPath: String?): Drawable? {
        if (xapkPath.isNullOrBlank()) return null
        val file = File(xapkPath)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            ZipFile(file).use { zip ->
                val iconEntry = zip.getEntry("icon.png") ?: return null
                if (!isSafeZipEntryName(iconEntry.name)) return null
                zip.getInputStream(iconEntry).use { input ->
                    val bitmap = BitmapFactory.decodeStream(input) ?: return null
                    BitmapDrawable(context.resources, bitmap)
                }
            }
        }.getOrNull()
    }

    fun extractAndValidate(context: Context, xapkPath: String?): PrepareResult {
        if (xapkPath.isNullOrBlank()) {
            return PrepareResult.Error("Missing XAPK file path.")
        }
        val sourceFile = File(xapkPath)
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return PrepareResult.Error("XAPK file no longer exists on storage.")
        }

        val stagingRoot = File(context.cacheDir, "xapk_staging")
        val stagingDir = File(stagingRoot, "${sourceFile.name.hashCode()}_${sourceFile.length()}")
        if (stagingDir.exists()) {
            stagingDir.deleteRecursively()
        }
        if (!stagingDir.mkdirs()) {
            return PrepareResult.Error("Unable to create temporary extraction directory.")
        }

        val apkFiles = ArrayList<File>()
        val obbFiles = ArrayList<File>()
        var manifestPkg: String? = null
        var manifestName: String? = null

        try {
            val canonicalStaging = stagingDir.canonicalPath
            ZipFile(sourceFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry: ZipEntry = entries.nextElement()
                    if (!isSafeZipEntryName(entry.name)) {
                        stagingDir.deleteRecursively()
                        return PrepareResult.Error("Security error: unsafe path in XAPK archive.")
                    }
                    if (entry.isDirectory) continue

                    val lower = entry.name.lowercase(Locale.US)
                    if (lower == "manifest.json") {
                        zip.getInputStream(entry).bufferedReader().use { reader ->
                            runCatching {
                                val json = JSONObject(reader.readText())
                                manifestPkg = json.optString("package_name").takeIf { it.isNotBlank() }
                                manifestName = json.optString("name").takeIf { it.isNotBlank() }
                            }
                        }
                        continue
                    }

                    if (!lower.endsWith(".apk") && !lower.endsWith(".obb")) {
                        continue
                    }

                    val outFile = File(stagingDir, entry.name)
                    if (!outFile.canonicalPath.startsWith(canonicalStaging + File.separator)) {
                        stagingDir.deleteRecursively()
                        return PrepareResult.Error("Security error: ZIP path traversal blocked.")
                    }
                    outFile.parentFile?.mkdirs()

                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(outFile).use { output ->
                            input.copyTo(output, 64 * 1024)
                        }
                    }

                    if (lower.endsWith(".apk")) {
                        apkFiles.add(outFile)
                    } else if (lower.endsWith(".obb")) {
                        obbFiles.add(outFile)
                    }
                }
            }
        } catch (e: Exception) {
            stagingDir.deleteRecursively()
            return PrepareResult.Error("Failed to extract XAPK: ${e.localizedMessage ?: "unknown error"}")
        }

        if (apkFiles.isEmpty()) {
            stagingDir.deleteRecursively()
            return PrepareResult.Error("No APK packages found inside XAPK.")
        }

        var detectedPackageName = manifestPkg
        var detectedLabel = manifestName

        for (apk in apkFiles) {
            val validation = InstallHelper.validateApkFile(context, apk.absolutePath)
            if (validation !is InstallHelper.ApkValidationResult.Valid) {
                val reason = (validation as InstallHelper.ApkValidationResult.Invalid).reason
                stagingDir.deleteRecursively()
                return PrepareResult.Error("Invalid APK inside XAPK (${apk.name}): $reason")
            }
            if (detectedPackageName.isNullOrBlank()) {
                detectedPackageName = validation.packageName
            }
            if (detectedLabel.isNullOrBlank()) {
                detectedLabel = validation.appLabel
            }
        }

        val finalPkg = detectedPackageName ?: run {
            stagingDir.deleteRecursively()
            return PrepareResult.Error("Unable to determine package name from XAPK.")
        }

        // Order base APK first if named base.apk or <package>.apk
        val orderedApks = apkFiles.sortedBy { file ->
            when {
                file.name.equals("base.apk", ignoreCase = true) -> 0
                file.name.equals("$finalPkg.apk", ignoreCase = true) -> 1
                !file.name.startsWith("config.", ignoreCase = true) -> 2
                else -> 3
            }
        }

        return PrepareResult.Ready(
            ExtractedXapk(
                stagingDir = stagingDir,
                packageName = finalPkg,
                appLabel = detectedLabel,
                apkFiles = orderedApks,
                obbFiles = obbFiles
            )
        )
    }

    fun installExtractedApks(
        context: Context,
        extracted: ExtractedXapk,
        onStatusResult: (success: Boolean, message: String) -> Unit
    ): SessionStartResult {
        if (!InstallHelper.canRequestPackageInstalls(context)) {
            return SessionStartResult.NeedsUnknownAppPermission(
                InstallHelper.createUnknownAppSourcesIntent(context)
            )
        }

        // Single APK inside XAPK: use standard FileProvider system installer
        if (extracted.apkFiles.size == 1) {
            val singleItem = DownloadItem(
                id = -1L,
                url = "",
                gameName = extracted.appLabel ?: extracted.packageName,
                fileName = extracted.apkFiles.first().name,
                format = DownloadFormat.APK,
                status = DownloadStatus.SUCCESSFUL,
                bytesDownloaded = extracted.apkFiles.first().length(),
                bytesTotal = extracted.apkFiles.first().length(),
                progressPercent = 100,
                localFilePath = extracted.apkFiles.first().absolutePath,
                isVerifiedPackage = true
            )
            return when (val launch = InstallHelper.launchApkInstaller(context, singleItem)) {
                is InstallHelper.InstallLaunchResult.Launched -> SessionStartResult.Started
                is InstallHelper.InstallLaunchResult.NeedsUnknownAppPermission ->
                    SessionStartResult.NeedsUnknownAppPermission(launch.settingsIntent)
                is InstallHelper.InstallLaunchResult.Error ->
                    SessionStartResult.Error(launch.message)
            }
        }

        // Multi-APK (base + splits): use Android PackageInstaller Session
        val packageInstaller = context.packageManager.packageInstaller
        var session: PackageInstaller.Session? = null
        var sessionId = -1
        return try {
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                setAppPackageName(extracted.packageName)
            }
            sessionId = packageInstaller.createSession(params)
            session = packageInstaller.openSession(sessionId)

            extracted.apkFiles.forEachIndexed { index, apkFile ->
                val splitName = "apk_${index}_${apkFile.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")}"
                session.openWrite(splitName, 0, apkFile.length()).use { out ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(out, 64 * 1024)
                    }
                    session.fsync(out)
                }
            }

            val action = "$ACTION_XAPK_INSTALL_STATUS.$sessionId"
            val appCtx = context.applicationContext
            val activityRef = WeakReference(context as? Activity)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val status = intent.getIntExtra(
                        PackageInstaller.EXTRA_STATUS,
                        PackageInstaller.STATUS_FAILURE
                    )
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

                    when (status) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                            } else {
                                @Suppress("DEPRECATION")
                                intent.getParcelableExtra(Intent.EXTRA_INTENT)
                            }
                            if (confirmIntent != null) {
                                val hostActivity = activityRef.get()
                                val launchedFromActivity = if (hostActivity != null &&
                                    !hostActivity.isFinishing &&
                                    !hostActivity.isDestroyed
                                ) {
                                    runCatching { hostActivity.startActivity(confirmIntent) }.isSuccess
                                } else {
                                    false
                                }
                                if (!launchedFromActivity) {
                                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { ctx.startActivity(confirmIntent) }
                                        .onFailure {
                                            unregisterQuietly(appCtx, this)
                                            extracted.stagingDir.deleteRecursively()
                                            onStatusResult(false, it.localizedMessage ?: "Failed to open installer prompt.")
                                        }
                                }
                            } else {
                                unregisterQuietly(appCtx, this)
                                extracted.stagingDir.deleteRecursively()
                                onStatusResult(false, "Missing system confirmation intent.")
                            }
                        }
                        PackageInstaller.STATUS_SUCCESS -> {
                            unregisterQuietly(appCtx, this)
                            extracted.stagingDir.deleteRecursively()
                            onStatusResult(true, appCtx.getString(R.string.install_xapk_success))
                        }
                        else -> {
                            unregisterQuietly(appCtx, this)
                            extracted.stagingDir.deleteRecursively()
                            onStatusResult(false, mapPackageInstallerError(appCtx, status, msg))
                        }
                    }
                }
            }

            ContextCompat.registerReceiver(
                appCtx,
                receiver,
                IntentFilter(action),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )

            val callbackIntent = Intent(action).apply {
                setPackage(appCtx.packageName)
                putExtra(EXTRA_SESSION_ID, sessionId)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

            val pendingIntent = PendingIntent.getBroadcast(
                appCtx,
                sessionId,
                callbackIntent,
                flags
            )
            session.commit(pendingIntent.intentSender)
            session.close()
            SessionStartResult.Started
        } catch (e: Exception) {
            runCatching { session?.abandon() }
            if (sessionId != -1) {
                runCatching { packageInstaller.abandonSession(sessionId) }
            }
            extracted.stagingDir.deleteRecursively()
            SessionStartResult.Error(e.localizedMessage ?: "Failed to create PackageInstaller session.")
        }
    }

    fun isSafeZipEntryName(entryName: String?): Boolean {
        if (entryName.isNullOrBlank()) return false
        if (entryName.startsWith("/") || entryName.startsWith("\\")) return false
        val normalized = entryName.replace('\\', '/')
        val segments = normalized.split('/')
        return segments.none { it == ".." }
    }

    private fun unregisterQuietly(context: Context, receiver: BroadcastReceiver) {
        runCatching { context.unregisterReceiver(receiver) }
    }

    private fun mapPackageInstallerError(context: Context, status: Int, systemMessage: String?): String {
        val base = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation was cancelled or blocked."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Installation was blocked by device security policy."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "Conflicts with an existing installed package signature."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Package is incompatible with this device CPU architecture or Android version."
            PackageInstaller.STATUS_FAILURE_INVALID -> "Invalid APK or split package."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Insufficient device storage space."
            else -> "Installation failed (code $status)."
        }
        val withSystem = if (!systemMessage.isNullOrBlank()) "$base\n($systemMessage)" else base
        val shouldSuggestMiuiHint = DeviceCompatibilityHelper.isMiuiOrHyperOs() && (
            status == PackageInstaller.STATUS_FAILURE_BLOCKED ||
                status == PackageInstaller.STATUS_FAILURE_ABORTED ||
                status == PackageInstaller.STATUS_FAILURE
            )
        return if (shouldSuggestMiuiHint) {
            "$withSystem\n\n${context.getString(R.string.install_miui_optimization_hint)}"
        } else {
            withSystem
        }
    }
}
