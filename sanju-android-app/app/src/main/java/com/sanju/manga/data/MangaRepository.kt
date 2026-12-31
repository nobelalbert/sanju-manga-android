package com.sanju.manga.data

import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import com.sanju.manga.providers.reading.MangaDexReadingProvider
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class MangaRepository(val client: OkHttpClient = defaultClient()) {
    private val discovery by lazy {
        if (this === shared) DiscoveryOrchestrator.shared
        else DiscoveryOrchestrator(ProviderRegistry(), ProviderCache(), client).apply { ensureDefaultProvidersRegistered() }
    }

    companion object {
        private const val USER_AGENT = "SanjuReader/1.0.0 (Android; BankingSafe)"
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                    .header("User-Agent", USER_AGENT)
                if (original.header("Accept") == null) {
                    builder.header("Accept", "application/json")
                }
                chain.proceed(builder.build())
            }
            .build()

        val shared: MangaRepository by lazy { MangaRepository() }

    }

    suspend fun discover(
        formatFilter: SeriesFormat? = null, trendingOnly: Boolean = false, offset: Int = 0, limit: Int = 24
    ): List<MangaSeries> = discovery.discoverCatalog(formatFilter, trendingOnly, offset.coerceAtLeast(0), limit.coerceIn(1, 50))

    suspend fun searchUnified(query: String, formatFilter: SeriesFormat? = null, limit: Int = 24): List<MangaSeries> {
        val size = limit.coerceIn(1, 50)
        if (query.isBlank()) return discover(formatFilter, limit = size)
        return discovery.searchAllProviders(query, formatFilter, size).deduplicatedSeries.take(size)
    }

    suspend fun loadSeriesDetails(series: MangaSeries) = discovery.enrichSeriesDetails(series)

    suspend fun fetchRawChapters(series: MangaSeries, language: String = "en") =
        discovery.discoverChaptersAcrossProviders(series, language).mergedChapters

    suspend fun fetchChapterPages(chapterId: String): ChapterPages {
        val reader = discovery.registry.getReadingProviders().filterIsInstance<MangaDexReadingProvider>().firstOrNull()
        val result = reader?.pages(chapterId) as? ChapterContentResult.NativePages
        return ChapterPages(chapterId, result?.pageUrls.orEmpty(), result?.dataSaverUrls.orEmpty())
    }

    suspend fun resolveImportedTitle(imported: ImportedTitle): MangaSeries? {
        val title = imported.title.trim().ifEmpty { return null }
        val results = searchUnified(title, limit = 5)
        val best = results.firstOrNull { series ->
            (series.altTitles + series.title).any { normalizeTitle(it) == normalizeTitle(title) }
        } ?: results.firstOrNull() ?: return null
        val url = ensureHttps(imported.altUrl)
        if (url.isEmpty() || best.officialLinks.any { it.url == url }) return best
        val label = imported.sourceHint?.takeIf { it.isNotBlank() } ?: inferHostLabel(url) ?: "Imported Link"
        return best.copy(officialLinks = best.officialLinks + OfficialLink(label, url))
    }
}
