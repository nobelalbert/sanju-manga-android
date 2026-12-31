package com.sanju.manga.providers.metadata

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONArray
import java.util.Locale

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

class AniListMetadataProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    CatalogAdapter(client, "anilist", "AniList", 10) {
    companion object {
        private const val ANILIST_GRAPHQL = "https://graphql.anilist.co"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val ANILIST_PAGE_QUERY = """
            query (${'$'}search: String, ${'$'}page: Int, ${'$'}perPage: Int, ${'$'}sort: [MediaSort], ${'$'}country: CountryCode) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                media(type: MANGA, isAdult: false, search: ${'$'}search, sort: ${'$'}sort, countryOfOrigin: ${'$'}country) {
                  id
                  title { english romaji native }
                  synonyms
                  countryOfOrigin
                  status
                  description(asHtml: false)
                  chapters
                  averageScore
                  startDate { year }
                  genres
                  tags { name isAdult }
                  coverImage { large extraLarge }
                  staff(perPage: 12) {
                    edges {
                      role
                      node { name { full } }
                    }
                  }
                  externalLinks { site url type language }
                }
              }
            }
        """.trimIndent()

        private val ANILIST_BY_ID_QUERY = """
            query (${'$'}id: Int) {
              Media(isAdult: false, id: ${'$'}id, type: MANGA) {
                id
                title { english romaji native }
                synonyms
                countryOfOrigin
                status
                description(asHtml: false)
                chapters
                averageScore
                startDate { year }
                genres
                tags { name isAdult }
                coverImage { large extraLarge }
                staff(perPage: 12) {
                  edges {
                    role
                    node { name { full } }
                  }
                }
                externalLinks { site url type language }
              }
            }
        """.trimIndent()
    }

    private fun graph(document: String, variables: JSONObject) = Request.Builder().url(ANILIST_GRAPHQL)
        .post(JSONObject().put("query", document).put("variables", variables).toString().toRequestBody(JSON_MEDIA_TYPE)).build()

    override fun request(query: String?, format: SeriesFormat?, trending: Boolean, offset: Int, limit: Int): Request {
        val sort = if (query != null) "SEARCH_MATCH" else if (trending) "TRENDING_DESC" else "POPULARITY_DESC"
        val country = when (format) {
            SeriesFormat.MANGA -> "JP"
            SeriesFormat.MANHWA -> "KR"
            SeriesFormat.MANHUA -> "CN"
            else -> null
        }
        return graph(ANILIST_PAGE_QUERY, JSONObject().put("search", query).put("page", offset / limit + 1)
            .put("perPage", limit).put("country", country).put("sort", JSONArray().put(sort)))
    }

    override fun parse(body: String) = JSONObject(body).getJSONObject("data").getJSONObject("Page")
        .getJSONArray("media").objects().mapNotNull(::parseAniListSeries)

    override suspend fun enrichMetadata(series: MangaSeries): MangaSeries? {
        val key = series.anilistId ?: series.sourceIds[id]?.toIntOrNull() ?: return super.enrichMetadata(series)
        val result = execute(graph(ANILIST_BY_ID_QUERY, JSONObject().put("id", key))) as? HttpOutcome.Success ?: return null
        return JSONObject(result.body).optJSONObject("data")?.optJSONObject("Media")?.let(::parseAniListSeries)
    }

