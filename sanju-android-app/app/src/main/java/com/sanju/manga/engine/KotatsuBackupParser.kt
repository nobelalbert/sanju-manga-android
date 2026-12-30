package com.sanju.manga.engine

import com.sanju.manga.model.ImportedTitle
import com.sanju.manga.model.LibraryCategory
import com.sanju.manga.model.LibraryEntry
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Parses Kotatsu (.bk.zip / .zip / JSON) and Sanju backup files safely with zip-bomb limits,
 * and exports Sanju libraries to formatted JSON.
 */
object KotatsuBackupParser {

    private const val MAX_ZIP_ENTRIES = 50
    private const val MAX_ENTRY_BYTES = 10 * 1024 * 1024 // 10 MB per entry
    private const val READ_BUFFER_SIZE = 8192

    private val KNOWN_BACKUP_ENTRY_NAMES = setOf(
        "favourites",
        "favourites.json",
        "favorites",
        "favorites.json",
        "history",
        "history.json",
        "manga",
        "manga.json",
        "library",
        "library.json"
    )

    private val WHITESPACE_REGEX = Regex("""\s+""")

    /**
     * Parses a Kotatsu ZIP backup stream (`.bk.zip` / `.zip` or PK\x03\x04 magic header)
     * or a plain UTF-8 JSON backup stream into deduplicated [ImportedTitle] entries.
     */
    fun parseBackupStream(inputStream: InputStream, fileName: String? = null): List<ImportedTitle> {
        val buffered = if (inputStream is BufferedInputStream) {
            inputStream
        } else {
            BufferedInputStream(inputStream)
        }

        val header = ByteArray(4)
        buffered.mark(4)
        val bytesRead = buffered.read(header)
        buffered.reset()

        val hasZipSignature = bytesRead == 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            (header[2] == 0x03.toByte() && header[3] == 0x04.toByte() ||
                header[2] == 0x05.toByte() && header[3] == 0x06.toByte())

        val lowerFileName = fileName?.lowercase(Locale.US).orEmpty()
        val hasZipExtension = lowerFileName.endsWith(".bk.zip") || lowerFileName.endsWith(".zip")

        return if (hasZipSignature || hasZipExtension) {
            parseZipBackup(buffered)
        } else {
            val jsonText = readBoundedUtf8(buffered, MAX_ENTRY_BYTES) ?: return emptyList()
            parseBackupJson(jsonText)
        }
    }

    /**
     * Parses Kotatsu v7-v9 JSON, Sanju export JSON, or plain JSON arrays of titles/objects.
     */
    fun parseBackupJson(jsonText: String): List<ImportedTitle> {
        val cleaned = jsonText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return emptyList()

        val root = try {
            JSONTokener(cleaned).nextValue()
        } catch (_: Exception) {
            return emptyList()
        }

        val collected = mutableListOf<ImportedTitle>()
        when (root) {
            is JSONObject -> extractFromRootObject(root, emptyMap(), collected)
            is JSONArray -> extractFromArray(root, emptyMap(), collected)
            else -> return emptyList()
        }

        return deduplicateTitles(collected)
    }

    /**
     * Exports a Sanju library to clean, indented JSON compatible with [parseBackupJson].
     */
    fun exportSanjuBackupJson(entries: List<LibraryEntry>): String {
        val root = JSONObject()
        root.put("app", "Sanju")
        root.put("version", 1)
        root.put("exportedAtMs", System.currentTimeMillis())

        val libraryArray = JSONArray()
        for (entry in entries) {
            val item = JSONObject()
            item.put("id", entry.series.id)
            item.put("title", entry.series.title)
            item.put("category", entry.category.name)
            item.put("format", entry.series.format.name)
            item.put("source", entry.series.primarySource)
            entry.series.officialLinks.firstOrNull()?.url?.takeIf { it.isNotBlank() }?.let { url ->
                item.put("altUrl", url)
            }
            item.put("addedAtMs", entry.addedAtMs)
            entry.lastReadChapterLabel?.takeIf { it.isNotBlank() }?.let { label ->
                item.put("lastReadChapterLabel", label)
            }
            libraryArray.put(item)
        }
        root.put("library", libraryArray)
        return root.toString(2)
    }

