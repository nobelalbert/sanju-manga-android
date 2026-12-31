package com.sanju.manga.providers

import com.sanju.manga.model.AccessRequirement
import com.sanju.manga.model.CuratedChapter
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.model.RawChapter
import com.sanju.manga.model.SeriesFormat

enum class ProviderCapability {
    METADATA, CHAPTER_DISCOVERY, NATIVE_READING, WEB_READING, CATALOG_SEARCH
}

enum class ProviderStatus(val label: String, val isHealthy: Boolean) {
    ONLINE("Online", true),
    DEGRADED("Partial / Degraded", true),
    TIMEOUT("Timed out", false),
    SERVER_ERROR("Server error", false),
    NETWORK_ERROR("Network error", false),
    NO_PUBLIC_API("No public API", false),
    NOT_CONFIGURED("Not configured", false),
    UNAVAILABLE("Unavailable", false)
}

data class ProviderHealthReport(
    val providerId: String,
    val providerName: String,
    val status: ProviderStatus,
    val message: String,
    val latencyMs: Long? = null,
    val capabilities: Set<ProviderCapability> = emptySet(),
    val accessRequirement: AccessRequirement = AccessRequirement.FREE_NATIVE,
    val apiLimitationNote: String? = null
)

data class ProviderSearchSection(
    val providerId: String,
    val providerName: String,
    val status: ProviderStatus,
    val statusMessage: String,
    val latencyMs: Long? = null,
    val totalResults: Int = 0,
    val availableChaptersHint: Int? = null,
    val results: List<MangaSeries> = emptyList(),
    val isMetadataOnly: Boolean = false,
    val accessRequirement: AccessRequirement = AccessRequirement.FREE_NATIVE,
    val apiLimitationNote: String? = null
)

data class ProviderChapterListing(
    val providerId: String,
    val providerName: String,
    val status: ProviderStatus,
    val statusMessage: String,
    val language: String = "en",
    val accessRequirement: AccessRequirement = AccessRequirement.FREE_NATIVE,
    val chapters: List<RawChapter> = emptyList(),
    val directUrl: String? = null,
    val latencyMs: Long? = null,
    val apiLimitationNote: String? = null
)

data class FallbackAlternative(
    val providerId: String,
    val providerName: String,
    val language: String,
    val accessRequirement: AccessRequirement,
    val chapterCount: Int,
    val directUrl: String? = null,
    val canReadNatively: Boolean = false,
    val reason: String = "",
    val apiLimitationNote: String? = null
)

sealed class ChapterContentResult {
    data class NativePages(
        val providerId: String,
        val chapterId: String,
        val pageUrls: List<String>,
        val dataSaverUrls: List<String> = pageUrls
    ) : ChapterContentResult()

    data class WebPortal(
        val providerId: String,
        val url: String,
        val title: String,
        val accessRequirement: AccessRequirement,
        val note: String = ""
    ) : ChapterContentResult()

    data class Unavailable(
        val providerId: String,
        val reason: String,
        val accessRequirement: AccessRequirement,
        val fallbackSuggestions: List<FallbackAlternative> = emptyList()
    ) : ChapterContentResult()

    data class LoadFailure(
        val providerId: String,
        val httpCode: Int? = null,
        val errorMessage: String,
        val retryable: Boolean = true,
        val fallbackSuggestions: List<FallbackAlternative> = emptyList()
    ) : ChapterContentResult()
}

data class MultiSourceSearchResult(
    val query: String,
    val deduplicatedSeries: List<MangaSeries>,
    val providerSections: List<ProviderSearchSection>
)

data class AggregatedChapterDiscovery(
    val series: MangaSeries,
    val providerListings: List<ProviderChapterListing>,
    val mergedChapters: List<RawChapter>,
    val activeProviderId: String?,
    val fallbackTriggered: Boolean,
    val fallbackReason: String?,
    val alternatives: List<FallbackAlternative>
)

interface ProviderAdapter {
    val id: String
    val name: String
    val description: String
    val capabilities: Set<ProviderCapability>
    val accessRequirement: AccessRequirement
    val apiLimitationNote: String?
    val priority: Int get() = 100

    suspend fun checkHealth(): ProviderHealthReport
}

interface MetadataProvider : ProviderAdapter {
    suspend fun searchMetadata(
        query: String,
        formatFilter: SeriesFormat? = null,
        limit: Int = 20
    ): ProviderSearchSection

    suspend fun discoverMetadata(
        formatFilter: SeriesFormat? = null,
        trendingOnly: Boolean = false,
        offset: Int = 0,
        limit: Int = 20
    ): ProviderSearchSection

    suspend fun enrichMetadata(series: MangaSeries): MangaSeries?
}

interface ChapterDiscoveryProvider : ProviderAdapter {
    val supportsNativeChapters: Boolean

    suspend fun searchSeriesMatches(
        query: String,
        formatFilter: SeriesFormat? = null,
        limit: Int = 15
    ): ProviderSearchSection

    suspend fun discoverChapters(series: MangaSeries, language: String = "en"): ProviderChapterListing
}

interface ReadingProvider : ProviderAdapter {
    fun canHandle(chapter: CuratedChapter): Boolean
    suspend fun loadChapterContent(series: MangaSeries, chapter: CuratedChapter): ChapterContentResult
}
