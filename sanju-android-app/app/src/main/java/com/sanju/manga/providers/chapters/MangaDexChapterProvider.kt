package com.sanju.manga.providers.chapters

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import com.sanju.manga.providers.metadata.MangaDexMetadataProvider
import org.json.JSONObject

class MangaDexChapterProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    ChapterAdapter(client, "mangadex", "MangaDex", 10, AccessRequirement.FREE_NATIVE, true) {
    private val metadata = MangaDexMetadataProvider(client)
    override fun probe() = get("https://api.mangadex.org/ping")

    override suspend fun searchSeriesMatches(query: String, formatFilter: SeriesFormat?, limit: Int): ProviderSearchSection {
        val result = metadata.searchMetadata(query, formatFilter, limit)
        return result.copy(providerId = id, providerName = name, isMetadataOnly = false,
            accessRequirement = accessRequirement,
            results = result.results.map { it.copy(discoveredByProviders = listOf(id)) })
    }

    override suspend fun discoverChapters(series: MangaSeries, language: String): ProviderChapterListing {
        var key = (series.mangadexId?.takeIf { it.isNotBlank() } ?: series.sourceIds[id])?.takeIf { it.isNotBlank() }
        if (key == null) {
            for (alias in (listOf(series.title) + series.altTitles).distinct().take(5)) {
                val result = searchSeriesMatches(alias)
                if (!result.status.isHealthy) return listing(language, result.status, result.statusMessage, ms = result.latencyMs)
                key = result.results.firstOrNull { it.matches(series) }?.mangadexId
                if (key != null) break
            }
        }
        val mdId = key ?: return listing(language, ProviderStatus.ONLINE, "No matching title")
        val direct = "https://mangadex.org/title".toHttpUrl().newBuilder().addPathSegment(mdId).build().toString()
        var latency = 0L
        val chapters = mutableListOf<RawChapter>()
        val pageLimit = 500
        val maxPages = 10
        var offset = 0

        for (pageIndex in 0 until maxPages) {
            val url = "https://api.mangadex.org/manga".toHttpUrl().newBuilder()
                .addPathSegment(mdId).addPathSegment("feed")
                .addQueryParameter("translatedLanguage[]", language)
                .addQueryParameter("includes[]", "scanlation_group")
                .addQueryParameter("contentRating[]", "safe")
                .addQueryParameter("contentRating[]", "suggestive")
                .addQueryParameter("includeEmptyPages", "0")
                .addQueryParameter("includeExternalUrl", "1")
                .addQueryParameter("includeFuturePublishAt", "0")
                .addQueryParameter("includeUnavailable", "0")
                .addQueryParameter("order[chapter]", "asc")
                .addQueryParameter("limit", pageLimit.toString())
                .addQueryParameter("offset", offset.toString())
                .build()
            val response = execute(get(url.toString()))
            latency += response.ms
            if (response !is HttpOutcome.Success) {
                if (chapters.isEmpty()) return failure(language, response, direct)
                return listing(language, ProviderStatus.DEGRADED, response.toProviderStatus().second, chapters, direct, ms = latency)
            }
            val json = JSONObject(response.body)
            val data = json.getJSONArray("data")
            chapters += data.objects().mapNotNull { parseMangaDexChapter(it, language) }
            offset += pageLimit
            if (data.length() == 0 || offset >= json.optInt("total", offset)) break
        }
        return listing(language, ProviderStatus.ONLINE, chapters = chapters, url = direct, ms = latency,
            access = chapters.minByOrNull { it.accessRequirement.ordinal }?.accessRequirement ?: accessRequirement)
    }

    private fun parseMangaDexChapter(obj: JSONObject, fallbackLang: String): RawChapter? {
        val id = obj.optStringOrNull("id") ?: return null
        val attrs = obj.optJSONObject("attributes") ?: return null

        val chapterRaw = attrs.optStringOrNull("chapter")
        val chapterNumber = parseChapterNumberSafe(chapterRaw)
        val volume = attrs.optStringOrNull("volume")
        val title = attrs.optStringOrNull("title").orEmpty()
        val language = attrs.optStringOrNull("translatedLanguage") ?: fallbackLang
        val pages = attrs.optInt("pages", 0)
        val externalUrl = ensureHttps(attrs.optStringOrNull("externalUrl")).takeIf { it.isNotEmpty() && pages == 0 }
        if (pages <= 0 && externalUrl == null) return null
        val publishedAt = attrs.optStringOrNull("publishAt")
            ?: attrs.optStringOrNull("readableAt")
            ?: ""

        var groupName = ""
        val rels = obj.optJSONArray("relationships")
        if (rels != null) {
            for (i in 0 until rels.length()) {
                val rel = rels.optJSONObject(i) ?: continue
                if (rel.optStringOrNull("type") == "scanlation_group") {
                    val name = rel.optJSONObject("attributes")?.optStringOrNull("name")
                    if (!name.isNullOrBlank()) {
                        groupName = name
                        break
                    }
                }
            }
        }

        val resolvedSource = if (externalUrl != null) {
            inferHostLabel(externalUrl) ?: "Official Portal"
        } else {
            "MangaDex"
        }
        val resolvedGroup = groupName.ifBlank {
            if (externalUrl != null) resolvedSource else "Independent Group"
        }

        return RawChapter(
            id = id,
            chapterNumberRaw = chapterRaw,
            chapterNumber = chapterNumber,
            volume = volume,
            title = title,
            language = language,
            groupName = resolvedGroup,
            pageCount = pages,
            externalUrl = externalUrl,
            publishedAt = publishedAt,
            sourceName = resolvedSource,
            providerId = this.id,
            accessRequirement = if (externalUrl != null && pages == 0) AccessRequirement.FREE_WEB else AccessRequirement.FREE_NATIVE
        )
    }
}
