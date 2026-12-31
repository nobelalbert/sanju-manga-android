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
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.sanju.manga.providers.AggregatedChapterDiscovery
import com.sanju.manga.providers.DiscoveryOrchestrator
import com.sanju.manga.providers.FallbackAlternative
import com.sanju.manga.providers.ProviderStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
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
    private var discovery: AggregatedChapterDiscovery? = null
    private var merged = emptyList<CuratedChapter>()
    private var counts = emptyMap<String, Int>()
    private var activeId: String? = null
    private var detailsJob: Job? = null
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
        DiscoveryOrchestrator.shared.ensureDefaultProvidersRegistered(libraryStore.getOpdsCatalogUrl())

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
            if (discovery != null) selectSource(libraryStore.getPreferredProviderId(currentSeries.id))
            else updatePrimaryReadButton()
        }
    }

    private fun setupRecycler() {
        chapterAdapter = ChapterAdapter { chapter -> openChapter(chapter) }
        binding.chaptersRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.chaptersRecyclerView.adapter = chapterAdapter
    }

    private fun setupListeners() {
        binding.backButton.setOnClickListener { finish() }
        binding.refreshButton.setOnClickListener { loadDetailsAndChapters(true) }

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
        binding.detailAltTitlesText.text = series.altTitles.filter { it.isNotBlank() && it != series.title }
            .distinct().take(2).joinToString(" • ")
        binding.detailAltTitlesText.isVisible = binding.detailAltTitlesText.text.isNotEmpty()
        binding.detailAuthorText.text = listOfNotNull(
            series.author.takeIf { it.isNotBlank() },
            series.artist.takeIf { it.isNotBlank() && !it.equals(series.author, true) }?.let { "Art: $it" }
        ).joinToString(" • ").ifBlank { series.primarySource }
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

    private fun loadDetailsAndChapters(force: Boolean = false) {
        detailsJob?.cancel()
        binding.primaryReadButton.isEnabled = false
        binding.chaptersLoadingLayout.visibility = View.VISIBLE
        binding.chaptersEmptyText.visibility = View.GONE

        detailsJob = lifecycleScope.launch {
            val enriched = try {
                DiscoveryOrchestrator.shared.enrichSeriesDetails(currentSeries, force)
            } catch (_: Exception) {
                currentSeries
            }
            if (!isActive) return@launch
            currentSeries = enriched.copy(id = currentSeries.id)
            NavigationCache.putSeries(currentSeries)
            if (libraryStore.isInLibrary(currentSeries.id)) {
                val existingCategory = libraryStore.getLibraryEntry(currentSeries.id)?.category
                    ?: LibraryCategory.READING
                libraryStore.saveToLibrary(currentSeries, existingCategory)
            }
            renderSeriesHeader(currentSeries)

            val preferred = libraryStore.getPreferredProviderId(currentSeries.id)
            val result = try {
                DiscoveryOrchestrator.shared.discoverChaptersAcrossProviders(currentSeries, "en", preferred, force)
            } catch (error: Exception) {
                if (!isActive) return@launch
                binding.primaryReadButton.isEnabled = true
                binding.chaptersLoadingLayout.isVisible = false
                binding.chaptersEmptyText.isVisible = true
                binding.chaptersEmptyText.text = error.message ?: "Chapter discovery failed. Refresh to retry."
                return@launch
            }
            if (!isActive) return@launch
            binding.primaryReadButton.isEnabled = true
            discovery = result
            merged = ChapterFlowEngine.curateChapters(result.mergedChapters).chapters
            counts = result.providerListings.associate {
                it.providerId to ChapterFlowEngine.curateChapters(it.chapters).chapters.size
            }
            NavigationCache.putProviderListings(currentSeries.id, result.providerListings)
            binding.chaptersLoadingLayout.isVisible = false
            binding.chaptersEmptyText.setText(R.string.chapters_empty)
            selectSource(libraryStore.getPreferredProviderId(currentSeries.id))
        }
    }

    private fun selectSource(id: String?, persist: Boolean = false) {
        val result = discovery ?: return
        val selected = result.providerListings.firstOrNull { it.providerId == id }
        activeId = selected?.providerId
        if (persist) libraryStore.setPreferredProviderId(currentSeries.id, activeId)
        NavigationCache.putActiveProviderId(currentSeries.id, activeId)
        rawChapters = selected?.chapters ?: result.mergedChapters
        val group = binding.sourcesChipGroup
        group.removeAllViews()
        fun addChoice(key: String?, label: String) {
            val chip = Chip(this@SeriesDetailActivity).apply {
                this.id = View.generateViewId()
                text = label
                isCheckable = true
                setOnClickListener { selectSource(key, true) }
            }
            group.addView(chip)
            if (key == activeId) {
                group.check(chip.id)
                if (persist) chip.post { chip.requestRectangleOnScreen(android.graphics.Rect(0, 0, chip.width, chip.height)) }
            }
        }
        val total = merged.size
        addChoice(null, "All Sources (Merged) · $total")
        result.providerListings.forEach { listing ->
            val count = counts[listing.providerId] ?: 0
            val badge = when {
                count > 0 -> "$count ch"
                listing.status == ProviderStatus.NO_PUBLIC_API -> listing.accessRequirement.shortLabel()
                !listing.status.isHealthy -> listing.status.label
                !listing.accessRequirement.isFreeToRead -> listing.accessRequirement.shortLabel()
                else -> "0 ch"
            }
            addChoice(listing.providerId, "${listing.providerName} ($badge)")
        }
        applyChapterFlow()
    }

    private fun renderFallback(flow: ChapterFlowResult) {
        val result = discovery ?: return
        val source = result.providerListings.find { it.providerId == activeId }
        val reasons = buildList {
            if (result.fallbackTriggered) {
                add("Discovery: " + (result.fallbackReason ?: "The preferred source has limited coverage."))
            }
            if (source != null && !source.status.isHealthy) add(source.statusMessage)
            if (flow.chapters.isEmpty()) add("No English chapters listed.")
            val numbers = flow.chapters.mapNotNull { it.chapterNumber }
            if (flow.gaps.isNotEmpty() || (numbers.firstOrNull() ?: 0.0) > 1.0 ||
                (numbers.isNotEmpty() && numbers.last() < (currentSeries.totalChaptersHint ?: 0))) {
                add("Some chapters are missing from this list.")
            }
            if (source?.status == ProviderStatus.DEGRADED) add(source.statusMessage)
            if (source != null && !source.accessRequirement.isFreeToRead) add(source.accessRequirement.label)
            flow.chapters.map { it.accessRequirement }.distinct().filterNot { it.isFreeToRead }
                .forEach { add(it.label) }
        }.distinct()
        val banner = binding.fallbackBanner
        banner.removeAllViews()
        banner.isVisible = reasons.isNotEmpty()
        if (reasons.isEmpty()) return
        banner.addView(TextView(this).apply {
            text = reasons.joinToString(" • ")
            setTextColor(getColor(R.color.status_warning))
        })
        val choices = result.alternatives + result.providerListings.map {
            FallbackAlternative(it.providerId, it.providerName, it.language, it.accessRequirement,
                counts[it.providerId] ?: 0, it.directUrl,
                it.chapters.any { ch -> ch.externalUrl.isNullOrBlank() }, reason = it.statusMessage)
        }
        choices.distinctBy { it.providerId to it.providerName }.forEach { alt ->
            val canSwitch = alt.providerId != activeId && result.providerListings.any {
                it.providerId == alt.providerId && it.chapters.isNotEmpty()
            }
            val url = alt.directUrl?.takeIf { UrlPolicy.isSafeHttpsUrl(it) }
            if (!canSwitch && url == null) return@forEach
            val portal = url != null && (!alt.canReadNatively || !canSwitch)
            banner.addView(MaterialButton(this).apply {
                val action = if (portal && alt.chapterCount == 0) "Check " else ""
                text = "$action${alt.providerName} · ${alt.language.uppercase()} · ${alt.chapterCount} ch\n" +
                    alt.accessRequirement.label + if (portal) " ↗" else " →"
                isAllCaps = false
                setOnClickListener {
                    if (portal && url != null) openPortal(alt.providerName, url, "")
                    else selectSource(alt.providerId, true)
                }
            })
        }
    }

    private fun applyChapterFlow() {
        val flow = ChapterFlowEngine.curateChapters(
            rawChapters = rawChapters,
            preferredGroup = preferredGroup,
            includeExternalOfficial = true,
            ascending = true
        )
        val providersByNumber = merged.filter { it.chapterNumber != null }.associateBy { it.chapterNumber }
        ascendingChapters = if (activeId == null) flow.chapters else flow.chapters.map { chapter ->
            val providers = providersByNumber[chapter.chapterNumber]?.availableProviderIds.orEmpty()
            chapter.copy(availableProviderIds = (chapter.availableProviderIds + providers).distinct())
        }
        val displayFlow = flow.copy(chapters = if (sortAscending) ascendingChapters else ascendingChapters.reversed())
        currentFlow = displayFlow

        // Keep chronological ascending chapter sequence cached for seamless Reader Prev/Next
        NavigationCache.putChapters(currentSeries.id, ascendingChapters)

        val readIds = libraryStore.getReadChapterIds(currentSeries.id)
        val numbers = libraryStore.getReadChapterNumbers(currentSeries.id)
        chapterAdapter.submitChapters(displayFlow.chapters, readIds, numbers,
            rawChapters.associate { (it.providerId to it.id) to it.language })
        renderFallback(displayFlow)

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
        val read = libraryStore.getReadChapterNumbers(currentSeries.id)
        val ids = libraryStore.getReadChapterIds(currentSeries.id)
        val count = maxOf(read.size, merged.count {
            it.id in ids || ChapterFlowEngine.formatChapterNumber(it.chapterNumber, null) in read
        })
        val total = maxOf(currentSeries.totalChaptersHint ?: 0, merged.size)
        binding.detailProgressText.text = "Reading progress: $count / ${total.takeIf { it > 0 } ?: "—"} chapters" +
            lastLabel?.let { " • Last: $it" }.orEmpty()
        if (!lastLabel.isNullOrBlank() && history != null && libraryStore.isChapterRead(
                currentSeries.id, history.chapterId, ChapterFlowEngine.parseChapterNumber(lastLabel)) &&
            ChapterFlowEngine.findMatchingChapter(ascendingChapters,
                ChapterFlowEngine.parseChapterNumber(lastLabel), history.chapterId) != null) {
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
            val matched = ChapterFlowEngine.findMatchingChapter(ascendingChapters,
                ChapterFlowEngine.parseChapterNumber(history.chapterLabel), history.chapterId)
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
