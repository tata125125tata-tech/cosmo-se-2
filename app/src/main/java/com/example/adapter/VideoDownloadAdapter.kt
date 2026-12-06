package com.example.adapter

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.databinding.ItemVideoDownloadBinding
import com.example.download.VideoDownloadRecord
import com.example.download.VideoDownloadStatus

class VideoDownloadAdapter(
    private val onCancel: (VideoDownloadRecord) -> Unit,
    private val onRetry: (VideoDownloadRecord) -> Unit,
    private val onOpen: (VideoDownloadRecord) -> Unit,
    private val onDelete: (VideoDownloadRecord) -> Unit
) : ListAdapter<VideoDownloadRecord, VideoDownloadAdapter.VideoDownloadViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoDownloadViewHolder {
        val binding = ItemVideoDownloadBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return VideoDownloadViewHolder(binding)
    }

    override fun onBindViewHolder(holder: VideoDownloadViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class VideoDownloadViewHolder(
        private val binding: ItemVideoDownloadBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(record: VideoDownloadRecord) {
            val ctx = binding.root.context

            binding.videoDownloadTitle.text = record.title
            binding.videoDownloadFileName.text = record.fileName

            val thumb = record.thumbnailUrl
            if (!thumb.isNullOrBlank()) {
                binding.videoDownloadThumb.load(thumb) {
                    crossfade(true)
                    placeholder(R.drawable.ic_video_placeholder)
                    error(R.drawable.ic_video_placeholder)
                    fallback(R.drawable.ic_video_placeholder)
                }
            } else {
                binding.videoDownloadThumb.setImageResource(R.drawable.ic_video_placeholder)
            }

            val isActive = record.status == VideoDownloadStatus.PENDING ||
                record.status == VideoDownloadStatus.RUNNING ||
                record.status == VideoDownloadStatus.PAUSED
            val isCompletedOffline = record.status == VideoDownloadStatus.SUCCESSFUL &&
                record.isFileAvailableOffline
            val isMissingFile = record.isMissingCompletedFile

            val (statusLabel, badgeTintRes) = when {
                record.status == VideoDownloadStatus.PENDING ->
                    ctx.getString(R.string.status_pending) to R.color.cosmo_surface_container
                record.status == VideoDownloadStatus.RUNNING ->
                    ctx.getString(R.string.status_running) to R.color.cosmo_primary_container
                record.status == VideoDownloadStatus.PAUSED ->
                    ctx.getString(R.string.status_paused) to R.color.cosmo_warning_container
                isCompletedOffline ->
                    ctx.getString(R.string.status_completed_file) to R.color.cosmo_success_container
                isMissingFile ->
                    ctx.getString(R.string.status_missing_file) to R.color.cosmo_warning_container
                record.status == VideoDownloadStatus.CANCELLED ->
                    ctx.getString(R.string.status_cancelled) to R.color.cosmo_surface_container
                else ->
                    ctx.getString(R.string.status_failed) to R.color.cosmo_error_container
            }
            binding.videoDownloadStatusBadge.text = statusLabel
            binding.videoDownloadStatusBadge.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, badgeTintRes)
            )

            binding.videoDownloadProgressBar.visibility =
                if (isActive || isCompletedOffline) View.VISIBLE else View.GONE
            val indeterminate = isActive && record.bytesTotal <= 0L
            binding.videoDownloadProgressBar.isIndeterminate = indeterminate
            if (!indeterminate) {
                binding.videoDownloadProgressBar.progress = record.progressPercent
            }

            val baseSize = record.formattedSizeProgress(ctx)
            binding.videoDownloadSizeText.text = if (isCompletedOffline && !record.galleryDisplayPath.isNullOrBlank()) {
                "$baseSize • ${ctx.getString(R.string.videos_download_saved_gallery, record.galleryDisplayPath)}"
            } else {
                baseSize
            }
            binding.videoDownloadPercentText.text =
                if (record.bytesTotal > 0L || isCompletedOffline) {
                    ctx.getString(R.string.percent_format, record.progressPercent)
                } else {
                    ""
                }

            val errText = when {
                isMissingFile -> ctx.getString(R.string.status_missing_file)
                !record.failureReason.isNullOrBlank() -> record.failureReason
                else -> null
            }
            if (!errText.isNullOrBlank()) {
                binding.videoDownloadErrorText.visibility = View.VISIBLE
                binding.videoDownloadErrorText.text = errText
            } else {
                binding.videoDownloadErrorText.visibility = View.GONE
            }

            binding.videoDownloadCancelButton.visibility = if (isActive) View.VISIBLE else View.GONE
            binding.videoDownloadOpenButton.visibility = if (isCompletedOffline) View.VISIBLE else View.GONE
            binding.videoDownloadRetryButton.visibility =
                if (record.status == VideoDownloadStatus.FAILED ||
                    record.status == VideoDownloadStatus.CANCELLED ||
                    isMissingFile
                ) View.VISIBLE else View.GONE
            binding.videoDownloadDeleteButton.visibility = if (!isActive) View.VISIBLE else View.GONE

            binding.videoDownloadCancelButton.setOnClickListener { onCancel(record) }
            binding.videoDownloadRetryButton.setOnClickListener { onRetry(record) }
            binding.videoDownloadOpenButton.setOnClickListener { onOpen(record) }
            binding.videoDownloadDeleteButton.setOnClickListener { onDelete(record) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<VideoDownloadRecord>() {
        override fun areItemsTheSame(
            oldItem: VideoDownloadRecord,
            newItem: VideoDownloadRecord
        ): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: VideoDownloadRecord,
            newItem: VideoDownloadRecord
        ): Boolean = oldItem == newItem
    }
}
