package com.example.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.size.Dimension
import coil.size.Precision
import com.example.R
import com.example.UrlClassifier
import com.example.databinding.ItemComicPageBinding
import com.example.databinding.ItemComicReaderHeaderBinding
import com.example.model.Comic
import com.google.android.material.chip.Chip

/**
 * Displays the comic header (cover, title, tags, chapter selector) followed by
 * the active chapter's image URLs in their exact API-provided order.
 */
class ComicReaderAdapter(
    private val comic: Comic,
    private val onChapterSelected: (Int) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var activeChapterIndex: Int = 0
    private var pages: List<String> = comic.chapters.firstOrNull()?.images.orEmpty()

    fun setChapter(index: Int) {
        if (comic.chapters.isEmpty()) {
            activeChapterIndex = 0
            pages = emptyList()
            notifyDataSetChanged()
            return
        }
        val clamped = index.coerceIn(0, comic.chapters.lastIndex)
        activeChapterIndex = clamped
        // Preserve exact API-provided image ordering — never sort or shuffle.
        pages = comic.chapters[clamped].images
        notifyDataSetChanged()
    }

    fun getCurrentPages(): List<String> = pages

    override fun getItemViewType(position: Int): Int {
        return if (position == 0) VIEW_TYPE_HEADER else VIEW_TYPE_PAGE
    }

    override fun getItemCount(): Int {
        return 1 + pages.size
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_HEADER) {
            HeaderViewHolder(
                ItemComicReaderHeaderBinding.inflate(inflater, parent, false),
                onChapterSelected
            )
        } else {
            PageViewHolder(ItemComicPageBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is HeaderViewHolder) {
            holder.bind(comic, activeChapterIndex)
        } else if (holder is PageViewHolder) {
            val pageIndex = position - 1
            holder.bind(pages[pageIndex], pageIndex + 1, pages.size)
        }
    }

    class HeaderViewHolder(
        private val binding: ItemComicReaderHeaderBinding,
        private val onChapterSelected: (Int) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(comic: Comic, activeIndex: Int) {
            val context = binding.root.context
            binding.readerHeaderTitle.text = comic.title
            binding.readerHeaderStats.text = context.getString(
                R.string.comics_chapters_count_format,
                comic.chapterCount,
                comic.totalPageCount
            )

            if (UrlClassifier.isSafeHttpsUrl(comic.coverUrl)) {
                binding.readerHeaderCover.load(comic.coverUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_comic_placeholder)
                    error(R.drawable.ic_comic_placeholder)
                }
            } else {
                binding.readerHeaderCover.setImageResource(R.drawable.ic_comic_placeholder)
            }

            // Tags chips
            binding.readerTagsChipGroup.removeAllViews()
            if (comic.tags.isEmpty()) {
                binding.readerTagsChipGroup.isVisible = false
            } else {
                binding.readerTagsChipGroup.isVisible = true
                for (tag in comic.tags) {
                    val chip = Chip(context).apply {
                        text = tag
                        isClickable = false
                        isCheckable = false
                        textSize = 11f
                        ensureAccessibleTouchTarget(0)
                    }
                    binding.readerTagsChipGroup.addView(chip)
                }
            }

            // Chapter selector chips in exact API order
            binding.readerChapterChipGroup.setOnCheckedStateChangeListener(null)
            binding.readerChapterChipGroup.removeAllViews()
            if (comic.chapters.isEmpty()) {
                binding.readerChapterStripScroll.isVisible = false
                binding.readerActiveChapterHeading.isVisible = false
            } else {
                binding.readerChapterStripScroll.isVisible = true
                binding.readerActiveChapterHeading.isVisible = true
                val activeChapter = comic.chapters.getOrNull(activeIndex)
                if (activeChapter != null) {
                    binding.readerActiveChapterHeading.text = context.getString(
                        R.string.comics_reader_chapter_pages,
                        activeChapter.name,
                        activeChapter.pageCount
                    )
                }
                comic.chapters.forEachIndexed { idx, chapter ->
                    val chip = Chip(context).apply {
                        id = View.generateViewId()
                        text = chapter.name
                        isCheckable = true
                        isChecked = idx == activeIndex
                        tag = idx
                    }
                    binding.readerChapterChipGroup.addView(chip)
                }
                binding.readerChapterChipGroup.setOnCheckedStateChangeListener { group, checkedIds ->
                    val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
                    val selectedChip = group.findViewById<Chip>(checkedId) ?: return@setOnCheckedStateChangeListener
                    val selectedIdx = selectedChip.tag as? Int ?: return@setOnCheckedStateChangeListener
                    if (selectedIdx != activeIndex) {
                        onChapterSelected(selectedIdx)
                    }
                }
            }
        }
    }

    class PageViewHolder(
        private val binding: ItemComicPageBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(imageUrl: String, pageNumber: Int, totalPages: Int) {
            val context = binding.root.context
            binding.comicPageImage.contentDescription =
                context.getString(R.string.comics_cd_page, pageNumber)
            binding.comicPageNumberBadge.text = "$pageNumber / $totalPages"

            loadPage(imageUrl, pageNumber)

            binding.comicPageErrorLayout.setOnClickListener {
                loadPage(imageUrl, pageNumber)
            }
        }

        private fun loadPage(imageUrl: String, pageNumber: Int) {
            val context = binding.root.context
            if (!UrlClassifier.isSafeHttpsUrl(imageUrl)) {
                binding.comicPageLoading.isVisible = false
                binding.comicPageImage.setImageDrawable(null)
                binding.comicPageErrorLayout.isVisible = true
                binding.comicPageErrorText.text =
                    context.getString(R.string.comics_reader_page_error, pageNumber)
                return
            }

            binding.comicPageErrorLayout.isVisible = false
            binding.comicPageLoading.isVisible = true
            binding.comicPageImage.isVisible = true

            val targetWidth = context.resources.displayMetrics.widthPixels.coerceAtLeast(320)

            binding.comicPageImage.load(imageUrl) {
                crossfade(true)
                precision(Precision.INEXACT)
                size(Dimension.Pixels(targetWidth), Dimension.Undefined)
                listener(
                    onSuccess = { _, _ ->
                        binding.comicPageLoading.isVisible = false
                        binding.comicPageErrorLayout.isVisible = false
                    },
                    onError = { _, _ ->
                        binding.comicPageLoading.isVisible = false
                        binding.comicPageErrorLayout.isVisible = true
                        binding.comicPageErrorText.text =
                            context.getString(R.string.comics_reader_page_error, pageNumber)
                    }
                )
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_PAGE = 1
    }
}
