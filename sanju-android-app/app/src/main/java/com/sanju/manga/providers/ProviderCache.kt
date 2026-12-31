package com.sanju.manga.providers

import kotlinx.coroutines.CompletableDeferred

class ProviderCache(private val clockMs: () -> Long = { System.currentTimeMillis() }) {
    private data class Entry(val value: Any, val expiresAtMs: Long)

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private val inFlight = mutableMapOf<String, CompletableDeferred<Any>>()

    /** Each key must identify a single result type as well as all request parameters. */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T : Any> getOrFetch(
        key: String,
        ttlMs: Long,
        forceRefresh: Boolean = false,
        fetcher: suspend () -> T
    ): T {
        var owner = false
        val pending = synchronized(lock) {
            val cached = entries[key]
            if (!forceRefresh && cached != null && clockMs() < cached.expiresAtMs) {
                return cached.value as T
            }
            inFlight.getOrPut(key) {
                owner = true
                CompletableDeferred()
            }
        }
        if (!owner) return pending.await() as T

        try {
            val value = fetcher()
            synchronized(lock) {
                // Invalidated requests may finish for their callers but cannot repopulate the cache.
                if (inFlight[key] === pending) {
                    entries.remove(key)
                    if (ttlMs > 0) {
                        entries[key] = Entry(value, clockMs() + ttlMs)
                        if (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
                    }
                }
            }
            pending.complete(value)
            return value
        } catch (failure: Throwable) {
            pending.completeExceptionally(failure)
            throw failure
        } finally {
            synchronized(lock) { inFlight.remove(key, pending) }
        }
    }

    fun invalidatePrefix(prefix: String) {
        synchronized(lock) {
            entries.keys.removeAll { it.startsWith(prefix) }
            inFlight.keys.removeAll { it.startsWith(prefix) }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            entries.clear()
            inFlight.clear()
        }
    }

    companion object {
        private const val MAX_ENTRIES = 250
        const val TTL_SEARCH_MS = 5 * 60 * 1000L
        const val TTL_DETAILS_MS = 10 * 60 * 1000L
        const val TTL_CHAPTERS_MS = 5 * 60 * 1000L
        const val TTL_PAGES_MS = 10 * 60 * 1000L
        val shared = ProviderCache()
    }
}
