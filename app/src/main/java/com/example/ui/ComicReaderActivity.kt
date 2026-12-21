package com.example.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.R
import com.example.adapter.ComicReaderAdapter
import com.example.databinding.ActivityComicReaderBinding
import com.example.model.Comic
import com.example.version.VersionGateBinder
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class ComicReaderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityComicReaderBinding
    private lateinit var comic: Comic
    private lateinit var readerAdapter: ComicReaderAdapter
    private var activeChapterIndex: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityComicReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val extraComic = extractComic(intent)
        if (extraComic == null) {
            Toast.makeText(this, R.string.comics_reader_no_comic, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        comic = extraComic
        activeChapterIndex = savedInstanceState?.getInt(KEY_CHAPTER_INDEX, 0) ?: 0
        if (comic.chapters.isNotEmpty()) {
            activeChapterIndex = activeChapterIndex.coerceIn(0, comic.chapters.lastIndex)
        } else {
            activeChapterIndex = 0
        }

        applyWindowInsets()
        setupToolbar()
        setupReader()
        setupChapterControls()
        updateChapterUi()
        VersionGateBinder.bind(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_CHAPTER_INDEX, activeChapterIndex)
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.comicReaderRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val params = binding.readerTopInsetSpacer.layoutParams
            params.height = systemBars.top
            binding.readerTopInsetSpacer.layoutParams = params

            binding.readerBottomBar.updatePadding(bottom = systemBars.bottom)
            insets
        }
    }

    private fun setupToolbar() {
        binding.readerTitleText.text = comic.title
        binding.btnReaderBack.setOnClickListener { finish() }
        binding.btnReaderChapters.isVisible = comic.chapters.isNotEmpty()
        binding.btnReaderChapters.setOnClickListener { showChapterPickerDialog() }
    }

    private fun setupReader() {
        readerAdapter = ComicReaderAdapter(comic) { selectedChapterIndex ->
            switchChapter(selectedChapterIndex)
        }
        binding.readerRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@ComicReaderActivity)
            adapter = readerAdapter
            itemAnimator = null
        }

        if (comic.chapters.isEmpty()) {
            binding.readerEmptyLayout.isVisible = true
            binding.readerZoomContainer.isVisible = false
        } else {
            binding.readerEmptyLayout.isVisible = false
            binding.readerZoomContainer.isVisible = true
            readerAdapter.setChapter(activeChapterIndex)
        }
    }

    private fun setupChapterControls() {
        binding.btnPrevChapter.setOnClickListener {
            if (activeChapterIndex > 0) {
                switchChapter(activeChapterIndex - 1)
            }
        }
        binding.btnNextChapter.setOnClickListener {
            if (activeChapterIndex < comic.chapters.lastIndex) {
                switchChapter(activeChapterIndex + 1)
            }
        }
        binding.btnChapterPicker.setOnClickListener {
            showChapterPickerDialog()
        }
    }

    internal fun switchChapter(index: Int) {
        if (comic.chapters.isEmpty()) return
        val clamped = index.coerceIn(0, comic.chapters.lastIndex)
        activeChapterIndex = clamped
        binding.readerZoomContainer.resetZoom()
        readerAdapter.setChapter(clamped)
        binding.readerRecyclerView.scrollToPosition(0)
        updateChapterUi()
    }

    private fun updateChapterUi() {
        val total = comic.chapters.size
        if (total == 0) {
            binding.readerChapterSubtitle.text = getString(R.string.comics_no_chapters_title)
            binding.readerBottomBar.isVisible = false
            binding.readerBottomDivider.isVisible = false
            return
        }
        binding.readerBottomBar.isVisible = true
        binding.readerBottomDivider.isVisible = true

        val chapter = comic.chapters[activeChapterIndex]
        binding.readerChapterSubtitle.text = getString(
            R.string.comics_reader_chapter_pages,
            chapter.name,
            chapter.pageCount
        )
        binding.btnChapterPicker.text = getString(
            R.string.comics_reader_chapter_indicator,
            activeChapterIndex + 1,
            total
        )
        binding.btnPrevChapter.isEnabled = activeChapterIndex > 0
        binding.btnNextChapter.isEnabled = activeChapterIndex < total - 1
    }

    private fun showChapterPickerDialog() {
        if (comic.chapters.isEmpty()) return
        val labels = comic.chapters.map { chapter ->
            getString(R.string.comics_reader_chapter_item, chapter.name, chapter.pageCount)
        }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.comics_reader_pick_chapter)
            .setSingleChoiceItems(labels, activeChapterIndex) { dialog, which ->
                switchChapter(which)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    override fun onDestroy() {
        if (isFinishing) {
            comicCacheKey?.let { key ->
                synchronized(comicHandoffCache) {
                    comicHandoffCache.remove(key)
                }
            }
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun extractComic(intent: Intent): Comic? {
        val key = intent.getStringExtra(EXTRA_COMIC_KEY)
        if (!key.isNullOrBlank()) {
            comicCacheKey = key
            val cached = synchronized(comicHandoffCache) { comicHandoffCache[key] }
            if (cached != null) return cached
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getSerializableExtra(EXTRA_COMIC, Comic::class.java)
        } else {
            intent.getSerializableExtra(EXTRA_COMIC) as? Comic
        }
    }

    private var comicCacheKey: String? = null

    companion object {
        private const val EXTRA_COMIC = "extra_comic"
        private const val EXTRA_COMIC_KEY = "extra_comic_key"
        private const val KEY_CHAPTER_INDEX = "key_chapter_index"
        private const val MAX_HANDOFF_ENTRIES = 8

        private val comicHandoffCache = object : LinkedHashMap<String, Comic>(MAX_HANDOFF_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Comic>?): Boolean {
                return size > MAX_HANDOFF_ENTRIES
            }
        }

        fun createIntent(context: Context, comic: Comic): Intent {
            val key = "${comic.id}_${System.nanoTime()}"
            synchronized(comicHandoffCache) {
                comicHandoffCache[key] = comic
            }
            return Intent(context, ComicReaderActivity::class.java).apply {
                putExtra(EXTRA_COMIC_KEY, key)
            }
        }
    }
}
