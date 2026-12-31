package com.sanju.manga.engine

import com.sanju.manga.model.AccessRequirement
import com.sanju.manga.model.ChapterFlowResult
import com.sanju.manga.model.ChapterGap
import com.sanju.manga.model.CuratedChapter
import com.sanju.manga.model.RawChapter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Curates raw chapter feeds into a clean, numerically ordered, deduplicated reading sequence
 * that prioritizes translation continuity, complete page counts, and official publishers.
 */
object ChapterFlowEngine {

    private val CHAPTER_MARKER_REGEX =
        Regex("""(?:ch(?:apter)?\.?|ep(?:isode)?\.?|#)\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    private val ANY_NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")

    private val GENERIC_TITLE_REGEX =
        Regex("""^(?:ch(?:apter)?\.?|ep(?:isode)?\.?|#)?\s*\d+(?:\.\d+)?$""", RegexOption.IGNORE_CASE)

    private val OFFICIAL_PUBLISHER_KEYWORDS = listOf(
        "manga plus",
        "mangaplus",
        "shueisha",
        "webtoon",
        "viz",
        "tapas",
        "comikey",
        "kodansha",
        "k manga",
        "kmanga",
        "tappytoon",
        "globalcomix",
        "azuki",
        "square enix",
        "manga up",
        "yen press",
        "seven seas",
        "j-novel",
        "manta",
        "lezhin",
        "official"
    )

    private val OFFICIAL_URL_HOSTS = listOf(
        "mangaplus.shueisha.co.jp",
        "shueisha.co.jp",
        "webtoons.com",
        "tapas.io",
        "viz.com",
        "comikey.com",
        "globalcomix.com",
        "kmanga.kodansha.com",
        "kodansha.com",
        "tappytoon.com"
    )

    private const val UNKNOWN_GROUP = "Unknown Group"

    /**
     * Parses chapter numbers from raw strings such as "12", "12.5", "Ch. 42", "003".
     * Returns null if blank, negative, non-finite, or unparseable.
     */
    fun parseChapterNumber(raw: String?): Double? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith("-")) {
            return null
        }

        trimmed.toDoubleOrNull()?.let { direct ->
            if (direct.isFinite() && direct >= 0.0) {
                return direct
            }
            return null
        }

        val markedMatch = CHAPTER_MARKER_REGEX.find(trimmed)
        if (markedMatch != null) {
            val parsed = markedMatch.groupValues[1].toDoubleOrNull()
            if (parsed != null && parsed.isFinite() && parsed >= 0.0) {
                return parsed
            }
        }

        val fallbackMatch = ANY_NUMBER_REGEX.find(trimmed)
        if (fallbackMatch != null) {
            val parsed = fallbackMatch.groupValues[1].toDoubleOrNull()
            if (parsed != null && parsed.isFinite() && parsed >= 0.0) {
                return parsed
            }
        }

        return null
    }

    /**
     * Formats whole chapter numbers cleanly ("12"), decimals ("12.5"), or "Oneshot" when null/blank.
     */
    fun formatChapterNumber(num: Double?, fallbackRaw: String?): String {
        if (num != null && num.isFinite() && num >= 0.0) {
            val rounded = Math.round(num)
            if (abs(num - rounded.toDouble()) < 1e-6) {
                return rounded.toString()
            }
            return String.format(Locale.US, "%.3f", num)
                .trimEnd('0')
                .trimEnd('.')
        }

        val fallback = fallbackRaw?.trim().orEmpty()
        return if (fallback.isNotEmpty()) fallback else "Oneshot"
    }

    /**
     * Finds missing integer chapter ranges starting from Chapter 1 up through the highest
     * integer chapter >= 1, ignoring decimal extras (e.g. 12.5) and chapter 0/oneshots.
     */
    fun detectGaps(chapters: List<CuratedChapter>): List<ChapterGap> {
        val integerChapters = chapters
            .mapNotNull { chapter ->
                val n = chapter.chapterNumber ?: return@mapNotNull null
                if (!n.isFinite() || n < 1.0) return@mapNotNull null
                val rounded = Math.round(n)
                if (abs(n - rounded.toDouble()) < 1e-6) rounded.toInt() else null
            }
            .distinct()
            .sorted()

        if (integerChapters.isEmpty()) {
            return emptyList()
        }

        val gaps = mutableListOf<ChapterGap>()
        val firstInt = integerChapters.first()
        if (firstInt > 1) {
            gaps.add(ChapterGap(afterChapter = 0, beforeChapter = firstInt))
        }
        for (i in 0 until integerChapters.size - 1) {
            val current = integerChapters[i]
            val next = integerChapters[i + 1]
            if (next - current > 1) {
                gaps.add(ChapterGap(afterChapter = current, beforeChapter = next))
            }
        }
        return gaps
    }

