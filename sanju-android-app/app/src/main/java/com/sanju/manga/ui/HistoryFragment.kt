package com.sanju.manga.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanju.manga.R
import com.sanju.manga.data.LibraryStore
import com.sanju.manga.databinding.FragmentHistoryBinding
import com.sanju.manga.model.CuratedChapter
import com.sanju.manga.model.HistoryEntry

class HistoryFragment : Fragment() {

    private var _binding: FragmentHistoryBinding? = null
    private val binding get() = _binding!!

    private lateinit var libraryStore: LibraryStore
    private lateinit var adapter: HistoryAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        libraryStore = LibraryStore(requireContext())

        adapter = HistoryAdapter(
            onItemClick = { entry -> openSeriesDetail(entry) },
            onResumeClick = { entry -> resumeReading(entry) }
        )

        binding.historyRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.historyRecyclerView.adapter = adapter

        binding.clearHistoryButton.setOnClickListener {
            confirmClearHistory()
        }

        refreshHistory()
    }

    override fun onResume() {
        super.onResume()
        refreshHistory()
    }

    fun refreshHistory() {
        if (_binding == null || !::libraryStore.isInitialized) return
        val history = libraryStore.getHistory()
        adapter.submitList(history)
        binding.emptyHistoryLayout.visibility = if (history.isEmpty()) View.VISIBLE else View.GONE
        binding.clearHistoryButton.visibility = if (history.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openSeriesDetail(entry: HistoryEntry) {
        NavigationCache.putSeries(entry.series)
        val intent = Intent(requireContext(), SeriesDetailActivity::class.java).apply {
            putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, entry.series.id)
        }
        startActivity(intent)
    }

    private fun resumeReading(entry: HistoryEntry) {
        NavigationCache.putSeries(entry.series)
        // Ensure at least the resumed chapter is present in NavigationCache so ReaderActivity opens immediately
        val cachedChapters = NavigationCache.getChapters(entry.series.id)
        if (cachedChapters.none { it.id == entry.chapterId }) {
            val fallbackChapter = CuratedChapter(
                id = entry.chapterId,
                chapterNumber = null,
                displayNumber = entry.chapterLabel.removePrefix("Ch.").trim().ifEmpty { entry.chapterLabel },
                volume = null,
                title = entry.chapterTitle,
                groupName = entry.series.primarySource,
                pageCount = entry.totalPages,
                externalUrl = null,
                publishedAt = "",
                sourceName = entry.series.primarySource,
                qualityScore = 0
            )
            NavigationCache.putChapters(entry.series.id, listOf(fallbackChapter))
        }

        val intent = Intent(requireContext(), ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_SERIES_ID, entry.series.id)
            putExtra(ReaderActivity.EXTRA_CHAPTER_ID, entry.chapterId)
            putExtra(ReaderActivity.EXTRA_START_PAGE, entry.pageIndex)
        }
        startActivity(intent)
    }

    private fun confirmClearHistory() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.history_clear_title)
            .setMessage(R.string.history_clear_message)
            .setPositiveButton(R.string.action_confirm_clear) { _, _ ->
                libraryStore.clearHistory()
                refreshHistory()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
