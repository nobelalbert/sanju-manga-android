package com.sanju.manga.providers

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.*
import com.sanju.manga.providers.chapters.*
import com.sanju.manga.providers.metadata.*
import com.sanju.manga.providers.reading.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import java.net.SocketTimeoutException

class DiscoveryOrchestrator(
    val registry: ProviderRegistry = ProviderRegistry.shared,
    val cache: ProviderCache = ProviderCache.shared,
    val client: OkHttpClient = MangaRepository.defaultClient()
) {
    fun ensureDefaultProvidersRegistered(opdsCatalogUrl: String = "") {
        synchronized(registry) {
            val metadata = registry.getMetadataProviders(false).map { it.id }
            listOf(AniListMetadataProvider(client), MangaDexMetadataProvider(client),
                JikanMetadataProvider(client), KitsuMetadataProvider(client))
                .filterNot { it.id in metadata }.forEach(registry::registerMetadataProvider)
            val chapters = registry.getChapterProviders(false).map { it.id }
            listOf(MangaDexChapterProvider(client), OpdsCatalogChapterProvider(client, opdsCatalogUrl),
                WebtoonOfficialChapterProvider(client), InternetArchiveMangaProvider(client),
                MangaPlusChapterProvider(client), OfficialPortalsChapterProvider(client))
                .filterNot { it.id in chapters }.forEach(registry::registerChapterProvider)
            val readers = registry.getReadingProviders(false).map { it.id }
            listOf(MangaDexReadingProvider(client, cache), OpdsReadingProvider(client, opdsCatalogUrl),
                OfficialPortalReadingProvider(client))
                .filterNot { it.id in readers }.forEach(registry::registerReadingProvider)
            if (opdsCatalogUrl.isNotBlank()) configureOpdsCatalogUrl(opdsCatalogUrl)
        }
    }

    fun configureOpdsCatalogUrl(url: String) {
        registry.getChapterProviders(false).filterIsInstance<OpdsCatalogChapterProvider>().forEach { it.catalogUrl = url.trim() }
        registry.getReadingProviders(false).filterIsInstance<OpdsReadingProvider>().forEach { it.catalogUrl = url.trim() }
        cache.invalidatePrefix("opds_custom:")
    }

    private suspend fun <P : ProviderAdapter, T> parallel(
        providers: List<P>, failure: (P, ProviderStatus, String) -> T, action: suspend (P) -> T
    ): List<T> = coroutineScope {
        providers.map { provider ->
            async(Dispatchers.IO) {
                try {
                    action(provider)
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    val status = if (error is SocketTimeoutException || error is TimeoutCancellationException)
                        ProviderStatus.TIMEOUT else ProviderStatus.NETWORK_ERROR
                    failure(provider, status, "${provider.name}: ${status.label}")
                }
            }
        }.awaitAll()
    }

    private fun failedSearch(p: ProviderAdapter, status: ProviderStatus, message: String) =
        ProviderSearchSection(p.id, p.name, status, message, isMetadataOnly = p is MetadataProvider,
            accessRequirement = p.accessRequirement, apiLimitationNote = p.apiLimitationNote)

    suspend fun discoverCatalog(
        formatFilter: SeriesFormat? = null, trendingOnly: Boolean = false, offset: Int = 0,
        limit: Int = 24, forceRefresh: Boolean = false
    ): List<MangaSeries> {
        val sections = parallel(registry.getMetadataProviders(), ::failedSearch) { p ->
            cache.getOrFetch("${p.id}:catalog:$formatFilter:$trendingOnly:$offset:$limit",
                ProviderCache.TTL_SEARCH_MS, forceRefresh) {
                p.discoverMetadata(formatFilter, trendingOnly, offset, limit)
            }
        }
        return deduplicate(sections).take(limit.coerceAtLeast(0))
    }

    suspend fun searchAllProviders(
        query: String, formatFilter: SeriesFormat? = null, limitPerProvider: Int = 15, forceRefresh: Boolean = false
    ): MultiSourceSearchResult {
        val cleaned = UrlPolicy.sanitizeSearchQuery(query)
        val providers = registry.getMetadataProviders() + registry.getChapterProviders()
        val sections = parallel(providers.distinctBy { it.id }, ::failedSearch) { p ->
            cache.getOrFetch("${p.id}:search:$formatFilter:$limitPerProvider:$cleaned",
                ProviderCache.TTL_SEARCH_MS, forceRefresh) {
                when (p) {
                    is MetadataProvider -> p.searchMetadata(cleaned, formatFilter, limitPerProvider)
                    is ChapterDiscoveryProvider -> p.searchSeriesMatches(cleaned, formatFilter, limitPerProvider)
                    else -> error("Unsupported search provider")
                }
            }
        }
        return MultiSourceSearchResult(cleaned, deduplicate(sections), sections)
    }

    suspend fun enrichSeriesDetails(series: MangaSeries, forceRefresh: Boolean = false): MangaSeries {
        val details = parallel(registry.getMetadataProviders(), { _, _, _ -> emptyList<MangaSeries>() }) { p ->
            cache.getOrFetch("${p.id}:details:$series", ProviderCache.TTL_DETAILS_MS, forceRefresh) {
                listOfNotNull(p.enrichMetadata(series))
            }
        }
        return details.flatten().fold(series, ::merge)
    }

    suspend fun discoverChaptersAcrossProviders(
        series: MangaSeries, language: String = "en", preferredProviderId: String? = null,
        forceRefresh: Boolean = false
    ): AggregatedChapterDiscovery {
        val providers = registry.getChapterProviders()
        val listings = parallel(providers, { p, status, message ->
            ProviderChapterListing(p.id, p.name, status, message, language, p.accessRequirement,
                apiLimitationNote = p.apiLimitationNote)
        }) { p ->
            cache.getOrFetch("${p.id}:chapters:$language:$series", ProviderCache.TTL_CHAPTERS_MS, forceRefresh) {
                p.discoverChapters(series, language)
            }
        }
        val primary = listings.find { it.providerId == preferredProviderId } ?: listings.firstOrNull()
        fun matching(list: ProviderChapterListing) = list.chapters.filter {
            it.language.equals(language, true) || it.language == "und" || it.language.isBlank()
        }
        val chapters = primary?.let(::matching).orEmpty()
        val numbers = chapters.mapNotNull { it.chapterNumber?.toInt() }.distinct().sorted()
        val reason = when {
            primary == null -> "No chapter providers enabled"
            !primary.status.isHealthy || primary.status == ProviderStatus.DEGRADED -> primary.statusMessage
            primary.chapters.isEmpty() -> "No chapters from ${primary.providerName}"
            chapters.isEmpty() || (!primary.language.equals(language, true) && primary.language !in listOf("und", "")) -> "No chapters in $language"
            !primary.accessRequirement.isFreeToRead || chapters.any { !it.accessRequirement.isFreeToRead } ->
                "Access restricted on ${primary.providerName}"
            numbers.firstOrNull()?.let { it > 1 } == true || numbers.zipWithNext().any { (a, b) -> b > a + 1 } ||
                (series.totalChaptersHint ?: 0) > (numbers.lastOrNull() ?: Int.MAX_VALUE) -> "Missing chapters"
            else -> null
        }
        val candidates = listings.filter {
            it.status.isHealthy && matching(it).isNotEmpty() &&
                (it.language.equals(language, true) || it.language.isBlank() || it.language == "und")
        }
            .sortedWith(compareBy<ProviderChapterListing> { it.accessRequirement.ordinal }
                .thenBy { it.language != language }.thenByDescending { matching(it).size })
        val active = if (reason == null) primary else candidates.firstOrNull()
        val extra = providers.filterIsInstance<OfficialPortalsChapterProvider>().flatMap { it.portals(series, language).drop(1) }
        val alternatives = alternatives(listings.filter { it !== primary || it.status == ProviderStatus.NO_PUBLIC_API } + extra)
        return AggregatedChapterDiscovery(series, listings, candidates.flatMap(::matching), active?.providerId,
            reason != null, reason, alternatives)
    }

    private fun alternatives(listings: List<ProviderChapterListing>) = listings.mapNotNull { list ->
        val url = (list.directUrl ?: list.chapters.firstOrNull()?.externalUrl)?.takeIf(UrlPolicy::isSafeHttpsUrl)
        if (list.chapters.isEmpty() && url == null) return@mapNotNull null
        FallbackAlternative(list.providerId, list.providerName, list.language, list.accessRequirement,
            list.chapters.size, url, list.accessRequirement == AccessRequirement.FREE_NATIVE && list.chapters.isNotEmpty(),
            list.statusMessage, list.apiLimitationNote)
    }.distinctBy { it.providerId to it.directUrl }.sortedBy { it.accessRequirement.ordinal }

    suspend fun loadChapterContent(
        series: MangaSeries, chapter: CuratedChapter, allProviderListings: List<ProviderChapterListing> = emptyList()
    ): ChapterContentResult {
        val suggestions = alternatives(allProviderListings.filter { it.providerId != chapter.providerId })
        val reader = registry.findReadingProviderFor(chapter)
            ?: return ChapterContentResult.Unavailable(chapter.providerId, "No compatible reader", chapter.accessRequirement, suggestions)
        val key = "${chapter.providerId}:pages:${reader.id}:${series.id}:${chapter.id}:${chapter.externalUrl}:${chapter.pageCount}:${chapter.accessRequirement}"
        val result = try {
            cache.getOrFetch(key, ProviderCache.TTL_PAGES_MS) { reader.loadChapterContent(series, chapter) }
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            ChapterContentResult.LoadFailure(chapter.providerId, errorMessage = "Reader request failed")
        }
        return when (result) {
            is ChapterContentResult.LoadFailure -> {
                cache.invalidatePrefix(key)
                result.copy(fallbackSuggestions = result.fallbackSuggestions.ifEmpty { suggestions })
            }
            is ChapterContentResult.Unavailable -> result.copy(fallbackSuggestions = result.fallbackSuggestions.ifEmpty { suggestions })
            else -> result
        }
    }

    suspend fun checkAllProvidersHealth() = parallel(registry.getAllAdapters(), { p, status, message ->
        ProviderHealthReport(p.id, p.name, status, message, capabilities = p.capabilities,
            accessRequirement = p.accessRequirement, apiLimitationNote = p.apiLimitationNote)
    }) { it.checkHealth() }

    fun invalidateAllCaches() = cache.clearAll()

    companion object {
        val shared: DiscoveryOrchestrator by lazy {
            DiscoveryOrchestrator().apply { ensureDefaultProvidersRegistered() }
        }
    }
}