    /**
     * Filters, scores, deduplicates, sorts, and analyzes flow continuity for a chapter list.
     */
    fun curateChapters(
        rawChapters: List<RawChapter>,
        preferredGroup: String? = null,
        includeExternalOfficial: Boolean = true,
        ascending: Boolean = true
    ): ChapterFlowResult {
        if (rawChapters.isEmpty()) {
            return ChapterFlowResult(
                chapters = emptyList(),
                gaps = emptyList(),
                availableGroups = emptyList(),
                recommendedGroup = null,
                flowCompletenessPercent = 0,
                duplicateChaptersRemoved = 0
            )
        }

        // 1. Prefer English chapters, fallback to all if zero English exist.
        val englishOnly = rawChapters.filter { raw ->
            val lang = raw.language.trim().lowercase(Locale.US)
            lang == "en" || lang.startsWith("en-")
        }
        val languageFiltered = if (englishOnly.isNotEmpty()) englishOnly else rawChapters

        // 2. Optionally exclude external-only official entries (non-blank externalUrl and pageCount == 0).
        val eligible = if (includeExternalOfficial) {
            languageFiltered
        } else {
            languageFiltered.filterNot { !it.externalUrl.isNullOrBlank() && it.pageCount == 0 }
        }

        if (eligible.isEmpty()) {
            return ChapterFlowResult(
                chapters = emptyList(),
                gaps = emptyList(),
                availableGroups = emptyList(),
                recommendedGroup = null,
                flowCompletenessPercent = 0,
                duplicateChaptersRemoved = 0
            )
        }

        // 3. Normalize chapter numbers, keys, and group names.
        val candidates = eligible.map { raw ->
            val resolvedNumber = raw.chapterNumber?.takeIf { it.isFinite() && it >= 0.0 }
                ?: parseChapterNumber(raw.chapterNumberRaw)
            val displayNumber = formatChapterNumber(resolvedNumber, raw.chapterNumberRaw)
            val chapterKey = buildChapterKey(resolvedNumber, raw)
            val cleanGroup = raw.groupName.trim().ifEmpty { UNKNOWN_GROUP }
            val normalizedGroupKey = cleanGroup.lowercase(Locale.US)
            val isOfficial = isOfficialPublisher(raw)
            val isOfficialExternal = !raw.externalUrl.isNullOrBlank() && (raw.pageCount == 0 || isOfficial)

            Candidate(
                raw = raw,
                chapterNumber = resolvedNumber,
                displayNumber = displayNumber,
                chapterKey = chapterKey,
                groupName = cleanGroup,
                groupKey = normalizedGroupKey,
                isOfficialPublisher = isOfficial,
                isOfficialExternal = isOfficialExternal
            )
        }

        // 4. Compute per-group distinct chapter coverage so consistent groups get a strong continuity bonus.
        val totalDistinctChapters = candidates.map { it.chapterKey }.distinct().size.coerceAtLeast(1)
        val groupDisplayNames = LinkedHashMap<String, String>()
        val groupValidCoverage = HashMap<String, MutableSet<String>>()
        val groupTotalCoverage = HashMap<String, MutableSet<String>>()

        for (candidate in candidates) {
            groupDisplayNames.putIfAbsent(candidate.groupKey, candidate.groupName)
            groupTotalCoverage.getOrPut(candidate.groupKey) { HashSet() }.add(candidate.chapterKey)
            val isSubstantial = candidate.raw.pageCount >= 3 || !candidate.raw.externalUrl.isNullOrBlank()
            if (isSubstantial) {
                groupValidCoverage.getOrPut(candidate.groupKey) { HashSet() }.add(candidate.chapterKey)
            }
        }

        val sortedGroupKeys = groupDisplayNames.keys.sortedWith(
            compareByDescending<String> { groupValidCoverage[it]?.size ?: 0 }
                .thenByDescending { groupTotalCoverage[it]?.size ?: 0 }
                .thenBy { groupDisplayNames[it] ?: it }
        )
        val availableGroups = sortedGroupKeys.mapNotNull { groupDisplayNames[it] }
        val recommendedGroup = availableGroups.firstOrNull { !it.equals(UNKNOWN_GROUP, ignoreCase = true) }
            ?: availableGroups.firstOrNull()

        val normalizedPreferredGroup = preferredGroup?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.US)

