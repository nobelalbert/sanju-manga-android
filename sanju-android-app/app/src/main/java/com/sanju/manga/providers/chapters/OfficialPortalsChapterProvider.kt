package com.sanju.manga.providers.chapters

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import com.sanju.manga.data.SourceCatalog

class OfficialPortalsChapterProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    ChapterAdapter(client, "official_portals", "Official Publishers", 50, AccessRequirement.WAIT_UNTIL_FREE,
        note = "Official publishers (Tapas, VIZ, Comikey, GlobalComix, K MANGA, Tappytoon) do not expose public chapter-list APIs; Sanju surfaces direct official links and honest access requirements without bypassing paywalls or DRM.") {
    override val capabilities = setOf(ProviderCapability.CHAPTER_DISCOVERY)
    override fun probe() = get("https://globalcomix.com/comics", "text/html")

    override suspend fun searchSeriesMatches(query: String, formatFilter: SeriesFormat?, limit: Int) =
        section(ProviderStatus.NO_PUBLIC_API, apiLimitationNote.orEmpty())

    internal fun portals(series: MangaSeries, language: String): List<ProviderChapterListing> {
        val ordered = SourceCatalog.officialPortalsForFormat(series.format)
        return ordered.map { portal ->
            val host = portal.baseUrl.toHttpUrl().host.removePrefix("www.")
            val link = series.officialLinks.firstOrNull { it.url.onDomain(host) }
            val requirement = when (portal.id) {
                "webtoon", "mangaplus", "globalcomix" -> AccessRequirement.FREE_WEB
                "comikey", "tapas" -> AccessRequirement.WAIT_UNTIL_FREE
                else -> AccessRequirement.SUBSCRIPTION_OR_PAYWALL
            }
            listing(language, ProviderStatus.NO_PUBLIC_API,
                if (link == null) "Search ${portal.name} (availability unverified)" else "Open ${portal.name}",
                url = link?.url ?: SourceCatalog.buildSearchUrl(portal, series.title), access = requirement)
                .copy(providerName = portal.name)
        }.sortedByDescending { listing -> series.officialLinks.any { it.url == listing.directUrl } }
    }

    override suspend fun discoverChapters(series: MangaSeries, language: String) = portals(series, language).first()
}
