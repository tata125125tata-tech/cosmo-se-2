package com.example.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.databinding.ItemVideoBinding
import com.example.model.Video

class VideoAdapter(
    private val onVideoClick: (Video) -> Unit
) : ListAdapter<Video, VideoAdapter.VideoViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        val binding = ItemVideoBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return VideoViewHolder(binding)
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class VideoViewHolder(
        private val binding: ItemVideoBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(video: Video) {
            val ctx = binding.root.context

            if (video.hasValidTitle()) {
                binding.videoTitleText.visibility = View.VISIBLE
                binding.videoTitleText.text = video.title
            } else {
                // Keep exact 2-line box height so all cards in the 3-column grid have identical dimensions
                binding.videoTitleText.visibility = View.INVISIBLE
                binding.videoTitleText.text = ""
            }

            binding.videoAgeVerifyBadge.visibility =
                if (video.requiresAgeVerification) View.VISIBLE else View.GONE

            val duration = video.formattedDuration()
            if (duration.isNotBlank()) {
                binding.videoDurationBadge.visibility = View.VISIBLE
                binding.videoDurationBadge.text = duration
            } else {
                binding.videoDurationBadge.visibility = View.GONE
            }

            val viewsLabel = ctx.getString(R.string.videos_views_format, video.formattedViews())
            val dateLabel = video.formattedDate()
            binding.videoMetaText.text = if (dateLabel.isNotBlank()) {
                "$viewsLabel • $dateLabel"
            } else {
                viewsLabel
            }

            val thumb = video.coverUrl
            if (!thumb.isNullOrBlank()) {
                binding.videoThumbnailImage.load(thumb) {
                    crossfade(true)
                    placeholder(R.drawable.ic_video_placeholder)
                    error(R.drawable.ic_video_placeholder)
                    fallback(R.drawable.ic_video_placeholder)
                }
            } else {
                binding.videoThumbnailImage.setImageResource(R.drawable.ic_video_placeholder)
            }

            binding.root.setOnClickListener { onVideoClick(video) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<Video>() {
        override fun areItemsTheSame(oldItem: Video, newItem: Video): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: Video, newItem: Video): Boolean =
            oldItem == newItem
    }
}
