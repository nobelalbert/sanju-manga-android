package com.sanju.manga.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.sanju.manga.R
import com.sanju.manga.data.MangaRepository
import com.sanju.manga.databinding.FragmentExploreBinding
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.model.SeriesFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ExploreFragment : Fragment() {

    private var _binding: FragmentExploreBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: SeriesGridAdapter

    private var selectedFormat: SeriesFormat? = null
    private var trendingOnly: Boolean = false
    private var currentQuery: String = ""
    private var currentOffset: Int = 0
    private var isLoadingMore: Boolean = false
    private var loadedCount: Int = 0

    private var loadJob: Job? = null
    private var searchDebounceJob: Job? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentExploreBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        adapter = SeriesGridAdapter(onSeriesClick = { series -> openSeriesDetail(series) })
        binding.seriesRecyclerView.layoutManager = GridLayoutManager(requireContext(), 3)
        binding.seriesRecyclerView.adapter = adapter

        binding.swipeRefresh.setColorSchemeColors(
            ContextCompat.getColor(requireContext(), R.color.accent_primary),
            ContextCompat.getColor(requireContext(), R.color.accent_secondary)
        )
        binding.swipeRefresh.setProgressBackgroundColorSchemeColor(
            ContextCompat.getColor(requireContext(), R.color.bg_card)
        )
        binding.swipeRefresh.setOnRefreshListener {
            loadCatalog(reset = true)
        }

        setupSearch()
        setupChips()

        binding.retryButton.setOnClickListener { loadCatalog(reset = true) }
        binding.loadMoreButton.setOnClickListener {
            if (!isLoadingMore && currentQuery.isEmpty()) {
                loadCatalog(reset = false)
            }
        }

        loadCatalog(reset = true)
    }

    private fun setupSearch() {
        binding.searchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val raw = s?.toString().orEmpty()
                binding.clearSearchButton.visibility = if (raw.isNotEmpty()) View.VISIBLE else View.GONE
                val sanitized = UrlPolicy.sanitizeSearchQuery(raw)
                if (sanitized == currentQuery) return
                currentQuery = sanitized

                searchDebounceJob?.cancel()
                searchDebounceJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(420L)
                    loadCatalog(reset = true)
                }
            }
        })

        binding.searchEditText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchDebounceJob?.cancel()
                currentQuery = UrlPolicy.sanitizeSearchQuery(binding.searchEditText.text?.toString().orEmpty())
                hideKeyboard()
                loadCatalog(reset = true)
                true
            } else {
                false
            }
        }

        binding.clearSearchButton.setOnClickListener {
            searchDebounceJob?.cancel()
            binding.searchEditText.setText("")
            currentQuery = ""
            hideKeyboard()
            loadCatalog(reset = true)
        }
    }

    private fun setupChips() {
        binding.filterChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.chipAll
            when (checkedId) {
                R.id.chipAll -> {
                    selectedFormat = null
                    trendingOnly = false
                }
                R.id.chipManhwa -> {
                    selectedFormat = SeriesFormat.MANHWA
                    trendingOnly = false
                }
                R.id.chipManga -> {
                    selectedFormat = SeriesFormat.MANGA
                    trendingOnly = false
                }
                R.id.chipManhua -> {
                    selectedFormat = SeriesFormat.MANHUA
                    trendingOnly = false
                }
                R.id.chipTrending -> {
                    selectedFormat = null
                    trendingOnly = true
                }
            }
            loadCatalog(reset = true)
        }
    }

    fun applyExternalSearch(query: String) {
        if (_binding == null) return
        val clean = UrlPolicy.sanitizeSearchQuery(query)
        searchDebounceJob?.cancel()
        currentQuery = clean
        binding.searchEditText.setText(clean)
        binding.searchEditText.setSelection(clean.length)
        loadCatalog(reset = true)
    }

    private fun loadCatalog(reset: Boolean) {
        if (reset) {
            loadJob?.cancel()
            currentOffset = 0
            loadedCount = 0
            isLoadingMore = false
        } else {
            isLoadingMore = true
            binding.loadMoreButton.isEnabled = false
            binding.loadMoreButton.text = getString(R.string.loading)
        }

        binding.inlineProgress.visibility = View.VISIBLE
        binding.emptyStateLayout.visibility = View.GONE
        binding.statusText.text = if (currentQuery.isNotEmpty()) {
            getString(R.string.explore_status_searching, currentQuery)
        } else {
            getString(R.string.explore_status_default)
        }

        val querySnapshot = currentQuery
        val formatSnapshot = selectedFormat
        val trendingSnapshot = trendingOnly
        val offsetSnapshot = currentOffset

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val results: List<MangaSeries> = try {
                if (querySnapshot.isNotEmpty()) {
                    MangaRepository.shared.searchUnified(
                        query = querySnapshot,
                        formatFilter = formatSnapshot,
                        limit = PAGE_LIMIT
                    )
                } else {
                    MangaRepository.shared.discover(
                        formatFilter = formatSnapshot,
                        trendingOnly = trendingSnapshot,
                        offset = offsetSnapshot,
                        limit = PAGE_LIMIT
                    )
                }
            } catch (_: Exception) {
                emptyList()
            }

            if (_binding == null) return@launch

            binding.swipeRefresh.isRefreshing = false
            binding.inlineProgress.visibility = View.GONE
            isLoadingMore = false
            binding.loadMoreButton.isEnabled = true
            binding.loadMoreButton.text = getString(R.string.action_load_more)

            if (reset) {
                adapter.submitSeries(results)
                loadedCount = results.size
                currentOffset = results.size
            } else {
                adapter.appendSeries(results)
                loadedCount += results.size
                currentOffset += results.size
            }

            val isEmpty = loadedCount == 0
            binding.emptyStateLayout.visibility = if (isEmpty) View.VISIBLE else View.GONE
            binding.loadMoreButton.visibility =
                if (!isEmpty && querySnapshot.isEmpty() && results.size >= PAGE_LIMIT / 2) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

            binding.statusText.text = if (isEmpty) {
                getString(R.string.explore_empty_title)
            } else {
                val filterLabel = when {
                    querySnapshot.isNotEmpty() -> "\"$querySnapshot\""
                    trendingSnapshot -> getString(R.string.chip_trending)
                    formatSnapshot != null -> formatSnapshot.label
                    else -> getString(R.string.chip_all)
                }
                "${getString(R.string.explore_status_results, loadedCount)} • $filterLabel"
            }
        }
    }

    private fun openSeriesDetail(series: MangaSeries) {
        NavigationCache.putSeries(series)
        val intent = Intent(requireContext(), SeriesDetailActivity::class.java).apply {
            putExtra(SeriesDetailActivity.EXTRA_SERIES_ID, series.id)
        }
        startActivity(intent)
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(binding.searchEditText.windowToken, 0)
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        searchDebounceJob?.cancel()
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val PAGE_LIMIT = 24
    }
}
