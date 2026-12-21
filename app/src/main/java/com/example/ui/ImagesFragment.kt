package com.example.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.adapter.ComicAdapter
import com.example.databinding.FragmentImagesBinding
import com.example.model.Comic
import com.example.repository.ComicRepository
import com.example.repository.ComicResult
import kotlinx.coroutines.launch

class ImagesFragment : Fragment() {

    private var _binding: FragmentImagesBinding? = null
    private val binding get() = _binding!!

    private val repository: ComicRepository by lazy { repositoryProvider() }
    private lateinit var comicAdapter: ComicAdapter

    private var allComics: List<Comic> = emptyList()
    private var filteredComics: List<Comic> = emptyList()
    private var displayedCount: Int = 0
    private var isLoadingMore: Boolean = false
    private var searchQuery: String = ""

    private val searchHandler = Handler(Looper.getMainLooper())
    private var pendingSearchRunnable: Runnable? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentImagesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupRecyclerView()
        setupSearch()
        setupActions()
        loadComics(forceRefresh = false)
    }

    override fun onDestroyView() {
        pendingSearchRunnable?.let { searchHandler.removeCallbacks(it) }
        pendingSearchRunnable = null
        _binding = null
        super.onDestroyView()
    }

    private fun setupRecyclerView() {
        comicAdapter = ComicAdapter { comic ->
            startActivity(ComicReaderActivity.createIntent(requireContext(), comic))
        }

        val gridLayoutManager = GridLayoutManager(requireContext(), 2)
        binding.comicsRecyclerView.apply {
            layoutManager = gridLayoutManager
            adapter = comicAdapter
            setHasFixedSize(false)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    super.onScrolled(recyclerView, dx, dy)
                    if (dy <= 0 || isLoadingMore) return
                    val totalItems = gridLayoutManager.itemCount
                    val lastVisible = gridLayoutManager.findLastVisibleItemPosition()
                    if (displayedCount < filteredComics.size && lastVisible >= totalItems - 4) {
                        loadNextPage()
                    }
                }
            })
        }
    }

    private fun setupSearch() {
        binding.comicsSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                binding.btnClearComicSearch.isVisible = query.isNotEmpty()
                pendingSearchRunnable?.let { searchHandler.removeCallbacks(it) }
                val runnable = Runnable {
                    searchQuery = query
                    applyFilterAndResetPagination()
                }
                pendingSearchRunnable = runnable
                searchHandler.postDelayed(runnable, SEARCH_DEBOUNCE_MS)
            }
        })

        binding.comicsSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                pendingSearchRunnable?.let { searchHandler.removeCallbacks(it) }
                searchQuery = binding.comicsSearchInput.text?.toString().orEmpty()
                applyFilterAndResetPagination()
                true
            } else {
                false
            }
        }

        binding.btnClearComicSearch.setOnClickListener {
            binding.comicsSearchInput.setText("")
            searchQuery = ""
            applyFilterAndResetPagination()
        }
    }

    private fun setupActions() {
        binding.comicsSwipeRefresh.setColorSchemeResources(R.color.cosmo_primary)
        binding.comicsSwipeRefresh.setOnRefreshListener {
            loadComics(forceRefresh = true)
        }
        binding.btnRefreshComics.setOnClickListener {
            loadComics(forceRefresh = true)
        }
        binding.btnRetryComics.setOnClickListener {
            loadComics(forceRefresh = true)
        }
        binding.btnEmptyRefreshComics.setOnClickListener {
            if (searchQuery.isNotBlank()) {
                binding.comicsSearchInput.setText("")
                searchQuery = ""
            }
            loadComics(forceRefresh = true)
        }
    }

    private fun loadComics(forceRefresh: Boolean) {
        val currentBinding = _binding ?: return
        val hasExistingContent = allComics.isNotEmpty()

        if (!currentBinding.comicsSwipeRefresh.isRefreshing && !hasExistingContent) {
            showLoadingState()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val result = repository.fetchComics(forceRefresh = forceRefresh)
            val b = _binding ?: return@launch
            b.comicsSwipeRefresh.isRefreshing = false

            when (result) {
                is ComicResult.Success -> {
                    allComics = result.data
                    applyFilterAndResetPagination()
                }
                is ComicResult.Error -> {
                    if (allComics.isEmpty()) {
                        showErrorState(result.message)
                    } else {
                        // Keep showing existing catalog on transient refresh failure
                        b.comicsErrorLayout.isVisible = false
                        b.comicsLoadingLayout.isVisible = false
                        b.comicsSwipeRefresh.isVisible = true
                        Toast.makeText(
                            requireContext(),
                            result.message.ifBlank { getString(R.string.comics_error_message) },
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    private fun applyFilterAndResetPagination() {
        val b = _binding ?: return
        filteredComics = repository.filterAndSearch(allComics, searchQuery)
        displayedCount = 0
        updateCountSubtitle()

        if (filteredComics.isEmpty()) {
            comicAdapter.submitList(emptyList())
            showEmptyState()
        } else {
            b.comicsLoadingLayout.isVisible = false
            b.comicsErrorLayout.isVisible = false
            b.comicsEmptyLayout.isVisible = false
            b.comicsSwipeRefresh.isVisible = true
            displayedCount = minOf(PAGE_SIZE, filteredComics.size)
            comicAdapter.submitList(filteredComics.subList(0, displayedCount).toList()) {
                _binding?.comicsRecyclerView?.scrollToPosition(0)
            }
        }
    }

    private fun loadNextPage() {
        val b = _binding ?: return
        if (isLoadingMore || displayedCount >= filteredComics.size) return
        isLoadingMore = true
        b.comicsPaginationProgress.isVisible = true

        val nextEnd = minOf(displayedCount + PAGE_SIZE, filteredComics.size)
        displayedCount = nextEnd
        val slice = filteredComics.subList(0, displayedCount).toList()
        comicAdapter.submitList(slice) {
            isLoadingMore = false
            _binding?.comicsPaginationProgress?.isVisible = false
        }
    }

    private fun updateCountSubtitle() {
        val b = _binding ?: return
        if (allComics.isEmpty()) {
            b.imagesCountText.isVisible = false
        } else {
            b.imagesCountText.isVisible = true
            b.imagesCountText.text = getString(R.string.images_subtitle_count, filteredComics.size)
        }
    }

    private fun showLoadingState() {
        val b = _binding ?: return
        b.comicsLoadingLayout.isVisible = true
        b.comicsEmptyLayout.isVisible = false
        b.comicsErrorLayout.isVisible = false
        b.comicsSwipeRefresh.isVisible = false
        b.comicsPaginationProgress.isVisible = false
    }

    private fun showEmptyState() {
        val b = _binding ?: return
        b.comicsLoadingLayout.isVisible = false
        b.comicsEmptyLayout.isVisible = true
        b.comicsErrorLayout.isVisible = false
        b.comicsSwipeRefresh.isVisible = true
        b.comicsPaginationProgress.isVisible = false
    }

    private fun showErrorState(message: String) {
        val b = _binding ?: return
        b.comicsLoadingLayout.isVisible = false
        b.comicsEmptyLayout.isVisible = false
        b.comicsErrorLayout.isVisible = true
        b.comicsSwipeRefresh.isVisible = false
        b.comicsPaginationProgress.isVisible = false
        b.comicsErrorMessage.text = message.ifBlank { getString(R.string.comics_error_message) }
    }

    companion object {
        private const val PAGE_SIZE = 20
        private const val SEARCH_DEBOUNCE_MS = 220L

        internal var repositoryProvider: () -> ComicRepository = { ComicRepository.getInstance() }
    }
}
