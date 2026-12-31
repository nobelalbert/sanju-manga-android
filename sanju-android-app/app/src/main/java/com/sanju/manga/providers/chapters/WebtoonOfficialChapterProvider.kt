package com.sanju.manga.providers.chapters

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class WebtoonOfficialChapterProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    ChapterAdapter(client, "webtoon", "WEBTOON", 20, AccessRequirement.FREE_WEB,
        note = "Discovers freely available public WEBTOON episodes; Fast Pass episodes require official WEBTOON access.") {
    private val base = "https://www.webtoons.com/en/".toHttpUrl()
    override fun probe() = get(base.toString(), "text/html")

    override suspend fun searchSeriesMatches(query: String, formatFilter: SeriesFormat?, limit: Int): ProviderSearchSection {
        val url = base.newBuilder().addPathSegment("search").addQueryParameter("keyword", query).build()
        return section(execute(get(url.toString(), "text/html"))) { html ->
            val cards = Regex("""(?is)<a\b[^>]*?\bhref\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""")
            val titleTag = Regex("""(?is)<\w+[^>]*class=["'][^"']*(?:title|subj)[^"']*["'][^>]*>(.*?)</\w+>""")
            cards.findAll(html).mapNotNull { match ->
                val link = base.resolve(match.groupValues[1].replace("&amp;", "&")) ?: return@mapNotNull null
                if (!link.toString().onDomain("webtoons.com") || !link.encodedPath.endsWith("/list")) return@mapNotNull null
                val key = link.queryParameter("title_no") ?: return@mapNotNull null
                val card = match.groupValues[2]
                val title = cleanDescription(titleTag.find(card)?.groupValues?.get(1) ?: card)
                if (title.isBlank()) return@mapNotNull null
                MangaSeries("$id:$key", title = title, format = SeriesFormat.MANHWA, primarySource = name,
                    sourceIds = mapOf(id to link.toString()), discoveredByProviders = listOf(id),
                    officialLinks = listOf(OfficialLink(name, link.toString())))
            }.distinctBy { it.id }.filter { formatFilter == null || it.format == formatFilter }.take(limit).toList()
        }
    }

    override suspend fun discoverChapters(series: MangaSeries, language: String): ProviderChapterListing {
        val key = series.sourceIds[id]
        var direct = (listOfNotNull(key) + series.officialLinks.map { it.url }).firstOrNull {
            it.onDomain("webtoons.com") && it.toHttpUrl().queryParameter("title_no") != null
        }
        if (direct == null) {
            val search = searchSeriesMatches(series.title)
            if (!search.status.isHealthy) return listing(language, search.status, search.statusMessage)
            direct = search.results.firstOrNull {
                it.matches(series) || it.sourceIds[id]?.toHttpUrlOrNull()?.queryParameter("title_no") == key && key != null
            }?.sourceIds?.get(id) ?: return listing(language, ProviderStatus.ONLINE, "No matching title")
        }
        val link = direct.toHttpUrl()
        val lang = link.pathSegments.firstOrNull()?.ifEmpty { "en" } ?: "en"
        val rss = link.newBuilder().setPathSegment(link.pathSize - 1, "rss").query(null)
            .addQueryParameter("title_no", link.queryParameter("title_no")).build()
        val response = execute(get(rss.toString(), "application/rss+xml, application/xml"))
        if (response !is HttpOutcome.Success) return failure(lang, response, direct)
        val channel = try {
            feedRoot(response.body).children("channel").first()
        } catch (_: Exception) {
            return listing(lang, ProviderStatus.UNAVAILABLE, "Public RSS feed unavailable", url = direct)
        }
        val episodes = channel.children("item").mapNotNull { item ->
            val url = item.value("link").takeIf { it.onDomain("webtoons.com") } ?: return@mapNotNull null
            val title = item.value("title")
            val number = episodeNumber(title) ?: url.toHttpUrl().queryParameter("episode_no")
            RawChapter("$id:$url", number, number?.toDoubleOrNull(), null, title, lang, name, 0,
                url, item.value("pubDate"), name, id, accessRequirement)
        }
        return listing(lang, ProviderStatus.ONLINE, chapters = episodes, url = direct, ms = response.ms)
    }
}
