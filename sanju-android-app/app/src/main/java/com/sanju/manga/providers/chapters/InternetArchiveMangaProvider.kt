package com.sanju.manga.providers.chapters

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

class InternetArchiveMangaProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    ChapterAdapter(client, "internet_archive", "Internet Archive", 30, AccessRequirement.FREE_WEB,
        note = "Searches open-access and legally archived comics/manga on Internet Archive.") {
    private fun request(query: String, limit: Int): Request {
        val title = query.replace(Regex("""[^\p{L}\p{N}\s]"""), " ").trim()
        val filter = "title:(\"$title\") AND mediatype:texts AND NOT access-restricted-item:true " +
            "AND (licenseurl:http\\://creativecommons.org/* OR licenseurl:https\\://creativecommons.org/* OR rights:\"Public Domain\")"
        val url = "https://archive.org/advancedsearch.php".toHttpUrl().newBuilder()
            .addQueryParameter("q", filter).addQueryParameter("rows", limit.coerceIn(1, 100).toString())
            .addQueryParameter("output", "json")
        listOf("identifier", "title", "creator", "date", "downloads").forEach { url.addQueryParameter("fl[]", it) }
        return get(url.build().toString())
    }

    override fun probe() = request("comics", 1)

    private fun documents(body: String) = JSONObject(body).getJSONObject("response").getJSONArray("docs").objects()
        .filter { it.optString("identifier").matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")) && !it.isNull("title") }

    private fun details(key: String) = "https://archive.org/details/$key"

    override suspend fun searchSeriesMatches(query: String, formatFilter: SeriesFormat?, limit: Int) =
        section(execute(request(query, limit))) { body ->
            documents(body).map { doc ->
                val key = doc.getString("identifier")
                MangaSeries("$id:$key", title = doc.getString("title"), primarySource = name,
                    format = SeriesFormat.COMIC, coverUrl = "https://archive.org/services/img/$key",
                    author = doc.optJSONArray("creator")?.toStringList()?.joinToString() ?: doc.optStringOrNull("creator").orEmpty(),
                    year = doc.optString("date").take(4).toIntOrNull(), sourceIds = mapOf(id to key),
                    discoveredByProviders = listOf(id), officialLinks = listOf(OfficialLink(name, details(key))))
            }.filter { formatFilter == null || it.format == formatFilter }
        }

    override suspend fun discoverChapters(series: MangaSeries, language: String): ProviderChapterListing {
        val response = execute(request(series.title, 50))
        if (response !is HttpOutcome.Success) return failure(language, response)
        val chapters = documents(response.body).mapNotNull { doc ->
            val key = doc.getString("identifier")
            val title = doc.getString("title")
            if (key != series.sourceIds[id] && !title.equals(series.title, true) &&
                !(title.startsWith(series.title, true) && episodeNumber(title.drop(series.title.length).trim()) != null))
                return@mapNotNull null
            val number = episodeNumber(title)
            RawChapter("$id:$key", number, number?.toDoubleOrNull(), null, title, "und", name,
                0, details(key), doc.optStringOrNull("date").orEmpty(), name, id, accessRequirement)
        }
        return listing("und", ProviderStatus.ONLINE, chapters = chapters, url = chapters.firstOrNull()?.externalUrl, ms = response.ms)
    }
}