    private fun parseZipBackup(inputStream: InputStream): List<ImportedTitle> {
        val entryPayloads = LinkedHashMap<String, String>()
        var categoryMap: Map<Long, LibraryCategory> = emptyMap()

        try {
            ZipInputStream(inputStream).use { zis ->
                var entriesProcessed = 0
                while (entriesProcessed < MAX_ZIP_ENTRIES) {
                    val entry = zis.nextEntry ?: break
                    entriesProcessed++
                    try {
                        if (entry.isDirectory) continue
                        val baseName = entry.name
                            .substringAfterLast('/')
                            .substringAfterLast('\\')
                            .lowercase(Locale.US)

                        if (baseName == "categories" || baseName == "categories.json") {
                            val text = readBoundedUtf8(zis, MAX_ENTRY_BYTES)
                            if (text != null) {
                                categoryMap = parseKotatsuCategories(text)
                            }
                            continue
                        }

                        if (!isRelevantZipEntry(baseName)) continue

                        val content = readBoundedUtf8(zis, MAX_ENTRY_BYTES) ?: continue
                        entryPayloads[baseName] = content
                    } finally {
                        zis.closeEntry()
                    }
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }

        // Process favourites/library entries before history/generic entries so library categories win on duplicates.
        val orderedPayloads = entryPayloads.entries.sortedBy { (name, _) ->
            when {
                name.startsWith("favourit") || name.startsWith("favorit") || name.startsWith("library") -> 0
                name.startsWith("manga") -> 1
                name.startsWith("history") -> 2
                else -> 3
            }
        }

        val collected = mutableListOf<ImportedTitle>()
        for ((_, payload) in orderedPayloads) {
            val cleaned = payload.removePrefix("\uFEFF").trim()
            if (cleaned.isEmpty()) continue
            val parsed = try {
                JSONTokener(cleaned).nextValue()
            } catch (_: Exception) {
                continue
            }
            when (parsed) {
                is JSONObject -> extractFromRootObject(parsed, categoryMap, collected)
                is JSONArray -> extractFromArray(parsed, categoryMap, collected)
            }
        }

        return deduplicateTitles(collected)
    }

    private fun isRelevantZipEntry(baseName: String): Boolean {
        if (baseName in KNOWN_BACKUP_ENTRY_NAMES) return true
        return baseName.endsWith(".json")
    }

    private fun parseKotatsuCategories(jsonText: String): Map<Long, LibraryCategory> {
        val cleaned = jsonText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return emptyMap()

        val result = HashMap<Long, LibraryCategory>()
        val parsed = try {
            JSONTokener(cleaned).nextValue()
        } catch (_: Exception) {
            return emptyMap()
        }

        if (parsed is JSONArray) {
            for (i in 0 until parsed.length()) {
                val obj = parsed.optJSONObject(i) ?: continue
                val id = obj.optLong("category_id", Long.MIN_VALUE)
                if (id == Long.MIN_VALUE) continue
                val title = obj.optNonNullString("title") ?: obj.optNonNullString("name")
                result[id] = parseCategory(title)
            }
        }
        return result
    }

    private fun extractFromRootObject(
        root: JSONObject,
        categoryMap: Map<Long, LibraryCategory>,
        out: MutableList<ImportedTitle>
    ) {
        var foundCollection = false

        val collectionKeys = listOf("library", "favourites", "favorites", "manga", "history", "items")
        for (key in collectionKeys) {
            val arr = root.optJSONArray(key)
            if (arr != null) {
                foundCollection = true
                extractFromArray(arr, categoryMap, out)
            }
        }

        if (!foundCollection) {
            extractFromObject(root, categoryMap)?.let { out.add(it) }
        }
    }

    private fun extractFromArray(
        array: JSONArray,
        categoryMap: Map<Long, LibraryCategory>,
        out: MutableList<ImportedTitle>
    ) {
        for (i in 0 until array.length()) {
            val item = array.opt(i) ?: continue
            when (item) {
                is String -> {
                    val clean = normalizeWhitespace(item)
                    if (clean.isNotEmpty()) {
                        out.add(ImportedTitle(title = clean))
                    }
                }
                is JSONObject -> {
                    extractFromObject(item, categoryMap)?.let { out.add(it) }
                }
            }
        }
    }

    private fun extractFromObject(
        obj: JSONObject,
        categoryMap: Map<Long, LibraryCategory>
    ): ImportedTitle? {
        val nestedManga = obj.optJSONObject("manga")
        val target = nestedManga ?: obj

        val rawTitle = target.optNonNullString("title")
            ?: target.optNonNullString("name")
            ?: obj.optNonNullString("title")
            ?: obj.optNonNullString("name")
            ?: return null

        val cleanTitle = normalizeWhitespace(rawTitle)
        if (cleanTitle.isEmpty()) return null

        val altUrl = target.optNonNullString("public_url")
            ?: target.optNonNullString("url")
            ?: target.optNonNullString("altUrl")
            ?: obj.optNonNullString("altUrl")
            ?: obj.optNonNullString("url")

        val sourceHint = target.optNonNullString("source")
            ?: target.optNonNullString("sourceHint")
            ?: target.optNonNullString("primarySource")
            ?: obj.optNonNullString("source")
            ?: obj.optNonNullString("sourceHint")

        val category = resolveCategory(obj, target, categoryMap)

        return ImportedTitle(
            title = cleanTitle,
            altUrl = altUrl,
            sourceHint = sourceHint,
            category = category
        )
    }

    private fun resolveCategory(
        outer: JSONObject,
        inner: JSONObject,
        categoryMap: Map<Long, LibraryCategory>
    ): LibraryCategory {
        val explicitCategory = outer.optNonNullString("category")
            ?: inner.optNonNullString("category")
        if (explicitCategory != null) {
            return parseCategory(explicitCategory)
        }

        if (outer.has("category_id") && !outer.isNull("category_id")) {
            val catId = outer.optLong("category_id", Long.MIN_VALUE)
            if (catId != Long.MIN_VALUE) {
                categoryMap[catId]?.let { return it }
            }
        }

        return LibraryCategory.READING
    }

    private fun parseCategory(raw: String?): LibraryCategory {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return LibraryCategory.READING

        LibraryCategory.entries.firstOrNull {
            it.name.equals(value, ignoreCase = true) || it.label.equals(value, ignoreCase = true)
        }?.let { return it }

        val lower = value.lowercase(Locale.US)
        return when {
            lower.contains("complet") || lower.contains("finish") -> LibraryCategory.COMPLETED
            lower.contains("plan") || lower.contains("later") || lower.contains("want") || lower.contains("queue") ->
                LibraryCategory.PLAN_TO_READ
            else -> LibraryCategory.READING
        }
    }

    private fun deduplicateTitles(items: List<ImportedTitle>): List<ImportedTitle> {
        val seen = LinkedHashMap<String, ImportedTitle>()
        for (item in items) {
            val cleanTitle = normalizeWhitespace(item.title)
            if (cleanTitle.isEmpty()) continue
            val key = cleanTitle.lowercase(Locale.US)
            if (!seen.containsKey(key)) {
                seen[key] = item.copy(title = cleanTitle)
            }
        }
        return seen.values.toList()
    }

    private fun readBoundedUtf8(inputStream: InputStream, maxBytes: Int): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER_SIZE)
        var total = 0
        while (true) {
            val count = inputStream.read(buffer)
            if (count == -1) break
            total += count
            if (total > maxBytes) {
                return null
            }
            output.write(buffer, 0, count)
        }
        return output.toString(StandardCharsets.UTF_8.name())
    }

    private fun normalizeWhitespace(value: String): String {
        return WHITESPACE_REGEX.replace(value.trim(), " ")
    }

    private fun JSONObject.optNonNullString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() }
    }
}
