package com.sanju.manga.providers.chapters

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import com.sanju.manga.data.SourceCatalog

class MangaPlusChapterProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    ChapterAdapter(client, "mangaplus", "MANGA Plus", 40, AccessRequirement.FREE_WEB,
        note = "MANGA Plus does not expose a public JSON chapter API; opens official simulpub pages cleanly (first & latest chapters free; full back-catalog requires MANGA Plus subscription).") {
    override val capabilities = setOf(ProviderCapability.CHAPTER_DISCOVERY)
    private val source = SourceCatalog.defaultSources().first { it.id == id }
    override fun probe() = get(source.healthCheckUrl, "text/html")

    override suspend fun searchSeriesMatches(query: String, formatFilter: SeriesFormat?, limit: Int): ProviderSearchSection {
        val response = execute(get(SourceCatalog.buildSearchUrl(source, query), "text/html"))
        val (status, message) = response.toProviderStatus()
        return if (response is HttpOutcome.Success) section(ProviderStatus.NO_PUBLIC_API, apiLimitationNote.orEmpty(), response.ms)
        else section(status, message, response.ms)
    }

    override suspend fun discoverChapters(series: MangaSeries, language: String): ProviderChapterListing {
        val link = series.officialLinks.firstOrNull { it.url.onDomain("mangaplus.shueisha.co.jp") }
        val url = link?.url ?: SourceCatalog.buildSearchUrl(source, series.title)
        val response = execute(get(url, "text/html"))
        if (response !is HttpOutcome.Success) return failure(language, response, url)
        return listing(language, ProviderStatus.NO_PUBLIC_API,
            if (link == null) "Search MANGA Plus (availability unverified)" else apiLimitationNote.orEmpty(),
            url = url, ms = response.ms)
    }
}
