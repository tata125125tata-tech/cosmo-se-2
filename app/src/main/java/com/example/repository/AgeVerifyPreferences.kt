package com.example.repository

import android.content.Context
import android.content.SharedPreferences

/**
 * Persists UI acknowledgement state for the Age Verify dialog across app restarts.
 *
 * SECURITY INVARIANT:
 * Local storage records ONLY whether the age-restriction notice was displayed and what UI state
 * to restore. It MUST NEVER be treated as proof of age and MUST NEVER unlock or bypass
 * age-restricted video playback or downloads.
 */
object AgeVerifyPreferences {

    private const val PREFS_NAME = "cosmo_age_verify_prefs"
    private const val KEY_NOTICE_DISPLAYED = "age_notice_displayed"
    private const val KEY_NOTICE_ACKNOWLEDGED = "age_notice_acknowledged"
    private const val KEY_LAST_UI_DECISION = "age_last_ui_decision"
    private const val KEY_LAST_VIDEO_ID = "age_last_video_id"
    private const val KEY_ACKNOWLEDGED_AT_MS = "age_acknowledged_at_ms"

    enum class NoticeUiState(val storageValue: String) {
        NONE("none"),
        UNDERAGE_DECLINED("underage_declined"),
        ADULT_NOTICE_ACKNOWLEDGED("adult_notice_acknowledged");

        companion object {
            fun fromStorage(raw: String?): NoticeUiState {
                return entries.firstOrNull { it.storageValue == raw } ?: NONE
            }
        }
    }

    data class Snapshot(
        val noticeDisplayed: Boolean,
        val noticeAcknowledged: Boolean,
        val lastUiState: NoticeUiState,
        val lastVideoId: Long,
        val acknowledgedAtMillis: Long
    ) {
        /**
         * Always returns false: persisted preferences can never prove age or unlock playback.
         */
        val canUnlockRestrictedPlayback: Boolean
            get() = false
    }

    private fun prefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getSnapshot(context: Context): Snapshot {
        val p = prefs(context)
        return Snapshot(
            noticeDisplayed = p.getBoolean(KEY_NOTICE_DISPLAYED, false),
            noticeAcknowledged = p.getBoolean(KEY_NOTICE_ACKNOWLEDGED, false),
            lastUiState = NoticeUiState.fromStorage(p.getString(KEY_LAST_UI_DECISION, null)),
            lastVideoId = p.getLong(KEY_LAST_VIDEO_ID, -1L),
            acknowledgedAtMillis = p.getLong(KEY_ACKNOWLEDGED_AT_MS, 0L)
        )
    }

    fun hasDisplayedNotice(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NOTICE_DISPLAYED, false)
    }

    fun hasAcknowledgedNotice(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_NOTICE_ACKNOWLEDGED, false)
    }

    fun markNoticeDisplayed(context: Context, videoId: Long) {
        prefs(context).edit()
            .putBoolean(KEY_NOTICE_DISPLAYED, true)
            .putLong(KEY_LAST_VIDEO_ID, videoId)
            .apply()
    }

    fun recordAcknowledgementChoice(
        context: Context,
        confirmed18Plus: Boolean,
        videoId: Long
    ) {
        val decision = if (confirmed18Plus) {
            NoticeUiState.ADULT_NOTICE_ACKNOWLEDGED
        } else {
            NoticeUiState.UNDERAGE_DECLINED
        }
        prefs(context).edit()
            .putBoolean(KEY_NOTICE_DISPLAYED, true)
            .putBoolean(KEY_NOTICE_ACKNOWLEDGED, true)
            .putString(KEY_LAST_UI_DECISION, decision.storageValue)
            .putLong(KEY_LAST_VIDEO_ID, videoId)
            .putLong(KEY_ACKNOWLEDGED_AT_MS, System.currentTimeMillis())
            .apply()
    }

    /**
     * Explicit guard API: local persistence NEVER authorizes or unlocks restricted playback.
     */
    fun canUnlockRestrictedPlayback(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = false

    fun clearForTesting(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
