package com.sanju.manga.data

import com.sanju.manga.model.MangaSource
import com.sanju.manga.model.SeriesFormat
import com.sanju.manga.model.SourceHealthState
import com.sanju.manga.model.SourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

object SourceCatalog {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    fun defaultSources(): List<MangaSource> = listOf(
        // Native APIs
        MangaSource(
            id = "mangadex",
            name = "MangaDex",
            subtitle = "Community-curated English reader & multi-language chapters",
            baseUrl = "https://mangadex.org",
            searchUrlTemplate = "https://mangadex.org/titles?q={query}",
            kind = SourceKind.NATIVE_API,
            specialty = "Manhwa & Manga",
            translationBadge = "Curated EN · Native",
            healthCheckUrl = "https://api.mangadex.org/ping"
        ),
        MangaSource(
            id = "anilist",
            name = "AniList Discovery",
            subtitle = "Rich metadata, scores, synonyms & licensed reader detection",
            baseUrl = "https://anilist.co",
            searchUrlTemplate = "https://anilist.co/search/manga?search={query}",
            kind = SourceKind.NATIVE_API,
            specialty = "Manhwa, Manga & Manhua",
            translationBadge = "Metadata & Detection",
            healthCheckUrl = "https://graphql.anilist.co"
        ),
        MangaSource(
            id = "jikan",
            name = "MyAnimeList (Jikan)",
            subtitle = "Resilient catalog search & community rankings fallback",
            baseUrl = "https://myanimelist.net",
            searchUrlTemplate = "https://myanimelist.net/manga.php?q={query}",
            kind = SourceKind.NATIVE_API,
            specialty = "Manga & Manhwa",
            translationBadge = "Catalog Fallback",
            healthCheckUrl = "https://api.jikan.moe/v4/top/manga?limit=1"
        ),

        // Official High-Quality Portals
        MangaSource(
            id = "mangaplus",
            name = "MANGA Plus by SHUEISHA",
            subtitle = "Official simultaneous Shonen Jump & Jump+ chapters",
            baseUrl = "https://mangaplus.shueisha.co.jp/updates",
            searchUrlTemplate = "https://mangaplus.shueisha.co.jp/search_result?keyword={query}",
            kind = SourceKind.OFFICIAL_PORTAL,
            specialty = "Manga",
            translationBadge = "Official EN",
            healthCheckUrl = "https://mangaplus.shueisha.co.jp/updates"
        ),
        MangaSource(
            id = "webtoon",
            name = "WEBTOON",
            subtitle = "Official vertical-scroll Korean manhwa & original series",
            baseUrl = "https://www.webtoons.com/en/",
            searchUrlTemplate = "https://www.webtoons.com/en/search?keyword={query}",
            kind = SourceKind.OFFICIAL_PORTAL,
            specialty = "Manhwa",
            translationBadge = "Official EN",
            healthCheckUrl = "https://www.webtoons.com/en/"
        ),
        MangaSource(
            id = "tapas",
            name = "Tapas",
            subtitle = "Licensed full-color manhwa, fantasy & action webcomics",
            baseUrl = "https://tapas.io/comics",
            searchUrlTemplate = "https://tapas.io/search?q={query}",
            kind = SourceKind.OFFICIAL_PORTAL,
            specialty = "Manhwa",
            translationBadge = "Official EN",
            healthCheckUrl = "https://tapas.io/comics"
        ),
        MangaSource(
            id = "viz",
            name = "VIZ / Shonen Jump",
            subtitle = "Official English Shonen Jump & VIZ Manga simulpubs",
            baseUrl = "https://www.viz.com/shonenjump",
            searchUrlTemplate = "https://www.viz.com/search?search={query}",
            kind = SourceKind.OFFICIAL_PORTAL,
            specialty = "Manga",
            translationBadge = "Official EN",
            healthCheckUrl = "https://www.viz.com/shonenjump"
        ),
        MangaSource(
            id = "comikey",
            name = "Comikey",
            subtitle = "Official simulpub manhwa & manga with pro localization",
            baseUrl = "https://comikey.com/comics/",
            searchUrlTemplate = "https://comikey.com/comics/?q={query}",
            kind = SourceKind.OFFICIAL_PORTAL,
            specialty = "Manhwa & Manga",
            translationBadge = "Official EN",
            healthCheckUrl = "https://comikey.com/comics/"
        ),
        MangaSource(
            id = "globalcomix",
            name = "GlobalComix",
            subtitle = "Official digital manga, comics & graphic novel library",
            baseUrl = "https://globalcomix.com/comics",
            searchUrlTemplate = "https://globalcomix.com/search?q={query}",
            kind = SourceKind.OFFICIAL_PORTAL,
            specialty = "Manga & Comics",
            translationBadge = "Official EN",
            healthCheckUrl = "https://globalcomix.com/comics"
        ),
        MangaSource(
            id = "kmanga",
            name = "K MANGA (Kodansha)",
            subtitle = "Official Kodansha simulpub catalog & classic manga",
            baseUrl = "https://kmanga.kodansha.com/",
            searchUrlTemplate = "https://kmanga.kodansha.com/search?keyword={query}",
            kind = SourceKind.OFFICIAL_PORTAL,
            specialty = "Manga",
            translationBadge = "Official EN",
            healthCheckUrl = "https://kmanga.kodansha.com/"
        ),
        MangaSource(
            id = "tappytoon",
            name = "Tappytoon",
            subtitle = "Official English action, fantasy & romance manhwa",
            baseUrl = "https://www.tappytoon.com/en/comics/home",
            searchUrlTemplate = "https://www.tappytoon.com/en/search?q={query}",
            kind = SourceKind.OFFICIAL_PORTAL,
            specialty = "Manhwa",
            translationBadge = "Official EN",
            healthCheckUrl = "https://www.tappytoon.com/en/comics/home"
        )
    )

