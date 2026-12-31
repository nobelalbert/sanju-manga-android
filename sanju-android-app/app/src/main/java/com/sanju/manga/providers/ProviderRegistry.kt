package com.sanju.manga.providers

import com.sanju.manga.model.CuratedChapter

/** Lower priority numbers run first. Role-specific registration replaces only that role. */
class ProviderRegistry {
    private val lock = Any()
    private val metadata = linkedMapOf<String, MetadataProvider>()
    private val chapters = linkedMapOf<String, ChapterDiscoveryProvider>()
    private val readers = linkedMapOf<String, ReadingProvider>()
    private val disabled = mutableSetOf<String>()

    fun registerMetadataProvider(provider: MetadataProvider) {
        synchronized(lock) { metadata[provider.id] = provider }
    }

    fun unregisterMetadataProvider(id: String) {
        synchronized(lock) { metadata.remove(id) }
    }

    fun getMetadataProviders(enabledOnly: Boolean = true): List<MetadataProvider> =
        snapshot(metadata, enabledOnly)

    fun registerChapterProvider(provider: ChapterDiscoveryProvider) {
        synchronized(lock) { chapters[provider.id] = provider }
    }

    fun unregisterChapterProvider(id: String) {
        synchronized(lock) { chapters.remove(id) }
    }

    fun getChapterProviders(enabledOnly: Boolean = true): List<ChapterDiscoveryProvider> =
        snapshot(chapters, enabledOnly)

    fun registerReadingProvider(provider: ReadingProvider) {
        synchronized(lock) { readers[provider.id] = provider }
    }

    fun unregisterReadingProvider(id: String) {
        synchronized(lock) { readers.remove(id) }
    }

    fun getReadingProviders(enabledOnly: Boolean = true): List<ReadingProvider> =
        snapshot(readers, enabledOnly)

    private fun <T : ProviderAdapter> snapshot(providers: Map<String, T>, enabledOnly: Boolean): List<T> =
        synchronized(lock) {
            providers.filterKeys { !enabledOnly || it !in disabled }.values
        }.sortedBy { it.priority }

    /** Replace all roles atomically, preserving the user's enabled setting for this ID. */
    fun registerAdapter(adapter: ProviderAdapter) {
        val id = adapter.id
        synchronized(lock) {
            if (adapter is MetadataProvider) metadata[id] = adapter else metadata.remove(id)
            if (adapter is ChapterDiscoveryProvider) chapters[id] = adapter else chapters.remove(id)
            if (adapter is ReadingProvider) readers[id] = adapter else readers.remove(id)
        }
    }

    fun findReadingProviderFor(chapter: CuratedChapter): ReadingProvider? {
        val enabled = getReadingProviders()
        val exact = enabled.firstOrNull { it.id == chapter.providerId }
        if (exact != null && exact.canHandle(chapter)) return exact
        return enabled.firstOrNull { it !== exact && it.canHandle(chapter) }
    }

    /** Includes disabled adapters so they remain visible in provider settings. */
    fun getAllAdapters(): List<ProviderAdapter> = synchronized(lock) {
        metadata.values + chapters.values + readers.values
    }.sortedBy { it.priority }.distinctBy { it.id }

    fun setProviderEnabled(providerId: String, enabled: Boolean) {
        synchronized(lock) {
            if (enabled) disabled.remove(providerId) else disabled.add(providerId)
        }
    }

    fun isProviderEnabled(providerId: String): Boolean = synchronized(lock) { providerId !in disabled }

    fun clear() {
        synchronized(lock) {
            metadata.clear()
            chapters.clear()
            readers.clear()
            disabled.clear()
        }
    }

    companion object {
        val shared: ProviderRegistry = ProviderRegistry()
    }
}
