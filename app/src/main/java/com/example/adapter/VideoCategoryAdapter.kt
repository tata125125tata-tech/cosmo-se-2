package com.example.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.databinding.ItemVideoCategoryBinding
import com.example.model.VideoCategory

class VideoCategoryAdapter(
    private val onCategorySelected: (VideoCategory) -> Unit
) : ListAdapter<VideoCategory, VideoCategoryAdapter.CategoryViewHolder>(DiffCallback) {

    private var selectedCategoryId: Long = VideoCategory.ALL_CATEGORY_ID

    fun setSelectedCategoryId(categoryId: Long) {
        if (selectedCategoryId == categoryId) return
        selectedCategoryId = categoryId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CategoryViewHolder {
        val binding = ItemVideoCategoryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return CategoryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CategoryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class CategoryViewHolder(
        private val binding: ItemVideoCategoryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(category: VideoCategory) {
            binding.categoryChip.setOnCheckedChangeListener(null)
            binding.categoryChip.text = category.name
            binding.categoryChip.isChecked = category.id == selectedCategoryId
            binding.categoryChip.setOnClickListener {
                if (selectedCategoryId != category.id) {
                    selectedCategoryId = category.id
                    notifyDataSetChanged()
                    onCategorySelected(category)
                }
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<VideoCategory>() {
        override fun areItemsTheSame(oldItem: VideoCategory, newItem: VideoCategory): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: VideoCategory, newItem: VideoCategory): Boolean =
            oldItem == newItem
    }
}
