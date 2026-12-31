package com.sanju.manga.providers.metadata

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

class KitsuMetadataProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    CatalogAdapter(client, "kitsu", "Kitsu", 40) {
    override fun request(query: String?, format: SeriesFormat?, trending: Boolean, offset: Int, limit: Int): Request {
        val url = "https://kitsu.io/api/edge/manga".toHttpUrl().newBuilder()
            .addQueryParameter("page[limit]", limit.coerceAtMost(20).toString())
            .addQueryParameter("page[offset]", offset.toString())
        if (query != null) url.addQueryParameter("filter[text]", query)
        else url.addQueryParameter("sort", "-userCount")
        return get(url.build().toString(), "application/vnd.api+json")
    }

    override fun parse(body: String) = JSONObject(body).getJSONArray("data").objects().mapNotNull { item ->
        val key = item.optStringOrNull("id") ?: return@mapNotNull null
        val attrs = item.optJSONObject("attributes") ?: return@mapNotNull null
        if (attrs.optBoolean("nsfw")) return@mapNotNull null
        val titles = attrs.optJSONObject("titles")
        val names = listOfNotNull(attrs.optStringOrNull("canonicalTitle")) +
            listOf("en", "en_jp", "ja_jp").mapNotNull { titles?.optStringOrNull(it) } +
            attrs.optJSONArray("abbreviatedTitles").toStringList()
        val title = names.firstOrNull() ?: return@mapNotNull null
        val poster = attrs.optJSONObject("posterImage")
        val subtype = attrs.optStringOrNull("subtype") ?: attrs.optString("mangaType")
        MangaSeries(id = "$id:$key", title = title, altTitles = names.distinct().drop(1),
            coverUrl = ensureHttps(poster?.optStringOrNull("large") ?: poster?.optStringOrNull("medium")),
            format = SeriesFormat.entries.find { it.name.equals(subtype, true) } ?: SeriesFormat.MANGA,
            status = formatStatus(attrs.optStringOrNull("status")),
            description = cleanDescription(attrs.optStringOrNull("synopsis").orEmpty()),
            rating = attrs.optDouble("averageRating").takeIf { it.isFinite() }?.let { (it / 10).coerceIn(0.0, 10.0) },
            totalChaptersHint = attrs.optIntOrNull("chapterCount"), primarySource = name,
            sourceIds = mapOf(id to key), discoveredByProviders = listOf(id))
    }
}
