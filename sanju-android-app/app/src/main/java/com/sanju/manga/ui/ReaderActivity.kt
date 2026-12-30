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
import com.sanju.manga.data.MangaRepository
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

        libraryStore = LibraryStore(this)

        val seriesId = intent.getStringExtra(EXTRA_SERIES_ID)
        val chapterId = intent.getStringExtra(EXTRA_CHAPTER_ID)
        initialStartPage = intent.getIntExtra(EXTRA_START_PAGE, 0).coerceAtLeast(0)

        val resolvedSeries = NavigationCache.getSeries(seriesId)
            ?: seriesId?.let { libraryStore.getLibraryEntry(it)?.series }
            ?: seriesId?.let { id -> libraryStore.getHistory().firstOrNull { it.series.id == id }?.series }

        if (resolvedSeries == null || chapterId.isNullOrBlank()) {
            finish()
            return
        }
        series = resolvedSeries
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
        loadCurrentChapter(startPage = initialStartPage)

        // If opened from History with only 1 fallback chapter, hydrate full chapter list in background
        if (chapters.size <= 1) {
            hydrateFullChapterList(chapterId)
        }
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
        binding.readerRetryButton.setOnClickListener { loadCurrentChapter(currentPageIndex) }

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
        lifecycleScope.launch {
            val raw = try {
                MangaRepository.shared.fetchRawChapters(series, "en")
            } catch (_: Exception) {
                emptyList()
            }
            if (raw.isEmpty()) return@launch
            val curated = ChapterFlowEngine.curateChapters(
                rawChapters = raw,
                preferredGroup = null,
                includeExternalOfficial = true,
                ascending = true
            ).chapters
            if (curated.isNotEmpty()) {
                val newIdx = curated.indexOfFirst { it.id == activeChapterId }
                if (newIdx >= 0) {
                    chapters = curated
                    currentChapterIndex = newIdx
                    NavigationCache.putChapters(series.id, curated)
                    updateChapterHeaderAndNavButtons()
                    renderLoadedPages(startPage = currentPageIndex)
                }
            }
        }
    }

    private fun loadCurrentChapter(startPage: Int) {
        val chapter = chapters.getOrNull(currentChapterIndex) ?: return

        // If the chapter is an external official portal chapter, hand off to PortalWebViewActivity
        val externalUrl = chapter.externalUrl
        if ((chapter.isOfficialExternal || chapter.pageCount == 0) &&
            !externalUrl.isNullOrBlank() &&
            UrlPolicy.isSafeHttpsUrl(externalUrl)
        ) {
            libraryStore.markChapterRead(series.id, chapter.id)
            val intent = Intent(this, PortalWebViewActivity::class.java).apply {
                putExtra(PortalWebViewActivity.EXTRA_URL, externalUrl)
                putExtra(PortalWebViewActivity.EXTRA_TITLE, "${series.title} • ${formatChapterLabel(chapter)}")
            }
            startActivity(intent)
            return
        }

        updateChapterHeaderAndNavButtons()
        binding.readerLoadingLayout.visibility = View.VISIBLE
        binding.readerErrorLayout.visibility = View.GONE

        pageLoadJob?.cancel()
        pageLoadJob = lifecycleScope.launch {
            val loaded = try {
                MangaRepository.shared.fetchChapterPages(chapter.id)
            } catch (_: Exception) {
                ChapterPages(chapter.id, emptyList(), emptyList())
            }

            binding.readerLoadingLayout.visibility = View.GONE
            currentPages = loaded

            val urls = activeUrls(loaded)
            if (urls.isEmpty()) {
                binding.readerErrorLayout.visibility = View.VISIBLE
                pageAdapter.submitPages(emptyList(), readingMode, formatChapterLabel(chapter), null, 1080)
                return@launch
            }

            renderLoadedPages(startPage = startPage)
            saveCurrentProgress()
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
        binding.readerChapterSubtitle.text = chSubtitle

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
        if (!::series.isInitialized) return
        val chapter = chapters.getOrNull(currentChapterIndex) ?: return
        val totalPages = pageAdapter.getPageCount().coerceAtLeast(chapter.pageCount)
        libraryStore.recordReadProgress(
            series = series,
            chapterId = chapter.id,
            chapterLabel = formatChapterLabel(chapter),
            chapterTitle = chapter.title,
            pageIndex = currentPageIndex,
            totalPages = totalPages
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
