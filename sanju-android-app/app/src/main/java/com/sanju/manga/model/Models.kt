package com.sanju.manga.model

enum class SeriesFormat(val label: String, val badgeColorHex: Int) {
    MANHWA("Manhwa", 0xFF7C4DFF.toInt()),
    MANGA("Manga", 0xFF00BFA5.toInt()),
    MANHUA("Manhua", 0xFFFF6D00.toInt()),
    COMIC("Comic", 0xFF2979FF.toInt());

    val prefersWebtoonMode: Boolean
        get() = this == MANHWA || this == MANHUA

    companion object {
        fun fromOrigin(originalLanguage: String?, countryOfOrigin: String?, tags: List<String> = emptyList()): SeriesFormat {
            val lang = originalLanguage?.lowercase()?.trim().orEmpty()
            val country = countryOfOrigin?.uppercase()?.trim().orEmpty()
            val lowerTags = tags.map { it.lowercase() }
            return when {
                lang == "ko" || country == "KR" || lowerTags.any { it == "manhwa" || it == "long strip" || it == "web comic" && country == "KR" } -> MANHWA
                lang.startsWith("zh") || country == "CN" || country == "TW" || lowerTags.contains("manhua") -> MANHUA
                lang == "ja" || country == "JP" -> MANGA
                lowerTags.contains("long strip") -> MANHWA
                else -> MANGA
            }
        }
    }
}

enum class LibraryCategory(val label: String) {
    READING("Reading"),
    PLAN_TO_READ("Plan to Read"),
    COMPLETED("Completed");

    companion object {
        fun fromName(name: String?): LibraryCategory =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: READING
    }
}

enum class ReadingMode(val label: String) {
    WEBTOON("Webtoon Strip"),
    RTL("Manga (RTL)"),
    LTR("Paged (LTR)");

    fun next(): ReadingMode = when (this) {
        WEBTOON -> RTL
        RTL -> LTR
        LTR -> WEBTOON
    }
}

data class OfficialLink(
    val sourceName: String,
    val url: String
)

data class MangaSeries(
    val id: String,                    // Primary ID (MangaDex UUID or "anilist:<id>" or "jikan:<id>")
    val mangadexId: String? = null,
    val anilistId: Int? = null,
    val title: String,
    val altTitles: List<String> = emptyList(),
    val coverUrl: String = "",
    val format: SeriesFormat = SeriesFormat.MANGA,
    val status: String = "Ongoing",
    val author: String = "",
    val description: String = "",
    val tags: List<String> = emptyList(),
    val rating: Double? = null,        // 0.0..10.0 scale
    val year: Int? = null,
    val primarySource: String = "MangaDex",
    val officialLinks: List<OfficialLink> = emptyList(),
    val totalChaptersHint: Int? = null,
    val artist: String = "",
    val sourceIds: Map<String, String> = emptyMap(),
    val discoveredByProviders: List<String> = emptyList()
)

enum class AccessRequirement(val label: String, val isFreeToRead: Boolean) {
    FREE_NATIVE("Free · Native", true),
    FREE_WEB("Free · Web", true),
    WAIT_UNTIL_FREE("Free / Wait-Until-Free", false),
    SUBSCRIPTION_OR_PAYWALL("Subscription / Paywall", false),
    API_UNAVAILABLE("No Public Chapter API", false)
}

data class RawChapter(
    val id: String,
    val chapterNumberRaw: String?,
    val chapterNumber: Double?,
    val volume: String?,
    val title: String,
    val language: String,
    val groupName: String,
    val pageCount: Int,
    val externalUrl: String?,
    val publishedAt: String,
    val sourceName: String = "MangaDex",
    val providerId: String = "mangadex",
    val accessRequirement: AccessRequirement = AccessRequirement.FREE_NATIVE
)

data class ChapterGap(
    val afterChapter: Int,
    val beforeChapter: Int
) {
    val missingCount: Int
        get() = (beforeChapter - afterChapter - 1).coerceAtLeast(0)

    fun describe(): String = if (missingCount == 1) {
        "Ch. ${afterChapter + 1}"
    } else {
        "Ch. ${afterChapter + 1}–${beforeChapter - 1}"
    }
}

data class CuratedChapter(
    val id: String,
    val chapterNumber: Double?,
    val displayNumber: String,
    val volume: String?,
    val title: String,
    val groupName: String,
    val pageCount: Int,
    val externalUrl: String?,
    val publishedAt: String,
    val sourceName: String,
    val qualityScore: Int,
    val alternateCount: Int = 0,
    val isOfficialExternal: Boolean = false,
    val providerId: String = "mangadex",
    val accessRequirement: AccessRequirement = AccessRequirement.FREE_NATIVE,
    val availableProviderIds: List<String> = listOf(providerId),
    val alternateChapters: List<RawChapter> = emptyList()
)

data class ProviderChapterSummary(
    val providerId: String,
    val providerName: String,
    val chapterCount: Int,
    val accessRequirement: AccessRequirement,
    val language: String = "en",
    val statusMessage: String = "Online",
    val isAvailable: Boolean = true,
    val directUrl: String? = null,
    val apiLimitationNote: String? = null
)

data class ChapterFlowResult(
    val chapters: List<CuratedChapter>,
    val gaps: List<ChapterGap>,
    val availableGroups: List<String>,
    val recommendedGroup: String?,
    val flowCompletenessPercent: Int,
    val duplicateChaptersRemoved: Int
)

data class ChapterPages(
    val chapterId: String,
    val pageUrls: List<String>,
    val dataSaverUrls: List<String>
)

data class LibraryEntry(
    val series: MangaSeries,
    val category: LibraryCategory = LibraryCategory.READING,
    val addedAtMs: Long = System.currentTimeMillis(),
    val lastReadChapterId: String? = null,
    val lastReadChapterLabel: String? = null,
    val lastReadPage: Int = 0,
    val lastReadAtMs: Long = 0L
)

data class HistoryEntry(
    val series: MangaSeries,
    val chapterId: String,
    val chapterLabel: String,
    val chapterTitle: String,
    val pageIndex: Int,
    val totalPages: Int,
    val readAtMs: Long = System.currentTimeMillis()
)

enum class SourceKind(val label: String) {
    NATIVE_API("Native API"),
    OFFICIAL_PORTAL("Official Portal")
}

enum class SourceHealthState {
    UNKNOWN,
    CHECKING,
    ONLINE,
    OFFLINE
}

data class MangaSource(
    val id: String,
    val name: String,
    val subtitle: String,
    val baseUrl: String,
    val searchUrlTemplate: String,
    val kind: SourceKind,
    val specialty: String,        // "Manhwa & Manga", "Manhwa", "Manga"
    val translationBadge: String, // "Official EN", "Curated EN", "Metadata & Discovery"
    val healthCheckUrl: String,
    val healthState: SourceHealthState = SourceHealthState.UNKNOWN,
    val latencyMs: Long? = null
)

data class ImportedTitle(
    val title: String,
    val altUrl: String? = null,
    val sourceHint: String? = null,
    val category: LibraryCategory = LibraryCategory.READING
)
