package com.example

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import java.util.Locale

object DeviceCompatibilityHelper {

    fun isXiaomiOrRedmi(): Boolean {
        val manufacturer = Build.MANUFACTURER.orEmpty().lowercase(Locale.US)
        val brand = Build.BRAND.orEmpty().lowercase(Locale.US)
        return manufacturer.contains("xiaomi") ||
            manufacturer.contains("redmi") ||
            manufacturer.contains("poco") ||
            brand.contains("xiaomi") ||
            brand.contains("redmi") ||
            brand.contains("poco") ||
            !getSystemProperty("ro.miui.ui.version.name").isNullOrBlank()
    }

    fun isMiuiOrHyperOs(): Boolean {
        return isXiaomiOrRedmi() || !getSystemProperty("ro.mi.os.version.name").isNullOrBlank()
    }

    fun createAppDetailsSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
    }

    fun launchUnknownAppSourcesSettings(
        context: Context,
        launcher: ActivityResultLauncher<Intent>,
        primaryIntent: Intent
    ): Boolean {
        return try {
            launcher.launch(primaryIntent)
            true
        } catch (_: ActivityNotFoundException) {
            runCatching {
                launcher.launch(createAppDetailsSettingsIntent(context))
            }.isSuccess
        } catch (_: SecurityException) {
            runCatching {
                launcher.launch(createAppDetailsSettingsIntent(context))
            }.isSuccess
        }
    }

    fun launchSafFolderPicker(
        launcher: ActivityResultLauncher<Intent>,
        pickerIntent: Intent
    ): Boolean {
        return try {
            launcher.launch(pickerIntent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun getSystemProperty(key: String): String? {
        return runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val method = clazz.getMethod("get", String::class.java)
            (method.invoke(null, key) as? String)?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
