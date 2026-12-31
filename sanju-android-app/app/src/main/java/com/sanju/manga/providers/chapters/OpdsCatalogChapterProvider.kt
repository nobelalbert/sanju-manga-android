package com.sanju.manga.providers.chapters

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.w3c.dom.Element

class OpdsCatalogChapterProvider(
    client: OkHttpClient = MangaRepository.defaultClient(),
    @Volatile var catalogUrl: String = ""
) : ChapterAdapter(client, "opds_custom", "OPDS", 15, AccessRequirement.FREE_NATIVE, true,
    "Configure an HTTPS OPDS / Komga / Kavita / Suwayomi URL in Sources") {
    override val apiLimitationNote: String?
        get() = if (UrlPolicy.isSafeHttpsUrl(catalogUrl)) null else super.apiLimitationNote

    override fun probe() = catalogUrl.takeIf(UrlPolicy::isSafeHttpsUrl)?.let { get(it, "application/atom+xml, application/xml") }

    private data class Entry(val series: MangaSeries, val chapter: RawChapter?, val feed: String?)

    private fun parse(response: HttpOutcome.Success): List<Entry> {
        val base = response.finalUrl.toHttpUrl()
        val root = feedRoot(response.body)
        require(root.localName == "feed")
        return root.children("entry").mapNotNull { item ->
            val title = item.value("title").ifBlank { return@mapNotNull null }
            val links = item.children("link")
            fun Element.href() = getAttribute("href").takeIf { it.isNotBlank() }?.let {
                base.resolve(it.replace("{pageNumber}", "%7BpageNumber%7D"))?.toString()?.takeIf(UrlPolicy::isSafeHttpsUrl)
            }
            fun Element.rel() = getAttribute("rel")
            val cover = links.firstOrNull { it.rel().startsWith("http://opds-spec.org/image") }?.href().orEmpty()
            val feed = links.firstOrNull { it.getAttribute("type").startsWith("application/atom") }?.href()
            val stream = links.firstOrNull { it.rel().endsWith("/stream") }
            val access = stream ?: links.firstOrNull {
                it.rel() in setOf("http://opds-spec.org/acquisition", "http://opds-spec.org/acquisition/open-access", "enclosure")
            } ?: links.firstOrNull { it.rel() == "alternate" && it.getAttribute("type").startsWith("text/html") }
            val url = access?.href()
            val key = item.value("id").ifBlank { feed ?: url ?: return@mapNotNull null }
            val series = MangaSeries("$id:$key", title = title, coverUrl = cover, primarySource = name,
                author = item.children("author").firstOrNull()?.value("name").orEmpty(),
                description = cleanDescription(item.value("summary")), sourceIds = mapOf(id to key), discoveredByProviders = listOf(id))
            val number = episodeNumber(title)
            val count = stream?.getAttributeNS("http://vaemendis.net/opds-pse/ns", "count")?.toIntOrNull()
                ?: stream?.getAttribute("pse:count")?.toIntOrNull() ?: 0
            val native = stream != null || access?.getAttribute("type")?.startsWith("image/") == true
            val chapter = url?.let {
                RawChapter("$id:$key", number, number?.toDoubleOrNull(), null, title,
                    item.value("language").ifBlank { root.getAttribute("xml:lang").ifBlank { "und" } },
                    name, if (native && stream == null) 1 else count, it, item.value("updated"), name, id,
                    if (native) accessRequirement else AccessRequirement.FREE_WEB)
            }
            Entry(series, chapter, feed)
        }
    }

    override suspend fun searchSeriesMatches(query: String, formatFilter: SeriesFormat?, limit: Int): ProviderSearchSection {
        val request = probe() ?: return section(ProviderStatus.NOT_CONFIGURED, apiLimitationNote.orEmpty())
        val response = execute(request)
        return section(response) {
            parse(response as HttpOutcome.Success).map { it.series }.filter {
                normalizeTitle(it.title).contains(normalizeTitle(query)) && (formatFilter == null || it.format == formatFilter)
            }.take(limit)
        }
    }

    override suspend fun discoverChapters(series: MangaSeries, language: String): ProviderChapterListing =
        try {
            discoverFeed(series, language)
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            listing(language, ProviderStatus.SERVER_ERROR, "Invalid OPDS feed")
        }

    private suspend fun discoverFeed(series: MangaSeries, language: String): ProviderChapterListing {
        val request = probe() ?: return listing(language, ProviderStatus.NOT_CONFIGURED, apiLimitationNote.orEmpty())
        val response = execute(request)
        if (response !is HttpOutcome.Success) return failure(language, response)
        val entries = parse(response).filter {
            it.series.matches(series) || (listOf(series.title) + series.altTitles).any { alias ->
                alias.isNotBlank() && it.series.title.startsWith(alias, true) &&
                    Regex("""(?i)^[\s:#-]*(?:ch(?:apter)?|vol(?:ume)?|ep(?:isode)?)?\.?\s*\d""")
                        .containsMatchIn(it.series.title.drop(alias.length))
            }
        }
        val nested = entries.firstNotNullOfOrNull { it.feed }
        val volumes = if (nested == null) entries else {
            val feed = execute(get(nested, "application/atom+xml, application/xml"))
            if (feed !is HttpOutcome.Success) return failure(language, feed)
            parse(feed)
        }
        val chapters = volumes.mapNotNull { it.chapter }.sortedByDescending { it.language == language }
        return listing(chapters.firstOrNull()?.language ?: language, ProviderStatus.ONLINE, chapters = chapters,
            url = nested ?: chapters.firstOrNull()?.externalUrl, ms = response.ms,
            access = chapters.minByOrNull { it.accessRequirement.ordinal }?.accessRequirement ?: accessRequirement)
    }
}
