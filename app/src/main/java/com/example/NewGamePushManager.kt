package com.example

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object NewGamePushManager {

    private const val TAG = "NewGamePushManager"
    private const val PREFS_NAME = "cosmo_push_prefs"
    private const val KEY_FCM_TOKEN = "fcm_token"
    private const val KEY_LAST_SYNCED_TOKEN = "last_synced_token"
    private const val KEY_LAST_SYNCED_ENABLED = "last_synced_enabled"
    private const val KEY_BACKEND_SYNC_STATE = "backend_sync_state"

    const val TOPIC_NEW_GAMES = "new_games"
    const val TOPIC_COSMO_USERS = "cosmo_users"

    enum class BackendSyncState {
        FIREBASE_NOT_CONFIGURED,
        AWAITING_TOKEN,
        AWAITING_BACKEND_ENDPOINT,
        REGISTERED,
        FAILED
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isFirebaseConfigured(context: Context): Boolean {
        return runCatching {
            val appContext = context.applicationContext
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            FirebaseApp.getApps(appContext).isNotEmpty()
        }.getOrDefault(false)
    }

    fun initializeAndSync(context: Context) {
        val appContext = context.applicationContext
        if (!isFirebaseConfigured(appContext)) {
            setBackendSyncState(appContext, BackendSyncState.FIREBASE_NOT_CONFIGURED)
            return
        }

        val enabled = ThemeManager.isNewGameNotificationsEnabled(appContext)
        updateTopicSubscription(appContext, enabled)

        FirebaseMessaging.getInstance().token
            .addOnSuccessListener { token ->
                if (!token.isNullOrBlank()) {
                    onTokenRefreshed(appContext, token)
                }
            }
            .addOnFailureListener { e ->
                Log.w(TAG, "Unable to retrieve FCM registration token", e)
            }
    }

    fun setNewGameNotificationsEnabled(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        ThemeManager.setNewGameNotificationsEnabled(appContext, enabled)

        if (!isFirebaseConfigured(appContext)) {
            setBackendSyncState(appContext, BackendSyncState.FIREBASE_NOT_CONFIGURED)
            return
        }

        updateTopicSubscription(appContext, enabled)
        val cachedToken = getSavedToken(appContext)
        if (!cachedToken.isNullOrBlank()) {
            scope.launch {
                registerTokenWithBackendIfConfigured(appContext, cachedToken, enabled)
            }
        } else if (enabled) {
            initializeAndSync(appContext)
        }
    }

    fun onTokenRefreshed(context: Context, token: String) {
        val appContext = context.applicationContext
        if (token.isBlank()) return
        saveToken(appContext, token)

        val enabled = ThemeManager.isNewGameNotificationsEnabled(appContext)
        updateTopicSubscription(appContext, enabled)

        scope.launch {
            registerTokenWithBackendIfConfigured(appContext, token, enabled)
        }
    }

    private fun updateTopicSubscription(context: Context, enabled: Boolean) {
        if (!isFirebaseConfigured(context)) return
        val messaging = FirebaseMessaging.getInstance()
        val topics = listOf(TOPIC_COSMO_USERS, TOPIC_NEW_GAMES)
        for (topic in topics) {
            val task = if (enabled) {
                messaging.subscribeToTopic(topic)
            } else {
                messaging.unsubscribeFromTopic(topic)
            }
            task.addOnFailureListener { e ->
                Log.w(TAG, "Topic '$topic' subscription update failed (enabled=$enabled)", e)
            }
        }
    }

    internal fun registerTokenWithBackendIfConfigured(
        context: Context,
        token: String,
        enabled: Boolean
    ): BackendSyncState {
        val endpoint = resolvePushRegisterEndpoint()
        if (endpoint.isBlank() || !UrlClassifier.isSafeHttpsUrl(endpoint)) {
            setBackendSyncState(context, BackendSyncState.AWAITING_BACKEND_ENDPOINT)
            return BackendSyncState.AWAITING_BACKEND_ENDPOINT
        }

        var conn: HttpURLConnection? = null
        return try {
            val payload = JSONObject().apply {
                put("token", token)
                put("package_name", BuildConfig.APPLICATION_ID)
                put("platform", "android")
                put("topic", TOPIC_COSMO_USERS)
                put("new_game_notifications_enabled", enabled)
            }

            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
            }

            val code = conn.responseCode
            if (code in 200..299) {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_SYNCED_TOKEN, token)
                    .putBoolean(KEY_LAST_SYNCED_ENABLED, enabled)
                    .apply()
                setBackendSyncState(context, BackendSyncState.REGISTERED)
                BackendSyncState.REGISTERED
            } else {
                Log.w(TAG, "Backend token registration returned HTTP $code")
                setBackendSyncState(context, BackendSyncState.FAILED)
                BackendSyncState.FAILED
            }
        } catch (e: Exception) {
            Log.w(TAG, "Backend token registration failed", e)
            setBackendSyncState(context, BackendSyncState.FAILED)
            BackendSyncState.FAILED
        } finally {
            conn?.disconnect()
        }
    }

    fun getSavedToken(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_FCM_TOKEN, null)
    }

    fun getBackendSyncState(context: Context): BackendSyncState {
        if (!isFirebaseConfigured(context)) {
            return BackendSyncState.FIREBASE_NOT_CONFIGURED
        }
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BACKEND_SYNC_STATE, null)
        return runCatching {
            if (stored != null) BackendSyncState.valueOf(stored) else null
        }.getOrNull() ?: if (getSavedToken(context).isNullOrBlank()) {
            BackendSyncState.AWAITING_TOKEN
        } else if (resolvePushRegisterEndpoint().isBlank()) {
            BackendSyncState.AWAITING_BACKEND_ENDPOINT
        } else {
            BackendSyncState.AWAITING_TOKEN
        }
    }

    private fun resolvePushRegisterEndpoint(): String {
        return runCatching {
            BuildConfig::class.java.getField("COSMO_PUSH_REGISTER_URL").get(null) as? String
        }.getOrNull()?.trim().orEmpty()
    }

    fun getPushStatusSummary(context: Context): String {
        if (!ThemeManager.isNewGameNotificationsEnabled(context)) {
            return context.getString(R.string.settings_new_game_status_disabled)
        }
        if (!DownloadNotificationHelper.areNotificationsAllowed(context)) {
            return context.getString(R.string.settings_new_game_status_permission_needed)
        }
        return when (getBackendSyncState(context)) {
            BackendSyncState.FIREBASE_NOT_CONFIGURED ->
                context.getString(R.string.settings_new_game_status_firebase_missing)
            BackendSyncState.AWAITING_TOKEN ->
                context.getString(R.string.settings_new_game_status_initializing)
            BackendSyncState.AWAITING_BACKEND_ENDPOINT ->
                context.getString(R.string.settings_new_game_status_awaiting_backend)
            BackendSyncState.REGISTERED ->
                context.getString(R.string.settings_new_game_status_registered)
            BackendSyncState.FAILED ->
                context.getString(R.string.settings_new_game_status_sync_retry)
        }
    }

    private fun saveToken(context: Context, token: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_FCM_TOKEN, token)
            .apply()
    }

    private fun setBackendSyncState(context: Context, state: BackendSyncState) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BACKEND_SYNC_STATE, state.name)
            .apply()
    }
}
