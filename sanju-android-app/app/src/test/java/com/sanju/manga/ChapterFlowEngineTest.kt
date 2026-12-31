package com.sanju.manga

import com.sanju.manga.engine.ChapterFlowEngine
import com.sanju.manga.model.AccessRequirement
import com.sanju.manga.model.RawChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterFlowEngineTest {

    @Test
    fun freeNativeWinsEvenWhenPreferredGroupRequiresWaitingAndSwitchKeepsNumber() {
        val waiting = rawChapter("wait", "12.5", group = "Preferred", pages = 50)
            .copy(providerId = "wait", accessRequirement = AccessRequirement.WAIT_UNTIL_FREE)
        val native = rawChapter("free", "12.5", pages = 5)
            .copy(providerId = "native", accessRequirement = AccessRequirement.FREE_NATIVE)
        val selected = ChapterFlowEngine.curateChapters(listOf(waiting, native), preferredGroup = "Preferred")
            .chapters.single()
        assertEquals(native.id, selected.id)
        assertEquals(listOf("native", "wait"), selected.availableProviderIds)
        assertEquals(listOf(waiting), selected.alternateChapters)

        val otherFeed = ChapterFlowEngine.curateChapters(
            listOf(rawChapter("free", "12").copy(providerId = "wait"), waiting)
        ).chapters
        val match = ChapterFlowEngine.findMatchingChapter(otherFeed, selected.chapterNumber, selected.id)
        assertEquals(waiting.id, match?.id)
    }

    private fun rawChapter(
        id: String,
        chapterRaw: String?,
        chapterNum: Double? = null,
        title: String = "",
        language: String = "en",
        group: String = "Reaper Scans",
        pages: Int = 24,
        externalUrl: String? = null,
        publishedAt: String = "2025-01-01T00:00:00Z",
        sourceName: String = "MangaDex"
    ): RawChapter = RawChapter(
        id = id,
        chapterNumberRaw = chapterRaw,
        chapterNumber = chapterNum,
        volume = null,
        title = title,
        language = language,
        groupName = group,
        pageCount = pages,
        externalUrl = externalUrl,
        publishedAt = publishedAt,
        sourceName = sourceName
    )

    @Test
    fun parseChapterNumberHandlesStandardPrefixedAndInvalidInputs() {
        assertEquals(12.0, ChapterFlowEngine.parseChapterNumber("12")!!, 0.0001)
        assertEquals(12.5, ChapterFlowEngine.parseChapterNumber("12.5")!!, 0.0001)
        assertEquals(42.0, ChapterFlowEngine.parseChapterNumber("Ch. 42")!!, 0.0001)
        assertEquals(3.0, ChapterFlowEngine.parseChapterNumber("003")!!, 0.0001)
        assertEquals(14.5, ChapterFlowEngine.parseChapterNumber("Vol. 2 Ch. 14.5")!!, 0.0001)
        assertNull(ChapterFlowEngine.parseChapterNumber(null))
        assertNull(ChapterFlowEngine.parseChapterNumber("   "))
        assertNull(ChapterFlowEngine.parseChapterNumber("Oneshot"))
        assertNull(ChapterFlowEngine.parseChapterNumber("-5"))
    }

    @Test
    fun formatChapterNumberFormatsWholeDecimalsAndFallbacks() {
        assertEquals("12", ChapterFlowEngine.formatChapterNumber(12.0, "12"))
        assertEquals("12.5", ChapterFlowEngine.formatChapterNumber(12.5, "12.5"))
        assertEquals("Oneshot", ChapterFlowEngine.formatChapterNumber(null, null))
        assertEquals("Oneshot", ChapterFlowEngine.formatChapterNumber(null, "   "))
        assertEquals("Special", ChapterFlowEngine.formatChapterNumber(null, "Special"))
    }

    @Test
    fun curateChaptersSortsNumericallyNotLexicographically() {
        val input = listOf(
            rawChapter(id = "c10", chapterRaw = "10", chapterNum = 10.0),
            rawChapter(id = "c2", chapterRaw = "2", chapterNum = 2.0),
            rawChapter(id = "c1", chapterRaw = "1", chapterNum = 1.0),
            rawChapter(id = "c12_5", chapterRaw = "12.5", chapterNum = 12.5)
        )

        val asc = ChapterFlowEngine.curateChapters(input, ascending = true)
        assertEquals(listOf("1", "2", "10", "12.5"), asc.chapters.map { it.displayNumber })

        val desc = ChapterFlowEngine.curateChapters(input, ascending = false)
        assertEquals(listOf("12.5", "10", "2", "1"), desc.chapters.map { it.displayNumber })
    }

    @Test
    fun curateChaptersDeduplicatesPreferringConsistentGroupAndCompletePagesOverPromo() {
        val input = listOf(
            rawChapter(id = "r1", chapterRaw = "1", chapterNum = 1.0, group = "Consistent Scans", pages = 28),
            rawChapter(id = "r2", chapterRaw = "2", chapterNum = 2.0, group = "Consistent Scans", pages = 30),
            rawChapter(id = "r3", chapterRaw = "3", chapterNum = 3.0, group = "Consistent Scans", pages = 26, title = "Awakening"),
            rawChapter(id = "r4", chapterRaw = "4", chapterNum = 4.0, group = "Consistent Scans", pages = 29),
            rawChapter(id = "p3", chapterRaw = "3", chapterNum = 3.0, group = "PromoNotice", pages = 1, title = "Read on our site"),
            rawChapter(id = "o3", chapterRaw = "3", chapterNum = 3.0, group = "OneOffTL", pages = 22)
        )

        val result = ChapterFlowEngine.curateChapters(input)

        assertEquals(4, result.chapters.size)
        assertEquals(2, result.duplicateChaptersRemoved)
        assertEquals("Consistent Scans", result.recommendedGroup)
        assertEquals("Consistent Scans", result.availableGroups.first())

        val ch3 = result.chapters.first { it.displayNumber == "3" }
        assertEquals("r3", ch3.id)
        assertEquals("Consistent Scans", ch3.groupName)
        assertEquals(2, ch3.alternateCount)
    }

    @Test
    fun curateChaptersDetectsGapsAndComputesFlowCompletenessPercent() {
        val input = listOf(
            rawChapter(id = "c1", chapterRaw = "1", chapterNum = 1.0),
            rawChapter(id = "c2", chapterRaw = "2", chapterNum = 2.0),
            rawChapter(id = "c2_5", chapterRaw = "2.5", chapterNum = 2.5, title = "Side Story"),
            rawChapter(id = "c5", chapterRaw = "5", chapterNum = 5.0)
        )

        val result = ChapterFlowEngine.curateChapters(input)

        assertEquals(1, result.gaps.size)
        assertEquals(2, result.gaps[0].afterChapter)
        assertEquals(5, result.gaps[0].beforeChapter)
        assertEquals(2, result.gaps[0].missingCount)
        assertEquals("Ch. 3–4", result.gaps[0].describe())
        // Expected integer span 1..5 = 5, present integer chapters {1, 2, 5} = 3 -> 60%.
        assertEquals(60, result.flowCompletenessPercent)
    }

    @Test
    fun curateChaptersHonorsPreferredGroupSelection() {
        val input = listOf(
            rawChapter(id = "a1", chapterRaw = "1", chapterNum = 1.0, group = "Main Group", pages = 25),
            rawChapter(id = "a2", chapterRaw = "2", chapterNum = 2.0, group = "Main Group", pages = 25),
            rawChapter(id = "a3", chapterRaw = "3", chapterNum = 3.0, group = "Main Group", pages = 25),
            rawChapter(id = "b2", chapterRaw = "2", chapterNum = 2.0, group = "Asura Scans", pages = 24)
        )

        val result = ChapterFlowEngine.curateChapters(input, preferredGroup = "Asura Scans")
        val ch2 = result.chapters.first { it.displayNumber == "2" }

        assertEquals("b2", ch2.id)
        assertEquals("Asura Scans", ch2.groupName)
    }

    @Test
    fun curateChaptersHandlesDecimalChaptersAndExternalOfficialToggle() {
        val input = listOf(
            rawChapter(id = "c12", chapterRaw = "12", chapterNum = 12.0, pages = 20),
            rawChapter(id = "c12_5", chapterRaw = "12.5", chapterNum = 12.5, pages = 8, title = "Bonus"),
            rawChapter(
                id = "c13_ext",
                chapterRaw = "13",
                chapterNum = 13.0,
                group = "MANGA Plus",
                pages = 0,
                externalUrl = "https://mangaplus.shueisha.co.jp/viewer/1001234"
            )
        )

        val withExternal = ChapterFlowEngine.curateChapters(input, includeExternalOfficial = true)
        assertEquals(3, withExternal.chapters.size)
        assertEquals(1, withExternal.gaps.size)
        assertEquals("Ch. 1–11", withExternal.gaps[0].describe())
        assertEquals(15, withExternal.flowCompletenessPercent)
        assertTrue(withExternal.chapters.last().isOfficialExternal)

        val withoutExternal = ChapterFlowEngine.curateChapters(input, includeExternalOfficial = false)
        assertEquals(2, withoutExternal.chapters.size)
        assertFalse(withoutExternal.chapters.any { it.id == "c13_ext" })
    }

    @Test
    fun testDetectsLeadingMissingChaptersWhenStartIsAfterChapter1() {
        val input = (151..161).map { num ->
            rawChapter(id = "c$num", chapterRaw = num.toString(), chapterNum = num.toDouble())
        }

        val result = ChapterFlowEngine.curateChapters(input)

        assertEquals(11, result.chapters.size)
        assertEquals(1, result.gaps.size)
        assertEquals(0, result.gaps[0].afterChapter)
        assertEquals(151, result.gaps[0].beforeChapter)
        assertEquals(150, result.gaps[0].missingCount)
        assertEquals("Ch. 1–150", result.gaps[0].describe())
        assertEquals(7, result.flowCompletenessPercent)
    }

    @Test
    fun testSingleMissingChapter1Detected() {
        val input = listOf(
            rawChapter(id = "c2", chapterRaw = "2", chapterNum = 2.0),
            rawChapter(id = "c3", chapterRaw = "3", chapterNum = 3.0),
            rawChapter(id = "c4", chapterRaw = "4", chapterNum = 4.0)
        )

        val result = ChapterFlowEngine.curateChapters(input)

        assertEquals(1, result.gaps.size)
        assertEquals(0, result.gaps[0].afterChapter)
        assertEquals(2, result.gaps[0].beforeChapter)
        assertEquals(1, result.gaps[0].missingCount)
        assertEquals("Ch. 1", result.gaps[0].describe())
        assertEquals(75, result.flowCompletenessPercent)
    }

    @Test
    fun testCompleteSeriesFromChapter1Has100PercentAndNoGaps() {
        val input = listOf(
            rawChapter(id = "c1", chapterRaw = "1", chapterNum = 1.0),
            rawChapter(id = "c2", chapterRaw = "2", chapterNum = 2.0),
            rawChapter(id = "c3", chapterRaw = "3", chapterNum = 3.0),
            rawChapter(id = "c4", chapterRaw = "4", chapterNum = 4.0)
        )

        val result = ChapterFlowEngine.curateChapters(input)

        assertTrue(result.gaps.isEmpty())
        assertEquals(100, result.flowCompletenessPercent)
    }

    @Test
    fun testOneshotOnlySeriesHas100PercentAndNoGaps() {
        val input = listOf(
            rawChapter(id = "os1", chapterRaw = null, chapterNum = null, title = "Oneshot Special")
        )

        val result = ChapterFlowEngine.curateChapters(input)

        assertEquals(1, result.chapters.size)
        assertTrue(result.gaps.isEmpty())
        assertEquals(100, result.flowCompletenessPercent)
    }

    @Test
    fun curateChaptersFallsBackToNonEnglishWhenZeroEnglishExist() {
        val input = listOf(
            rawChapter(id = "jp1", chapterRaw = "1", chapterNum = 1.0, language = "ja", pages = 20),
            rawChapter(id = "jp2", chapterRaw = "2", chapterNum = 2.0, language = "ja", pages = 20)
        )

        val result = ChapterFlowEngine.curateChapters(input)
        assertEquals(2, result.chapters.size)
        assertEquals(100, result.flowCompletenessPercent)
    }
}