    private fun parseAniListSeries(obj: JSONObject): MangaSeries? {
        val id = obj.optIntOrNull("id") ?: return null
        val titleObj = obj.optJSONObject("title")
        val english = titleObj?.optStringOrNull("english")
        val romaji = titleObj?.optStringOrNull("romaji")
        val native = titleObj?.optStringOrNull("native")

        val displayTitle = english ?: romaji ?: native ?: return null
        val rawAlts = mutableListOf<String>()
        if (romaji != null) rawAlts.add(romaji)
        if (native != null) rawAlts.add(native)
        rawAlts.addAll(obj.optJSONArray("synonyms").toStringList())

        val altTitles = rawAlts
            .filter { !it.equals(displayTitle, ignoreCase = true) }
            .distinctBy { normalizeTitle(it) }


        val tags = mutableListOf<String>()
        tags.addAll(obj.optJSONArray("genres").toStringList())
        val tagArray = obj.optJSONArray("tags")
        if (tagArray != null) {
            for (i in 0 until tagArray.length()) {
                val tagObj = tagArray.optJSONObject(i) ?: continue
                if (tagObj.optBoolean("isAdult", false)) continue
                tagObj.optStringOrNull("name")?.let { tags.add(it) }
            }
        }

        val country = obj.optStringOrNull("countryOfOrigin")
        val format = SeriesFormat.fromOrigin(
            originalLanguage = null,
            countryOfOrigin = country,
            tags = tags
        )

        val coverObj = obj.optJSONObject("coverImage")
        val coverUrl = ensureHttps(
            coverObj?.optStringOrNull("extraLarge") ?: coverObj?.optStringOrNull("large")
        )

        val avgScore = obj.optIntOrNull("averageScore")
        val rating = avgScore?.let { (it / 10.0).coerceIn(0.0, 10.0) }
        val year = obj.optJSONObject("startDate")?.optIntOrNull("year")
        val totalChapters = obj.optIntOrNull("chapters")

        val credits = obj.optJSONObject("staff")?.optJSONArray("edges").objects()
        fun staff(role: String) = credits.filter { it.optString("role").contains(role, true) }
            .mapNotNull { it.optJSONObject("node")?.optJSONObject("name")?.optStringOrNull("full") }
            .distinct().joinToString()
        val officialLinks = extractAniListOfficialLinks(obj.optJSONArray("externalLinks"))

        return MangaSeries(
            id = "anilist:$id",
            mangadexId = null,
            anilistId = id,
            title = displayTitle,
            altTitles = altTitles,
            coverUrl = coverUrl,
            format = format,
            status = formatStatus(obj.optStringOrNull("status")),
            author = staff("Story"),
            artist = staff("Art"),
            sourceIds = mapOf("anilist" to id.toString()),
            discoveredByProviders = listOf("anilist"),
            description = cleanDescription(obj.optStringOrNull("description").orEmpty()),
            tags = tags.distinctBy { it.lowercase(Locale.ROOT) },
            rating = rating,
            year = year,
            primarySource = "AniList",
            officialLinks = officialLinks,
            totalChaptersHint = totalChapters
        )
    }

    private fun extractAniListOfficialLinks(linksArray: JSONArray?): List<OfficialLink> {
        if (linksArray == null) return emptyList()
        val result = mutableListOf<OfficialLink>()
        for (i in 0 until linksArray.length()) {
            val linkObj = linksArray.optJSONObject(i) ?: continue
            val url = ensureHttps(linkObj.optStringOrNull("url"))
            if (url.isEmpty()) continue

            val host = extractHost(url) ?: continue
            if (IGNORED_LINK_HOSTS.any { host == it || host.endsWith(".$it") }) continue

            val site = linkObj.optStringOrNull("site")
            val linkType = linkObj.optStringOrNull("type")
            val language = linkObj.optStringOrNull("language")

            val knownLabel = inferHostLabel(url)
            val isOfficialReader = knownLabel != null ||
                linkType.equals("STREAMING", ignoreCase = true) ||
                (site != null && (site.contains("Official", ignoreCase = true) ||
                    site.contains("Manga", ignoreCase = true) ||
                    site.contains("Webtoon", ignoreCase = true)))

            if (!isOfficialReader) continue
            if (language != null &&
                !language.equals("English", ignoreCase = true) &&
                knownLabel == null
            ) {
                continue
            }

            val label = knownLabel ?: site ?: host
            result.add(OfficialLink(sourceName = label, url = url))
        }
        return result.distinctBy { it.url.lowercase(Locale.ROOT) }
    }
}
