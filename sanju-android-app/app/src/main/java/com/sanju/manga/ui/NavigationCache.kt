package com.sanju.manga.ui

import com.sanju.manga.model.CuratedChapter
import com.sanju.manga.model.MangaSeries
import com.sanju.manga.providers.ProviderChapterListing
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight in-memory navigation cache so Activities pass compact String IDs via Intent extras
 * rather than large Parcelable graphs.
 */
object NavigationCache {
    private val seriesMap = ConcurrentHashMap<String, MangaSeries>()
    private val chaptersMap = ConcurrentHashMap<String, List<CuratedChapter>>()

    private val listingsMap = ConcurrentHashMap<String, List<ProviderChapterListing>>()
    private val activeProviders = ConcurrentHashMap<String, String>()

    fun putProviderListings(seriesId: String, listings: List<ProviderChapterListing>) {
        listingsMap[seriesId] = listings
    }

    fun getProviderListings(seriesId: String): List<ProviderChapterListing> = listingsMap[seriesId].orEmpty()

    fun putActiveProviderId(seriesId: String, providerId: String?) {
        if (providerId == null) activeProviders.remove(seriesId) else activeProviders[seriesId] = providerId
    }

    fun getActiveProviderId(seriesId: String): String? = activeProviders[seriesId]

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
