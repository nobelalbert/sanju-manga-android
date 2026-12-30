package com.sanju.manga.data

import com.sanju.manga.model.ChapterPages
import com.sanju.manga.model.ImportedTitle
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.model.OfficialLink
import com.sanju.manga.model.RawChapter
import com.sanju.manga.model.SeriesFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

class MangaRepository(val client: OkHttpClient = defaultClient()) {

    companion object {
        private const val USER_AGENT = "SanjuReader/1.0.0 (Android; BankingSafe)"
        private const val MANGADEX_API = "https://api.mangadex.org"
        private const val MANGADEX_UPLOADS = "https://uploads.mangadex.org"
        private const val ANILIST_GRAPHQL = "https://graphql.anilist.co"
        private const val JIKAN_API = "https://api.jikan.moe/v4"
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
                  staff(perPage: 3) {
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
              Media(id: ${'$'}id, type: MANGA) {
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
                staff(perPage: 3) {
                  edges {
                    role
                    node { name { full } }
                  }
                }
                externalLinks { site url type language }
              }
            }
        """.trimIndent()

        private val OFFICIAL_HOST_LABELS = listOf(
            "mangaplus.shueisha.co.jp" to "MANGA Plus",
            "webtoons.com" to "WEBTOON",
            "tapas.io" to "Tapas",
            "viz.com" to "VIZ / Shonen Jump",
            "comikey.com" to "Comikey",
            "globalcomix.com" to "GlobalComix",
            "kmanga.kodansha.com" to "K MANGA",
            "kodansha.us" to "Kodansha",
            "tappytoon.com" to "Tappytoon",
            "manta.net" to "Manta",
            "lezhinus.com" to "Lezhin",
            "pocketcomics.com" to "Pocket Comics",
            "yenpress.com" to "Yen Press",
            "sevenseasentertainment.com" to "Seven Seas",
            "bookwalker.jp" to "BOOK☆WALKER",
            "global.bookwalker.jp" to "BOOK☆WALKER",
            "azuki.co" to "Azuki",
            "inkr.com" to "INKR",
            "manga-up.com" to "Manga UP!",
            "square-enix-books.com" to "Square Enix"
        )

        private val IGNORED_LINK_HOSTS = setOf(
            "twitter.com",
            "x.com",
            "instagram.com",
            "facebook.com",
            "youtube.com",
            "youtu.be",
            "tiktok.com",
            "reddit.com",
            "discord.gg",
            "discord.com",
            "anilist.co",
            "myanimelist.net",
            "mangaupdates.com",
            "kitsu.io",
            "kitsu.app",
            "anime-planet.com"
        )

        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val MULTI_NEWLINE_REGEX = Regex("\\n{3,}")
        private val NUMBER_EXTRACT_REGEX = Regex("(\\d+(?:\\.\\d+)?)")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val original = chain.request()
                val builder = original.newBuilder()
                    .header("User-Agent", USER_AGENT)
                if (original.header("Accept") == null) {
                    builder.header("Accept", "application/json")
                }
                chain.proceed(builder.build())
            }
            .build()

        val shared: MangaRepository by lazy { MangaRepository() }
    }

    suspend fun discover(
        formatFilter: SeriesFormat? = null,
        trendingOnly: Boolean = false,
        offset: Int = 0,
        limit: Int = 24
    ): List<MangaSeries> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 50)
        val safeOffset = offset.coerceAtLeast(0)
        val page = (safeOffset / safeLimit) + 1

        if (trendingOnly) {
            val (mdList, alList) = coroutineScope {
                val mdDeferred = async {
                    fetchMangaDexList(
                        query = null,
                        formatFilter = formatFilter,
                        trendingOnly = true,
                        offset = safeOffset,
                        limit = safeLimit
                    )
                }
                val alDeferred = async {
                    fetchAniListPage(
                        query = null,
                        formatFilter = formatFilter,
                        sort = "TRENDING_DESC",
                        page = page,
                        perPage = safeLimit
                    )
                }
                mdDeferred.await() to alDeferred.await()
            }

            val merged = mergeSeriesLists(mdList, alList, formatFilter, safeLimit)
            if (merged.isNotEmpty()) return@withContext merged
        } else {
            val mdList = fetchMangaDexList(
                query = null,
                formatFilter = formatFilter,
                trendingOnly = false,
                offset = safeOffset,
                limit = safeLimit
            )
            if (mdList.isNotEmpty()) return@withContext mdList

            val alFallback = fetchAniListPage(
                query = null,
                formatFilter = formatFilter,
                sort = "POPULARITY_DESC",
                page = page,
                perPage = safeLimit
            )
            if (alFallback.isNotEmpty()) return@withContext alFallback
        }

        fetchJikanTop(formatFilter = formatFilter, page = page, limit = safeLimit)
    }

    suspend fun searchUnified(
        query: String,
        formatFilter: SeriesFormat? = null,
        limit: Int = 24
    ): List<MangaSeries> = withContext(Dispatchers.IO) {
        val cleanedQuery = query.trim()
        val safeLimit = limit.coerceIn(1, 50)
        if (cleanedQuery.isEmpty()) {
            return@withContext discover(formatFilter = formatFilter, limit = safeLimit)
        }

        val (mdList, alList) = coroutineScope {
            val mdDeferred = async {
                fetchMangaDexList(
                    query = cleanedQuery,
                    formatFilter = formatFilter,
                    trendingOnly = false,
                    offset = 0,
                    limit = safeLimit
                )
            }
            val alDeferred = async {
                fetchAniListPage(
                    query = cleanedQuery,
                    formatFilter = formatFilter,
                    sort = "SEARCH_MATCH",
                    page = 1,
                    perPage = safeLimit
                )
            }
            mdDeferred.await() to alDeferred.await()
        }

        val merged = mergeSeriesLists(mdList, alList, formatFilter, safeLimit)
        if (merged.isNotEmpty()) return@withContext merged

        fetchJikanSearch(query = cleanedQuery, formatFilter = formatFilter, limit = safeLimit)
    }

    suspend fun loadSeriesDetails(series: MangaSeries): MangaSeries = withContext(Dispatchers.IO) {
        var current = series

        // 1. Resolve MangaDex ID if missing
        if (current.mangadexId == null) {
            val resolvedMd = resolveMangaDexMatch(current)
            if (resolvedMd != null) {
                current = enrichSeries(primary = resolvedMd, secondary = current)
            }
        }

        // 2. Fetch full MangaDex detail payload if we have a MangaDex ID
        val mdId = current.mangadexId
        if (mdId != null) {
            val detailedMd = fetchMangaDexById(mdId)
            if (detailedMd != null) {
                current = enrichSeries(primary = detailedMd, secondary = current)
            }
        }

        // 3. Enrich with AniList metadata, rating & licensed official reader links
        if (current.anilistId == null || current.rating == null || current.officialLinks.size < 2) {
            val existingAnilistId = current.anilistId
            val alMatch = if (existingAnilistId != null) {
                fetchAniListById(existingAnilistId)
            } else {
                findBestMatch(
                    targetTitle = current.title,
                    targetAltTitles = current.altTitles,
                    preferredFormat = current.format,
                    candidates = fetchAniListPage(
                        query = current.title,
                        formatFilter = null,
                        sort = "SEARCH_MATCH",
                        page = 1,
                        perPage = 8
                    )
                )
            }
            if (alMatch != null) {
                current = enrichSeries(primary = current, secondary = alMatch)
            }
        }

        current
    }

    suspend fun fetchRawChapters(
        series: MangaSeries,
        language: String = "en"
    ): List<RawChapter> = withContext(Dispatchers.IO) {
        val mdId = series.mangadexId ?: loadSeriesDetails(series).mangadexId ?: return@withContext emptyList()
        val chapters = mutableListOf<RawChapter>()
        val pageLimit = 500
        val maxPages = 10
        var offset = 0

        for (pageIndex in 0 until maxPages) {
            val url = "$MANGADEX_API/manga/$mdId/feed".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("translatedLanguage[]", language)
                ?.addQueryParameter("includes[]", "scanlation_group")
                ?.addQueryParameter("contentRating[]", "safe")
                ?.addQueryParameter("contentRating[]", "suggestive")
                ?.addQueryParameter("includeEmptyPages", "0")
                ?.addQueryParameter("includeExternalUrl", "1")
                ?.addQueryParameter("includeFuturePublishAt", "0")
                ?.addQueryParameter("includeUnavailable", "0")
                ?.addQueryParameter("order[chapter]", "asc")
                ?.addQueryParameter("limit", pageLimit.toString())
                ?.addQueryParameter("offset", offset.toString())
                ?.build() ?: break

            val json = executeGetJson(url.toString()) ?: break
            val data = json.optJSONArray("data") ?: break
            val total = json.optInt("total", data.length())

            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                parseMangaDexChapter(obj, language)?.let { chapters.add(it) }
            }

            offset += pageLimit
            if (offset >= total || data.length() == 0) break
        }

        chapters
    }

    suspend fun fetchChapterPages(chapterId: String): ChapterPages = withContext(Dispatchers.IO) {
        if (chapterId.isBlank()) {
            return@withContext ChapterPages(chapterId, emptyList(), emptyList())
        }
        val json = executeGetJson("$MANGADEX_API/at-home/server/$chapterId")
            ?: return@withContext ChapterPages(chapterId, emptyList(), emptyList())

        val baseUrl = ensureHttps(json.optStringOrNull("baseUrl")).trimEnd('/')
        val chapterObj = json.optJSONObject("chapter")
            ?: return@withContext ChapterPages(chapterId, emptyList(), emptyList())
        val hash = chapterObj.optStringOrNull("hash")
            ?: return@withContext ChapterPages(chapterId, emptyList(), emptyList())

        if (baseUrl.isEmpty()) {
            return@withContext ChapterPages(chapterId, emptyList(), emptyList())
        }

        val dataFiles = chapterObj.optJSONArray("data").toStringList()
        val dataSaverFiles = chapterObj.optJSONArray("dataSaver").toStringList()

        val pageUrls = dataFiles.map { file -> "$baseUrl/data/$hash/$file" }
        val dataSaverUrls = dataSaverFiles.map { file -> "$baseUrl/data-saver/$hash/$file" }

        ChapterPages(
            chapterId = chapterId,
            pageUrls = pageUrls,
            dataSaverUrls = dataSaverUrls
        )
    }

    suspend fun resolveImportedTitle(imported: ImportedTitle): MangaSeries? = withContext(Dispatchers.IO) {
        val cleaned = imported.title.trim()
        if (cleaned.isEmpty()) return@withContext null

        val results = searchUnified(cleaned, limit = 5)
        if (results.isEmpty()) return@withContext null

        val best = findBestMatch(
            targetTitle = cleaned,
            targetAltTitles = emptyList(),
            preferredFormat = null,
            candidates = results
        ) ?: results.first()

        val altUrl = ensureHttps(imported.altUrl)
        if (altUrl.isNotEmpty() && best.officialLinks.none { it.url.equals(altUrl, ignoreCase = true) }) {
            val label = imported.sourceHint?.takeIf { it.isNotBlank() } ?: inferHostLabel(altUrl) ?: "Imported Link"
            best.copy(officialLinks = mergeOfficialLinks(best.officialLinks, listOf(OfficialLink(label, altUrl))))
        } else {
            best
        }
    }

    // -------------------------------------------------------------------------
    // MangaDex v5 API
    // -------------------------------------------------------------------------

    private fun fetchMangaDexList(
        query: String?,
        formatFilter: SeriesFormat?,
        trendingOnly: Boolean,
        offset: Int,
        limit: Int
    ): List<MangaSeries> {
        val builder = "$MANGADEX_API/manga".toHttpUrlOrNull()?.newBuilder() ?: return emptyList()
        builder.addQueryParameter("includes[]", "cover_art")
        builder.addQueryParameter("includes[]", "author")
        builder.addQueryParameter("contentRating[]", "safe")
        builder.addQueryParameter("contentRating[]", "suggestive")
        builder.addQueryParameter("availableTranslatedLanguage[]", "en")
        builder.addQueryParameter("limit", limit.toString())
        builder.addQueryParameter("offset", offset.toString())

        if (!query.isNullOrBlank()) {
            builder.addQueryParameter("title", query)
            builder.addQueryParameter("order[relevance]", "desc")
        } else {
            builder.addQueryParameter("hasAvailableChapters", "true")
            if (trendingOnly) {
                builder.addQueryParameter("order[latestUploadedChapter]", "desc")
                builder.addQueryParameter("order[followedCount]", "desc")
            } else {
                builder.addQueryParameter("order[followedCount]", "desc")
            }
        }

        when (formatFilter) {
            SeriesFormat.MANHWA -> builder.addQueryParameter("originalLanguage[]", "ko")
            SeriesFormat.MANGA -> builder.addQueryParameter("originalLanguage[]", "ja")
            SeriesFormat.MANHUA -> {
                builder.addQueryParameter("originalLanguage[]", "zh")
                builder.addQueryParameter("originalLanguage[]", "zh-hk")
            }
            SeriesFormat.COMIC -> builder.addQueryParameter("originalLanguage[]", "en")
            null -> Unit
        }

        val json = executeGetJson(builder.build().toString()) ?: return emptyList()
        val data = json.optJSONArray("data") ?: return emptyList()
        val result = mutableListOf<MangaSeries>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            parseMangaDexSeries(item)?.let { result.add(it) }
        }
        return result
    }

    private fun fetchMangaDexById(mangaId: String): MangaSeries? {
        val url = "$MANGADEX_API/manga/$mangaId".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("includes[]", "cover_art")
            ?.addQueryParameter("includes[]", "author")
            ?.addQueryParameter("includes[]", "artist")
            ?.build() ?: return null

        val json = executeGetJson(url.toString()) ?: return null
        val data = json.optJSONObject("data") ?: return null
        return parseMangaDexSeries(data)
    }

    private fun resolveMangaDexMatch(series: MangaSeries): MangaSeries? {
        val primaryCandidates = fetchMangaDexList(
            query = series.title,
            formatFilter = null,
            trendingOnly = false,
            offset = 0,
            limit = 8
        )
        findBestMatch(series.title, series.altTitles, series.format, primaryCandidates)?.let { return it }

        val englishAlias = series.altTitles.firstOrNull { alias ->
            alias.isNotBlank() && alias.any { it in 'a'..'z' || it in 'A'..'Z' }
        }
        if (!englishAlias.isNullOrBlank()) {
            val aliasCandidates = fetchMangaDexList(
                query = englishAlias,
                formatFilter = null,
                trendingOnly = false,
                offset = 0,
                limit = 6
            )
            return findBestMatch(series.title, series.altTitles, series.format, aliasCandidates)
        }
        return null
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
                    "author", "artist" -> {
                        val name = relAttrs?.optStringOrNull("name")
                        if (!name.isNullOrBlank() && authorName.isBlank()) {
                            authorName = name
                        }
                    }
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
            format = format,
            status = status,
            author = authorName,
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

    private fun parseMangaDexChapter(obj: JSONObject, fallbackLang: String): RawChapter? {
        val id = obj.optStringOrNull("id") ?: return null
        val attrs = obj.optJSONObject("attributes") ?: return null

        val chapterRaw = attrs.optStringOrNull("chapter")
        val chapterNumber = parseChapterNumberSafe(chapterRaw)
        val volume = attrs.optStringOrNull("volume")
        val title = attrs.optStringOrNull("title").orEmpty()
        val language = attrs.optStringOrNull("translatedLanguage") ?: fallbackLang
        val pages = attrs.optInt("pages", 0)
        val externalUrl = ensureHttps(attrs.optStringOrNull("externalUrl")).ifEmpty { null }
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
            sourceName = resolvedSource
        )
    }

    // -------------------------------------------------------------------------
    // AniList GraphQL API
    // -------------------------------------------------------------------------

    private fun fetchAniListPage(
        query: String?,
        formatFilter: SeriesFormat?,
        sort: String,
        page: Int,
        perPage: Int
    ): List<MangaSeries> {
        val variables = JSONObject().apply {
            put("page", page.coerceAtLeast(1))
            put("perPage", perPage.coerceIn(1, 50))
            put("sort", JSONArray().put(sort))
            if (!query.isNullOrBlank()) {
                put("search", query)
            }
            when (formatFilter) {
                SeriesFormat.MANHWA -> put("country", "KR")
                SeriesFormat.MANGA -> put("country", "JP")
                SeriesFormat.MANHUA -> put("country", "CN")
                SeriesFormat.COMIC -> put("country", "US")
                null -> Unit
            }
        }

        val payload = JSONObject().apply {
            put("query", ANILIST_PAGE_QUERY)
            put("variables", variables)
        }

        val response = executePostJson(ANILIST_GRAPHQL, payload) ?: return emptyList()
        val mediaArray = response.optJSONObject("data")
            ?.optJSONObject("Page")
            ?.optJSONArray("media") ?: return emptyList()

        val result = mutableListOf<MangaSeries>()
        for (i in 0 until mediaArray.length()) {
            val item = mediaArray.optJSONObject(i) ?: continue
            parseAniListSeries(item)?.let { result.add(it) }
        }
        return result
    }

    private fun fetchAniListById(anilistId: Int): MangaSeries? {
        val variables = JSONObject().apply {
            put("id", anilistId)
        }
        val payload = JSONObject().apply {
            put("query", ANILIST_BY_ID_QUERY)
            put("variables", variables)
        }
        val response = executePostJson(ANILIST_GRAPHQL, payload) ?: return null
        val mediaObj = response.optJSONObject("data")?.optJSONObject("Media") ?: return null
        return parseAniListSeries(mediaObj)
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
            .take(10)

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

        var author = ""
        val staffEdges = obj.optJSONObject("staff")?.optJSONArray("edges")
        if (staffEdges != null) {
            for (i in 0 until staffEdges.length()) {
                val edge = staffEdges.optJSONObject(i) ?: continue
                val role = edge.optStringOrNull("role").orEmpty()
                val name = edge.optJSONObject("node")?.optJSONObject("name")?.optStringOrNull("full")
                if (!name.isNullOrBlank()) {
                    if (author.isBlank() || role.contains("Story", ignoreCase = true)) {
                        author = name
                        if (role.contains("Story", ignoreCase = true)) break
                    }
                }
            }
        }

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
            author = author,
            description = cleanDescription(obj.optStringOrNull("description").orEmpty()),
            tags = tags.distinctBy { it.lowercase(Locale.ROOT) }.take(12),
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

    // -------------------------------------------------------------------------
    // Jikan v4 Fallback API (MyAnimeList)
    // -------------------------------------------------------------------------

    private fun fetchJikanSearch(
        query: String,
        formatFilter: SeriesFormat?,
        limit: Int
    ): List<MangaSeries> {
        val builder = "$JIKAN_API/manga".toHttpUrlOrNull()?.newBuilder() ?: return emptyList()
        builder.addQueryParameter("q", query)
        builder.addQueryParameter("sfw", "true")
        builder.addQueryParameter("limit", limit.coerceIn(1, 25).toString())
        when (formatFilter) {
            SeriesFormat.MANHWA -> builder.addQueryParameter("type", "manhwa")
            SeriesFormat.MANGA -> builder.addQueryParameter("type", "manga")
            SeriesFormat.MANHUA -> builder.addQueryParameter("type", "manhua")
            SeriesFormat.COMIC, null -> Unit
        }
        return parseJikanList(executeGetJson(builder.build().toString()))
    }

    private fun fetchJikanTop(
        formatFilter: SeriesFormat?,
        page: Int,
        limit: Int
    ): List<MangaSeries> {
        val builder = "$JIKAN_API/top/manga".toHttpUrlOrNull()?.newBuilder() ?: return emptyList()
        builder.addQueryParameter("sfw", "true")
        builder.addQueryParameter("page", page.coerceAtLeast(1).toString())
        builder.addQueryParameter("limit", limit.coerceIn(1, 25).toString())
        when (formatFilter) {
            SeriesFormat.MANHWA -> builder.addQueryParameter("type", "manhwa")
            SeriesFormat.MANGA -> builder.addQueryParameter("type", "manga")
            SeriesFormat.MANHUA -> builder.addQueryParameter("type", "manhua")
            SeriesFormat.COMIC, null -> Unit
        }
        return parseJikanList(executeGetJson(builder.build().toString()))
    }

    private fun parseJikanList(json: JSONObject?): List<MangaSeries> {
        val data = json?.optJSONArray("data") ?: return emptyList()
        val result = mutableListOf<MangaSeries>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            parseJikanSeries(item)?.let { result.add(it) }
        }
        return result
    }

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

        val authors = obj.optJSONArray("authors")
        val author = authors?.optJSONObject(0)?.optStringOrNull("name").orEmpty()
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
            author = author,
            description = cleanDescription(obj.optStringOrNull("synopsis").orEmpty()),
            tags = tags.distinctBy { it.lowercase(Locale.ROOT) }.take(12),
            rating = score,
            year = year,
            primarySource = "MyAnimeList",
            officialLinks = emptyList(),
            totalChaptersHint = chapters
        )
    }

    // -------------------------------------------------------------------------
    // Merging, Matching & Helpers
    // -------------------------------------------------------------------------

    private fun mergeSeriesLists(
        primaryMd: List<MangaSeries>,
        secondaryAl: List<MangaSeries>,
        formatFilter: SeriesFormat?,
        limit: Int
    ): List<MangaSeries> {
        val usedAlIndices = HashSet<Int>()
        val merged = mutableListOf<MangaSeries>()

        for (md in primaryMd) {
            val mdKeys = titleKeys(md)
            var matchedIndex = -1

            // Prefer exact AniList ID match first
            if (md.anilistId != null) {
                matchedIndex = secondaryAl.indices.firstOrNull { idx ->
                    idx !in usedAlIndices && secondaryAl[idx].anilistId == md.anilistId
                } ?: -1
            }

            // Otherwise match via normalized title / altTitle overlap
            if (matchedIndex == -1) {
                for (idx in secondaryAl.indices) {
                    if (idx in usedAlIndices) continue
                    val alKeys = titleKeys(secondaryAl[idx])
                    if (mdKeys.any { it in alKeys }) {
                        matchedIndex = idx
                        break
                    }
                }
            }

            if (matchedIndex != -1) {
                usedAlIndices.add(matchedIndex)
                merged.add(enrichSeries(primary = md, secondary = secondaryAl[matchedIndex]))
            } else {
                merged.add(md)
            }
        }

        // Append remaining AniList entries (great for official-portal manhwa/manga)
        for (idx in secondaryAl.indices) {
            if (idx in usedAlIndices) continue
            val al = secondaryAl[idx]
            if (formatFilter != null && al.format != formatFilter) continue
            merged.add(al)
        }

        return merged.take(limit)
    }

    private fun enrichSeries(primary: MangaSeries, secondary: MangaSeries): MangaSeries {
        val mergedAlts = (primary.altTitles + secondary.altTitles + listOf(secondary.title))
            .filter { it.isNotBlank() && !it.equals(primary.title, ignoreCase = true) }
            .distinctBy { normalizeTitle(it) }
            .take(10)

        val bestDescription = when {
            primary.description.isBlank() -> secondary.description
            secondary.description.length > primary.description.length + 40 -> secondary.description
            else -> primary.description
        }

        return primary.copy(
            mangadexId = primary.mangadexId ?: secondary.mangadexId,
            anilistId = primary.anilistId ?: secondary.anilistId,
            altTitles = mergedAlts,
            coverUrl = primary.coverUrl.ifBlank { secondary.coverUrl },
            author = primary.author.ifBlank { secondary.author },
            description = bestDescription,
            tags = (primary.tags + secondary.tags).distinctBy { it.lowercase(Locale.ROOT) }.take(12),
            rating = primary.rating ?: secondary.rating,
            year = primary.year ?: secondary.year,
            officialLinks = mergeOfficialLinks(primary.officialLinks, secondary.officialLinks),
            totalChaptersHint = primary.totalChaptersHint ?: secondary.totalChaptersHint
        )
    }

    private fun mergeOfficialLinks(
        first: List<OfficialLink>,
        second: List<OfficialLink>
    ): List<OfficialLink> = (first + second).distinctBy { it.url.lowercase(Locale.ROOT) }

    private fun findBestMatch(
        targetTitle: String,
        targetAltTitles: List<String>,
        preferredFormat: SeriesFormat?,
        candidates: List<MangaSeries>
    ): MangaSeries? {
        if (candidates.isEmpty()) return null
        val normalizedTarget = normalizeTitle(targetTitle)
        val targetKeys = buildSet {
            if (normalizedTarget.isNotEmpty()) add(normalizedTarget)
            targetAltTitles.map(::normalizeTitle).filter { it.isNotEmpty() }.forEach(::add)
        }

        var bestCandidate: MangaSeries? = null
        var bestScore = 0

        for (candidate in candidates) {
            val candTitleNorm = normalizeTitle(candidate.title)
            val candKeys = titleKeys(candidate)
            var score = when {
                candTitleNorm == normalizedTarget && normalizedTarget.isNotEmpty() -> 100
                normalizedTarget.isNotEmpty() && normalizedTarget in candKeys -> 90
                candKeys.any { it in targetKeys } -> 80
                normalizedTarget.length >= 4 && (candTitleNorm.contains(normalizedTarget) || normalizedTarget.contains(candTitleNorm)) -> 55
                else -> 0
            }

            if (score > 0 && preferredFormat != null && candidate.format == preferredFormat) {
                score += 10
            }

            if (score > bestScore) {
                bestScore = score
                bestCandidate = candidate
            }
        }

        return if (bestScore >= 55) bestCandidate else null
    }

    private fun titleKeys(series: MangaSeries): Set<String> = buildSet {
        normalizeTitle(series.title).takeIf { it.isNotEmpty() }?.let(::add)
        series.altTitles.forEach { alt ->
            normalizeTitle(alt).takeIf { it.isNotEmpty() }?.let(::add)
        }
    }

    private fun normalizeTitle(raw: String): String {
        if (raw.isBlank()) return ""
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFKD)
        val ascii = decomposed.replace(DIACRITICS_REGEX, "")
        return NON_ALNUM_REGEX.replace(ascii.lowercase(Locale.ROOT), " ").trim()
    }

    private fun parseChapterNumberSafe(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        trimmed.toDoubleOrNull()?.let { return it }
        return NUMBER_EXTRACT_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    }

    private fun cleanDescription(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace("<br>", "\n", ignoreCase = true)
            .replace("<br/>", "\n", ignoreCase = true)
            .replace("<br />", "\n", ignoreCase = true)
            .replace(HTML_TAG_REGEX, "")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace("\r\n", "\n")
            .replace(MULTI_NEWLINE_REGEX, "\n\n")
            .trim()
    }

    private fun formatStatus(raw: String?): String = when (raw?.uppercase(Locale.ROOT)?.trim()) {
        "ONGOING", "RELEASING", "PUBLISHING" -> "Ongoing"
        "COMPLETED", "FINISHED" -> "Completed"
        "HIATUS", "ON HIATUS" -> "Hiatus"
        "CANCELLED", "DISCONTINUED" -> "Cancelled"
        "NOT_YET_RELEASED" -> "Upcoming"
        else -> "Ongoing"
    }

    private fun ensureHttps(url: String?): String {
        val trimmed = url?.trim().orEmpty()
        return when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            else -> ""
        }
    }

    private fun extractHost(url: String): String? = try {
        URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.")
    } catch (_: Exception) {
        null
    }

    private fun inferHostLabel(url: String): String? {
        val host = extractHost(url) ?: return null
        return OFFICIAL_HOST_LABELS.firstOrNull { (domain, _) ->
            host == domain || host.endsWith(".$domain")
        }?.second
    }

    // -------------------------------------------------------------------------
    // HTTP + JSON utilities
    // -------------------------------------------------------------------------

    private fun executeGetJson(url: String): JSONObject? {
        if (!url.startsWith("https://", ignoreCase = true)) return null
        return try {
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                JSONObject(body)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun executePostJson(url: String, payload: JSONObject): JSONObject? {
        if (!url.startsWith("https://", ignoreCase = true)) return null
        return try {
            val body = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
            val request = Request.Builder()
                .url(url)
                .post(body)
                .header("Content-Type", "application/json")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val responseBody = response.body?.string() ?: return null
                JSONObject(responseBody)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = optString(key).trim()
        return value.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun JSONObject.optIntOrNull(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        val raw = opt(key)
        return when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        }
    }

    private fun JSONObject.firstNonEmptyString(): String? {
        val keys = keys()
        while (keys.hasNext()) {
            val candidate = optStringOrNull(keys.next())
            if (candidate != null) return candidate
        }
        return null
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val list = ArrayList<String>(length())
        for (i in 0 until length()) {
            if (isNull(i)) continue
            val value = optString(i).trim()
            if (value.isNotEmpty() && !value.equals("null", ignoreCase = true)) {
                list.add(value)
            }
        }
        return list
    }
}
