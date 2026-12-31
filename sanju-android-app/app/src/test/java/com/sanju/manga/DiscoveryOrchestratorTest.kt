package com.sanju.manga

import com.sanju.manga.engine.ChapterFlowEngine
import com.sanju.manga.model.AccessRequirement.*
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.model.SeriesFormat
import com.sanju.manga.providers.*
import com.sanju.manga.providers.ProviderStatus.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DiscoveryOrchestratorTest {
    private val registry = ProviderRegistry()
    private val discovery = DiscoveryOrchestrator(registry = registry, cache = ProviderCache())
    private val series = MangaSeries(
        id = "index:42", title = "Paper Moon", primarySource = "index",
        sourceIds = mapOf("index" to "42"), totalChaptersHint = 0
    )

    @Test
    fun metadataChaptersAndPagesCanComeFromThreeSeparateAdapters() = runBlocking {
        registry.registerAdapter(FakeMetadata("index", results = listOf(series)))
        registry.registerAdapter(FakeChapters("feed", 1, (1..5).map { release("feed", it) }))
        registry.registerAdapter(FakeReader("reader"))

        val found = discovery.searchAllProviders(series.title).deduplicatedSeries.single()
        assertEquals("42", found.sourceIds["index"])
        val listing = discovery.discoverChaptersAcrossProviders(found)
        val chapters = ChapterFlowEngine.curateChapters(listing.mergedChapters).chapters
        assertEquals((1..5).map { it.toDouble() }, chapters.map { it.chapterNumber })
        assertTrue(chapters.all { it.providerId == "feed" })
        val content = discovery.loadChapterContent(found, chapters.first(), listing.providerListings)
        assertEquals(
            ChapterContentResult.NativePages("reader", "feed-1", listOf("https://example.invalid/feed-1/1")),
            content
        )
    }

    @Test
    fun independentErrorSectionsSurviveAlongsideDeduplicatedHealthyResults() = runBlocking {
        registry.registerAdapter(FakeMetadata("broken", status = SERVER_ERROR))
        registry.registerAdapter(FakeMetadata("slow", status = TIMEOUT))
        registry.registerAdapter(FakeMetadata("index", results = listOf(series, series)))

        val result = discovery.searchAllProviders(series.title)
        assertEquals(series.title, result.deduplicatedSeries.single().title)
        assertEquals(
            mapOf("broken" to SERVER_ERROR, "slow" to TIMEOUT, "index" to ONLINE),
            result.providerSections.associate { it.providerId to it.status }
        )
    }

    @Test
    fun throwingProviderDoesNotCancelHealthySearch() = runBlocking {
        registry.registerAdapter(object : FakeMetadata("throws") {
            override suspend fun searchMetadata(query: String, formatFilter: SeriesFormat?, limit: Int) =
                error("Malformed provider response")
        })
        registry.registerAdapter(FakeMetadata("index", results = listOf(series)))
        val result = discovery.searchAllProviders(series.title)
        assertEquals(series.title, result.deduplicatedSeries.single().title)
        assertFalse(result.providerSections.single { it.providerId == "throws" }.status.isHealthy)
        assertEquals(ONLINE, result.providerSections.single { it.providerId == "index" }.status)
    }

    @Test
    fun subscriptionPrimaryFallsBackToFreeNativeChapters() = runBlocking {
        val locked = release("paid", 1, SUBSCRIPTION_OR_PAYWALL)
        registry.registerAdapter(FakeChapters("paid", 1, listOf(locked), SUBSCRIPTION_OR_PAYWALL))
        registry.registerAdapter(FakeChapters("open", 2, listOf(release("open", 1))))
        val result = discovery.discoverChaptersAcrossProviders(series, preferredProviderId = "paid")
        assertTrue(result.fallbackTriggered)
        assertEquals("open", result.activeProviderId)
        val alternative = result.alternatives.single { it.providerId == "open" }
        assertEquals("en", alternative.language)
        assertEquals(FREE_NATIVE, alternative.accessRequirement)
        assertEquals(1, alternative.chapterCount)
    }

    @Test
    fun emptyPrimarySurfacesFreeWebAlternative() = runBlocking {
        val web = release("web", 1, FREE_WEB).copy(
            externalUrl = "https://example.invalid/chapter/1", pageCount = 0, language = "fr"
        )
        registry.registerAdapter(FakeChapters("empty", 1, emptyList()))
        registry.registerAdapter(FakeChapters("web", 2, listOf(web), FREE_WEB))
        val result = discovery.discoverChaptersAcrossProviders(series, "fr", "empty")
        assertTrue(result.fallbackTriggered)
        assertEquals("web", result.activeProviderId)
        val alternative = result.alternatives.single { it.providerId == "web" }
        assertEquals("fr", alternative.language)
        assertEquals(FREE_WEB, alternative.accessRequirement)
    }

    @Test
    fun duplicateTitlesMergeMetadataAndProviderSwitchPreservesChapterNumber() = runBlocking {
        val first = series.copy(altTitles = listOf("Paper Satellite"))
        val second = series.copy(
            id = "catalog:7", primarySource = "catalog", sourceIds = mapOf("catalog" to "7"),
            artist = "J. River", altTitles = listOf("Lune de papier")
        )
        registry.registerAdapter(FakeMetadata("index", 1, listOf(first)))
        registry.registerAdapter(FakeMetadata("catalog", 2, listOf(second)))
        val waiting = release("wait", 2, WAIT_UNTIL_FREE)
        registry.registerAdapter(FakeChapters("wait", 1, listOf(waiting), WAIT_UNTIL_FREE))
        registry.registerAdapter(FakeChapters("open", 2, listOf(release("open", 2))))

        val merged = discovery.searchAllProviders(series.title).deduplicatedSeries.single()
        assertEquals("42", merged.sourceIds["index"])
        assertEquals("7", merged.sourceIds["catalog"])
        assertEquals(second.artist, merged.artist)
        assertTrue(merged.altTitles.containsAll(first.altTitles + second.altTitles))

        val result = discovery.discoverChaptersAcrossProviders(merged)
        val selected = ChapterFlowEngine.curateChapters(result.mergedChapters).chapters.single()
        assertEquals(FREE_NATIVE, selected.accessRequirement)
        assertEquals("open", selected.providerId)
        assertEquals(listOf("open", "wait"), selected.availableProviderIds)
        assertEquals(listOf(waiting.id), selected.alternateChapters.map { it.id })
        val otherFeed = result.providerListings.single { it.providerId == "wait" }.chapters
        val match = ChapterFlowEngine.findMatchingChapter(
            ChapterFlowEngine.curateChapters(otherFeed).chapters, selected.chapterNumber, selected.id
        )
        assertEquals(waiting.id, match?.id)
        assertEquals(selected.chapterNumber, match?.chapterNumber)
    }
}
