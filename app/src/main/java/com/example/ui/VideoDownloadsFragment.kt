package com.example.ui

import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.R
import com.example.ad.AdvertisementManager
import com.example.adapter.VideoDownloadAdapter
import com.example.databinding.FragmentVideoDownloadsBinding
import com.example.download.VideoDownloadManager
import com.example.download.VideoDownloadRecord
import com.example.download.VideoDownloadStatus
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

class VideoDownloadsFragment : Fragment() {

    private var _binding: FragmentVideoDownloadsBinding? = null
    private val binding get() = _binding!!

    private lateinit var downloadManager: VideoDownloadManager
    private lateinit var adapter: VideoDownloadAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentVideoDownloadsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        downloadManager = VideoDownloadManager.getInstance(requireContext())

        setupRecyclerView()
        setupControls()
        observeVideoDownloads()
    }

    override fun onResume() {
        super.onResume()
        downloadManager.refreshDownloads()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun setupRecyclerView() {
        adapter = VideoDownloadAdapter(
            onCancel = { record ->
                downloadManager.cancelDownload(record.id)
            },
            onRetry = { record ->
                val hostActivity = activity ?: return@VideoDownloadAdapter
                AdvertisementManager.getInstance(hostActivity).runWithDownloadAd(hostActivity) {
                    if (!isAdded || _binding == null) return@runWithDownloadAd
                    viewLifecycleOwner.lifecycleScope.launch {
                        val res = downloadManager.retryDownload(record.id)
                        if (res is VideoDownloadManager.EnqueueResult.Unavailable && _binding != null) {
                            Snackbar.make(binding.videoDownloadsRoot, res.reason, Snackbar.LENGTH_LONG).show()
                        }
                    }
                }
            },
            onOpen = { record ->
                val opened = downloadManager.openCompletedVideo(requireContext(), record)
                if (!opened && _binding != null) {
                    Snackbar.make(
                        binding.videoDownloadsRoot,
                        R.string.video_open_error,
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            },
            onDelete = { record ->
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.delete_download_title)
                    .setMessage(getString(R.string.delete_download_message, record.title))
                    .setPositiveButton(R.string.action_delete) { _, _ ->
                        downloadManager.deleteDownload(record.id, deleteLocalFile = true)
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
        )
        binding.videoDownloadsRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.videoDownloadsRecyclerView.adapter = adapter
        binding.videoDownloadsRecyclerView.itemAnimator = null
    }

    private fun setupControls() {
        binding.videoDownloadsSwipeRefresh.setColorSchemeResources(R.color.cosmo_primary)
        binding.videoDownloadsSwipeRefresh.setOnRefreshListener {
            downloadManager.refreshDownloads()
            binding.videoDownloadsSwipeRefresh.isRefreshing = false
        }

        binding.videoClearCompletedButton.setOnClickListener {
            downloadManager.clearCompleted()
        }
    }

    private fun observeVideoDownloads() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                downloadManager.downloads.collect { list ->
                    updateSummary(list)
                    adapter.submitList(list)
                    binding.videoDownloadsEmptyState.visibility =
                        if (list.isEmpty()) View.VISIBLE else View.GONE
                    binding.videoDownloadsRecyclerView.visibility =
                        if (list.isEmpty()) View.GONE else View.VISIBLE
                }
            }
        }
    }

    private fun updateSummary(list: List<VideoDownloadRecord>) {
        val activeCount = list.count {
            it.status == VideoDownloadStatus.PENDING ||
                it.status == VideoDownloadStatus.RUNNING ||
                it.status == VideoDownloadStatus.PAUSED
        }
        val completedCount = list.count {
            it.status == VideoDownloadStatus.SUCCESSFUL && it.isFileAvailableOffline
        }
        val totalStorage = Formatter.formatShortFileSize(
            requireContext(),
            downloadManager.getTotalVideoStorageBytes()
        )
        binding.videoDownloadsSummaryText.text = getString(
            R.string.video_downloads_summary_format,
            activeCount,
            completedCount,
            totalStorage
        )
    }
}
