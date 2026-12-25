package com.animestream.tv

import com.animestream.tv.data.ArchivePage
import com.animestream.tv.data.SearchCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SearchCacheTest {

    private fun page(tag: Long) = ArchivePage(emptyList(), 1, 1, tag.toInt())

    @Test
    fun putGetAndKeyIsolation() {
        val cache = SearchCache(nowMs = { 1_000L })
        val p = page(1)
        cache.put("ALL||1", p)
        assertSame(p, cache.get("ALL||1"))
        assertNull(cache.get("DUB||1"))
        assertNull(cache.get("ALL||2"))
        assertNull(cache.get("ALL|one piece|1"))
    }

    @Test
    fun entriesExpireAfterTtl() {
        var now = 1_000L
        val cache = SearchCache(ttlMs = 5_000L, nowMs = { now })
        cache.put("k", page(1))
        now += 5_000L
        assertNotNull(cache.get("k"))
        now += 1L
        assertNull(cache.get("k"))
    }

    @Test
    fun lruEvictsLeastRecentlyUsedAndGetRefreshesRecency() {
        val cache = SearchCache(maxEntries = 2, nowMs = { 1_000L })
        cache.put("a", page(1))
        cache.put("b", page(2))
        // Access "a" so "b" becomes the least recently used.
        assertNotNull(cache.get("a"))
        cache.put("c", page(3))
        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"))
        assertNotNull(cache.get("c"))
        assertEquals(2, cache.size())
    }

    @Test
    fun puttingSameKeyRefreshesRecency() {
        val cache = SearchCache(maxEntries = 2, nowMs = { 1_000L })
        cache.put("a", page(1))
        cache.put("b", page(2))
        cache.put("a", page(11))
        cache.put("c", page(3))
        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"))
        assertEquals(11, cache.get("a")?.total)
    }

    @Test
    fun clearEmptiesTheCache() {
        val cache = SearchCache(nowMs = { 1_000L })
        cache.put("a", page(1))
        cache.clear()
        assertNull(cache.get("a"))
        assertEquals(0, cache.size())
    }
}
