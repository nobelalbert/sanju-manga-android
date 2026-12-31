package com.sanju.manga.providers.metadata

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.util.Locale

class MangaDexMetadataProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    CatalogAdapter(client, "mangadex_meta", "MangaDex Metadata", 20) {
    companion object {
        private const val MANGADEX_API = "https://api.mangadex.org"
        private const val MANGADEX_UPLOADS = "https://uploads.mangadex.org"
    }

    override fun request(query: String?, format: SeriesFormat?, trending: Boolean, offset: Int, limit: Int): Request {
        val builder = "$MANGADEX_API/manga".toHttpUrl().newBuilder()
        builder.addQueryParameter("includes[]", "artist")
        builder.addQueryParameter("includes[]", "cover_art")
        builder.addQueryParameter("includes[]", "author")
        builder.addQueryParameter("contentRating[]", "safe")
        builder.addQueryParameter("contentRating[]", "suggestive")
        builder.addQueryParameter("limit", limit.toString())
        builder.addQueryParameter("offset", offset.toString())

        if (!query.isNullOrBlank()) {
            builder.addQueryParameter("title", query)
            builder.addQueryParameter("order[relevance]", "desc")
        } else {
            if (trending) {
                builder.addQueryParameter("order[latestUploadedChapter]", "desc")
                builder.addQueryParameter("order[followedCount]", "desc")
            } else {
                builder.addQueryParameter("order[followedCount]", "desc")
            }
        }

        when (format) {
            SeriesFormat.MANHWA -> builder.addQueryParameter("originalLanguage[]", "ko")
            SeriesFormat.MANGA -> builder.addQueryParameter("originalLanguage[]", "ja")
            SeriesFormat.MANHUA -> {
                builder.addQueryParameter("originalLanguage[]", "zh")
                builder.addQueryParameter("originalLanguage[]", "zh-hk")
            }
            SeriesFormat.COMIC -> builder.addQueryParameter("originalLanguage[]", "en")
            null -> Unit
        }

        return get(builder.build().toString())
    }

    override fun parse(body: String) = JSONObject(body).getJSONArray("data").objects().mapNotNull(::parseMangaDexSeries)

    override suspend fun enrichMetadata(series: MangaSeries): MangaSeries? {
        val key = series.mangadexId ?: series.sourceIds["mangadex"] ?: return super.enrichMetadata(series)
        val url = "$MANGADEX_API/manga".toHttpUrl().newBuilder().addPathSegment(key)
            .addQueryParameter("includes[]", "author").addQueryParameter("includes[]", "artist")
            .addQueryParameter("includes[]", "cover_art").build()
        val result = execute(get(url.toString())) as? HttpOutcome.Success ?: return null
        return JSONObject(result.body).optJSONObject("data")?.let(::parseMangaDexSeries)
    }

