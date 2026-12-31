package com.sanju.manga.providers.metadata

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.util.Locale

class JikanMetadataProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    CatalogAdapter(client, "jikan", "Jikan", 30) {
    override fun request(query: String?, format: SeriesFormat?, trending: Boolean, offset: Int, limit: Int): Request {
        val size = limit.coerceAtMost(25)
        val endpoint = if (query == null) "top/manga" else "manga"
        val url = "https://api.jikan.moe/v4/$endpoint".toHttpUrl().newBuilder()
            .addQueryParameter("sfw", "true").addQueryParameter("limit", size.toString())
            .addQueryParameter("page", (1 + offset / size).toString())
        if (query != null) url.addQueryParameter("q", query)
        else if (trending) url.addQueryParameter("filter", "bypopularity")
        if (format != null && format != SeriesFormat.COMIC) url.addQueryParameter("type", format.name.lowercase())
        return get(url.build().toString())
    }

    override fun parse(body: String) = JSONObject(body).getJSONArray("data").objects().mapNotNull(::parseJikanSeries)

    private fun parseJikanSeries(obj: JSONObject): MangaSeries? {
        val malId = obj.optIntOrNull("mal_id") ?: return null
        val title = obj.optStringOrNull("title_english")
            ?: obj.optStringOrNull("title")
            ?: return null

        val rawAlts = mutableListOf<String>()
        obj.optStringOrNull("title")?.let { rawAlts.add(it) }
        obj.optStringOrNull("title_japanese")?.let { rawAlts.add(it) }
        rawAlts.addAll(obj.optJSONArray("title_synonyms").toStringList())
        val altTitles = rawAlts
            .filter { !it.equals(title, ignoreCase = true) }
            .distinctBy { normalizeTitle(it) }
            .take(8)

        val typeStr = obj.optStringOrNull("type").orEmpty()
        val tags = mutableListOf<String>()
        val genres = obj.optJSONArray("genres")
        if (genres != null) {
            for (i in 0 until genres.length()) {
                genres.optJSONObject(i)?.optStringOrNull("name")?.let { tags.add(it) }
            }
        }
        val themes = obj.optJSONArray("themes")
        if (themes != null) {
            for (i in 0 until themes.length()) {
                themes.optJSONObject(i)?.optStringOrNull("name")?.let { tags.add(it) }
            }
        }

        val format = when {
            typeStr.equals("Manhwa", ignoreCase = true) -> SeriesFormat.MANHWA
            typeStr.equals("Manhua", ignoreCase = true) -> SeriesFormat.MANHUA
            else -> SeriesFormat.fromOrigin(null, null, tags)
        }

        val images = obj.optJSONObject("images")
        val jpg = images?.optJSONObject("jpg")
        val coverUrl = ensureHttps(
            jpg?.optStringOrNull("large_image_url") ?: jpg?.optStringOrNull("image_url")
        )

        val authors = obj.optJSONArray("authors").objects()
        fun JSONObject.role() = optStringOrNull("role") ?: optString("position")
        val author = authors.firstOrNull { it.role().contains("story", true) }
            ?: authors.firstOrNull { !it.role().contains("art", true) }
        val artist = obj.optJSONArray("artists")?.optJSONObject(0)
            ?: authors.firstOrNull { it.role().contains("art", true) }
        val score = if (!obj.isNull("score")) obj.optDouble("score").takeIf { !it.isNaN() && it > 0.0 } else null
        val chapters = obj.optIntOrNull("chapters")
        val year = obj.optJSONObject("published")?.optJSONObject("prop")?.optJSONObject("from")?.optIntOrNull("year")

        return MangaSeries(
            id = "jikan:$malId",
            mangadexId = null,
            anilistId = null,
            title = title,
            altTitles = altTitles,
            coverUrl = coverUrl,
            format = format,
            status = formatStatus(obj.optStringOrNull("status")),
            author = author?.optStringOrNull("name").orEmpty(),
            artist = artist?.optStringOrNull("name").orEmpty(),
            sourceIds = mapOf("jikan" to malId.toString()),
            discoveredByProviders = listOf("jikan"),
            description = cleanDescription(obj.optStringOrNull("synopsis").orEmpty()),
            tags = tags.distinctBy { it.lowercase(Locale.ROOT) }.take(12),
            rating = score,
            year = year,
            primarySource = "MyAnimeList",
            officialLinks = emptyList(),
            totalChaptersHint = chapters
        )
    }
}
