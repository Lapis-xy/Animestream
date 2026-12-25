package com.animestream.tv

import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.ArchiveCacheStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ArchiveCacheStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun record(id: Long, title: String = "Anime $id") = AnimeRecord(
        id = id,
        slug = "slug-$id",
        title = title,
        type = "tv",
        year = "2020",
        score = "8.0",
        plot = "plot",
        genres = listOf("Action"),
        studios = listOf("Studio"),
        posterUrl = "https://img/$id.jpg",
        bannerUrl = "https://img/b$id.jpg",
        posterColor = "#112233",
        languages = listOf("ita", "jpn"),
        statuses = listOf("completed"),
        episodeCount = 12,
        anilistId = id,
        malId = id,
    )

    @Test
    fun roundTripKeepsEveryField() {
        val store = ArchiveCacheStore(temp.newFolder("rt"), nowMs = { 1_000L })
        val items = listOf(record(1, "One Piece"), record(2))
        store.put("home:trending", items)
        assertEquals(items, store.get("home:trending"))
        assertNull(store.get("home:latest"))
    }

    @Test
    fun entriesExpireAfterTheConfiguredTtlAndAreDeleted() {
        var now = 1_000L
        val dir = temp.newFolder("ttl")
        val store = ArchiveCacheStore(dir, ttlMs = 10_000L, nowMs = { now })
        store.put("home:trending", listOf(record(1)))
        now += 10_000L
        assertNotNull(store.get("home:trending"))
        now += 1L
        assertNull(store.get("home:trending"))
        assertEquals(0, dir.listFiles()!!.count { it.name.startsWith("archive_") })
    }

    @Test
    fun oldestEntriesAreEvictedBeyondMaxEntries() {
        var now = 1_000L
        val store = ArchiveCacheStore(temp.newFolder("lru"), maxEntries = 2, nowMs = { now })
        store.put("k1", listOf(record(1)))
        now++
        store.put("k2", listOf(record(2)))
        now++
        store.put("k3", listOf(record(3)))
        assertNull(store.get("k1"))
        assertNotNull(store.get("k2"))
        assertNotNull(store.get("k3"))
    }

    @Test
    fun corruptOrForeignFileIsTreatedAsMiss() {
        val dir = temp.newFolder("corrupt")
        val store = ArchiveCacheStore(dir, nowMs = { 1_000L })
        File(dir, "archive_home_trending.json").writeText("{broken", Charsets.UTF_8)
        assertNull(store.get("home:trending"))
        assertFalse(File(dir, "archive_home_trending.json").exists())

        store.put("home:trending", listOf(record(1)))
        // Same sanitized file name for a different key (':' vs '_') must not leak data.
        assertNull(store.get("home_trending"))
    }

    @Test
    fun invalidateAndClearRemoveEntries() {
        val dir = temp.newFolder("clear")
        val store = ArchiveCacheStore(dir, nowMs = { 1_000L })
        store.put("home:trending", listOf(record(1)))
        store.put("home:latest", listOf(record(2)))
        store.invalidate("home:trending")
        assertNull(store.get("home:trending"))
        assertNotNull(store.get("home:latest"))
        store.clear()
        assertEquals(0, dir.listFiles()!!.size)
    }
}
