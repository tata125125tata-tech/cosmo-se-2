package com.example

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.databinding.ItemDownloadBinding

class DownloadAdapter(
    private val onPause: (DownloadItem) -> Unit,
    private val onResume: (DownloadItem) -> Unit,
    private val onCancel: (DownloadItem) -> Unit,
    private val onRetry: (DownloadItem) -> Unit,
    private val onInstall: (DownloadItem) -> Unit,
    private val onDelete: (DownloadItem) -> Unit
) : ListAdapter<DownloadItem, DownloadAdapter.DownloadViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DownloadViewHolder {
        val binding = ItemDownloadBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return DownloadViewHolder(binding)
    }

    override fun onBindViewHolder(holder: DownloadViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class DownloadViewHolder(
        private val binding: ItemDownloadBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DownloadItem) {
            val ctx = binding.root.context

            binding.downloadGameName.text = item.displayGameName
            binding.downloadFileName.text = item.fileName
            binding.downloadFormatBadge.text = item.format.name
            binding.downloadHostName.text = item.hostName

            // Icon priority: extracted APK/XAPK icon > website metadata gameIconUrl > official logo
            val packageIcon = if (item.isFileAvailableOffline && item.isVerifiedPackage) {
                InstallHelper.extractPackageIcon(ctx, item.localFilePath, item.format)
            } else {
                null
            }
            when {
                packageIcon != null -> {
                    binding.downloadItemIcon.imageTintList = null
                    binding.downloadItemIcon.setImageDrawable(packageIcon)
                }
                !item.gameIconUrl.isNullOrBlank() -> {
                    binding.downloadItemIcon.imageTintList = null
                    binding.downloadItemIcon.load(item.gameIconUrl) {
                        crossfade(false)
                        placeholder(R.drawable.ic_cosmo_logo)
                        error(R.drawable.ic_cosmo_logo)
                    }
                }
                else -> {
                    binding.downloadItemIcon.imageTintList = null
                    binding.downloadItemIcon.setImageResource(R.drawable.ic_cosmo_logo)
                }
            }

            val isMissingFile = item.isMissingCompletedFile

            val (statusLabel, badgeBgColor, badgeTextColor) = when {
                isMissingFile -> Triple(
                    ctx.getString(R.string.status_missing_file),
                    R.color.cosmo_warning_container,
                    R.color.cosmo_warning
                )
                item.status == DownloadStatus.PENDING -> Triple(
                    ctx.getString(R.string.status_pending),
                    R.color.cosmo_surface_container,
                    R.color.cosmo_text_primary
                )
                item.status == DownloadStatus.RUNNING -> Triple(
                    ctx.getString(R.string.status_running),
                    R.color.cosmo_primary_container,
                    R.color.cosmo_on_primary_container
                )
                item.status == DownloadStatus.PAUSED -> Triple(
                    ctx.getString(R.string.status_paused),
                    R.color.cosmo_warning_container,
                    R.color.cosmo_warning
                )
                item.status == DownloadStatus.SUCCESSFUL -> if (item.isVerifiedPackage) {
                    Triple(
                        ctx.getString(R.string.status_ready_install),
                        R.color.cosmo_success_container,
                        R.color.cosmo_success
                    )
                } else {
                    Triple(
                        ctx.getString(R.string.status_completed_file),
                        R.color.cosmo_surface_container,
                        R.color.cosmo_text_primary
                    )
                }
                item.status == DownloadStatus.FAILED -> Triple(
                    ctx.getString(R.string.status_failed),
                    R.color.cosmo_error_container,
                    R.color.cosmo_error
                )
                else -> Triple(
                    ctx.getString(R.string.status_cancelled),
                    R.color.cosmo_error_container,
                    R.color.cosmo_error
                )
            }

            binding.downloadStatusBadge.text = statusLabel
            binding.downloadStatusBadge.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(ctx, badgeBgColor))
            binding.downloadStatusBadge.setTextColor(ContextCompat.getColor(ctx, badgeTextColor))

            val isActiveOrPaused = item.status == DownloadStatus.PENDING ||
                item.status == DownloadStatus.RUNNING ||
                item.status == DownloadStatus.PAUSED

            binding.downloadProgressBar.visibility =
                if (isActiveOrPaused || (item.status == DownloadStatus.SUCCESSFUL && !isMissingFile)) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            binding.downloadProgressBar.isIndeterminate =
                (item.status == DownloadStatus.PENDING ||
                    (item.status == DownloadStatus.RUNNING && item.bytesTotal <= 0L))
            binding.downloadProgressBar.setProgressCompat(item.progressPercent, false)

            binding.downloadSizeText.text = item.formattedSizeProgress(ctx)
            binding.downloadPercentText.text =
                ctx.getString(R.string.percent_format, item.progressPercent)

            if (!item.reasonMessage.isNullOrBlank() &&
                (item.status == DownloadStatus.FAILED || item.status == DownloadStatus.PAUSED)
            ) {
                binding.downloadErrorText.visibility = View.VISIBLE
                binding.downloadErrorText.text = item.reasonMessage
            } else if (isMissingFile) {
                binding.downloadErrorText.visibility = View.VISIBLE
                binding.downloadErrorText.text = ctx.getString(R.string.status_missing_file)
            } else {
                binding.downloadErrorText.visibility = View.GONE
            }

            binding.downloadPauseButton.visibility = if (item.canPause) View.VISIBLE else View.GONE
            binding.downloadResumeButton.visibility = if (item.canResume) View.VISIBLE else View.GONE
            binding.downloadCancelButton.visibility =
                if (item.status == DownloadStatus.PENDING || item.status == DownloadStatus.RUNNING) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            binding.downloadRetryButton.visibility =
                if (item.status == DownloadStatus.FAILED ||
                    item.status == DownloadStatus.CANCELLED ||
                    isMissingFile
                ) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            binding.downloadInstallButton.visibility =
                if (item.isFileAvailableOffline &&
                    (item.isVerifiedPackage || item.format == DownloadFormat.APK || item.format == DownloadFormat.XAPK)
                ) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            binding.downloadDeleteButton.visibility =
                if (!isActiveOrPaused || item.status == DownloadStatus.PAUSED) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

            binding.downloadPauseButton.setOnClickListener { onPause(item) }
            binding.downloadResumeButton.setOnClickListener { onResume(item) }
            binding.downloadCancelButton.setOnClickListener { onCancel(item) }
            binding.downloadRetryButton.setOnClickListener { onRetry(item) }
            binding.downloadInstallButton.setOnClickListener { onInstall(item) }
            binding.downloadDeleteButton.setOnClickListener { onDelete(item) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<DownloadItem>() {
        override fun areItemsTheSame(oldItem: DownloadItem, newItem: DownloadItem): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: DownloadItem, newItem: DownloadItem): Boolean =
            oldItem == newItem
    }
}
