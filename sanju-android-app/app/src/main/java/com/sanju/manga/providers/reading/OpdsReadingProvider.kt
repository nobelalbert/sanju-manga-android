package com.sanju.manga.providers.reading

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
class OpdsReadingProvider(
    client: OkHttpClient = MangaRepository.defaultClient(),
    @Volatile var catalogUrl: String = ""
) : HttpAdapter(client, "opds_custom", "OPDS", 15, AccessRequirement.FREE_NATIVE), ReadingProvider {
    override val capabilities = setOf(ProviderCapability.NATIVE_READING, ProviderCapability.WEB_READING)
    override fun probe() = catalogUrl.takeIf(UrlPolicy::isSafeHttpsUrl)?.let { get(it, "application/atom+xml") }
    override fun canHandle(chapter: CuratedChapter) = chapter.providerId == id

    override suspend fun loadChapterContent(series: MangaSeries, chapter: CuratedChapter): ChapterContentResult {
        val unavailable = ChapterContentResult.Unavailable(id, "No supported HTTPS reader link", chapter.accessRequirement)
        val url = chapter.externalUrl?.takeIf(UrlPolicy::isSafeHttpsUrl) ?: return unavailable
        val path = url.toHttpUrl().encodedPath
        val pages = when {
            url.contains("%7BpageNumber%7D", true) && chapter.pageCount in 1..10000 ->
                List(chapter.pageCount) { url.replace("%7BpageNumber%7D", it.toString(), true) }
            Regex("""(?i)\.(?:jpe?g|png|webp|gif|avif)$""").containsMatchIn(path) ||
                chapter.pageCount == 1 && chapter.accessRequirement == AccessRequirement.FREE_NATIVE -> listOf(url)
            Regex("""(?i)\.(?:cbz|cbr|zip|epub)$""").containsMatchIn(path) -> return unavailable
            else -> return ChapterContentResult.WebPortal(id, url, chapter.title.ifBlank { series.title },
                AccessRequirement.FREE_WEB, "Open the catalog reader.")
        }
        return ChapterContentResult.NativePages(id, chapter.id, pages)
    }
}
