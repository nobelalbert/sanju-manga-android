package com.sanju.manga.providers.reading

import com.sanju.manga.data.MangaRepository
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
class OfficialPortalReadingProvider(client: OkHttpClient = MangaRepository.defaultClient()) :
    HttpAdapter(client, "official_portals", "Official Publishers", 50, AccessRequirement.WAIT_UNTIL_FREE), ReadingProvider {
    override val capabilities = setOf(ProviderCapability.WEB_READING)
    override fun probe() = get("https://globalcomix.com/comics", "text/html")
    override fun canHandle(chapter: CuratedChapter) = UrlPolicy.isSafeHttpsUrl(chapter.externalUrl)

    override suspend fun loadChapterContent(series: MangaSeries, chapter: CuratedChapter): ChapterContentResult {
        val url = chapter.externalUrl?.takeIf(UrlPolicy::isSafeHttpsUrl)
            ?: return ChapterContentResult.Unavailable(chapter.providerId, "Invalid reader URL", chapter.accessRequirement)
        val note = when (chapter.accessRequirement) {
            AccessRequirement.SUBSCRIPTION_OR_PAYWALL -> "A subscription or purchase may be required."
            AccessRequirement.WAIT_UNTIL_FREE -> "The publisher may require a wait before free reading."
            AccessRequirement.API_UNAVAILABLE -> "Check availability on the publisher site."
            else -> "Open the free web reader."
        }
        return ChapterContentResult.WebPortal(chapter.providerId, url, chapter.title.ifBlank { series.title },
            chapter.accessRequirement, note)
    }
}
