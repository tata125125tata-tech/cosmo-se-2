package com.example.version

import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import com.example.BuildConfig
import com.example.R
import com.example.databinding.DialogVersionBlockedBinding

class VersionBlockedDialogFragment : DialogFragment() {

    private var _binding: DialogVersionBlockedBinding? = null
    private val binding get() = _binding!!

    private var currentInstalledVersion: String = BuildConfig.VERSION_NAME
    private var currentLatestVersion: String = ""
    private var currentDownloadUrl: String = ""
    private var currentMode: VersionDisplayMode = VersionDisplayMode.FULLSCREEN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isCancelable = false

        val args = arguments
        currentInstalledVersion = args?.getString(ARG_INSTALLED_VERSION).orEmpty()
            .ifBlank { BuildConfig.VERSION_NAME }
        currentLatestVersion = args?.getString(ARG_LATEST_VERSION).orEmpty()
        currentDownloadUrl = args?.getString(ARG_DOWNLOAD_URL).orEmpty()
        currentMode = runCatching {
            VersionDisplayMode.valueOf(
                args?.getString(ARG_DISPLAY_MODE) ?: VersionDisplayMode.FULLSCREEN.name
            )
        }.getOrDefault(VersionDisplayMode.FULLSCREEN)

        val themeRes = if (currentMode == VersionDisplayMode.FULLSCREEN) {
            R.style.Theme_CosmoGameStore_VersionBlockedFullScreen
        } else {
            R.style.Theme_CosmoGameStore_VersionBlockedDialog
        }
        setStyle(STYLE_NO_TITLE, themeRes)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnKeyListener { _, keyCode, _ ->
            keyCode == KeyEvent.KEYCODE_BACK
        }
        if (dialog is ComponentDialog) {
            dialog.onBackPressedDispatcher.addCallback(
                this,
                object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        // Intentionally block dismissal while version is closed
                    }
                }
            )
        }
        return dialog
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogVersionBlockedBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        applyPresentationMode()
        renderContent()

        binding.versionDownloadButton.setOnClickListener {
            openConfiguredDownloadUrl()
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            if (currentMode == VersionDisplayMode.FULLSCREEN) {
                window.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                window.setGravity(Gravity.CENTER)
            } else {
                val maxWidthPx = (resources.displayMetrics.widthPixels * 0.92f).toInt()
                    .coerceAtMost((440 * resources.displayMetrics.density).toInt())
                window.setLayout(maxWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
                window.setGravity(Gravity.CENTER)
            }
        }
    }

    fun getCurrentDisplayMode(): VersionDisplayMode = currentMode

    fun updateFromState(state: VersionGateState) {
        currentInstalledVersion = state.installedVersion.ifBlank { BuildConfig.VERSION_NAME }
        currentLatestVersion = state.latestVersion
        currentDownloadUrl = state.downloadUrl
        currentMode = state.displayMode
        if (_binding != null) {
            applyPresentationMode()
            renderContent()
        }
    }

    private fun applyPresentationMode() {
        if (_binding == null) return
        val isFullscreen = currentMode == VersionDisplayMode.FULLSCREEN
        binding.versionBlockedScroll.setBackgroundResource(
            if (isFullscreen) R.color.cosmo_surface else android.R.color.transparent
        )
        if (isFullscreen) {
            ViewCompat.setOnApplyWindowInsetsListener(binding.versionBlockedContainer) { v, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                val horizontal = (24 * resources.displayMetrics.density).toInt()
                val vertical = (28 * resources.displayMetrics.density).toInt()
                v.updatePadding(
                    left = horizontal + bars.left,
                    top = vertical + bars.top,
                    right = horizontal + bars.right,
                    bottom = vertical + bars.bottom
                )
                insets
            }
        } else {
            binding.versionBlockedContainer.setPadding(0, 0, 0, 0)
        }
    }

    private fun renderContent() {
        if (_binding == null) return
        binding.versionInstalledValue.text = currentInstalledVersion
        binding.versionLatestValue.text = currentLatestVersion.ifBlank {
            getString(R.string.version_closed_latest_unknown)
        }
        val hasValidUrl = VersionControlEvaluator.isSafeDownloadUrl(currentDownloadUrl)
        binding.versionDownloadButton.isEnabled = hasValidUrl
        binding.versionDownloadButton.alpha = if (hasValidUrl) 1.0f else 0.5f
        if (!hasValidUrl) {
            binding.versionDownloadErrorText.text =
                getString(R.string.version_closed_download_unavailable)
            binding.versionDownloadErrorText.visibility = View.VISIBLE
        } else {
            binding.versionDownloadErrorText.visibility = View.GONE
        }
    }

    private fun openConfiguredDownloadUrl() {
        val url = currentDownloadUrl.trim()
        if (!VersionControlEvaluator.isSafeDownloadUrl(url)) {
            binding.versionDownloadErrorText.text =
                getString(R.string.version_closed_download_unavailable)
            binding.versionDownloadErrorText.visibility = View.VISIBLE
            return
        }
        val launched = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }.isSuccess
        if (!launched && _binding != null) {
            binding.versionDownloadErrorText.text =
                getString(R.string.version_closed_download_open_error)
            binding.versionDownloadErrorText.visibility = View.VISIBLE
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "version_blocked_dialog"
        private const val ARG_INSTALLED_VERSION = "arg_installed_version"
        private const val ARG_LATEST_VERSION = "arg_latest_version"
        private const val ARG_DOWNLOAD_URL = "arg_download_url"
        private const val ARG_DISPLAY_MODE = "arg_display_mode"

        fun newInstance(state: VersionGateState): VersionBlockedDialogFragment {
            return VersionBlockedDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_INSTALLED_VERSION, state.installedVersion)
                    putString(ARG_LATEST_VERSION, state.latestVersion)
                    putString(ARG_DOWNLOAD_URL, state.downloadUrl)
                    putString(ARG_DISPLAY_MODE, state.displayMode.name)
                }
            }
        }
    }
}
