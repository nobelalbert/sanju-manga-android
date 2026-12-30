package com.sanju.manga.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanju.manga.R
import com.sanju.manga.data.ImageLoader
import com.sanju.manga.data.LibraryStore
import com.sanju.manga.data.MangaRepository
import com.sanju.manga.data.SourceCatalog
import com.sanju.manga.databinding.ActivitySeriesDetailBinding
import com.sanju.manga.engine.ChapterFlowEngine
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.ChapterFlowResult
import com.sanju.manga.model.CuratedChapter
import com.sanju.manga.model.LibraryCategory
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.model.RawChapter
import kotlinx.coroutines.launch
import java.util.Locale

class SeriesDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySeriesDetailBinding
    private lateinit var libraryStore: LibraryStore
    private lateinit var chapterAdapter: ChapterAdapter

    private lateinit var currentSeries: MangaSeries
    private var rawChapters: List<RawChapter> = emptyList()
    private var currentFlow: ChapterFlowResult? = null
    private var ascendingChapters: List<CuratedChapter> = emptyList()

    private var preferredGroup: String? = null
    private var sortAscending: Boolean = false // Default: newest chapters at top like Kotatsu
    private var synopsisExpanded: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeriesDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        EdgeToEdgeHelper.applyTopSystemBarInset(binding.detailTopBar)
        EdgeToEdgeHelper.applyBottomSystemBarInset(binding.detailScrollView)

        libraryStore = LibraryStore(this)

        val seriesId = intent.getStringExtra(EXTRA_SERIES_ID)
        val resolved = NavigationCache.getSeries(seriesId)
            ?: seriesId?.let { libraryStore.getLibraryEntry(it)?.series }
            ?: seriesId?.let { id -> libraryStore.getHistory().firstOrNull { it.series.id == id }?.series }

        if (resolved == null) {
            finish()
            return
        }
        currentSeries = resolved
        NavigationCache.putSeries(currentSeries)

        setupRecycler()
        setupListeners()
        renderSeriesHeader(currentSeries)
        updateLibraryButton()
        loadDetailsAndChapters()
    }

    override fun onResume() {
        super.onResume()
        if (::currentSeries.isInitialized) {
            updateLibraryButton()
            chapterAdapter.updateReadIds(libraryStore.getReadChapterIds(currentSeries.id))
            updatePrimaryReadButton()
        }
    }

    private fun setupRecycler() {
        chapterAdapter = ChapterAdapter { chapter -> openChapter(chapter) }
        binding.chaptersRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.chaptersRecyclerView.adapter = chapterAdapter
    }

    private fun setupListeners() {
        binding.backButton.setOnClickListener { finish() }
        binding.refreshButton.setOnClickListener { loadDetailsAndChapters() }

        binding.synopsisToggleText.setOnClickListener {
            synopsisExpanded = !synopsisExpanded
            binding.synopsisText.maxLines = if (synopsisExpanded) Int.MAX_VALUE else 3
            binding.synopsisToggleText.setText(
                if (synopsisExpanded) R.string.synopsis_show_less else R.string.synopsis_show_more
            )
        }

        binding.libraryToggleButton.setOnClickListener {
            onLibraryButtonClicked()
        }

        binding.officialSourcesButton.setOnClickListener {
            showOfficialPortalsDialog()
        }

        binding.gapOpenOfficialButton.setOnClickListener {
            showOfficialPortalsDialog()
        }

        binding.groupFilterButton.setOnClickListener {
            showGroupPickerDialog()
        }

        binding.sortOrderButton.setOnClickListener {
            sortAscending = !sortAscending
            binding.sortOrderButton.setText(
                if (sortAscending) R.string.sort_ascending else R.string.sort_descending
            )
            applyChapterFlow()
        }

        binding.primaryReadButton.setOnClickListener {
            startOrContinueReading()
        }
    }

    private fun renderSeriesHeader(series: MangaSeries) {
        binding.toolbarTitle.text = series.title
        binding.detailTitleText.text = series.title
        binding.detailAuthorText.text = series.author.ifBlank { series.primarySource }
        binding.detailFormatPill.text = series.format.label
        binding.detailFormatPill.backgroundTintList = ColorStateList.valueOf(series.format.badgeColorHex)
        binding.detailStatusPill.text = series.status.ifBlank { "Ongoing" }

        val rating = series.rating
        if (rating != null && rating > 0.0) {
            binding.detailRatingPill.visibility = View.VISIBLE
            binding.detailRatingPill.text = String.format(Locale.US, "★ %.1f", rating)
        } else {
            binding.detailRatingPill.visibility = View.GONE
        }

        val yearSuffix = series.year?.let { " • $it" }.orEmpty()
        binding.detailSourceText.text = "Source: ${series.primarySource}$yearSuffix"

        if (series.tags.isNotEmpty()) {
            binding.detailTagsText.visibility = View.VISIBLE
            binding.detailTagsText.text = series.tags.take(6).joinToString(" • ")
        } else {
            binding.detailTagsText.visibility = View.GONE
        }

        val desc = series.description.trim()
        if (desc.isNotEmpty()) {
            binding.synopsisText.text = desc
            binding.synopsisToggleText.visibility = if (desc.length > 140) View.VISIBLE else View.GONE
        } else {
            binding.synopsisText.setText(R.string.synopsis_empty)
            binding.synopsisToggleText.visibility = View.GONE
        }

        ImageLoader.load(
            context = this,
            url = series.coverUrl,
            target = binding.detailCoverImage,
            placeholderRes = R.drawable.ic_placeholder_cover,
            maxWidthPx = 540
        )
    }

    private fun loadDetailsAndChapters() {
        binding.chaptersLoadingLayout.visibility = View.VISIBLE
        binding.chaptersEmptyText.visibility = View.GONE

        lifecycleScope.launch {
            val enriched = try {
                MangaRepository.shared.loadSeriesDetails(currentSeries)
            } catch (_: Exception) {
                currentSeries
            }
            currentSeries = enriched
            NavigationCache.putSeries(currentSeries)
            if (libraryStore.isInLibrary(currentSeries.id)) {
                val existingCategory = libraryStore.getLibraryEntry(currentSeries.id)?.category
                    ?: LibraryCategory.READING
                libraryStore.saveToLibrary(currentSeries, existingCategory)
            }
            renderSeriesHeader(currentSeries)

            rawChapters = try {
                MangaRepository.shared.fetchRawChapters(currentSeries, "en")
            } catch (_: Exception) {
                emptyList()
            }

            binding.chaptersLoadingLayout.visibility = View.GONE
            applyChapterFlow()
        }
    }

    private fun applyChapterFlow() {
        val displayFlow = ChapterFlowEngine.curateChapters(
            rawChapters = rawChapters,
            preferredGroup = preferredGroup,
            includeExternalOfficial = true,
            ascending = sortAscending
        )
        currentFlow = displayFlow

        // Keep chronological ascending chapter sequence cached for seamless Reader Prev/Next
        ascendingChapters = ChapterFlowEngine.curateChapters(
            rawChapters = rawChapters,
            preferredGroup = preferredGroup,
            includeExternalOfficial = true,
            ascending = true
        ).chapters
        NavigationCache.putChapters(currentSeries.id, ascendingChapters)

        val readIds = libraryStore.getReadChapterIds(currentSeries.id)
        chapterAdapter.submitChapters(displayFlow.chapters, readIds)

        binding.chaptersEmptyText.visibility =
            if (displayFlow.chapters.isEmpty()) View.VISIBLE else View.GONE

        // Update Smart Chapter Flow summary card
        binding.flowCompletenessBadge.text = getString(
            R.string.chapter_flow_summary,
            displayFlow.flowCompletenessPercent,
            displayFlow.chapters.size
        )

        if (displayFlow.duplicateChaptersRemoved > 0) {
            binding.flowDupesRemovedText.visibility = View.VISIBLE
            binding.flowDupesRemovedText.text = getString(
                R.string.chapter_flow_dupes_removed,
                displayFlow.duplicateChaptersRemoved
            )
        } else {
            binding.flowDupesRemovedText.visibility = View.GONE
        }

        if (displayFlow.gaps.isNotEmpty()) {
            binding.gapWarningBanner.visibility = View.VISIBLE
            val gapSummary = displayFlow.gaps.take(4).joinToString(", ") { it.describe() }
            val extraSuffix = if (displayFlow.gaps.size > 4) " (+${displayFlow.gaps.size - 4} more)" else ""
            binding.gapWarningText.text = getString(
                R.string.chapter_flow_gaps_warning,
                "$gapSummary$extraSuffix"
            )
        } else {
            binding.gapWarningBanner.visibility = View.GONE
        }

        binding.groupFilterButton.text = if (preferredGroup == null) {
            getString(R.string.group_best_flow)
        } else {
            getString(R.string.group_filter_label, preferredGroup)
        }

        updatePrimaryReadButton()
    }

    private fun updateLibraryButton() {
        val entry = libraryStore.getLibraryEntry(currentSeries.id)
        if (entry != null) {
            binding.libraryToggleButton.text = "${getString(R.string.action_in_library)} (${entry.category.label})"
            binding.libraryToggleButton.setIconResource(R.drawable.ic_bookmark_filled)
            binding.libraryToggleButton.iconTint =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_primary))
        } else {
            binding.libraryToggleButton.setText(R.string.action_add_library)
            binding.libraryToggleButton.setIconResource(R.drawable.ic_bookmark_outline)
            binding.libraryToggleButton.iconTint =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun onLibraryButtonClicked() {
        val existing = libraryStore.getLibraryEntry(currentSeries.id)
        if (existing == null) {
            libraryStore.saveToLibrary(currentSeries, LibraryCategory.READING)
            updateLibraryButton()
            Toast.makeText(this, "Added to Library", Toast.LENGTH_SHORT).show()
            return
        }

        val categories = LibraryCategory.entries
        val labels = categories.map { it.label }.toTypedArray()
        val checkedIndex = categories.indexOf(existing.category).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.library_category_dialog_title)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, index ->
                libraryStore.updateCategory(currentSeries.id, categories[index])
                updateLibraryButton()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.action_remove_library) { _, _ ->
                libraryStore.removeFromLibrary(currentSeries.id)
                updateLibraryButton()
            }
            .setNeutralButton(R.string.action_cancel, null)
            .show()
    }

    private fun showGroupPickerDialog() {
        val groups = currentFlow?.availableGroups.orEmpty()
        if (groups.isEmpty()) {
            Toast.makeText(this, "No scanlation groups available yet", Toast.LENGTH_SHORT).show()
            return
        }
        val options = mutableListOf(getString(R.string.group_best_flow))
        options.addAll(groups)
        val currentIdx = if (preferredGroup == null) {
            0
        } else {
            (groups.indexOf(preferredGroup) + 1).coerceAtLeast(0)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Preferred Scanlation Group")
            .setSingleChoiceItems(options.toTypedArray(), currentIdx) { dialog, which ->
                preferredGroup = if (which == 0) null else groups[which - 1]
                applyChapterFlow()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showOfficialPortalsDialog() {
        val entries = mutableListOf<Triple<String, String, String>>()
        val seenUrls = mutableSetOf<String>()

        for (link in currentSeries.officialLinks) {
            if (UrlPolicy.isSafeHttpsUrl(link.url) && seenUrls.add(link.url.lowercase(Locale.US))) {
                entries.add(Triple("Direct • ${link.sourceName}", link.url, ""))
            }
        }

        for (portal in SourceCatalog.officialPortalsForFormat(currentSeries.format)) {
            val searchUrl = SourceCatalog.buildSearchUrl(portal, currentSeries.title)
            if (UrlPolicy.isSafeHttpsUrl(searchUrl) && seenUrls.add(searchUrl.lowercase(Locale.US))) {
                entries.add(Triple("Search on ${portal.name}", searchUrl, portal.searchUrlTemplate))
            }
        }

        if (entries.isEmpty()) {
            Toast.makeText(this, "No official portals available", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = entries.map { it.first }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.official_portal_chooser_title)
            .setItems(labels) { _, idx ->
                val (label, url, template) = entries[idx]
                openPortal(label, url, template)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun updatePrimaryReadButton() {
        val history = libraryStore.getHistory().firstOrNull { it.series.id == currentSeries.id }
        val libEntry = libraryStore.getLibraryEntry(currentSeries.id)

        val lastLabel = history?.chapterLabel ?: libEntry?.lastReadChapterLabel
        if (!lastLabel.isNullOrBlank()) {
            binding.primaryReadButton.text = getString(R.string.action_continue_reading, lastLabel)
        } else {
            val firstChapter = ascendingChapters.firstOrNull()
            if (firstChapter != null) {
                val label = if (firstChapter.displayNumber.equals("Oneshot", ignoreCase = true)) {
                    "Oneshot"
                } else {
                    "Ch. ${firstChapter.displayNumber}"
                }
                binding.primaryReadButton.text = "${getString(R.string.action_read_first)} ($label)"
            } else {
                binding.primaryReadButton.setText(R.string.action_read_first)
            }
        }
    }

    private fun startOrContinueReading() {
        val history = libraryStore.getHistory().firstOrNull { it.series.id == currentSeries.id }
        if (history != null) {
            val matched = ascendingChapters.firstOrNull { it.id == history.chapterId }
            if (matched != null) {
                openChapter(matched, startPage = history.pageIndex)
                return
            }
        }

        val firstReadable = ascendingChapters.firstOrNull { !it.isOfficialExternal }
            ?: ascendingChapters.firstOrNull()

        if (firstReadable != null) {
            openChapter(firstReadable, startPage = 0)
        } else {
            showOfficialPortalsDialog()
        }
    }

    private fun openChapter(chapter: CuratedChapter, startPage: Int = 0) {
        val externalUrl = chapter.externalUrl
        if ((chapter.isOfficialExternal || chapter.pageCount == 0) && !externalUrl.isNullOrBlank()) {
            if (UrlPolicy.isSafeHttpsUrl(externalUrl)) {
                libraryStore.markChapterRead(currentSeries.id, chapter.id)
                chapterAdapter.updateReadIds(libraryStore.getReadChapterIds(currentSeries.id))
                openPortal(
                    title = "${currentSeries.title} • Ch. ${chapter.displayNumber}",
                    url = externalUrl,
                    searchTemplate = ""
                )
                return
            }
        }

        NavigationCache.putSeries(currentSeries)
        NavigationCache.putChapters(currentSeries.id, ascendingChapters)

        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_SERIES_ID, currentSeries.id)
            putExtra(ReaderActivity.EXTRA_CHAPTER_ID, chapter.id)
            putExtra(ReaderActivity.EXTRA_START_PAGE, startPage)
        }
        startActivity(intent)
    }

    private fun openPortal(title: String, url: String, searchTemplate: String) {
        val intent = Intent(this, PortalWebViewActivity::class.java).apply {
            putExtra(PortalWebViewActivity.EXTRA_URL, url)
            putExtra(PortalWebViewActivity.EXTRA_TITLE, title)
            putExtra(PortalWebViewActivity.EXTRA_SEARCH_TEMPLATE, searchTemplate)
        }
        startActivity(intent)
    }

    companion object {
        const val EXTRA_SERIES_ID = "extra_series_id"
    }
}
