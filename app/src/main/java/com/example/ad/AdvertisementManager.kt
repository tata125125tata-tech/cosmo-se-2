package com.example.ad

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Centralized native advertisement coordinator managing:
 * 1) Download-triggered full-screen ads with guaranteed original download continuation.
 * 2) Automatic 3-minute foreground-only interval ads with background pause/resume.
 * 3) Active installation flow protection and duplicate-window prevention.
 */
class AdvertisementManager internal constructor(
    private val timeSource: TimeSource = SystemTimeSource,
    private val scheduler: TimerScheduler = MainHandlerScheduler,
    private val adPresenter: AdPresenter = DefaultAdPresenter
) : Application.ActivityLifecycleCallbacks {

    enum class TriggerSource {
        DOWNLOAD,
        AUTOMATIC_INTERVAL
    }

    interface TimeSource {
        fun elapsedRealtimeMs(): Long
    }

    interface TimerScheduler {
        fun schedule(delayMs: Long, action: Runnable)
        fun cancel(action: Runnable)
    }

    fun interface AdPresenter {
        fun presentAd(activity: Activity, requestToken: String, triggerSource: TriggerSource): Boolean
    }

    private data class PendingDownloadEntry(
        val token: String,
        val executed: AtomicBoolean = AtomicBoolean(false),
        val onContinue: () -> Unit
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val startedActivityIds = HashSet<Int>()
    private val resumedActivityIds = HashSet<Int>()
    private var topResumedActivityRef: WeakReference<Activity>? = null

    private val activeInstallFlows = HashSet<String>()
    private var activeDownloadChecker: (() -> Boolean)? = null
    private var activeAdSuppressionChecker: (() -> Boolean)? = null
    private var isLifecycleRegistered: Boolean = false

    private var isAdShowing: Boolean = false
    private var activeAdToken: String? = null
    private var pendingDownloadEntry: PendingDownloadEntry? = null

    private var remainingIntervalMs: Long = AUTO_AD_INTERVAL_MS
    private var timerScheduledAtMs: Long = 0L
    private var isAutoTimerScheduled: Boolean = false
    private var deferredAutoAdAfterInstall: Boolean = false

    private val autoAdRunnable = Runnable {
        onAutoIntervalElapsed()
    }

    fun registerLifecycle(application: Application) {
        if (!isLifecycleRegistered) {
            isLifecycleRegistered = true
            application.registerActivityLifecycleCallbacks(this)
        }
    }

    fun isAdCurrentlyShowing(): Boolean = isAdShowing

    fun isAppForeground(): Boolean = startedActivityIds.isNotEmpty()

    fun isInstallationInProgress(): Boolean = activeInstallFlows.isNotEmpty()

    fun setActiveDownloadChecker(checker: (() -> Boolean)?) {
        activeDownloadChecker = checker
    }

    fun setAdSuppressionChecker(checker: (() -> Boolean)?) {
        activeAdSuppressionChecker = checker
    }

    fun isActiveDownloadInProgress(): Boolean =
        runCatching { activeDownloadChecker?.invoke() == true }.getOrDefault(false)

    private fun isAdSuppressed(): Boolean =
        runCatching { activeAdSuppressionChecker?.invoke() == true }.getOrDefault(false)

    fun getRemainingIntervalMs(): Long {
        if (!isAutoTimerScheduled) return remainingIntervalMs
        val elapsed = (timeSource.elapsedRealtimeMs() - timerScheduledAtMs).coerceAtLeast(0L)
        return (remainingIntervalMs - elapsed).coerceAtLeast(0L)
    }

    fun beginInstallationFlow(flowId: String) {
        runOnMainThread {
            activeInstallFlows.add(flowId)
        }
    }

    fun endInstallationFlow(flowId: String) {
        runOnMainThread {
            activeInstallFlows.remove(flowId)
            if (activeInstallFlows.isEmpty() &&
                deferredAutoAdAfterInstall &&
                isAppForeground() &&
                !isAdShowing
            ) {
                if (isActiveDownloadInProgress()) {
                    scheduleBusyRecheck()
                } else {
                    deferredAutoAdAfterInstall = false
                    tryTriggerAutomaticAd()
                }
            }
        }
    }

    /**
     * Triggers the full-screen 10-second ad before continuing a user download action.
     * Guarantees no duplicate ads open for a single click and preserves the original download callback.
     */
    fun runWithDownloadAd(
        activity: Activity,
        onContinueDownload: () -> Unit
    ) {
        runOnMainThread {
            if (activity.isFinishing || activity.isDestroyed) {
                onContinueDownload()
                return@runOnMainThread
            }
            if (isAdShowing) {
                // Prevent duplicate advertisement windows for rapid taps or overlapping triggers
                return@runOnMainThread
            }

            pauseAutoAdTimer(preserveElapsed = false)
            val token = UUID.randomUUID().toString()
            isAdShowing = true
            activeAdToken = token
            pendingDownloadEntry = PendingDownloadEntry(
                token = token,
                onContinue = onContinueDownload
            )

            val launched = runCatching {
                adPresenter.presentAd(activity, token, TriggerSource.DOWNLOAD)
            }.getOrDefault(false)

            if (!launched) {
                val entry = pendingDownloadEntry
                isAdShowing = false
                activeAdToken = null
                pendingDownloadEntry = null
                resetAndScheduleAutoAd()
                if (entry != null && entry.executed.compareAndSet(false, true)) {
                    entry.onContinue.invoke()
                }
            }
        }
    }

    /**
     * Called by FullScreenAdActivity when the user taps Close after the 10-second countdown,
     * or during cleanup if the ad activity is destroyed.
     */
    fun onAdClosed(token: String, countdownCompleted: Boolean) {
        runOnMainThread {
            val currentToken = activeAdToken ?: return@runOnMainThread
            if (token != currentToken) return@runOnMainThread

            val entry = pendingDownloadEntry
            isAdShowing = false
            activeAdToken = null
            pendingDownloadEntry = null
            deferredAutoAdAfterInstall = false

            // Start a fresh 3-minute interval once the ad completes
            resetAndScheduleAutoAd()

            if (countdownCompleted && entry != null && entry.executed.compareAndSet(false, true)) {
                entry.onContinue.invoke()
            }
        }
    }

    private fun onAutoIntervalElapsed() {
        isAutoTimerScheduled = false
        remainingIntervalMs = 0L

        if (!isAppForeground() || isAdShowing) {
            return
        }
        if (isInstallationInProgress()) {
            deferredAutoAdAfterInstall = true
            return
        }
        if (isActiveDownloadInProgress()) {
            scheduleBusyRecheck()
            return
        }

        tryTriggerAutomaticAd()
    }

    private fun tryTriggerAutomaticAd() {
        if (!isAppForeground() || isAdShowing || isInstallationInProgress() || isAdSuppressed()) {
            return
        }
        if (isActiveDownloadInProgress()) {
            scheduleBusyRecheck()
            return
        }
        val hostActivity = topResumedActivityRef?.get()
        if (hostActivity == null ||
            hostActivity.isFinishing ||
            hostActivity.isDestroyed ||
            hostActivity is FullScreenAdActivity ||
            resumedActivityIds.isEmpty()
        ) {
            // Defer cleanly until a non-ad foreground Activity is resumed
            deferredAutoAdAfterInstall = true
            return
        }

        val token = UUID.randomUUID().toString()
        isAdShowing = true
        activeAdToken = token
        pendingDownloadEntry = null
        deferredAutoAdAfterInstall = false

        val launched = runCatching {
            adPresenter.presentAd(hostActivity, token, TriggerSource.AUTOMATIC_INTERVAL)
        }.getOrDefault(false)

        if (!launched) {
            isAdShowing = false
            activeAdToken = null
            resetAndScheduleAutoAd()
        }
    }

    private fun scheduleBusyRecheck() {
        if (!isAppForeground() || isAdShowing || isAutoTimerScheduled) {
            return
        }
        remainingIntervalMs = BUSY_RECHECK_DELAY_MS
        timerScheduledAtMs = timeSource.elapsedRealtimeMs()
        isAutoTimerScheduled = true
        scheduler.schedule(BUSY_RECHECK_DELAY_MS, autoAdRunnable)
    }

    private fun scheduleAutoAdIfEligible() {
        if (!isAppForeground() || isAdShowing || isAutoTimerScheduled) {
            return
        }
        if (deferredAutoAdAfterInstall && !isInstallationInProgress() && resumedActivityIds.isNotEmpty()) {
            if (isActiveDownloadInProgress()) {
                scheduleBusyRecheck()
                return
            }
            deferredAutoAdAfterInstall = false
            tryTriggerAutomaticAd()
            return
        }
        val delay = remainingIntervalMs.coerceAtLeast(MIN_RESUME_DELAY_MS)
        timerScheduledAtMs = timeSource.elapsedRealtimeMs()
        isAutoTimerScheduled = true
        scheduler.schedule(delay, autoAdRunnable)
    }

    private fun pauseAutoAdTimer(preserveElapsed: Boolean) {
        if (!isAutoTimerScheduled) return
        scheduler.cancel(autoAdRunnable)
        isAutoTimerScheduled = false
        if (preserveElapsed) {
            val elapsed = (timeSource.elapsedRealtimeMs() - timerScheduledAtMs).coerceAtLeast(0L)
            remainingIntervalMs = (remainingIntervalMs - elapsed).coerceAtLeast(MIN_RESUME_DELAY_MS)
        }
    }

    private fun resetAndScheduleAutoAd() {
        scheduler.cancel(autoAdRunnable)
        isAutoTimerScheduled = false
        remainingIntervalMs = AUTO_AD_INTERVAL_MS
        if (isAppForeground() && !isAdShowing) {
            scheduleAutoAdIfEligible()
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) {
        val wasInBackground = startedActivityIds.isEmpty()
        startedActivityIds.add(System.identityHashCode(activity))
        if (wasInBackground) {
            scheduleAutoAdIfEligible()
        }
    }

    override fun onActivityResumed(activity: Activity) {
        resumedActivityIds.add(System.identityHashCode(activity))
        if (activity !is FullScreenAdActivity) {
            topResumedActivityRef = WeakReference(activity)
            if (deferredAutoAdAfterInstall && !isAdShowing && !isInstallationInProgress()) {
                deferredAutoAdAfterInstall = false
                tryTriggerAutomaticAd()
            }
        }
    }

    override fun onActivityPaused(activity: Activity) {
        resumedActivityIds.remove(System.identityHashCode(activity))
        if (topResumedActivityRef?.get() === activity) {
            topResumedActivityRef = null
        }
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivityIds.remove(System.identityHashCode(activity))
        if (startedActivityIds.isEmpty() && !activity.isChangingConfigurations) {
            pauseAutoAdTimer(preserveElapsed = true)
        }
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        val id = System.identityHashCode(activity)
        startedActivityIds.remove(id)
        resumedActivityIds.remove(id)
        if (topResumedActivityRef?.get() === activity) {
            topResumedActivityRef = null
        }
    }

    private fun runOnMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    internal fun resetForTesting() {
        scheduler.cancel(autoAdRunnable)
        startedActivityIds.clear()
        resumedActivityIds.clear()
        topResumedActivityRef = null
        activeInstallFlows.clear()
        activeDownloadChecker = null
        activeAdSuppressionChecker = null
        isAdShowing = false
        activeAdToken = null
        pendingDownloadEntry = null
        remainingIntervalMs = AUTO_AD_INTERVAL_MS
        timerScheduledAtMs = 0L
        isAutoTimerScheduled = false
        deferredAutoAdAfterInstall = false
    }

    private object SystemTimeSource : TimeSource {
        override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
    }

    private object MainHandlerScheduler : TimerScheduler {
        private val handler = Handler(Looper.getMainLooper())
        override fun schedule(delayMs: Long, action: Runnable) {
            handler.postDelayed(action, delayMs)
        }

        override fun cancel(action: Runnable) {
            handler.removeCallbacks(action)
        }
    }

    private object DefaultAdPresenter : AdPresenter {
        override fun presentAd(
            activity: Activity,
            requestToken: String,
            triggerSource: TriggerSource
        ): Boolean {
            if (activity.isFinishing || activity.isDestroyed) return false
            val intent = FullScreenAdActivity.createIntent(
                context = activity,
                requestToken = requestToken,
                triggerSource = triggerSource
            )
            activity.startActivity(intent)
            return true
        }
    }

    companion object {
        const val AUTO_AD_INTERVAL_MS = 3L * 60L * 1000L // 3 minutes
        const val BUSY_RECHECK_DELAY_MS = 15L * 1000L
        const val AD_COUNTDOWN_SECONDS = 10
        const val AD_COUNTDOWN_DURATION_MS = AD_COUNTDOWN_SECONDS * 1000L
        private const val MIN_RESUME_DELAY_MS = 1000L

        @Volatile
        private var instance: AdvertisementManager? = null

        fun getInstance(context: Context): AdvertisementManager {
            return instance ?: synchronized(this) {
                instance ?: AdvertisementManager().also { manager ->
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
