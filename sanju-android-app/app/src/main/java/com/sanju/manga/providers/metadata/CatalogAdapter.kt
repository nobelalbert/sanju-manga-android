package com.sanju.manga.providers.metadata

import com.sanju.manga.model.*
import com.sanju.manga.providers.*
import okhttp3.OkHttpClient
import okhttp3.Request

abstract class CatalogAdapter(client: OkHttpClient, id: String, name: String, priority: Int) :
    HttpAdapter(client, id, name, priority, AccessRequirement.API_UNAVAILABLE), MetadataProvider {
    override val capabilities = setOf(ProviderCapability.METADATA, ProviderCapability.CATALOG_SEARCH)
    protected abstract fun request(query: String?, format: SeriesFormat?, trending: Boolean, offset: Int, limit: Int): Request
    protected abstract fun parse(body: String): List<MangaSeries>
    override fun probe() = request(null, null, false, 0, 1)

    private suspend fun fetch(query: String?, format: SeriesFormat?, trending: Boolean, offset: Int, limit: Int) =
        section(execute(request(query, format, trending, offset.coerceAtLeast(0), limit.coerceIn(1, 50)))) { body ->
            parse(body).filter { format == null || it.format == format }.take(limit.coerceAtLeast(0))
        }

    override suspend fun searchMetadata(query: String, formatFilter: SeriesFormat?, limit: Int) =
        fetch(query.trim().ifEmpty { null }, formatFilter, false, 0, limit)

    override suspend fun discoverMetadata(formatFilter: SeriesFormat?, trendingOnly: Boolean, offset: Int, limit: Int) =
        fetch(null, formatFilter, trendingOnly, offset, limit)

    override suspend fun enrichMetadata(series: MangaSeries): MangaSeries? =
        searchMetadata(series.title, limit = 10).results.firstOrNull { it.matches(series) }
}