// Interleave catalog pages so a full first provider does not hide every other source.
private fun deduplicate(sections: List<ProviderSearchSection>): List<MangaSeries> {
    val groups = linkedMapOf<Int, MangaSeries>()
    val owner = mutableMapOf<String, Int>()
    var next = 0
    repeat(sections.maxOfOrNull { it.results.size } ?: 0) { index ->
        for (section in sections) {
            val item = section.results.getOrNull(index) ?: continue
            val series = item.copy(discoveredByProviders = (item.discoveredByProviders + section.providerId).distinct())
            val overlaps = series.keysForMatch().mapNotNull(owner::get).distinct().sorted()
            val group = overlaps.firstOrNull() ?: next++
            var combined = groups[group]?.let { merge(it, series) } ?: series
            for (other in overlaps.drop(1)) {
                combined = merge(combined, groups.getValue(other))
                groups.remove(other)
                owner.entries.filter { it.value == other }.forEach { it.setValue(group) }
            }
            groups[group] = combined
            series.keysForMatch().forEach { owner[it] = group }
        }
    }
    return groups.values.toList()
}

private fun merge(a: MangaSeries, b: MangaSeries): MangaSeries {
    fun quality(url: String) = when {
        !UrlPolicy.isSafeHttpsUrl(url) -> 0
        Regex("(?i)thumb|small|medium|/100|/256").containsMatchIn(url) -> 1
        Regex("(?i)large|/xl|512|original|/l/").containsMatchIn(url) -> 3
        else -> 2
    }
    return a.copy(
        mangadexId = a.mangadexId ?: b.mangadexId, anilistId = a.anilistId ?: b.anilistId,
        altTitles = (a.altTitles + b.altTitles + b.title).distinct().filterNot { it.equals(a.title, true) },
        author = a.author.ifBlank { b.author }, artist = a.artist.ifBlank { b.artist },
        coverUrl = if (quality(b.coverUrl) > quality(a.coverUrl)) b.coverUrl else a.coverUrl,
        description = if (b.description.length > a.description.length) b.description else a.description,
        tags = (a.tags + b.tags).distinct(), rating = a.rating ?: b.rating, year = a.year ?: b.year,
        totalChaptersHint = listOfNotNull(a.totalChaptersHint, b.totalChaptersHint).maxOrNull(),
        sourceIds = b.sourceIds + a.sourceIds,
        officialLinks = (a.officialLinks + b.officialLinks).distinctBy { it.url },
        discoveredByProviders = (a.discoveredByProviders + b.discoveredByProviders).distinct()
    )
}
