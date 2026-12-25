package com.animestream.tv

import com.animestream.tv.data.AniListApi
import com.animestream.tv.data.TrailerCacheStore
import com.animestream.tv.data.TrailerLookup
import com.animestream.tv.data.TrailerRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TrailerCacheTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun foundTrailerIsCachedAndServedWithoutRefetching() = runBlocking {
        var now = 1_000L
        val store = TrailerCacheStore(temp.newFolder("found"), nowMs = { now })
        var calls = 0
        val repo = TrailerRepository(store) { id ->
            calls++
            assertEquals(21L, id)
            AniListApi.TrailerResult.Found("abc123")
        }
        assertEquals("abc123", repo.trailerFor(21))
        assertEquals("abc123", repo.trailerFor(21))
        assertEquals(1, calls)
        assertEquals(TrailerLookup.Found("abc123"), store.get(21))
    }

    @Test
    fun positiveEntryExpiresAfterThirtyDays() {
        var now = 1_000L
        val store = TrailerCacheStore(temp.newFolder("ttl"), nowMs = { now })
        store.putFound(1, "vid")
        now += TrailerCacheStore.DEFAULT_TTL_MS
        assertEquals(TrailerLookup.Found("vid"), store.get(1))
        now += 1
        assertEquals(TrailerLookup.Missing, store.get(1))
    }

    @Test
    fun negativeResultIsCachedForSevenDaysAndThenRetried() = runBlocking {
        var now = 1_000L
        val store = TrailerCacheStore(temp.newFolder("negative"), nowMs = { now })
        var calls = 0
        var result: AniListApi.TrailerResult = AniListApi.TrailerResult.None
        val repo = TrailerRepository(store) { calls++; result }
        assertNull(repo.trailerFor(5))
        assertEquals(TrailerLookup.NotFound, store.get(5))
        assertNull(repo.trailerFor(5))
        assertEquals(1, calls)
        now += TrailerCacheStore.DEFAULT_NEGATIVE_TTL_MS + 1
        result = AniListApi.TrailerResult.Found("new-id")
        assertEquals("new-id", repo.trailerFor(5))
        assertEquals(2, calls)
    }

    @Test
    fun unavailableIsNotCachedSoTransientErrorsRetry() = runBlocking {
        val store = TrailerCacheStore(temp.newFolder("unavailable"), nowMs = { 1_000L })
        var calls = 0
        var result: AniListApi.TrailerResult = AniListApi.TrailerResult.Unavailable
        val repo = TrailerRepository(store) { calls++; result }
        assertNull(repo.trailerFor(7))
        assertEquals(TrailerLookup.Missing, store.get(7))
        result = AniListApi.TrailerResult.Found("ok")
        assertEquals("ok", repo.trailerFor(7))
        assertEquals(2, calls)
    }

    @Test
    fun cacheKeepsOnlyTheNewestEntriesAndSurvivesCorruption() {
        var now = 1_000L
        val dir = temp.newFolder("lru")
        val store = TrailerCacheStore(dir, maxEntries = 2, nowMs = { now })
        store.putFound(1, "a")
        now++
        store.putFound(2, "b")
        now++
        store.putFound(3, "c")
        assertEquals(TrailerLookup.Missing, store.get(1))
        assertEquals(TrailerLookup.Found("b"), store.get(2))
        assertEquals(TrailerLookup.Found("c"), store.get(3))

        File(dir, "trailers-v1.json").writeText("{broken", Charsets.UTF_8)
        assertEquals(TrailerLookup.Missing, store.get(2))
        // The corrupt file is discarded on read; the store keeps working.
        store.putFound(9, "z")
        assertEquals(TrailerLookup.Found("z"), store.get(9))
    }

    @Test
    fun invalidIdsAndBlankTrailersAreIgnored() {
        val store = TrailerCacheStore(temp.newFolder("ids"), nowMs = { 1_000L })
        store.putFound(0, "x")
        store.putFound(-1, "y")
        store.putFound(3, " ")
        assertEquals(TrailerLookup.Missing, store.get(0))
        assertEquals(TrailerLookup.Missing, store.get(-1))
        assertEquals(TrailerLookup.Missing, store.get(3))
    }
}
