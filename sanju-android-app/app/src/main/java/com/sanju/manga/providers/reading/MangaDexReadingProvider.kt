package com.sanju.manga.providers.reading

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

class MangaDexReadingProvider(
    client: OkHttpClient = MangaRepository.defaultClient(),
    private val cache: ProviderCache = ProviderCache.shared
) : HttpAdapter(client, "mangadex", "MangaDex", 10, AccessRequirement.FREE_NATIVE), ReadingProvider {
    override val capabilities = setOf(ProviderCapability.NATIVE_READING)
    override fun probe() = get("https://api.mangadex.org/ping")
    override fun canHandle(chapter: CuratedChapter) = chapter.providerId == id && chapter.externalUrl.isNullOrBlank()

    override suspend fun loadChapterContent(series: MangaSeries, chapter: CuratedChapter) = pages(chapter.id)

    private class Failed(val result: ChapterContentResult) : Exception()

    internal suspend fun pages(key: String): ChapterContentResult {
        val unavailable = ChapterContentResult.Unavailable(id, "No pages available", accessRequirement)
        if (key.isBlank()) return unavailable
        return try {
            cache.getOrFetch("at-home:$key", ProviderCache.TTL_PAGES_MS) {
                val url = "https://api.mangadex.org/at-home/server".toHttpUrl().newBuilder().addPathSegment(key).build()
                val response = execute(get(url.toString()))
                if (response !is HttpOutcome.Success) {
                    val code = (response as? HttpOutcome.HttpError)?.code
                    if (code == 404) throw Failed(unavailable)
                    throw Failed(ChapterContentResult.LoadFailure(id, code, response.toProviderStatus().second,
                        retryable = code == null || code == 429 || code >= 500))
                }
                val json = JSONObject(response.body)
                val base = ensureHttps(json.optStringOrNull("baseUrl")).trimEnd('/')
                val chapter = json.optJSONObject("chapter") ?: throw Failed(unavailable)
                val hash = chapter.optStringOrNull("hash") ?: throw Failed(unavailable)
                if (base.isBlank()) throw Failed(unavailable)
                fun urls(field: String, path: String) = chapter.optJSONArray(field).toStringList().map { file ->
                    base.toHttpUrl().newBuilder().addPathSegment(path).addPathSegment(hash).addPathSegment(file).build().toString()
                }
                val pages = urls("data", "data")
                val saver = urls("dataSaver", "data-saver")
                if (pages.isEmpty() && saver.isEmpty()) throw Failed(unavailable)
                ChapterContentResult.NativePages(id, key, pages.ifEmpty { saver }, saver.ifEmpty { pages })
            }
        } catch (error: Failed) {
            error.result
        } catch (_: org.json.JSONException) {
            ChapterContentResult.LoadFailure(id, errorMessage = "Invalid page response")
        }
    }
}
