package com.example

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

object ThemeManager {

    private const val PREFS_NAME = "cosmo_settings_prefs"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_WIFI_ONLY = "wifi_only_downloads"
    private const val KEY_ALLOW_MOBILE_DATA = "allow_mobile_data_downloads"
    private const val KEY_RESUMABLE_ENGINE = "prefer_resumable_engine"
    private const val KEY_NEW_GAME_NOTIFICATIONS_ENABLED = "new_game_notifications_enabled"
    private const val KEY_PROMPTED_NOTIF_PERMISSION = "prompted_notification_permission"

    enum class ThemeMode(val storageValue: String) {
        FOLLOW_SYSTEM("system"),
        LIGHT("light"),
        DARK("dark");

        companion object {
            fun fromStorage(value: String?): ThemeMode {
                return entries.firstOrNull { it.storageValue == value } ?: FOLLOW_SYSTEM
            }
        }
    }

    fun getThemeMode(context: Context): ThemeMode {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ThemeMode.fromStorage(prefs.getString(KEY_THEME_MODE, null))
    }

    fun setThemeMode(context: Context, mode: ThemeMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.storageValue)
            .apply()
        applyTheme(mode)
    }

    fun applySavedTheme(context: Context) {
        applyTheme(getThemeMode(context))
    }

    fun applyTheme(mode: ThemeMode) {
        val nightMode = when (mode) {
            ThemeMode.FOLLOW_SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }

    fun isWifiOnlyDownloads(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIFI_ONLY, false)
    }

    fun setWifiOnlyDownloads(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WIFI_ONLY, enabled)
            .putBoolean(KEY_ALLOW_MOBILE_DATA, !enabled)
            .apply()
    }

    fun isMobileDataAllowed(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ALLOW_MOBILE_DATA, true)
    }

    fun setMobileDataAllowed(context: Context, allowed: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ALLOW_MOBILE_DATA, allowed)
            .putBoolean(KEY_WIFI_ONLY, !allowed)
            .apply()
    }

    fun isPreferResumableEngine(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RESUMABLE_ENGINE, true)
    }

    fun setPreferResumableEngine(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RESUMABLE_ENGINE, enabled)
            .apply()
    }

    fun isNewGameNotificationsEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_NEW_GAME_NOTIFICATIONS_ENABLED, true)
    }

    fun setNewGameNotificationsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NEW_GAME_NOTIFICATIONS_ENABLED, enabled)
            .apply()
    }

    fun hasPromptedNotificationPermission(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PROMPTED_NOTIF_PERMISSION, false)
    }

    fun setPromptedNotificationPermission(context: Context, prompted: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PROMPTED_NOTIF_PERMISSION, prompted)
            .apply()
    }
}
