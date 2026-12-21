package com.animestream.tv

import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.Episode
import com.animestream.tv.data.EpisodeBlock
import com.animestream.tv.data.EpisodeCacheEntry
import com.animestream.tv.data.EpisodeCachePolicy
import com.animestream.tv.data.EpisodeCacheStore
import com.animestream.tv.data.EpisodeIndexEntry
import com.animestream.tv.data.EpisodePage
import com.animestream.tv.data.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EpisodeCacheStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun record(id: Long, title: String) = AnimeRecord(
        id = id,
        slug = "slug-$id",
        title = title,
        type = "tv",
        year = "2000",
        score = "8.0",
        plot = "plot",
        genres = listOf("Action"),
        studios = listOf("Studio"),
        posterUrl = "https://img.test/$id.jpg",
        bannerUrl = "https://img.test/banner-$id.jpg",
        posterColor = "#112233",
        languages = listOf("ita"),
        statuses = listOf("ongoing"),
        episodeCount = 0,
        anilistId = id,
        malId = id,
    )

    private fun episode(id: Long) = Episode(id, id.toString(), listOf(VideoTrack(id * 10, "ita", 1400)))

    private fun entry(
        animeId: Long,
        total: Int,
        episodes: List<Episode> = emptyList(),
        title: String = "Anime $animeId",
        lastAccessMs: Long = 0L,
        contentUpdatedAtMs: Long = 0L,
    ) = EpisodeCacheEntry(
        animeId = animeId,
        record = record(animeId, title),
        total = total,
        tabSize = 120,
        blocks = if (episodes.isEmpty()) emptyList() else listOf(EpisodeBlock(1, episodes)),
        contentUpdatedAtMs = contentUpdatedAtMs,
        lastAccessMs = lastAccessMs,
    )

    @Test
    fun saveAndLoadRoundTrip() {
        val store = EpisodeCacheStore(temp.newFolder("cache"), nowMs = { 100L })
        val original = entry(
            12,
            24,
            (1L..3L).map { episode(it) },
            title = "One Piece",
            lastAccessMs = 50L,
            contentUpdatedAtMs = 40L,
        )
        store.save(original)

        val loaded = store.load(12)!!
        assertEquals(original.record, loaded.record)
        assertEquals(24, loaded.total)
        assertEquals(120, loaded.tabSize)
        assertEquals(listOf(1), loaded.blocks.map { it.start })
        assertEquals(listOf(1L, 2L, 3L), loaded.blocks[0].episodes.map { it.id })
        assertEquals(original.blocks[0].episodes[0], loaded.blocks[0].episodes[0])
        assertEquals(40L, loaded.contentUpdatedAtMs)
        assertEquals(100L, loaded.lastAccessMs)
    }

    @Test
    fun leastRecentlyUsedEntryIsEvicted() {
        val dir = temp.newFolder("lru")
        val store = EpisodeCacheStore(dir, maxEntries = 2, nowMs = { 0L })
        store.save(entry(1, 10, lastAccessMs = 1_000L))
        store.save(entry(2, 10, lastAccessMs = 2_000L))
        store.save(entry(1, 10, lastAccessMs = 3_000L))
        store.save(entry(3, 10, lastAccessMs = 4_000L))

        assertNotNull(store.load(1))
        assertNull(store.load(2))
        assertNotNull(store.load(3))
        assertEquals(2, dir.listFiles()!!.count { it.name.endsWith(".json") })
    }

    @Test
    fun corruptFileIsDeletedAndReturnsNull() {
        val dir = temp.newFolder("corrupt")
        val store = EpisodeCacheStore(dir)
        File(dir, "anime_9.json").writeText("{not json", Charsets.UTF_8)
        assertNull(store.load(9))
        assertFalse(File(dir, "anime_9.json").exists())
    }

    @Test
    fun indexEntriesExposeKnownTotalsAndTimestamps() {
        val store = EpisodeCacheStore(temp.newFolder("index"))
        store.save(entry(1, 1180, contentUpdatedAtMs = 100L, lastAccessMs = 100L))
        store.save(entry(2, 24, contentUpdatedAtMs = 300L, lastAccessMs = 300L))
        store.save(entry(3, 0, contentUpdatedAtMs = 400L, lastAccessMs = 400L))

        val index = store.indexEntries()
        assertEquals(listOf(2L, 1L), index.map { it.animeId })
        assertEquals(
            EpisodeIndexEntry(2, "Anime 2", "https://img.test/2.jpg", 24, 300L),
            index[0],
        )
    }

    @Test
    fun mergeIndexUpdatesExistingEntriesAndFillsOnlyFreeSlots() {
        val store = EpisodeCacheStore(temp.newFolder("merge"), maxEntries = 3)
        store.save(entry(1, 100, episodes = listOf(episode(1)), contentUpdatedAtMs = 100L, lastAccessMs = 100L))
        store.mergeIndex(
            listOf(
                EpisodeIndexEntry(1, "One Piece", "p1", 120, 500L),
                EpisodeIndexEntry(2, "Conan", "p2", 900, 600L),
                EpisodeIndexEntry(3, "Naruto", "p3", 220, 700L),
                EpisodeIndexEntry(4, "Bleach", "p4", 366, 800L),
            )
        )

        val one = store.load(1)!!
        assertEquals(120, one.total)
        // Existing local metadata wins; only the known total advances.
        assertEquals("Anime 1", one.record?.title)
        assertEquals(listOf(1L), one.blocks.flatMap { it.episodes }.map { it.id })
        assertEquals(500L, one.contentUpdatedAtMs)

        // Two free slots; the newest index entries (4, then 3) win, older missing ones are skipped.
        val four = store.load(4)!!
        assertEquals(366, four.total)
        assertTrue(four.blocks.isEmpty())
        assertEquals("Bleach", four.record?.title)
        assertNotNull(store.load(3))
        assertNull(store.load(2))
        assertEquals(3, store.all().size)
    }

    @Test
    fun mergedPlaceholderIsReplacedByRealFirstPage() {
        val store = EpisodeCacheStore(temp.newFolder("placeholder"))
        store.save(entry(5, 100, contentUpdatedAtMs = 10L, lastAccessMs = 10L))
        store.mergeIndex(listOf(EpisodeIndexEntry(5, "One Piece", "p", 150, 500L)))
        val merged = store.load(5)!!
        assertEquals(150, merged.total)

        val refreshed = EpisodeCachePolicy.withFirstPage(
            5,
            merged,
            merged.record,
            EpisodePage(listOf(episode(1), episode(2)), 120, 150),
            nowMs = 900L,
        )
        store.save(refreshed)

        val real = store.load(5)!!
        assertEquals(150, real.total)
        assertEquals(listOf(1L, 2L), real.blocks.flatMap { it.episodes }.map { it.id })
        assertEquals(900L, real.contentUpdatedAtMs)
    }

    @Test
    fun clearRemovesEveryCacheFile() {
        val dir = temp.newFolder("clear")
        val store = EpisodeCacheStore(dir)
        store.save(entry(1, 10))
        store.save(entry(2, 20))
        store.clear()
        assertTrue(store.all().isEmpty())
        assertEquals(0, dir.listFiles()!!.size)
    }
}
