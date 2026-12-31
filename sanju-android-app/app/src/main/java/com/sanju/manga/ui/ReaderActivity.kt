package com.sanju.manga.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.sanju.manga.R
import com.sanju.manga.data.ImageLoader
import com.sanju.manga.data.LibraryStore
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import android.view.ViewGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanju.manga.providers.*
import kotlinx.coroutines.isActive
import com.sanju.manga.databinding.ActivityReaderBinding
import com.sanju.manga.engine.ChapterFlowEngine
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.ChapterPages
import com.sanju.manga.model.CuratedChapter
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.model.ReadingMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ReaderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReaderBinding
    private lateinit var libraryStore: LibraryStore
    private lateinit var pageAdapter: ReaderPageAdapter

    private lateinit var series: MangaSeries
    private var providerListings = emptyList<ProviderChapterListing>()
    private var chapters: List<CuratedChapter> = emptyList()
    private var currentChapterIndex: Int = 0
    private var currentPages: ChapterPages? = null
    private var currentPageIndex: Int = 0
    private var initialStartPage: Int = 0

    private var readingMode: ReadingMode = ReadingMode.WEBTOON
    private var dataSaverEnabled: Boolean = false
    private var hudVisible: Boolean = true
    private var isUpdatingSliderProgrammatically: Boolean = false

    private var pagerSnapHelper: PagerSnapHelper? = null
    private var pageLoadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        EdgeToEdgeHelper.applyTopSystemBarInset(binding.topHudBar)
        EdgeToEdgeHelper.applyBottomSystemBarInset(binding.bottomHudBar)
        val fitErrorToHud = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            binding.readerErrorLayout.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = binding.topHudBar.height
                bottomMargin = binding.bottomHudBar.height
            }
        }
        binding.topHudBar.addOnLayoutChangeListener(fitErrorToHud)
        binding.bottomHudBar.addOnLayoutChangeListener(fitErrorToHud)

        libraryStore = LibraryStore(this)

        val seriesId = intent.getStringExtra(EXTRA_SERIES_ID)
        val chapterId = savedInstanceState?.getString(EXTRA_CHAPTER_ID) ?: intent.getStringExtra(EXTRA_CHAPTER_ID)
        initialStartPage = savedInstanceState?.getInt(EXTRA_START_PAGE) ?: intent.getIntExtra(EXTRA_START_PAGE, 0).coerceAtLeast(0)

        val resolvedSeries = NavigationCache.getSeries(seriesId)
            ?: seriesId?.let { libraryStore.getLibraryEntry(it)?.series }
            ?: seriesId?.let { id -> libraryStore.getHistory().firstOrNull { it.series.id == id }?.series }

        if (resolvedSeries == null || chapterId.isNullOrBlank()) {
            finish()
            return
        }
        series = resolvedSeries
        DiscoveryOrchestrator.shared.ensureDefaultProvidersRegistered(libraryStore.getOpdsCatalogUrl())
        providerListings = NavigationCache.getProviderListings(series.id)
        chapters = NavigationCache.getChapters(series.id)

        if (chapters.isEmpty()) {
            chapters = listOf(
                CuratedChapter(
                    id = chapterId,
                    chapterNumber = null,
                    displayNumber = "1",
                    volume = null,
                    title = "",
                    groupName = series.primarySource,
                    pageCount = 0,
                    externalUrl = null,
                    publishedAt = "",
                    sourceName = series.primarySource,
                    qualityScore = 0
                )
            )
        }

        currentChapterIndex = chapters.indexOfFirst { it.id == chapterId }.coerceAtLeast(0)

        val defaultMode = if (series.format.prefersWebtoonMode) ReadingMode.WEBTOON else ReadingMode.RTL
        readingMode = libraryStore.getPreferredReadingMode(series.id, defaultMode)
        dataSaverEnabled = libraryStore.isDataSaverEnabled()

        setupAdapterAndRecycler()
        setupControls()
        updateQualityButton()
        updateModeButton()
        currentPageIndex = initialStartPage
        if (providerListings.isEmpty() || chapters.none { it.id == chapterId } ||
            (chapters.size == 1 && chapters.first().qualityScore == 0)) {
            hydrateFullChapterList(chapterId)
        } else loadCurrentChapter(initialStartPage)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_CHAPTER_ID, chapters.getOrNull(currentChapterIndex)?.id)
        outState.putInt(EXTRA_START_PAGE, currentPageIndex)
    }

    override fun onPause() {
        super.onPause()
        saveCurrentProgress()
    }

    private fun setupAdapterAndRecycler() {
        pageAdapter = ReaderPageAdapter(
            onTapPage = { toggleHud() },
            onNextChapterClick = { goToAdjacentChapter(+1) },
            onBackToSeriesClick = { finish() }
        )
        binding.readerRecyclerView.adapter = pageAdapter
        applyLayoutManagerForMode()

        binding.readerRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                updateCurrentPageFromScroll()
                if (readingMode == ReadingMode.WEBTOON &&
                    recyclerView.scrollState != RecyclerView.SCROLL_STATE_IDLE &&
                    dy > 24 &&
                    hudVisible
                ) {
                    setHudVisible(false)
                }
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                super.onScrollStateChanged(recyclerView, newState)
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    updateCurrentPageFromScroll()
                    saveCurrentProgress()
                }
            }
        })
    }

    private fun applyLayoutManagerForMode() {
        pagerSnapHelper?.attachToRecyclerView(null)
        pagerSnapHelper = null

        val lm = when (readingMode) {
            ReadingMode.WEBTOON -> LinearLayoutManager(this, RecyclerView.VERTICAL, false)
            ReadingMode.RTL -> LinearLayoutManager(this, RecyclerView.HORIZONTAL, true)
            ReadingMode.LTR -> LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        }
        binding.readerRecyclerView.layoutManager = lm

        if (readingMode != ReadingMode.WEBTOON) {
            val helper = PagerSnapHelper()
            helper.attachToRecyclerView(binding.readerRecyclerView)
            pagerSnapHelper = helper
        }
        pageAdapter.updateReadingMode(readingMode)
    }

    private fun setupControls() {
        binding.readerBackButton.setOnClickListener { finish() }
        binding.readerChapterSubtitle.setOnClickListener { showChapterPicker(chapters) }
        binding.readerSourceButton.setOnClickListener { showSources() }

        binding.readerModeButton.setOnClickListener {
            val preservePage = currentPageIndex
            readingMode = readingMode.next()
            libraryStore.setPreferredReadingMode(series.id, readingMode)
            updateModeButton()
            applyLayoutManagerForMode()
            binding.readerRecyclerView.scrollToPosition(preservePage.coerceAtLeast(0))
            Toast.makeText(
                this,
                getString(R.string.reader_mode_changed, readingMode.label),
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.readerQualityButton.setOnClickListener {
            val preservePage = currentPageIndex
            dataSaverEnabled = !dataSaverEnabled
            libraryStore.setDataSaverEnabled(dataSaverEnabled)
            updateQualityButton()
            renderLoadedPages(startPage = preservePage)
        }

        binding.prevChapterButton.setOnClickListener { goToAdjacentChapter(-1) }
        binding.nextChapterButton.setOnClickListener { goToAdjacentChapter(+1) }

        binding.pageSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isUpdatingSliderProgrammatically) return@addOnChangeListener
            val targetIdx = (value.toInt() - 1).coerceIn(0, (pageAdapter.getPageCount() - 1).coerceAtLeast(0))
            currentPageIndex = targetIdx
            updatePageCounterText()
            binding.readerRecyclerView.scrollToPosition(targetIdx)
            prefetchUpcomingPages(targetIdx)
        }
    }

    private fun updateModeButton() {
        binding.readerModeButton.text = when (readingMode) {
            ReadingMode.WEBTOON -> "Webtoon"
            ReadingMode.RTL -> "RTL"
            ReadingMode.LTR -> "LTR"
        }
    }

    private fun updateQualityButton() {
        binding.readerQualityButton.setText(
            if (dataSaverEnabled) R.string.reader_data_saver else R.string.reader_hd
        )
    }

    private fun hydrateFullChapterList(activeChapterId: String) {
        binding.readerLoadingLayout.isVisible = true
        binding.readerErrorLayout.isVisible = false
        binding.readerChapterSubtitle.isEnabled = false
        binding.readerSourceButton.isEnabled = false
        binding.prevChapterButton.isEnabled = false
        binding.nextChapterButton.isEnabled = false
        pageLoadJob = lifecycleScope.launch {
            val preferred = libraryStore.getPreferredProviderId(series.id)
            val result = try {
                DiscoveryOrchestrator.shared.discoverChaptersAcrossProviders(series, "en", preferred)
            } catch (_: Exception) { null }
            if (!isActive) return@launch
            binding.readerLoadingLayout.isVisible = false
            val history = libraryStore.getHistory().find { it.series.id == series.id && it.chapterId == activeChapterId }
            val number = chapters.find { it.id == activeChapterId }?.chapterNumber
                ?: ChapterFlowEngine.parseChapterNumber(history?.chapterLabel)
            if (result != null) {
                providerListings = result.providerListings
                NavigationCache.putProviderListings(series.id, providerListings)
                val source = providerListings.find { it.providerId == preferred }
                val options = ChapterFlowEngine.curateChapters(source?.chapters ?: result.mergedChapters).chapters
                val match = ChapterFlowEngine.findMatchingChapter(options, number, activeChapterId)
                binding.readerSourceButton.isEnabled = true
                binding.readerSourceButton.setText(R.string.switch_source)
                if (match != null) {
                    jump(options, match, source?.providerId, initialStartPage)
                    return@launch
                }
            }
            showProblem("Loading Error", "Could not resolve this chapter. Retry or choose another source.")
            binding.readerRetryButton.setOnClickListener { hydrateFullChapterList(activeChapterId) }
        }
    }

    private fun showChapterPicker(options: List<CuratedChapter>, sourceId: String? =
        NavigationCache.getActiveProviderId(series.id)) {
        val search = EditText(this).apply {
            setHint(R.string.chapter_picker)
            setSingleLine()
        }
        val list = ListView(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(search)
            addView(list, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.48f).toInt()))
        }
        val dialog = MaterialAlertDialogBuilder(this).setTitle(series.title).setView(panel)
            .setNegativeButton(R.string.action_cancel, null).show()
        fun filter(query: String) {
            val matches = options.filter { it.displayNumber.contains(query, true) || it.title.contains(query, true) }
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
                matches.map { "${formatChapterLabel(it)}  ${it.title}" })
            list.setOnItemClickListener { _, _, index, _ ->
                dialog.dismiss()
                jump(options, matches[index], sourceId, 0)
            }
        }
        filter("")
        list.setSelection(options.indexOfFirst { it.id == chapters[currentChapterIndex].id }.coerceAtLeast(0))
        search.doAfterTextChanged { filter(it.toString().trim()) }
    }

    private fun jump(options: List<CuratedChapter>, target: CuratedChapter, sourceId: String?, page: Int) {
        saveCurrentProgress()
        chapters = options
        currentChapterIndex = options.indexOf(target)
        NavigationCache.putChapters(series.id, options)
        NavigationCache.putActiveProviderId(series.id, sourceId)
        libraryStore.setPreferredProviderId(series.id, sourceId)
        loadCurrentChapter(page)
    }

    private fun showSources(suggestions: List<FallbackAlternative> = emptyList()) {
        val choices = suggestions + providerListings.map {
            FallbackAlternative(it.providerId, it.providerName, it.language, it.accessRequirement,
                ChapterFlowEngine.curateChapters(it.chapters).chapters.size, it.directUrl, reason = it.statusMessage)
        }
        val sources = choices.distinctBy { it.providerId to it.providerName }
        if (sources.isEmpty()) {
            Toast.makeText(this, "No sources available. Retry discovery.", Toast.LENGTH_SHORT).show()
            return
        }
        fun choose(source: FallbackAlternative) {
            val listing = providerListings.find { it.providerId == source.providerId && it.providerName == source.providerName }
                ?: providerListings.find { it.providerId == source.providerId && it.chapters.isNotEmpty() }
            val options = ChapterFlowEngine.curateChapters(listing?.chapters.orEmpty()).chapters
            val current = chapters[currentChapterIndex]
            val match = ChapterFlowEngine.findMatchingChapter(options, current.chapterNumber, current.id)
            when {
                match != null -> jump(options, match, source.providerId, currentPageIndex)
                options.isNotEmpty() -> {
                    Toast.makeText(this, "Chapter unavailable here. Choose another chapter.", Toast.LENGTH_SHORT).show()
                    showChapterPicker(options, source.providerId)
                }
                source.directUrl != null -> openPortal(source.directUrl, source.providerName, source.accessRequirement.label)
                else -> Toast.makeText(this, source.reason.ifBlank { "No chapters available" }, Toast.LENGTH_LONG).show()
            }
        }
        if (suggestions.size == 1) return choose(suggestions.first())
        val visibleSources = if (suggestions.isEmpty()) sources else suggestions
        val labels = visibleSources.map {
            "${it.providerName} · ${it.language.uppercase()} · ${it.chapterCount} ch\n${it.accessRequirement.label}"
        }
        MaterialAlertDialogBuilder(this).setTitle(R.string.switch_source)
            .setItems(labels.toTypedArray()) { _, index -> choose(visibleSources[index]) }
            .setNegativeButton(R.string.action_cancel, null).show()
    }

    private fun openPortal(url: String, title: String, note: String) {
        if (!UrlPolicy.isSafeHttpsUrl(url)) {
            showProblem("Loading Error", getString(R.string.portal_blocked_non_https))
            return
        }
        Toast.makeText(this, note, Toast.LENGTH_LONG).show()
        startActivity(Intent(this, PortalWebViewActivity::class.java).apply {
            putExtra(PortalWebViewActivity.EXTRA_URL, url)
            putExtra(PortalWebViewActivity.EXTRA_TITLE, title)
        })
    }

    private fun showProblem(title: String, message: String, retry: Boolean = true,
                            suggestions: List<FallbackAlternative> = emptyList()) {
        binding.readerErrorLayout.isVisible = true
        binding.readerErrorLayout.scrollTo(0, 0)
        binding.readerErrorText.text = "$title\n\n$message"
        binding.readerRetryButton.isVisible = retry
        binding.readerRetryButton.setText(R.string.action_retry)
        binding.readerRetryButton.setOnClickListener { loadCurrentChapter(currentPageIndex) }
        binding.readerSwitchButton.isVisible = retry || suggestions.isNotEmpty() || providerListings.size > 1
        binding.readerSwitchButton.setText(if (suggestions.isEmpty()) R.string.switch_source else R.string.alternative_source)
        binding.readerSwitchButton.setOnClickListener { showSources(suggestions) }
    }

    private fun loadCurrentChapter(startPage: Int) {
        val chapter = chapters.getOrNull(currentChapterIndex) ?: return
        pageLoadJob?.cancel()
        currentPages = null
        currentPageIndex = startPage
        pageAdapter.submitPages(emptyList(), readingMode, formatChapterLabel(chapter), null, 1080)
        configureSlider(0, 0)
        updatePageCounterText()
        setHudVisible(true)
        updateChapterHeaderAndNavButtons()
        binding.readerChapterSubtitle.isEnabled = true
        binding.readerSourceButton.isEnabled = true
        binding.readerLoadingLayout.isVisible = true
        binding.readerErrorLayout.isVisible = false
        pageLoadJob = lifecycleScope.launch {
            val result = try {
                DiscoveryOrchestrator.shared.loadChapterContent(series, chapter, providerListings)
            } catch (error: Exception) {
                ChapterContentResult.LoadFailure(chapter.providerId, errorMessage = error.message ?: "Request failed")
            }
            if (!isActive) return@launch
            binding.readerLoadingLayout.isVisible = false
            when (result) {
                is ChapterContentResult.NativePages -> {
                    val pages = ChapterPages(result.chapterId, result.pageUrls, result.dataSaverUrls)
                    if (activeUrls(pages).isEmpty()) {
                        showProblem("Loading Error", getString(R.string.reader_error_loading))
                        return@launch
                    }
                    currentPages = pages
                    renderLoadedPages(startPage)
                    saveCurrentProgress()
                }
                is ChapterContentResult.WebPortal -> {
                    val note = listOf(result.accessRequirement.label, result.note).filter { it.isNotBlank() }.joinToString(" · ")
                    showProblem(result.title, note)
                    binding.readerRetryButton.setText(R.string.action_open_official_portal)
                    openPortal(result.url, result.title, note)
                }
                is ChapterContentResult.Unavailable -> showProblem("Content Unavailable / Restricted",
                    "${result.reason}\n${result.accessRequirement.label}", false, result.fallbackSuggestions)
                is ChapterContentResult.LoadFailure -> showProblem("Loading Error",
                    result.httpCode?.let { "HTTP $it · " }.orEmpty() + result.errorMessage,
                    suggestions = result.fallbackSuggestions)
            }
        }
    }

    private fun renderLoadedPages(startPage: Int) {
        val pages = currentPages ?: return
        val chapter = chapters.getOrNull(currentChapterIndex) ?: return
        val urls = activeUrls(pages)
        if (urls.isEmpty()) return

        val nextChapter = chapters.getOrNull(currentChapterIndex + 1)
        val maxWidth = if (dataSaverEnabled) 1280 else 2160

        pageAdapter.submitPages(
            urls = urls,
            mode = readingMode,
            chapterLabel = formatChapterLabel(chapter),
            nextLabel = nextChapter?.let { formatChapterLabel(it) },
            targetMaxWidthPx = maxWidth
        )

        val safeStart = startPage.coerceIn(0, urls.size - 1)
        currentPageIndex = safeStart
        configureSlider(urls.size, safeStart)
        updatePageCounterText()

        binding.readerRecyclerView.post {
            if (currentPages !== pages) return@post
            binding.readerRecyclerView.scrollToPosition(safeStart)
            prefetchUpcomingPages(safeStart)
        }
    }

    private fun activeUrls(pages: ChapterPages): List<String> {
        return if (dataSaverEnabled && pages.dataSaverUrls.isNotEmpty()) {
            pages.dataSaverUrls
        } else if (pages.pageUrls.isNotEmpty()) {
            pages.pageUrls
        } else {
            pages.dataSaverUrls
        }
    }

    private fun configureSlider(totalPages: Int, activePageIdx: Int) {
        isUpdatingSliderProgrammatically = true
        // Reset value to valueFrom first so shrinking valueTo on shorter chapters never throws
        binding.pageSlider.value = 1f
        if (totalPages <= 1) {
            binding.pageSlider.isEnabled = false
            binding.pageSlider.valueFrom = 1f
            binding.pageSlider.valueTo = 2f
            binding.pageSlider.value = 1f
        } else {
            binding.pageSlider.isEnabled = true
            binding.pageSlider.valueFrom = 1f
            binding.pageSlider.valueTo = totalPages.toFloat()
            binding.pageSlider.value = (activePageIdx + 1).coerceIn(1, totalPages).toFloat()
        }
        isUpdatingSliderProgrammatically = false
    }

    private fun updateChapterHeaderAndNavButtons() {
        val chapter = chapters.getOrNull(currentChapterIndex) ?: return
        binding.readerSeriesTitle.text = series.title
        val chLabel = formatChapterLabel(chapter)
        val chSubtitle = if (chapter.title.isNotBlank()) "$chLabel — ${chapter.title}" else chLabel
        binding.readerChapterSubtitle.text = "⌄  $chSubtitle"
        binding.readerSourceButton.text = providerListings.find { it.providerId == chapter.providerId }
            ?.providerName ?: chapter.sourceName

        binding.prevChapterButton.isEnabled = currentChapterIndex > 0
        binding.prevChapterButton.alpha = if (currentChapterIndex > 0) 1f else 0.45f
        binding.nextChapterButton.isEnabled = currentChapterIndex < chapters.lastIndex
        binding.nextChapterButton.alpha = if (currentChapterIndex < chapters.lastIndex) 1f else 0.45f
    }

    private fun updateCurrentPageFromScroll() {
        val total = pageAdapter.getPageCount()
        if (total <= 0) return
        val lm = binding.readerRecyclerView.layoutManager as? LinearLayoutManager ?: return
        val pos = lm.findFirstVisibleItemPosition()
        if (pos == RecyclerView.NO_POSITION) return

        val clamped = pos.coerceIn(0, total - 1)
        if (clamped != currentPageIndex) {
            currentPageIndex = clamped
            updatePageCounterText()
            if (total > 1) {
                isUpdatingSliderProgrammatically = true
                binding.pageSlider.value = (clamped + 1).coerceIn(1, total).toFloat()
                isUpdatingSliderProgrammatically = false
            }
            prefetchUpcomingPages(clamped)
        }
    }

    private fun prefetchUpcomingPages(currentIdx: Int) {
        val total = pageAdapter.getPageCount()
        if (total <= 0) return
        val upcoming = mutableListOf<String>()
        for (offset in 1..3) {
            val idx = currentIdx + offset
            if (idx < total) {
                pageAdapter.getPageUrl(idx)?.let { upcoming.add(it) }
            }
        }
        if (upcoming.isNotEmpty()) {
            val maxWidth = if (dataSaverEnabled) 1280 else 2160
            ImageLoader.prefetch(this, upcoming, maxWidth)
        }
    }

    private fun updatePageCounterText() {
        val total = pageAdapter.getPageCount()
        if (total <= 0) {
            binding.pageCounterText.text = ""
        } else {
            binding.pageCounterText.text = getString(
                R.string.reader_page_counter,
                (currentPageIndex + 1).coerceIn(1, total),
                total
            )
        }
    }

    private fun goToAdjacentChapter(delta: Int) {
        val targetIndex = currentChapterIndex + delta
        if (targetIndex !in chapters.indices) {
            Toast.makeText(this, R.string.reader_no_more_chapters, Toast.LENGTH_SHORT).show()
            return
        }
        saveCurrentProgress()
        currentChapterIndex = targetIndex
        currentPageIndex = 0
        loadCurrentChapter(startPage = 0)
    }

    private fun toggleHud() {
        setHudVisible(!hudVisible)
    }

    private fun setHudVisible(visible: Boolean) {
        if (hudVisible == visible) return
        hudVisible = visible
        val targetAlpha = if (hudVisible) 1f else 0f
        binding.topHudBar.animate().cancel()
        binding.bottomHudBar.animate().cancel()
        if (hudVisible) {
            binding.topHudBar.visibility = View.VISIBLE
            binding.bottomHudBar.visibility = View.VISIBLE
        }
        binding.topHudBar.animate().alpha(targetAlpha).setDuration(160L).withEndAction {
            if (!hudVisible) binding.topHudBar.visibility = View.GONE
        }.start()
        binding.bottomHudBar.animate().alpha(targetAlpha).setDuration(160L).withEndAction {
            if (!hudVisible) binding.bottomHudBar.visibility = View.GONE
        }.start()
    }

    private fun saveCurrentProgress() {
        if (!::series.isInitialized || currentPages == null) return
        val chapter = chapters.getOrNull(currentChapterIndex) ?: return
        val totalPages = pageAdapter.getPageCount().coerceAtLeast(chapter.pageCount)
        libraryStore.recordReadProgress(
            series = series,
            chapterId = chapter.id,
            chapterLabel = formatChapterLabel(chapter),
            chapterTitle = chapter.title,
            pageIndex = currentPageIndex,
            totalPages = totalPages,
            chapterNumber = chapter.chapterNumber
        )
    }

    private fun formatChapterLabel(chapter: CuratedChapter): String {
        return if (chapter.displayNumber.equals("Oneshot", ignoreCase = true)) {
            "Oneshot"
        } else {
            "Ch. ${chapter.displayNumber}"
        }
    }

    companion object {
        const val EXTRA_SERIES_ID = "extra_series_id"
        const val EXTRA_CHAPTER_ID = "extra_chapter_id"
        const val EXTRA_START_PAGE = "extra_start_page"
    }
}
