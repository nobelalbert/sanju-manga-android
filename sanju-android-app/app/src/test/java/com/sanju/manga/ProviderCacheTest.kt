package com.sanju.manga

import com.sanju.manga.providers.ProviderCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderCacheTest {
    private var now = 0L
    private val cache = ProviderCache(clockMs = { now })
    private var calls = 0
    private suspend fun fetch(key: String, refresh: Boolean = false) =
        cache.getOrFetch(key, ttlMs = 100, forceRefresh = refresh) { ++calls }

    @Test
    fun cachedUntilExactExpiry() = runBlocking {
        assertEquals(1, fetch("a"))
        now = 99
        assertEquals(1, fetch("a"))
        now = 100
        assertEquals(2, fetch("a"))
    }

    @Test
    fun refreshReplacesUnexpiredEntry() = runBlocking {
        assertEquals(1, fetch("a"))
        assertEquals(2, fetch("a", refresh = true))
        assertEquals(2, fetch("a"))
    }

    @Test
    fun overlappingCallsShareOneFetch() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        // Start both calls up to their first suspension before releasing the fetcher.
        val requests = List(2) {
            async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrFetch("same", ttlMs = 100) {
                    val value = ++calls
                    gate.await()
                    value
                }
            }
        }
        gate.complete(Unit)
        assertEquals(listOf(1, 1), requests.map { it.await() })
        assertEquals(1, calls)
    }

    @Test
    fun invalidationPreventsAnOlderInFlightResultFromOverwritingFreshData() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            cache.getOrFetch("a:1", ttlMs = 100) {
                gate.await()
                "stale"
            }
        }
        cache.invalidatePrefix("a:")
        val fresh = cache.getOrFetch("a:1", ttlMs = 100) { "fresh" }
        gate.complete(Unit)
        assertEquals("stale", pending.await())
        assertEquals("fresh", fresh)
        assertEquals("fresh", cache.getOrFetch("a:1", ttlMs = 100) { "unexpected" })
    }

    @Test
    fun prefixInvalidationIsSelectiveAndClearRemovesEveryEntry() = runBlocking {
        assertEquals(1, fetch("a:1"))
        assertEquals(2, fetch("a:2"))
        assertEquals(3, fetch("b:1"))
        cache.invalidatePrefix("a:")
        assertEquals(4, fetch("a:1"))
        assertEquals(5, fetch("a:2"))
        assertEquals(3, fetch("b:1"))
        cache.clearAll()
        assertEquals(6, fetch("a:1"))
        assertEquals(7, fetch("b:1"))
    }
}
