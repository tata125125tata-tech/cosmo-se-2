package com.example.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.UrlClassifier
import com.example.databinding.ItemComicBinding
import com.example.model.Comic

class ComicAdapter(
    private val onComicClick: (Comic) -> Unit
) : ListAdapter<Comic, ComicAdapter.ComicViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ComicViewHolder {
        val binding = ItemComicBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ComicViewHolder(binding, onComicClick)
    }

    override fun onBindViewHolder(holder: ComicViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ComicViewHolder(
        private val binding: ItemComicBinding,
        private val onComicClick: (Comic) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(comic: Comic) {
            val context = binding.root.context
            binding.comicTitleText.text = comic.title

            binding.comicTagsText.text = if (comic.tags.isNotEmpty()) {
                comic.tags.joinToString(" • ")
            } else {
                context.getString(R.string.comics_no_tags)
            }

            val chCount = comic.chapterCount
            binding.comicChapterBadge.text = if (chCount == 1) {
                context.getString(R.string.comics_chapters_badge_singular, chCount)
            } else {
                context.getString(R.string.comics_chapters_badge_plural, chCount)
            }

            if (UrlClassifier.isSafeHttpsUrl(comic.coverUrl)) {
                binding.comicCoverImage.load(comic.coverUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_comic_placeholder)
                    error(R.drawable.ic_comic_placeholder)
                }
            } else {
                binding.comicCoverImage.setImageResource(R.drawable.ic_comic_placeholder)
            }

            binding.comicCoverImage.contentDescription = comic.title
            binding.root.setOnClickListener { onComicClick(comic) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<Comic>() {
        override fun areItemsTheSame(oldItem: Comic, newItem: Comic): Boolean {
            return oldItem.id == newItem.id && oldItem.title == newItem.title
        }

        override fun areContentsTheSame(oldItem: Comic, newItem: Comic): Boolean {
            return oldItem == newItem
        }
    }
}
