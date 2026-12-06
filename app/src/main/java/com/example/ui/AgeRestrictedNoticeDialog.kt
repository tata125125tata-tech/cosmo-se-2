package com.example.ui

import android.app.Dialog
import android.os.Bundle
import android.view.View
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import com.example.R
import com.example.databinding.DialogAgeVerifyBinding
import com.example.model.Video
import com.example.repository.AgeVerifyPreferences
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Interactive 18+ / Under-18 Age Verification dialog shown when tapping an age-restricted video card.
 * Persists UI notice/acknowledgement state in AgeVerifyPreferences, while NEVER using persisted state
 * to bypass explicit confirmation or unlock restricted playback/downloads.
 */
class AgeRestrictedNoticeDialog : DialogFragment() {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        @Suppress("DEPRECATION")
        val targetVideo = arguments?.getSerializable(ARG_VIDEO) as? Video
        val displayTitle = targetVideo?.takeIf { it.hasValidTitle() }?.title.orEmpty()
        val appContext = requireContext().applicationContext

        val snapshotBeforeDisplay = AgeVerifyPreferences.getSnapshot(appContext)
        AgeVerifyPreferences.markNoticeDisplayed(appContext, targetVideo?.id ?: -1L)

        val dialogBinding = DialogAgeVerifyBinding.inflate(layoutInflater)
        dialogBinding.ageVerifyDialogMessage.text = if (displayTitle.isNotBlank()) {
            getString(R.string.videos_age_notice_message, displayTitle)
        } else {
            getString(R.string.videos_age_notice_message_untitled)
        }

        if (snapshotBeforeDisplay.noticeAcknowledged) {
            dialogBinding.ageVerifyRestoredHint.visibility = View.VISIBLE
            dialogBinding.ageVerifyRestoredHint.setText(R.string.videos_age_dialog_restored_note)
        } else {
            dialogBinding.ageVerifyRestoredHint.visibility = View.GONE
        }

        dialogBinding.ageVerifyConfirm18Button.setOnClickListener {
            AgeVerifyPreferences.recordAcknowledgementChoice(
                context = appContext,
                confirmed18Plus = true,
                videoId = targetVideo?.id ?: -1L
            )
            parentFragmentManager.setFragmentResult(
                REQUEST_KEY,
                bundleOf(
                    RESULT_CONFIRMED to true,
                    RESULT_VIDEO to targetVideo
                )
            )
            dismissAllowingStateLoss()
        }

        dialogBinding.ageVerifyUnder18Button.setOnClickListener {
            AgeVerifyPreferences.recordAcknowledgementChoice(
                context = appContext,
                confirmed18Plus = false,
                videoId = targetVideo?.id ?: -1L
            )
            parentFragmentManager.setFragmentResult(
                REQUEST_KEY,
                bundleOf(
                    RESULT_CONFIRMED to false,
                    RESULT_VIDEO to targetVideo
                )
            )
            dismissAllowingStateLoss()
        }

        return MaterialAlertDialogBuilder(requireContext())
            .setView(dialogBinding.root)
            .create()
    }

    companion object {
        const val TAG = "age_restricted_notice"
        const val REQUEST_KEY = "age_verify_request"
        const val RESULT_CONFIRMED = "result_age_confirmed"
        const val RESULT_VIDEO = "result_video"
        private const val ARG_VIDEO = "arg_video"

        fun newInstance(video: Video): AgeRestrictedNoticeDialog {
            return AgeRestrictedNoticeDialog().apply {
                arguments = Bundle().apply {
                    putSerializable(ARG_VIDEO, video)
                }
            }
        }
    }
}
