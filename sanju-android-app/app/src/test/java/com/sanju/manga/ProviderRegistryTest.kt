package com.sanju.manga

import com.sanju.manga.engine.ChapterFlowEngine
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import org.junit.Assert.*
import org.junit.Test

class ProviderRegistryTest {
    private val registry = ProviderRegistry()

    private class MultiRole(id: String, priority: Int) :
        FakeMetadata(id, priority), ChapterDiscoveryProvider, ReadingProvider {
        override val supportsNativeChapters = true
        override suspend fun searchSeriesMatches(query: String, formatFilter: SeriesFormat?, limit: Int) =
            searchMetadata(query, formatFilter, limit)
        override suspend fun discoverChapters(series: MangaSeries, language: String) =
            ProviderChapterListing(id, name, ProviderStatus.ONLINE, "OK")
        override fun canHandle(chapter: CuratedChapter) = true
        override suspend fun loadChapterContent(series: MangaSeries, chapter: CuratedChapter) =
            FakeReader(id).loadChapterContent(series, chapter)
    }

    @Test
    fun registerAdapterRoutesAllRolesInAscendingPriorityOrder() {
        val late = MultiRole("late", 50)
        val early = MultiRole("early", 5)
        registry.registerAdapter(late)
        registry.registerAdapter(early)
        val expected = listOf(early, late)
        assertEquals(expected, registry.getMetadataProviders())
        assertEquals(expected, registry.getChapterProviders())
        assertEquals(expected, registry.getReadingProviders())
        assertEquals(expected, registry.getAllAdapters())
    }

    @Test
    fun replacingAnAdapterRemovesObsoleteRolesAndSupportsUnregistration() {
        registry.registerAdapter(MultiRole("catalog", 10))
        val replacement = FakeMetadata("catalog")
        registry.registerAdapter(replacement)
        assertSame(replacement, registry.getMetadataProviders().single())
        assertTrue(registry.getChapterProviders().isEmpty())
        assertTrue(registry.getReadingProviders().isEmpty())
        registry.unregisterMetadataProvider("catalog")
        assertTrue(registry.getAllAdapters().isEmpty())
    }

    @Test
    fun disabledAdaptersRemainVisibleInSettingsAndCanBeReenabled() {
        val adapter = MultiRole("catalog", 1)
        registry.registerAdapter(adapter)
        registry.setProviderEnabled(adapter.id, false)
        assertTrue(registry.getMetadataProviders(enabledOnly = true).isEmpty())
        assertTrue(registry.getChapterProviders(enabledOnly = true).isEmpty())
        assertTrue(registry.getReadingProviders(enabledOnly = true).isEmpty())
        assertSame(adapter, registry.getAllAdapters().single())
        assertSame(adapter, registry.getReadingProviders(enabledOnly = false).single())
        registry.setProviderEnabled(adapter.id, true)
        assertSame(adapter, registry.getReadingProviders().single())
    }

    @Test
    fun capableExactReaderWinsBeforeHigherPriorityFallback() {
        val chapter = ChapterFlowEngine.curateChapters(listOf(release("exact", 1))).chapters.single()
        val fallback = FakeReader("fallback", 5)
        val exact = FakeReader("exact", 50)
        registry.registerReadingProvider(FakeReader("incapable", 1, accepts = false))
        registry.registerReadingProvider(fallback)
        registry.registerReadingProvider(exact)
        assertSame(exact, registry.findReadingProviderFor(chapter))
        registry.registerReadingProvider(FakeReader("exact", accepts = false))
        assertSame(fallback, registry.findReadingProviderFor(chapter))
        registry.unregisterReadingProvider("exact")
        assertSame(fallback, registry.findReadingProviderFor(chapter))
        registry.setProviderEnabled("fallback", false)
        assertNull(registry.findReadingProviderFor(chapter))
    }
}
