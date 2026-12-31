package com.sanju.manga.providers

import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.text.Normalizer
import java.util.Locale

internal fun String.onDomain(domain: String): Boolean {
    if (!UrlPolicy.isSafeHttpsUrl(this)) return false
    val host = toHttpUrl().host
    return host == domain || host.endsWith(".$domain")
}

internal fun MangaSeries.keysForMatch() = buildSet {
    (altTitles + title).map(::normalizeTitle).filter(String::isNotEmpty).forEach { add("title:$it") }
    sourceIds.filterValues { it.isNotBlank() }.forEach { (key, value) -> add("$key:$value") }
    mangadexId?.takeIf(String::isNotBlank)?.let { add("mangadex:$it") }
    anilistId?.let { add("anilist:$it") }
    if (id.isNotBlank()) add("id:$id")
}

internal fun MangaSeries.matches(other: MangaSeries) = keysForMatch().any(other.keysForMatch()::contains)

internal fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

internal val HttpOutcome.ms get() = when (this) {
    is HttpOutcome.Success -> latencyMs
    is HttpOutcome.Timeout -> latencyMs
    is HttpOutcome.HttpError -> latencyMs
    is HttpOutcome.NetworkError -> latencyMs
}

abstract class HttpAdapter(
    protected val client: OkHttpClient,
    override val id: String,
    override val name: String,
    override val priority: Int,
    override val accessRequirement: AccessRequirement,
    override val apiLimitationNote: String? = null
) : ProviderAdapter {
    override val description get() = apiLimitationNote ?: "$name · ${capabilities.joinToString()}"
    protected open fun probe(): Request? = null
    protected fun get(url: String, accept: String = "application/json") =
        Request.Builder().url(url).header("Accept", accept).build()

    protected suspend fun execute(request: Request) = HttpResilience.executeWithRetry(client, request)

    override suspend fun checkHealth(): ProviderHealthReport {
        val response = probe()?.let { HttpResilience.executeWithRetry(client, it, 6000, 0) }
        val (status, message) = response?.toProviderStatus()
            ?: (ProviderStatus.NOT_CONFIGURED to apiLimitationNote.orEmpty())
        return ProviderHealthReport(id, name, status, message, response?.ms, capabilities, accessRequirement, apiLimitationNote)
    }

    protected fun section(status: ProviderStatus, message: String = status.label, ms: Long? = null,
                          results: List<MangaSeries> = emptyList()) =
        ProviderSearchSection(id, name, status, message, ms, results.size, results = results,
            isMetadataOnly = this is MetadataProvider, accessRequirement = accessRequirement, apiLimitationNote = apiLimitationNote)

    protected fun section(response: HttpOutcome, parse: (String) -> List<MangaSeries>): ProviderSearchSection {
        val (status, message) = response.toProviderStatus()
        if (response !is HttpOutcome.Success) return section(status, message, response.ms)
        return try {
            section(status, message, response.ms, parse(response.body))
        } catch (error: Exception) {
            section(ProviderStatus.SERVER_ERROR, "Invalid $name response", response.ms)
        }
    }
}

abstract class ChapterAdapter(
    client: OkHttpClient, id: String, name: String, priority: Int, access: AccessRequirement,
    override val supportsNativeChapters: Boolean = false, note: String? = null
) : HttpAdapter(client, id, name, priority, access, note), ChapterDiscoveryProvider {
    override val capabilities = setOf(ProviderCapability.CHAPTER_DISCOVERY, ProviderCapability.CATALOG_SEARCH)

    protected fun listing(language: String, status: ProviderStatus, message: String = status.label,
                          chapters: List<RawChapter> = emptyList(), url: String? = null,
                          access: AccessRequirement = accessRequirement, ms: Long? = null) =
        ProviderChapterListing(id, name, status, message, language, access, chapters, url, ms, apiLimitationNote)

    protected fun failure(language: String, response: HttpOutcome, url: String? = null): ProviderChapterListing {
        val (status, message) = response.toProviderStatus()
        return listing(language, status, message, url = url, ms = response.ms)
    }
}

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

internal val IGNORED_LINK_HOSTS = setOf(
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

private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}]+""")
private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
private val HTML_TAG_REGEX = Regex("<[^>]+>")
private val MULTI_NEWLINE_REGEX = Regex("\\n{3,}")
private val NUMBER_EXTRACT_REGEX = Regex("(\\d+(?:\\.\\d+)?)")

internal fun normalizeTitle(raw: String): String {
    if (raw.isBlank()) return ""
    val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFKD)
    val ascii = decomposed.replace(DIACRITICS_REGEX, "")
    return NON_ALNUM_REGEX.replace(ascii.lowercase(Locale.ROOT), "").trim()
}

internal fun parseChapterNumberSafe(raw: String?): Double? {
    if (raw.isNullOrBlank()) return null
    val trimmed = raw.trim()
    trimmed.toDoubleOrNull()?.let { return it }
    return NUMBER_EXTRACT_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
}

internal fun cleanDescription(raw: String): String {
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

internal fun formatStatus(raw: String?): String = when (raw?.uppercase(Locale.ROOT)?.trim()) {
    "ONGOING", "RELEASING", "PUBLISHING" -> "Ongoing"
    "COMPLETED", "FINISHED" -> "Completed"
    "HIATUS", "ON HIATUS" -> "Hiatus"
    "CANCELLED", "DISCONTINUED" -> "Cancelled"
    "NOT_YET_RELEASED" -> "Upcoming"
    else -> "Ongoing"
}

internal fun ensureHttps(url: String?) = url?.trim()?.takeIf(UrlPolicy::isSafeHttpsUrl).orEmpty()

internal fun extractHost(url: String): String? = try {
    URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.")
} catch (_: Exception) {
    null
}

internal fun inferHostLabel(url: String): String? {
    val host = extractHost(url) ?: return null
    return OFFICIAL_HOST_LABELS.firstOrNull { (domain, _) ->
        host == domain || host.endsWith(".$domain")
    }?.second
}

internal fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val value = optString(key).trim()
    return value.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
}

internal fun JSONObject.optIntOrNull(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key)
    return when (raw) {
        is Number -> raw.toInt()
        is String -> raw.trim().toIntOrNull()
        else -> null
    }
}

internal fun JSONObject.firstNonEmptyString(): String? {
    val keys = keys()
    while (keys.hasNext()) {
        val candidate = optStringOrNull(keys.next())
        if (candidate != null) return candidate
    }
    return null
}

internal fun JSONArray?.toStringList(): List<String> {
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