        // 5. Score candidates and deduplicate by normalized chapter key.
        val groupedByChapter = candidates.groupBy { it.chapterKey }
        val curatedList = ArrayList<CuratedChapter>(groupedByChapter.size)
        var duplicatesRemoved = 0

        for ((_, groupCandidates) in groupedByChapter) {
            val scored = groupCandidates.map { candidate ->
                val validCount = groupValidCoverage[candidate.groupKey]?.size ?: 0
                val score = scoreCandidate(
                    candidate = candidate,
                    groupCoverageCount = validCount,
                    totalDistinctChapters = totalDistinctChapters,
                    normalizedPreferredGroup = normalizedPreferredGroup
                )
                candidate to score
            }

            // Rank access before translation quality, retaining one release per provider.
            val releases = scored.sortedWith(
                compareByDescending<Pair<Candidate, Int>> { it.first.raw.accessRequirement == AccessRequirement.FREE_NATIVE }
                    .thenByDescending { it.first.raw.accessRequirement.isFreeToRead }
                    .thenByDescending { it.second }
                    .thenByDescending { it.first.raw.pageCount }
                    .thenByDescending { it.first.raw.publishedAt }
                    .thenByDescending { it.first.raw.id }
            ).distinctBy { it.first.raw.providerId }

            val (best, bestScore) = releases.first()
            val alternates = (groupCandidates.size - 1).coerceAtLeast(0)
            duplicatesRemoved += alternates

            curatedList.add(
                CuratedChapter(
                    id = best.raw.id,
                    chapterNumber = best.chapterNumber,
                    displayNumber = best.displayNumber,
                    volume = best.raw.volume?.trim()?.takeIf { it.isNotEmpty() },
                    title = best.raw.title.trim(),
                    groupName = best.groupName,
                    pageCount = best.raw.pageCount,
                    externalUrl = best.raw.externalUrl?.trim()?.takeIf { it.isNotEmpty() },
                    publishedAt = best.raw.publishedAt,
                    sourceName = best.raw.sourceName,
                    qualityScore = bestScore,
                    alternateCount = alternates,
                    isOfficialExternal = best.isOfficialExternal,
                    providerId = best.raw.providerId,
                    accessRequirement = best.raw.accessRequirement,
                    availableProviderIds = releases.map { it.first.raw.providerId },
                    alternateChapters = releases.drop(1).map { it.first.raw }
                )
            )
        }

        // 6. Sort numerically (null chapter numbers always placed last).
        val sortedChapters = curatedList.sortedWith { a, b ->
            val aNum = a.chapterNumber
            val bNum = b.chapterNumber
            when {
                aNum == null && bNum == null -> {
                    val byDisplay = a.displayNumber.compareTo(b.displayNumber, ignoreCase = true)
                    if (byDisplay != 0) byDisplay else a.publishedAt.compareTo(b.publishedAt)
                }
                aNum == null -> 1
                bNum == null -> -1
                else -> {
                    val cmp = aNum.compareTo(bNum)
                    if (cmp != 0) {
                        if (ascending) cmp else -cmp
                    } else {
                        a.id.compareTo(b.id)
                    }
                }
            }
        }

        // 7. Compute gaps and flow completeness percentage.
        val gaps = detectGaps(sortedChapters)
        val flowCompletenessPercent = computeFlowCompletenessPercent(sortedChapters)

