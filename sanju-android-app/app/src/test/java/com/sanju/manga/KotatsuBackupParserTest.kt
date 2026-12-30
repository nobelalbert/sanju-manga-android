package com.sanju.manga

import com.sanju.manga.engine.KotatsuBackupParser
import com.sanju.manga.model.LibraryCategory
import com.sanju.manga.model.LibraryEntry
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.model.OfficialLink
import com.sanju.manga.model.SeriesFormat
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class KotatsuBackupParserTest {

    @Test
    fun parseBackupJsonSupportsKotatsuV7ToV9NestedAndFlatFormat() {
        val kotatsuJson = """
            {
              "favourites": [
                {
                  "manga_id": 1001,
                  "category": "READING",
                  "manga": {
                    "title": "Solo Leveling",
                    "url": "https://tapas.io/series/solo-leveling-comic",
                    "source": "TAPAS"
                  }
                },
                {
                  "title": "Omniscient Reader",
                  "url": "https://www.webtoons.com/en/action/omniscient-reader/list?title_no=2154",
                  "source": "WEBTOON",
                  "category": "PLAN_TO_READ"
                }
              ]
            }
        """.trimIndent()

        val imported = KotatsuBackupParser.parseBackupJson(kotatsuJson)

        assertEquals(2, imported.size)
        assertEquals("Solo Leveling", imported[0].title)
        assertEquals("https://tapas.io/series/solo-leveling-comic", imported[0].altUrl)
        assertEquals("TAPAS", imported[0].sourceHint)
        assertEquals(LibraryCategory.READING, imported[0].category)

        assertEquals("Omniscient Reader", imported[1].title)
        assertEquals("WEBTOON", imported[1].sourceHint)
        assertEquals(LibraryCategory.PLAN_TO_READ, imported[1].category)
    }

    @Test
    fun parseBackupStreamParsesInMemoryKotatsuBkZipWithCategoriesAndDeduplication() {
        val categoriesJson = """
            [
              {"category_id": 1, "title": "Reading"},
              {"category_id": 2, "title": "Completed"}
            ]
        """.trimIndent()

        val favouritesJson = """
            [
              {
                "category_id": 2,
                "manga": {
                  "title": "Fullmetal Alchemist",
                  "public_url": "https://www.viz.com/fullmetal-alchemist",
                  "source": "VIZ"
                }
              },
              {
                "category_id": 1,
                "manga": {
                  "title": "Tower of God",
                  "public_url": "https://www.webtoons.com/en/fantasy/tower-of-god/list?title_no=95",
                  "source": "WEBTOON"
                }
              }
            ]
        """.trimIndent()

        val historyJson = """
            [
              {
                "manga": {
                  "title": "tower of god",
                  "source": "WEBTOON"
                }
              },
              {
                "manga": {
                  "title": "Chainsaw Man",
                  "public_url": "https://mangaplus.shueisha.co.jp/titles/100037",
                  "source": "MANGAPLUS"
                }
              }
            ]
        """.trimIndent()

        val zipBytes = createZipBytes(
            mapOf(
                "categories" to categoriesJson,
                "favourites" to favouritesJson,
                "history" to historyJson
            )
        )

        // Test with .bk.zip file name
        val importedByName = KotatsuBackupParser.parseBackupStream(
            ByteArrayInputStream(zipBytes),
            fileName = "kotatsu_backup.bk.zip"
        )
        assertEquals(3, importedByName.size)
        assertEquals("Fullmetal Alchemist", importedByName[0].title)
        assertEquals(LibraryCategory.COMPLETED, importedByName[0].category)
        assertEquals("Tower of God", importedByName[1].title)
        assertEquals(LibraryCategory.READING, importedByName[1].category)
        assertEquals("Chainsaw Man", importedByName[2].title)

        // Test pure PK\x03\x04 signature detection without a file name
        val importedByMagic = KotatsuBackupParser.parseBackupStream(
            ByteArrayInputStream(zipBytes),
            fileName = null
        )
        assertEquals(3, importedByMagic.size)
    }

    @Test
    fun exportAndReimportSanjuBackupRoundTrip() {
        val entries = listOf(
            LibraryEntry(
                series = MangaSeries(
                    id = "md-1",
                    title = "Frieren: Beyond Journey's End",
                    format = SeriesFormat.MANGA,
                    primarySource = "MangaDex",
                    officialLinks = listOf(OfficialLink("VIZ", "https://www.viz.com/frieren"))
                ),
                category = LibraryCategory.READING,
                addedAtMs = 1_700_000_000_000L,
                lastReadChapterLabel = "Ch. 120"
            ),
            LibraryEntry(
                series = MangaSeries(
                    id = "md-2",
                    title = "The Beginning After the End",
                    format = SeriesFormat.MANHWA,
                    primarySource = "Tapas",
                    officialLinks = listOf(OfficialLink("Tapas", "https://tapas.io/series/tbate-comic"))
                ),
                category = LibraryCategory.COMPLETED,
                addedAtMs = 1_700_000_001_000L
            )
        )

        val exportedJson = KotatsuBackupParser.exportSanjuBackupJson(entries)
        val root = JSONObject(exportedJson)
        assertEquals("Sanju", root.getString("app"))
        assertEquals(1, root.getInt("version"))
        assertTrue(root.getLong("exportedAtMs") > 0L)
        assertEquals(2, root.getJSONArray("library").length())

        val reimported = KotatsuBackupParser.parseBackupJson(exportedJson)
        assertEquals(2, reimported.size)
        assertEquals("Frieren: Beyond Journey's End", reimported[0].title)
        assertEquals(LibraryCategory.READING, reimported[0].category)
        assertEquals("MangaDex", reimported[0].sourceHint)
        assertEquals("https://www.viz.com/frieren", reimported[0].altUrl)

        assertEquals("The Beginning After the End", reimported[1].title)
        assertEquals(LibraryCategory.COMPLETED, reimported[1].category)
        assertEquals("Tapas", reimported[1].sourceHint)
    }

    @Test
    fun parseBackupJsonHandlesPlainArraySkipsBlanksAndDeduplicates() {
        val plainJson = """
            [
              "Vagabond",
              "  vagabond  ",
              "",
              "   ",
              {"name": "Berserk", "source": "Dark Horse"},
              {"title": "BERSERK"},
              {"title": "   "}
            ]
        """.trimIndent()

        val imported = KotatsuBackupParser.parseBackupJson(plainJson)
        assertEquals(2, imported.size)
        assertEquals("Vagabond", imported[0].title)
        assertEquals("Berserk", imported[1].title)
        assertEquals("Dark Horse", imported[1].sourceHint)
    }

    private fun createZipBytes(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
