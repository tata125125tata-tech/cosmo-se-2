package com.example.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.adapter.VideoAdapter
import com.example.databinding.FragmentVideosBinding
import com.example.model.Video
import com.example.repository.AgeVerifyPreferences
import com.example.repository.VideoContentSafetyFilter
import com.example.repository.VideoRepository
import com.example.repository.VideoResult
import com.example.repository.VideoSortOrder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class VideosFragment : Fragment() {

    private var _binding: FragmentVideosBinding? = null
    private val binding get() = _binding!!

    private val repository by lazy { VideoRepository.getInstance() }
    private lateinit var videoAdapter: VideoAdapter

    private val loadedVideos = ArrayList<Video>()
    private var searchQuery: String = ""
    private var sortOrder: VideoSortOrder = VideoSortOrder.RECENT
    private var currentPage: Int = 1
    private var hasMorePages: Boolean = false
    private var isLoading: Boolean = false
    private var isLoadingMore: Boolean = false
    private var lastErrorMessage: String? = null

    private var loadJob: Job? = null
    private var searchDebounceJob: Job? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentVideosBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.videosCategoryRecycler.visibility = View.GONE
        restoreAgeVerifyUiState()
        setupAgeVerifyResultListener()
        setupVideosRecycler()
        setupSearchAndSortControls()
        setupRefreshAndRetry()

        loadCategoriesAndInitialVideos(forceRefresh = false)
    }

    override fun onResume() {
        super.onResume()
        restoreAgeVerifyUiState()
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        searchDebounceJob?.cancel()
        _binding = null
        super.onDestroyView()
    }

    private fun restoreAgeVerifyUiState() {
        val b = _binding ?: return
        val snapshot = AgeVerifyPreferences.getSnapshot(requireContext())
        when {
            snapshot.lastUiState == AgeVerifyPreferences.NoticeUiState.UNDERAGE_DECLINED -> {
                b.videosAgeStatusBanner.visibility = View.VISIBLE
                b.videosAgeStatusBanner.setText(R.string.videos_age_underage_banner)
            }
            snapshot.canUnlockRestrictedPlayback -> {
                b.videosAgeStatusBanner.visibility = View.VISIBLE
                b.videosAgeStatusBanner.setText(R.string.videos_age_restored_banner)
            }
            else -> {
                b.videosAgeStatusBanner.visibility = View.GONE
            }
        }
    }

    private fun setupAgeVerifyResultListener() {
        childFragmentManager.setFragmentResultListener(
            AgeRestrictedNoticeDialog.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            restoreAgeVerifyUiState()
            val confirmed = bundle.getBoolean(AgeRestrictedNoticeDialog.RESULT_CONFIRMED, false)
            @Suppress("DEPRECATION")
            val verifiedVideo = bundle.getSerializable(AgeRestrictedNoticeDialog.RESULT_VIDEO) as? Video
            if (confirmed && verifiedVideo != null) {
                startActivity(
                    VideoWatchActivity.createIntent(
                        context = requireContext(),
                        video = verifiedVideo,
                        ageVerified = true
                    )
                )
            } else {
                Snackbar.make(
                    binding.root,
                    R.string.videos_age_underage_blocked,
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun setupVideosRecycler() {
        videoAdapter = VideoAdapter { video ->
            val isRestricted = video.requiresAgeVerification || VideoContentSafetyFilter.isRestrictedVideo(video)
            if (isRestricted) {
                if (AgeVerifyPreferences.isAdultConfirmed(requireContext())) {
                    startActivity(
                        VideoWatchActivity.createIntent(
                            context = requireContext(),
                            video = video,
                            ageVerified = true
                        )
                    )
                } else if (childFragmentManager.findFragmentByTag(AgeRestrictedNoticeDialog.TAG) == null) {
                    AgeRestrictedNoticeDialog.newInstance(video)
                        .show(childFragmentManager, AgeRestrictedNoticeDialog.TAG)
                }
            } else {
                startActivity(
                    VideoWatchActivity.createIntent(
                        context = requireContext(),
                        video = video,
                        ageVerified = false
                    )
                )
            }
        }
        val gridLayoutManager = GridLayoutManager(requireContext(), 3)
        binding.videosRecyclerView.layoutManager = gridLayoutManager
        binding.videosRecyclerView.itemAnimator = null
        binding.videosRecyclerView.adapter = videoAdapter
        binding.videosRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || isLoading || isLoadingMore || !hasMorePages) return
                val totalCount = gridLayoutManager.itemCount
                val lastVisible = gridLayoutManager.findLastVisibleItemPosition()
                if (totalCount > 0 && lastVisible >= totalCount - 6) {
                    loadNextPage()
                }
            }
        })
    }

    private fun setupSearchAndSortControls() {
        binding.videosSortToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val nextSort = if (checkedId == R.id.sortPopularButton) {
                VideoSortOrder.POPULAR
            } else {
                VideoSortOrder.RECENT
            }
            if (sortOrder != nextSort) {
                sortOrder = nextSort
                reloadFirstPage(forceRefreshCategories = false)
            }
        }

        binding.videosSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString()?.trim().orEmpty()
                binding.videosClearSearchButton.visibility =
                    if (query.isNotEmpty()) View.VISIBLE else View.GONE

                if (query == searchQuery) return
                searchDebounceJob?.cancel()
                searchDebounceJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(350L)
                    searchQuery = query
                    reloadFirstPage(forceRefreshCategories = false)
                }
            }
        })

        binding.videosSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchDebounceJob?.cancel()
                searchQuery = binding.videosSearchInput.text?.toString()?.trim().orEmpty()
                reloadFirstPage(forceRefreshCategories = false)
                true
            } else {
                false
            }
        }

        binding.videosClearSearchButton.setOnClickListener {
            searchDebounceJob?.cancel()
            binding.videosSearchInput.text?.clear()
            searchQuery = ""
            reloadFirstPage(forceRefreshCategories = false)
        }
    }

    private fun setupRefreshAndRetry() {
        binding.videosSwipeRefresh.setColorSchemeResources(R.color.cosmo_primary)
        binding.videosSwipeRefresh.setOnRefreshListener {
            loadCategoriesAndInitialVideos(forceRefresh = true)
        }
        binding.videosRetryButton.setOnClickListener {
            loadCategoriesAndInitialVideos(forceRefresh = true)
        }
    }

    private fun loadCategoriesAndInitialVideos(forceRefresh: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            // Preserve api/categories fetch so backend category safety metadata stays updated
            repository.getSafeCategories(forceRefresh = forceRefresh)
            reloadFirstPage(forceRefreshCategories = false)
        }
    }

    private fun reloadFirstPage(forceRefreshCategories: Boolean) {
        loadJob?.cancel()
        currentPage = 1
        hasMorePages = false
        isLoading = true
        isLoadingMore = false
        lastErrorMessage = null

        val b = _binding ?: return
        if (!b.videosSwipeRefresh.isRefreshing && loadedVideos.isEmpty()) {
            b.videosLoadingIndicator.visibility = View.VISIBLE
        }
        b.videosEmptyState.visibility = View.GONE
        b.videosLoadMoreBar.visibility = View.GONE

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = repository.getCatalogVideos(
                searchQuery = searchQuery,
                sortOrder = sortOrder,
                page = 1,
                forceRefreshCategories = forceRefreshCategories
            )
            isLoading = false
            val currentBinding = _binding ?: return@launch
            currentBinding.videosSwipeRefresh.isRefreshing = false
            currentBinding.videosLoadingIndicator.visibility = View.GONE

            when (result) {
                is VideoResult.Success -> {
                    loadedVideos.clear()
                    loadedVideos.addAll(result.data.videos)
                    hasMorePages = result.data.hasMore
                    videoAdapter.submitList(loadedVideos.toList())
                    renderEmptyOrErrorState(errorMsg = null)
                }
                is VideoResult.Error -> {
                    lastErrorMessage = result.message
                    if (loadedVideos.isEmpty()) {
                        renderEmptyOrErrorState(errorMsg = result.message)
                    }
                }
            }
        }
    }

    private fun loadNextPage() {
        isLoadingMore = true
        val nextPage = currentPage + 1
        _binding?.videosLoadMoreBar?.visibility = View.VISIBLE

        viewLifecycleOwner.lifecycleScope.launch {
            val result = repository.getCatalogVideos(
                searchQuery = searchQuery,
                sortOrder = sortOrder,
                page = nextPage
            )
            isLoadingMore = false
            val currentBinding = _binding ?: return@launch
            currentBinding.videosLoadMoreBar.visibility = View.GONE

            when (result) {
                is VideoResult.Success -> {
                    val existingIds = loadedVideos.map { it.id }.toHashSet()
                    val newItems = result.data.videos.filter { it.id !in existingIds }
                    if (newItems.isEmpty()) {
                        hasMorePages = false
                    } else {
                        currentPage = nextPage
                        loadedVideos.addAll(newItems)
                        hasMorePages = result.data.hasMore
                        videoAdapter.submitList(loadedVideos.toList())
                    }
                }
                is VideoResult.Error -> {
                    hasMorePages = false
                }
            }
        }
    }

    private fun renderEmptyOrErrorState(errorMsg: String?) {
        val b = _binding ?: return
        if (loadedVideos.isNotEmpty()) {
            b.videosEmptyState.visibility = View.GONE
            b.videosRecyclerView.visibility = View.VISIBLE
            return
        }
        b.videosRecyclerView.visibility = View.GONE
        b.videosEmptyState.visibility = View.VISIBLE
        if (!errorMsg.isNullOrBlank()) {
            b.videosEmptyTitle.setText(R.string.videos_error_title)
            b.videosEmptySubtitle.text = "${getString(R.string.videos_error_message)}\n($errorMsg)"
        } else {
            b.videosEmptyTitle.setText(R.string.videos_empty_title)
            b.videosEmptySubtitle.setText(R.string.videos_empty_subtitle)
        }
    }
}