        return ChapterFlowResult(
            chapters = sortedChapters,
            gaps = gaps,
            availableGroups = availableGroups,
            recommendedGroup = recommendedGroup,
            flowCompletenessPercent = flowCompletenessPercent,
            duplicateChaptersRemoved = duplicatesRemoved
        )
    }

    fun findMatchingChapter(
        chapters: List<CuratedChapter>,
        targetNumber: Double?,
        fallbackId: String?
    ): CuratedChapter? {
        if (targetNumber != null) {
            chapters.firstOrNull { it.chapterNumber == targetNumber }?.let { return it }
        }
        return chapters.firstOrNull { it.id == fallbackId }
    }

    private fun scoreCandidate(
        candidate: Candidate,
        groupCoverageCount: Int,
        totalDistinctChapters: Int,
        normalizedPreferredGroup: String?
    ): Int {
        var score = 50

        // Preferred group override bonus.
        if (normalizedPreferredGroup != null && candidate.groupKey == normalizedPreferredGroup) {
            score += 100
        }

        // Series-wide translation consistency bonus proportional to group coverage.
        if (candidate.groupName.equals(UNKNOWN_GROUP, ignoreCase = true)) {
            score -= 10
        } else if (groupCoverageCount > 0) {
            val coverageRatio = groupCoverageCount.toDouble() / totalDistinctChapters.toDouble()
            score += (coverageRatio * 45.0).roundToInt()
            score += minOf(groupCoverageCount, 20)
        }

        // Official publisher bonus when readable or officially linked.
        if (candidate.isOfficialPublisher) {
            score += 25
        }

        // Page completeness bonus/penalty.
        val pages = candidate.raw.pageCount
        val hasExternal = !candidate.raw.externalUrl.isNullOrBlank()
        if (!hasExternal) {
            score += when {
                pages <= 0 -> -80
                pages <= 2 -> -50 // Likely promo, credits, or notice upload.
                pages == 3 -> -10
                else -> 25 + minOf((pages - 4) / 4, 15)
            }
        } else {
            score += if (pages >= 4) {
                25 + minOf((pages - 4) / 4, 15)
            } else {
                10
            }
        }

        // Clean title clarity bonus.
        val cleanTitle = candidate.raw.title.trim()
        if (cleanTitle.length in 2..120 && !GENERIC_TITLE_REGEX.matches(cleanTitle)) {
            score += 6
        }

        return score
    }

    private fun computeFlowCompletenessPercent(chapters: List<CuratedChapter>): Int {
        if (chapters.isEmpty()) return 0

        val integerChapters = chapters
            .mapNotNull { chapter ->
                val n = chapter.chapterNumber ?: return@mapNotNull null
                if (!n.isFinite() || n < 1.0) return@mapNotNull null
                val rounded = Math.round(n)
                if (abs(n - rounded.toDouble()) < 1e-6) rounded.toInt() else null
            }
            .distinct()
            .sorted()

        if (integerChapters.isEmpty()) {
            return 100
        }

        val maxChapter = integerChapters.last()
        val expectedCount = maxChapter.coerceAtLeast(1)
        return ((integerChapters.size.toDouble() / expectedCount.toDouble()) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
    }

    private fun buildChapterKey(resolvedNumber: Double?, raw: RawChapter): String {
        if (resolvedNumber != null) {
            return "num:${formatChapterNumber(resolvedNumber, null)}"
        }
        val rawStr = raw.chapterNumberRaw?.trim().orEmpty()
        if (rawStr.isNotEmpty()) {
            return "raw:${rawStr.lowercase(Locale.US)}"
        }
        val title = raw.title.trim()
        if (title.isNotEmpty()) {
            return "oneshot:${title.lowercase(Locale.US)}"
        }
        return "id:${raw.id}"
    }

    private fun isOfficialPublisher(raw: RawChapter): Boolean {
        val groupLower = raw.groupName.lowercase(Locale.US)
        val sourceLower = raw.sourceName.lowercase(Locale.US)
        if (OFFICIAL_PUBLISHER_KEYWORDS.any { kw -> groupLower.contains(kw) || sourceLower.contains(kw) }) {
            return true
        }
        val externalUrl = raw.externalUrl?.trim().orEmpty()
        if (externalUrl.isNotEmpty()) {
            val lowerUrl = externalUrl.lowercase(Locale.US)
            if (OFFICIAL_URL_HOSTS.any { host -> lowerUrl.contains(host) }) {
                return true
            }
        }
        return false
    }

    private data class Candidate(
        val raw: RawChapter,
        val chapterNumber: Double?,
        val displayNumber: String,
        val chapterKey: String,
        val groupName: String,
        val groupKey: String,
        val isOfficialPublisher: Boolean,
        val isOfficialExternal: Boolean
    )
}