    private fun parseMangaDexSeries(obj: JSONObject): MangaSeries? {
        val id = obj.optStringOrNull("id") ?: return null
        val attrs = obj.optJSONObject("attributes") ?: return null

        val titleMap = attrs.optJSONObject("title")
        val englishTitle = titleMap?.optStringOrNull("en")
        val fallbackTitle = titleMap?.optStringOrNull("ja-ro")
            ?: titleMap?.optStringOrNull("ko-ro")
            ?: titleMap?.optStringOrNull("zh-ro")
            ?: titleMap?.firstNonEmptyString()

        val collectedAltTitles = mutableListOf<String>()
        var englishAltTitle: String? = null
        val altArray = attrs.optJSONArray("altTitles")
        if (altArray != null) {
            for (i in 0 until altArray.length()) {
                val entry = altArray.optJSONObject(i) ?: continue
                val enVal = entry.optStringOrNull("en")
                if (enVal != null && englishAltTitle == null) {
                    englishAltTitle = enVal
                }
                val keys = entry.keys()
                while (keys.hasNext()) {
                    val v = entry.optStringOrNull(keys.next())
                    if (v != null) collectedAltTitles.add(v)
                }
            }
        }

        val displayTitle = englishTitle ?: englishAltTitle ?: fallbackTitle ?: return null
        val allTitlesRaw = buildList {
            if (fallbackTitle != null) add(fallbackTitle)
            addAll(collectedAltTitles)
        }
        val altTitles = allTitlesRaw
            .filter { !it.equals(displayTitle, ignoreCase = true) }
            .distinctBy { normalizeTitle(it) }
            .take(10)

        val descObj = attrs.optJSONObject("description")
        val description = cleanDescription(
            descObj?.optStringOrNull("en")
                ?: descObj?.firstNonEmptyString()
                ?: ""
        )

        val tags = mutableListOf<String>()
        val tagsArray = attrs.optJSONArray("tags")
        if (tagsArray != null) {
            for (i in 0 until tagsArray.length()) {
                val tagAttrs = tagsArray.optJSONObject(i)?.optJSONObject("attributes") ?: continue
                val tagName = tagAttrs.optJSONObject("name")?.optStringOrNull("en")
                if (tagName != null) tags.add(tagName)
            }
        }

        val originalLanguage = attrs.optStringOrNull("originalLanguage")
        val format = SeriesFormat.fromOrigin(
            originalLanguage = originalLanguage,
            countryOfOrigin = null,
            tags = tags
        )

        val status = formatStatus(attrs.optStringOrNull("status"))
        val year = attrs.optIntOrNull("year")
        val lastChapterHint = attrs.optStringOrNull("lastChapter")?.toDoubleOrNull()?.toInt()

        var coverFileName: String? = null
        var authorName = ""
        var artistName = ""
        val rels = obj.optJSONArray("relationships")
        if (rels != null) {
            for (i in 0 until rels.length()) {
                val rel = rels.optJSONObject(i) ?: continue
                val relType = rel.optStringOrNull("type")
                val relAttrs = rel.optJSONObject("attributes")
                when (relType) {
                    "cover_art" -> {
                        if (coverFileName == null) {
                            coverFileName = relAttrs?.optStringOrNull("fileName")
                        }
                    }
                    "author" -> authorName = relAttrs?.optStringOrNull("name") ?: authorName
                    "artist" -> artistName = relAttrs?.optStringOrNull("name") ?: artistName
                }
            }
        }

        val coverUrl = if (!coverFileName.isNullOrBlank()) {
            "$MANGADEX_UPLOADS/covers/$id/$coverFileName.512.jpg"
        } else {
            ""
        }

        val linksObj = attrs.optJSONObject("links")
        val anilistId = linksObj?.optStringOrNull("al")?.toIntOrNull()
        val officialLinks = extractMangaDexOfficialLinks(linksObj)

        return MangaSeries(
            id = id,
            mangadexId = id,
            anilistId = anilistId,
            title = displayTitle,
            altTitles = altTitles,
            coverUrl = coverUrl,
            format = if (originalLanguage == "en") SeriesFormat.COMIC else format,
            status = status,
            author = authorName,
            artist = artistName,
            sourceIds = mapOf("mangadex" to id),
            discoveredByProviders = listOf("mangadex_meta"),
            description = description,
            tags = tags.distinctBy { it.lowercase(Locale.ROOT) }.take(12),
            rating = null,
            year = year,
            primarySource = "MangaDex",
            officialLinks = officialLinks,
            totalChaptersHint = lastChapterHint
        )
    }

    private fun extractMangaDexOfficialLinks(linksObj: JSONObject?): List<OfficialLink> {
        if (linksObj == null) return emptyList()
        val result = mutableListOf<OfficialLink>()
        val engtl = ensureHttps(linksObj.optStringOrNull("engtl"))
        if (engtl.isNotEmpty()) {
            val label = inferHostLabel(engtl) ?: "Official English"
            result.add(OfficialLink(sourceName = label, url = engtl))
        }
        val bw = linksObj.optStringOrNull("bw")
        if (!bw.isNullOrBlank()) {
            val bwUrl = if (bw.startsWith("http", ignoreCase = true)) {
                ensureHttps(bw)
            } else {
                "https://bookwalker.jp/$bw"
            }
            if (bwUrl.isNotEmpty()) {
                result.add(OfficialLink(sourceName = "BOOK☆WALKER", url = bwUrl))
            }
        }
        return result.distinctBy { it.url.lowercase(Locale.ROOT) }
    }

}