    fun buildSearchUrl(source: MangaSource, query: String): String {
        val cleaned = query.trim()
        if (cleaned.isEmpty() || source.searchUrlTemplate.isBlank()) {
            return source.baseUrl
        }
        val encoded = URLEncoder.encode(cleaned, StandardCharsets.UTF_8.name())
        return source.searchUrlTemplate.replace("{query}", encoded)
    }

    fun officialPortalsForFormat(format: SeriesFormat): List<MangaSource> {
        val portals = defaultSources().filter { it.kind == SourceKind.OFFICIAL_PORTAL }
        val priorityOrder = when (format) {
            SeriesFormat.MANHWA, SeriesFormat.MANHUA -> listOf(
                "webtoon",
                "tapas",
                "tappytoon",
                "comikey",
                "globalcomix",
                "mangaplus",
                "viz",
                "kmanga"
            )
            SeriesFormat.MANGA -> listOf(
                "mangaplus",
                "viz",
                "kmanga",
                "comikey",
                "globalcomix",
                "webtoon",
                "tapas",
                "tappytoon"
            )
            SeriesFormat.COMIC -> listOf(
                "globalcomix",
                "tapas",
                "webtoon",
                "comikey",
                "tappytoon",
                "mangaplus",
                "viz",
                "kmanga"
            )
        }
        val orderMap = priorityOrder.withIndex().associate { it.value to it.index }
        return portals.sortedBy { orderMap[it.id] ?: Int.MAX_VALUE }
    }

    suspend fun checkAllSourcesHealth(client: OkHttpClient): List<MangaSource> =
        withContext(Dispatchers.IO) {
            val probeClient = client.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .callTimeout(6, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()

            coroutineScope {
                defaultSources().map { source ->
                    async { checkSourceHealth(probeClient, source) }
                }.awaitAll()
            }
        }

    private fun checkSourceHealth(probeClient: OkHttpClient, source: MangaSource): MangaSource {
        val startNs = System.nanoTime()
        return try {
            val request = if (source.id == "anilist") {
                val body = """{"query":"{__typename}"}""".toRequestBody(JSON_MEDIA_TYPE)
                Request.Builder()
                    .url(source.healthCheckUrl)
                    .post(body)
                    .header("Accept", "application/json")
                    .build()
            } else {
                Request.Builder()
                    .url(source.healthCheckUrl)
                    .get()
                    .header("Accept", "text/html,application/json,*/*;q=0.8")
                    .build()
            }

            probeClient.newCall(request).execute().use { response ->
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val code = response.code
                val isOnline = if (source.id == "anilist") {
                    code in 200..399 || code == 400
                } else {
                    code in 200..399
                }
                source.copy(
                    healthState = if (isOnline) SourceHealthState.ONLINE else SourceHealthState.OFFLINE,
                    latencyMs = if (isOnline) elapsedMs else null
                )
            }
        } catch (_: Exception) {
            source.copy(
                healthState = SourceHealthState.OFFLINE,
                latencyMs = null
            )
        }
    }
}
