package com.sanju.manga.data

import android.content.Context
import android.content.SharedPreferences
import com.sanju.manga.engine.ChapterFlowEngine
import com.sanju.manga.engine.UrlPolicy
import com.sanju.manga.model.HistoryEntry
import com.sanju.manga.model.ImportedTitle
import com.sanju.manga.model.LibraryCategory
import com.sanju.manga.model.LibraryEntry
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.model.OfficialLink
import com.sanju.manga.model.ReadingMode
import com.sanju.manga.model.SeriesFormat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Local-only SharedPreferences storage for the user's manga/manhwa library, reading history,
 * per-series read chapters, reading mode preferences, and Data Saver toggle.
 */
class LibraryStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getLibrary(category: LibraryCategory? = null): List<LibraryEntry> {
        val entries = loadLibraryEntries()
        val filtered = if (category != null) {
            entries.filter { it.category == category }
        } else {
            entries
        }
        return filtered.sortedByDescending { maxOf(it.lastReadAtMs, it.addedAtMs) }
    }

    @Synchronized
    fun isInLibrary(seriesId: String): Boolean {
        return loadLibraryEntries().any { it.series.id == seriesId }
    }

    @Synchronized
    fun getLibraryEntry(seriesId: String): LibraryEntry? {
        return loadLibraryEntries().firstOrNull { it.series.id == seriesId }
    }

    @Synchronized
    fun saveToLibrary(series: MangaSeries, category: LibraryCategory = LibraryCategory.READING) {
        val entries = loadLibraryEntries().toMutableList()
        val existingIndex = entries.indexOfFirst { it.series.id == series.id }
        if (existingIndex >= 0) {
            val existing = entries[existingIndex]
            entries[existingIndex] = existing.copy(
                series = series,
                category = category
            )
        } else {
            entries.add(
                LibraryEntry(
                    series = series,
                    category = category,
                    addedAtMs = System.currentTimeMillis()
                )
            )
        }
        saveLibraryEntries(entries)
    }

    @Synchronized
    fun removeFromLibrary(seriesId: String) {
        val entries = loadLibraryEntries()
        val updated = entries.filterNot { it.series.id == seriesId }
        if (updated.size != entries.size) {
            saveLibraryEntries(updated)
        }
    }

    @Synchronized
    fun updateCategory(seriesId: String, category: LibraryCategory) {
        val entries = loadLibraryEntries().toMutableList()
        val index = entries.indexOfFirst { it.series.id == seriesId }
        if (index >= 0) {
            entries[index] = entries[index].copy(category = category)
            saveLibraryEntries(entries)
        }
    }

    @Synchronized
    fun getHistory(): List<HistoryEntry> {
        return loadHistoryEntries()
            .sortedByDescending { it.readAtMs }
            .take(MAX_HISTORY_ITEMS)
    }

    @Synchronized
    fun recordReadProgress(
        series: MangaSeries,
        chapterId: String,
        chapterLabel: String,
        chapterTitle: String,
        pageIndex: Int,
        totalPages: Int,
        chapterNumber: Double? = null
    ) {
        val now = System.currentTimeMillis()
        val safePage = pageIndex.coerceAtLeast(0)
        val safeTotal = totalPages.coerceAtLeast(0)

        // 1. Update recent history (deduplicated per series, newest first, capped at 100).
        val history = loadHistoryEntries()
            .filterNot { it.series.id == series.id }
            .toMutableList()
        history.add(
            0,
            HistoryEntry(
                series = series,
                chapterId = chapterId,
                chapterLabel = chapterLabel,
                chapterTitle = chapterTitle,
                pageIndex = safePage,
                totalPages = safeTotal,
                readAtMs = now
            )
        )
        saveHistoryEntries(history.sortedByDescending { it.readAtMs }.take(MAX_HISTORY_ITEMS))

        // 2. Mark chapter as read.
        markChapterRead(series.id, chapterId)
        markChapterNumberRead(series.id, chapterNumber ?: ChapterFlowEngine.parseChapterNumber(chapterLabel))

        // 3. Update LibraryEntry last-read fields if series is in the user's library.
        val library = loadLibraryEntries().toMutableList()
        val libIndex = library.indexOfFirst { it.series.id == series.id }
        if (libIndex >= 0) {
            val existing = library[libIndex]
            library[libIndex] = existing.copy(
                series = series,
                lastReadChapterId = chapterId,
                lastReadChapterLabel = chapterLabel,
                lastReadPage = safePage,
                lastReadAtMs = now
            )
            saveLibraryEntries(library)
        }
    }

    @Synchronized
    fun getReadChapterIds(seriesId: String): Set<String> {
        val raw = prefs.getString(readChaptersKey(seriesId), null) ?: return emptySet()
        return try {
            val arr = JSONArray(raw)
            val result = LinkedHashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val id = arr.optString(i).trim()
                if (id.isNotEmpty()) result.add(id)
            }
            result
        } catch (_: Exception) {
            emptySet()
        }
    }

    @Synchronized
    fun markChapterRead(seriesId: String, chapterId: String) {
        val cleanChapterId = chapterId.trim()
        if (seriesId.isBlank() || cleanChapterId.isEmpty()) return

        val current = getReadChapterIds(seriesId).toMutableSet()
        if (current.add(cleanChapterId)) {
            val arr = JSONArray()
            for (id in current) {
                arr.put(id)
            }
            prefs.edit().putString(readChaptersKey(seriesId), arr.toString()).apply()
        }
    }

    private fun normalizedNumber(number: Double?): String? =
        number?.takeIf { it.isFinite() && it >= 0.0 }?.let { ChapterFlowEngine.formatChapterNumber(it, null) }

    @Synchronized
    fun getReadChapterNumbers(seriesId: String): Set<String> =
        prefs.getStringSet("read_numbers_$seriesId", null)?.toSet().orEmpty()

    @Synchronized
    fun markChapterNumberRead(seriesId: String, chapterNumber: Double?) {
        if (seriesId.isBlank()) return
        val number = normalizedNumber(chapterNumber) ?: return
        val current = getReadChapterNumbers(seriesId)
        if (number !in current) {
            prefs.edit().putStringSet("read_numbers_$seriesId", current + number).apply()
        }
    }

    @Synchronized
    fun isChapterRead(seriesId: String, chapterId: String, chapterNumber: Double?): Boolean {
        if (chapterId.trim() in getReadChapterIds(seriesId)) return true
        val number = normalizedNumber(chapterNumber) ?: return false
        return number in getReadChapterNumbers(seriesId)
    }

    fun getOpdsCatalogUrl(): String = prefs.getString(KEY_OPDS_URL, null).orEmpty()

    fun setOpdsCatalogUrl(url: String) {
        val clean = url.trim()
        when {
            clean.isEmpty() -> prefs.edit().remove(KEY_OPDS_URL).apply()
            UrlPolicy.isSafeHttpsUrl(clean) -> prefs.edit().putString(KEY_OPDS_URL, clean).apply()
        }
    }

    fun getPreferredProviderId(seriesId: String): String? =
        prefs.getString("preferred_provider_$seriesId", null)

    fun setPreferredProviderId(seriesId: String, providerId: String?) {
        if (seriesId.isBlank()) return
        val clean = providerId?.trim()?.takeIf { it.isNotEmpty() }
        prefs.edit().putString("preferred_provider_$seriesId", clean).apply()
    }

    @Synchronized
    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    fun isDataSaverEnabled(): Boolean {
        return prefs.getBoolean(KEY_DATA_SAVER, false)
    }

    fun setDataSaverEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DATA_SAVER, enabled).apply()
    }

    fun getPreferredReadingMode(seriesId: String, defaultMode: ReadingMode): ReadingMode {
        val saved = prefs.getString(readingModeKey(seriesId), null) ?: return defaultMode
        return ReadingMode.entries.firstOrNull { it.name == saved } ?: defaultMode
    }

    fun setPreferredReadingMode(seriesId: String, mode: ReadingMode) {
        if (seriesId.isBlank()) return
        prefs.edit().putString(readingModeKey(seriesId), mode.name).apply()
    }

    @Synchronized
    fun mergeImportedTitles(imported: List<ImportedTitle>): Int {
        if (imported.isEmpty()) return 0

        val entries = loadLibraryEntries().toMutableList()
        val existingNormalizedTitles = entries
            .map { normalizeTitle(it.series.title) }
            .toMutableSet()
        val existingIds = entries
            .map { it.series.id }
            .toMutableSet()

        var addedCount = 0
        val now = System.currentTimeMillis()

        for (item in imported) {
            val cleanTitle = WHITESPACE_REGEX.replace(item.title.trim(), " ")
            if (cleanTitle.isEmpty()) continue

            val normalizedTitle = cleanTitle.lowercase(Locale.US)
            val normalizedKey = NON_ALNUM_REGEX.replace(normalizedTitle, "_")
                .trim('_')
                .ifEmpty { normalizedTitle }
            val placeholderId = "imported:$normalizedKey"

            if (normalizedTitle in existingNormalizedTitles || placeholderId in existingIds) {
                continue
            }

            val sourceLabel = item.sourceHint?.trim()?.takeIf { it.isNotEmpty() } ?: "Kotatsu Import"
            val officialLinks = if (UrlPolicy.isSafeHttpsUrl(item.altUrl)) {
                listOf(OfficialLink(sourceName = sourceLabel, url = item.altUrl!!.trim()))
            } else {
                emptyList()
            }

            val placeholderSeries = MangaSeries(
                id = placeholderId,
                title = cleanTitle,
                primarySource = sourceLabel,
                officialLinks = officialLinks
            )

            entries.add(
                LibraryEntry(
                    series = placeholderSeries,
                    category = item.category,
                    addedAtMs = now + addedCount
                )
            )
            existingNormalizedTitles.add(normalizedTitle)
            existingIds.add(placeholderId)
            addedCount++
        }

        if (addedCount > 0) {
            saveLibraryEntries(entries)
        }
        return addedCount
    }

    private fun loadLibraryEntries(): List<LibraryEntry> {
        val raw = prefs.getString(KEY_LIBRARY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<LibraryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                deserializeLibraryEntry(obj)?.let { list.add(it) }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveLibraryEntries(entries: List<LibraryEntry>) {
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(serializeLibraryEntry(entry))
        }
        prefs.edit().putString(KEY_LIBRARY, arr.toString()).apply()
    }

    private fun loadHistoryEntries(): List<HistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<HistoryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                deserializeHistoryEntry(obj)?.let { list.add(it) }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveHistoryEntries(entries: List<HistoryEntry>) {
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(serializeHistoryEntry(entry))
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    private fun serializeLibraryEntry(entry: LibraryEntry): JSONObject {
        return JSONObject().apply {
            put("series", serializeSeries(entry.series))
            put("category", entry.category.name)
            put("addedAtMs", entry.addedAtMs)
            entry.lastReadChapterId?.let { put("lastReadChapterId", it) }
            entry.lastReadChapterLabel?.let { put("lastReadChapterLabel", it) }
            put("lastReadPage", entry.lastReadPage)
            put("lastReadAtMs", entry.lastReadAtMs)
        }
    }

    private fun deserializeLibraryEntry(obj: JSONObject): LibraryEntry? {
        val seriesObj = obj.optJSONObject("series") ?: return null
        val series = deserializeSeries(seriesObj) ?: return null
        return LibraryEntry(
            series = series,
            category = LibraryCategory.fromName(obj.optNullableString("category")),
            addedAtMs = obj.optLong("addedAtMs", 0L),
            lastReadChapterId = obj.optNullableString("lastReadChapterId"),
            lastReadChapterLabel = obj.optNullableString("lastReadChapterLabel"),
            lastReadPage = obj.optInt("lastReadPage", 0),
            lastReadAtMs = obj.optLong("lastReadAtMs", 0L)
        )
    }

    private fun serializeHistoryEntry(entry: HistoryEntry): JSONObject {
        return JSONObject().apply {
            put("series", serializeSeries(entry.series))
            put("chapterId", entry.chapterId)
            put("chapterLabel", entry.chapterLabel)
            put("chapterTitle", entry.chapterTitle)
            put("pageIndex", entry.pageIndex)
            put("totalPages", entry.totalPages)
            put("readAtMs", entry.readAtMs)
        }
    }

    private fun deserializeHistoryEntry(obj: JSONObject): HistoryEntry? {
        val seriesObj = obj.optJSONObject("series") ?: return null
        val series = deserializeSeries(seriesObj) ?: return null
        val chapterId = obj.optNullableString("chapterId") ?: return null
        return HistoryEntry(
            series = series,
            chapterId = chapterId,
            chapterLabel = obj.optString("chapterLabel", ""),
            chapterTitle = obj.optString("chapterTitle", ""),
            pageIndex = obj.optInt("pageIndex", 0),
            totalPages = obj.optInt("totalPages", 0),
            readAtMs = obj.optLong("readAtMs", 0L)
        )
    }

    private fun serializeSeries(series: MangaSeries): JSONObject {
        return JSONObject().apply {
            put("id", series.id)
            series.mangadexId?.let { put("mangadexId", it) }
            series.anilistId?.let { put("anilistId", it) }
            put("title", series.title)
            put("altTitles", JSONArray(series.altTitles))
            put("coverUrl", series.coverUrl)
            put("format", series.format.name)
            put("status", series.status)
            put("author", series.author)
            put("artist", series.artist)
            put("sourceIds", JSONObject(series.sourceIds))
            put("discoveredByProviders", JSONArray(series.discoveredByProviders))
            put("description", series.description)
            put("tags", JSONArray(series.tags))
            series.rating?.let { put("rating", it) }
            series.year?.let { put("year", it) }
            put("primarySource", series.primarySource)
            val linksArr = JSONArray()
            for (link in series.officialLinks) {
                linksArr.put(
                    JSONObject().apply {
                        put("sourceName", link.sourceName)
                        put("url", link.url)
                    }
                )
            }
            put("officialLinks", linksArr)
            series.totalChaptersHint?.let { put("totalChaptersHint", it) }
        }
    }

    private fun deserializeSeries(obj: JSONObject): MangaSeries? {
        val id = obj.optNullableString("id") ?: return null
        val title = obj.optNullableString("title") ?: return null

        val formatName = obj.optNullableString("format")
        val format = SeriesFormat.entries.firstOrNull { it.name == formatName } ?: SeriesFormat.MANGA

        val altTitles = parseStringList(obj.optJSONArray("altTitles"))
        val tags = parseStringList(obj.optJSONArray("tags"))
        val sourceIds = buildMap {
            val ids = obj.optJSONObject("sourceIds") ?: return@buildMap
            for (provider in ids.keys()) {
                ids.optNullableString(provider)?.let { put(provider, it) }
            }
        }

        val officialLinks = mutableListOf<OfficialLink>()
        val linksArr = obj.optJSONArray("officialLinks")
        if (linksArr != null) {
            for (i in 0 until linksArr.length()) {
                val linkObj = linksArr.optJSONObject(i) ?: continue
                val sourceName = linkObj.optNullableString("sourceName") ?: continue
                val url = linkObj.optNullableString("url") ?: continue
                officialLinks.add(OfficialLink(sourceName = sourceName, url = url))
            }
        }

        return MangaSeries(
            id = id,
            mangadexId = obj.optNullableString("mangadexId"),
            anilistId = obj.optNullableInt("anilistId"),
            title = title,
            altTitles = altTitles,
            coverUrl = obj.optString("coverUrl", ""),
            format = format,
            status = obj.optString("status", "Ongoing"),
            author = obj.optString("author", ""),
            artist = obj.optString("artist", ""),
            sourceIds = sourceIds,
            discoveredByProviders = parseStringList(obj.optJSONArray("discoveredByProviders")),
            description = obj.optString("description", ""),
            tags = tags,
            rating = obj.optNullableDouble("rating"),
            year = obj.optNullableInt("year"),
            primarySource = obj.optString("primarySource", "MangaDex"),
            officialLinks = officialLinks,
            totalChaptersHint = obj.optNullableInt("totalChaptersHint")
        )
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val list = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val value = arr.optString(i).trim()
            if (value.isNotEmpty()) list.add(value)
        }
        return list
    }

    private fun readChaptersKey(seriesId: String): String = "$KEY_READ_CHAPTERS_PREFIX$seriesId"

    private fun readingModeKey(seriesId: String): String = "$KEY_READING_MODE_PREFIX$seriesId"

    private fun normalizeTitle(title: String): String {
        return WHITESPACE_REGEX.replace(title.trim(), " ").lowercase(Locale.US)
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.optNullableInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        return optInt(key)
    }

    private fun JSONObject.optNullableDouble(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        return optDouble(key).takeIf { !it.isNaN() }
    }

    companion object {
        private const val PREFS_NAME = "sanju_library_store"
        private const val KEY_LIBRARY = "library_entries_json"
        private const val KEY_HISTORY = "history_entries_json"
        private const val KEY_READ_CHAPTERS_PREFIX = "read_chapters_"
        private const val KEY_DATA_SAVER = "data_saver_enabled"
        private const val KEY_OPDS_URL = "opds_catalog_url"
        private const val KEY_READING_MODE_PREFIX = "reading_mode_"
        private const val MAX_HISTORY_ITEMS = 100

        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
    }
}
