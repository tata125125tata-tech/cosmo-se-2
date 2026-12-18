package com.example.version

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

/**
 * Observes Firestore version-control state inside an activity and presents or dismisses
 * the in-app Version Closed UI in real time without losing underlying activity state.
 */
object VersionGateBinder {

    fun bind(
        activity: AppCompatActivity,
        onBlockedChanged: ((Boolean) -> Unit)? = null
    ) {
        val manager = VersionControlManager.getInstance(activity)
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                manager.gateState.collect { state ->
                    if (activity.isFinishing || activity.isDestroyed) return@collect
                    val fm = activity.supportFragmentManager
                    if (fm.isStateSaved) return@collect

                    val existing = fm.findFragmentByTag(VersionBlockedDialogFragment.TAG)
                        as? VersionBlockedDialogFragment

                    if (state.isBlocked) {
                        onBlockedChanged?.invoke(true)
                        if (existing == null) {
                            VersionBlockedDialogFragment.newInstance(state)
                                .show(fm, VersionBlockedDialogFragment.TAG)
                        } else if (existing.getCurrentDisplayMode() != state.displayMode) {
                            existing.dismissAllowingStateLoss()
                            VersionBlockedDialogFragment.newInstance(state)
                                .show(fm, VersionBlockedDialogFragment.TAG)
                        } else {
                            existing.updateFromState(state)
                        }
                    } else {
                        if (existing != null) {
                            existing.dismissAllowingStateLoss()
                        }
                        onBlockedChanged?.invoke(false)
                    }
                }
            }
        }
    }
}
