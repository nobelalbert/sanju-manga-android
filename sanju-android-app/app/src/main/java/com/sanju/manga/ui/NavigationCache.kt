package com.sanju.manga.ui

import com.sanju.manga.model.CuratedChapter
import com.sanju.manga.model.MangaSeries
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight in-memory navigation cache so Activities pass compact String IDs via Intent extras
 * rather than large Parcelable graphs.
 */
object NavigationCache {
    private val seriesMap = ConcurrentHashMap<String, MangaSeries>()
    private val chaptersMap = ConcurrentHashMap<String, List<CuratedChapter>>()

    fun putSeries(series: MangaSeries) {
        seriesMap[series.id] = series
    }

    fun getSeries(seriesId: String?): MangaSeries? {
        if (seriesId.isNullOrBlank()) return null
        return seriesMap[seriesId]
    }

    fun putChapters(seriesId: String, chapters: List<CuratedChapter>) {
        chaptersMap[seriesId] = chapters
    }

    fun getChapters(seriesId: String?): List<CuratedChapter> {
        if (seriesId.isNullOrBlank()) return emptyList()
        return chaptersMap[seriesId].orEmpty()
    }
}
