package com.sanju.manga

import com.sanju.manga.model.*
import com.sanju.manga.providers.*

internal fun release(provider: String, number: Int, access: AccessRequirement = AccessRequirement.FREE_NATIVE) =
    RawChapter(
        id = "$provider-$number", chapterNumberRaw = number.toString(), chapterNumber = number.toDouble(),
        volume = null, title = "", language = "en", groupName = provider, pageCount = 12,
        externalUrl = null, publishedAt = "", sourceName = provider, providerId = provider,
        accessRequirement = access
    )

internal abstract class FakeAdapter(
    override val id: String,
    override val priority: Int = 100,
    override val accessRequirement: AccessRequirement = AccessRequirement.FREE_NATIVE
) : ProviderAdapter {
    override val name = id
    override val description = id
    override val apiLimitationNote: String? = null
    override val capabilities get() = buildSet {
        if (this@FakeAdapter is MetadataProvider) add(ProviderCapability.METADATA)
        if (this@FakeAdapter is ChapterDiscoveryProvider) add(ProviderCapability.CHAPTER_DISCOVERY)
        if (this@FakeAdapter is ReadingProvider) add(ProviderCapability.NATIVE_READING)
    }

    override suspend fun checkHealth() = ProviderHealthReport(id, name, ProviderStatus.ONLINE, "OK")
}

internal open class FakeMetadata(
    id: String,
    priority: Int = 100,
    private val results: List<MangaSeries> = emptyList(),
    private val status: ProviderStatus = ProviderStatus.ONLINE
) : FakeAdapter(id, priority), MetadataProvider {
    override suspend fun searchMetadata(query: String, formatFilter: SeriesFormat?, limit: Int) =
        ProviderSearchSection(
            id, name, status, if (status == ProviderStatus.SERVER_ERROR) "HTTP 500" else status.label,
            totalResults = results.size, results = results, isMetadataOnly = this !is ChapterDiscoveryProvider
        )

    override suspend fun discoverMetadata(formatFilter: SeriesFormat?, trendingOnly: Boolean, offset: Int, limit: Int) =
        searchMetadata("", formatFilter, limit)

    override suspend fun enrichMetadata(series: MangaSeries) = series
}

internal class FakeChapters(
    id: String,
    priority: Int,
    private val chapters: List<RawChapter>,
    access: AccessRequirement = AccessRequirement.FREE_NATIVE
) : FakeAdapter(id, priority, access), ChapterDiscoveryProvider {
    override val supportsNativeChapters = access == AccessRequirement.FREE_NATIVE

    override suspend fun searchSeriesMatches(query: String, formatFilter: SeriesFormat?, limit: Int) =
        ProviderSearchSection(id, name, ProviderStatus.ONLINE, "OK")

    override suspend fun discoverChapters(series: MangaSeries, language: String) =
        ProviderChapterListing(id, name, ProviderStatus.ONLINE, "OK", language, accessRequirement, chapters)
}

internal class FakeReader(id: String, priority: Int = 100, private val accepts: Boolean = true) :
    FakeAdapter(id, priority), ReadingProvider {
    override fun canHandle(chapter: CuratedChapter) = accepts
    override suspend fun loadChapterContent(series: MangaSeries, chapter: CuratedChapter) =
        ChapterContentResult.NativePages(id, chapter.id, listOf("https://example.invalid/${chapter.id}/1"))
}
