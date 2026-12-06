package com.example.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.databinding.ItemRecommendedVideoBinding
import com.example.model.Video

class RecommendedVideoAdapter(
    private val onVideoClick: (Video) -> Unit
) : ListAdapter<Video, RecommendedVideoAdapter.RecommendedViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecommendedViewHolder {
        val binding = ItemRecommendedVideoBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return RecommendedViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RecommendedViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class RecommendedViewHolder(
        private val binding: ItemRecommendedVideoBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(video: Video) {
            val ctx = binding.root.context

            if (video.hasValidTitle()) {
                binding.recommendedTitleText.visibility = View.VISIBLE
                binding.recommendedTitleText.text = video.title
            } else {
                binding.recommendedTitleText.visibility = View.GONE
                binding.recommendedTitleText.text = ""
            }

            val duration = video.formattedDuration()
            if (duration.isNotBlank()) {
                binding.recommendedDurationBadge.visibility = View.VISIBLE
                binding.recommendedDurationBadge.text = duration
            } else {
                binding.recommendedDurationBadge.visibility = View.GONE
            }

            val viewsLabel = ctx.getString(R.string.videos_views_format, video.formattedViews())
            val dateLabel = video.formattedDate()
            binding.recommendedMetaText.text = if (dateLabel.isNotBlank()) {
                "$viewsLabel • $dateLabel"
            } else {
                viewsLabel
            }

            val thumb = video.coverUrl
            if (!thumb.isNullOrBlank()) {
                binding.recommendedThumbnailImage.load(thumb) {
                    crossfade(false)
                    placeholder(R.drawable.ic_video_placeholder)
                    error(R.drawable.ic_video_placeholder)
                    fallback(R.drawable.ic_video_placeholder)
                }
            } else {
                binding.recommendedThumbnailImage.setImageResource(R.drawable.ic_video_placeholder)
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
