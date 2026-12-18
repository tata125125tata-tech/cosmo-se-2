package com.example.version

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import com.example.BuildConfig
import com.example.R
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages real-time Cloud Firestore version control (`app_config/android`) while the app is active
 * and rechecks configuration cleanly when the app starts or resumes.
 */
class VersionControlManager private constructor(context: Context) : Application.ActivityLifecycleCallbacks {

    private val appContext = context.applicationContext
    private val startedActivityIds = HashSet<Int>()
    private var isLifecycleRegistered = false
    private var listenerRegistration: ListenerRegistration? = null
    private var lastFetchRealtimeMs = 0L

    private val _gateState = MutableStateFlow(
        VersionGateState(
            isBlocked = false,
            installedVersion = BuildConfig.VERSION_NAME
        )
    )
    val gateState: StateFlow<VersionGateState> = _gateState.asStateFlow()

    fun isVersionBlocked(): Boolean = _gateState.value.isBlocked

    fun registerLifecycle(application: Application) {
        if (!isLifecycleRegistered) {
            isLifecycleRegistered = true
            application.registerActivityLifecycleCallbacks(this)
        }
    }

    @Synchronized
    fun startRealtimeListener() {
        val db = resolveFirestoreOrNull() ?: return
        if (listenerRegistration != null) return

        val docRef = db.collection(COLLECTION_APP_CONFIG).document(DOCUMENT_ANDROID)
        listenerRegistration = docRef.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w(TAG, "Firestore version-control listener error; preserving non-blocked safety fallback", error)
                // Never permanently lock out users on temporary connection failures
                if (!_gateState.value.hasServerConfirmation) {
                    _gateState.value = _gateState.value.copy(
                        isBlocked = false,
                        lastErrorMessage = error.localizedMessage
                    )
                }
                return@addSnapshotListener
            }

            if (snapshot == null || !snapshot.exists()) {
                _gateState.value = VersionGateState(
                    isBlocked = false,
                    installedVersion = BuildConfig.VERSION_NAME,
                    hasServerConfirmation = true,
                    lastErrorMessage = null
                )
                return@addSnapshotListener
            }

            val config = VersionControlEvaluator.parseConfig(snapshot.data)
            val evaluated = VersionControlEvaluator.evaluate(
                installedVersion = BuildConfig.VERSION_NAME,
                config = config,
                hasServerConfirmation = !snapshot.metadata.isFromCache,
                lastErrorMessage = null
            )
            _gateState.value = evaluated
        }
    }

    @Synchronized
    fun stopRealtimeListener() {
        listenerRegistration?.remove()
        listenerRegistration = null
    }

    fun refreshConfig(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && (now - lastFetchRealtimeMs) < MIN_RESUME_RECHECK_INTERVAL_MS) {
            return
        }
        val db = resolveFirestoreOrNull() ?: return
        lastFetchRealtimeMs = now

        db.collection(COLLECTION_APP_CONFIG)
            .document(DOCUMENT_ANDROID)
            .get()
            .addOnSuccessListener { snapshot ->
                if (!snapshot.exists()) {
                    _gateState.value = VersionGateState(
                        isBlocked = false,
                        installedVersion = BuildConfig.VERSION_NAME,
                        hasServerConfirmation = true,
                        lastErrorMessage = null
                    )
                    return@addOnSuccessListener
                }
                val config = VersionControlEvaluator.parseConfig(snapshot.data)
                _gateState.value = VersionControlEvaluator.evaluate(
                    installedVersion = BuildConfig.VERSION_NAME,
                    config = config,
                    hasServerConfirmation = !snapshot.metadata.isFromCache,
                    lastErrorMessage = null
                )
            }
            .addOnFailureListener { error ->
                Log.w(TAG, "Firestore version-control recheck failed gracefully", error)
                if (!_gateState.value.hasServerConfirmation) {
                    _gateState.value = _gateState.value.copy(
                        isBlocked = false,
                        lastErrorMessage = error.localizedMessage
                    )
                }
            }
    }

    private fun resolveFirestoreOrNull(): FirebaseFirestore? {
        return runCatching {
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                return null
            }
            val databaseId = appContext.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(databaseId)
        }.onFailure { error ->
            Log.w(TAG, "Firestore unavailable; skipping remote version gate", error)
        }.getOrNull()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) {
        val wasInBackground = startedActivityIds.isEmpty()
        startedActivityIds.add(System.identityHashCode(activity))
        if (wasInBackground) {
            startRealtimeListener()
            refreshConfig(force = true)
        }
    }

    override fun onActivityResumed(activity: Activity) {
        if (listenerRegistration == null) {
            startRealtimeListener()
        }
        refreshConfig(force = false)
    }

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) {
        startedActivityIds.remove(System.identityHashCode(activity))
        if (startedActivityIds.isEmpty() && !activity.isChangingConfigurations) {
            stopRealtimeListener()
        }
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        startedActivityIds.remove(System.identityHashCode(activity))
    }

    internal fun setGateStateForTesting(state: VersionGateState) {
        _gateState.value = state
    }

    internal fun resetForTesting() {
        stopRealtimeListener()
        startedActivityIds.clear()
        lastFetchRealtimeMs = 0L
        _gateState.value = VersionGateState(
            isBlocked = false,
            installedVersion = BuildConfig.VERSION_NAME
        )
    }

    companion object {
        private const val TAG = "VersionControlManager"
        const val COLLECTION_APP_CONFIG = "app_config"
        const val DOCUMENT_ANDROID = "android"
        private const val MIN_RESUME_RECHECK_INTERVAL_MS = 2_000L

        @Volatile
        private var instance: VersionControlManager? = null

        fun getInstance(context: Context): VersionControlManager {
            return instance ?: synchronized(this) {
                instance ?: VersionControlManager(context).also { manager ->
                    instance = manager
                    val app = context.applicationContext as? Application
                    if (app != null) {
                        manager.registerLifecycle(app)
                    }
                }
            }
        }
    }
}
