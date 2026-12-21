package com.animestream.tv

import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.Episode
import com.animestream.tv.data.EpisodeBlock
import com.animestream.tv.data.EpisodeCacheEntry
import com.animestream.tv.data.EpisodeCachePolicy
import com.animestream.tv.data.EpisodePage
import com.animestream.tv.data.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpisodeCachePolicyTest {

    private fun record(id: Long = 12, count: Int = 1180) = AnimeRecord(
        id = id,
        slug = "one-piece",
        title = "One Piece",
        type = "tv",
        year = "1999",
        score = "9.18",
        plot = "",
        genres = emptyList(),
        studios = emptyList(),
        posterUrl = "p",
        bannerUrl = "b",
        posterColor = "",
        languages = listOf("ita"),
        statuses = listOf("ongoing"),
        episodeCount = count,
        anilistId = null,
        malId = null,
    )

    private fun episode(id: Long) = Episode(id, id.toString(), listOf(VideoTrack(id * 10, "ita", 1400)))

    private fun page(start: Int, count: Int, total: Int, tab: Int = 120): EpisodePage =
        EpisodePage((start until start + count).map { episode(it.toLong()) }, tab, total)

    private fun entry(
        total: Int,
        blocks: List<Pair<Int, List<Episode>>>,
        tab: Int = 120,
        contentUpdatedAtMs: Long = 100L,
    ) = EpisodeCacheEntry(
        animeId = 12,
        record = record(count = total),
        total = total,
        tabSize = tab,
        blocks = blocks.map { EpisodeBlock(it.first, it.second) },
        contentUpdatedAtMs = contentUpdatedAtMs,
        lastAccessMs = contentUpdatedAtMs,
    )

    @Test
    fun firstOpenStoresFirstBlockWithServerTotalAndTabSize() {
        val built = EpisodeCachePolicy.withFirstPage(12, null, record(count = 0), page(1, 3, total = 24), nowMs = 500L)
        assertEquals(24, built.total)
        assertEquals(120, built.tabSize)
        assertEquals(listOf(1), built.blocks.map { it.start })
        assertEquals(3, built.blocks[0].episodes.size)
        assertEquals(500L, built.contentUpdatedAtMs)
        assertEquals(500L, built.lastAccessMs)
    }

    @Test
    fun unchangedTotalKeepsAllBlocksUntouched() {
        val cached = entry(
            240,
            listOf(1 to (1..120).map { episode(it.toLong()) }, 121 to (121..240).map { episode(it.toLong()) }),
        )
        assertEquals(
            EpisodeCachePolicy.RevalidatePlan.Unchanged,
            EpisodeCachePolicy.revalidatePlan(cached, page(1, 120, 240), record(count = 240)),
        )
    }

    @Test
    fun grownTotalOnlyRefreshesTheTailBlock() {
        val cached = entry(
            240,
            listOf(1 to (1..120).map { episode(it.toLong()) }, 121 to (121..240).map { episode(it.toLong()) }),
        )
        // Episodes 241-243 live in the brand new block starting at 241: blocks 1 and 121 stay.
        val plan = EpisodeCachePolicy.revalidatePlan(cached, page(1, 120, 243), record(count = 243))
        assertEquals(EpisodeCachePolicy.RevalidatePlan.FetchTail(241), plan)

        val first = EpisodeCachePolicy.withFirstPage(12, cached, record(count = 243), page(1, 120, 243), nowMs = 200L)
        assertEquals(listOf(1, 121), first.blocks.map { it.start })
        val tail = EpisodeCachePolicy.withBlock(
            first,
            page(241, 3, 243),
            241,
            nowMs = 200L,
            totalOverride = 243,
        )
        assertEquals(243, tail.total)
        assertEquals(listOf(1, 121, 241), tail.blocks.map { it.start })
        val eps = EpisodeCachePolicy.episodes(tail)
        assertEquals(243, eps.size)
        assertEquals(121L, eps[120].id)
        assertEquals(241L, eps[240].id)
        assertEquals(243L, eps[242].id)
    }

    @Test
    fun grownTotalInsideTheLastBlockRefreshesOnlyThatBlock() {
        val cached = entry(
            230,
            listOf(1 to (1..120).map { episode(it.toLong()) }, 121 to (121..230).map { episode(it.toLong()) }),
        )
        val plan = EpisodeCachePolicy.revalidatePlan(cached, page(1, 120, 235), record(count = 235))
        assertEquals(EpisodeCachePolicy.RevalidatePlan.FetchTail(121), plan)
    }

    @Test
    fun tailStartFollowsThePageGrid() {
        assertEquals(1, EpisodeCachePolicy.tailStart(1, 120))
        assertEquals(1, EpisodeCachePolicy.tailStart(120, 120))
        assertEquals(121, EpisodeCachePolicy.tailStart(121, 120))
        assertEquals(241, EpisodeCachePolicy.tailStart(243, 120))
        assertEquals(1081, EpisodeCachePolicy.tailStart(1181, 120))
        assertEquals(1, EpisodeCachePolicy.tailStart(0, 120))
    }

    @Test
    fun smallerTotalOrDifferentPageSizeTriggersRebuild() {
        val cached = entry(240, listOf(1 to (1..120).map { episode(it.toLong()) }))
        assertEquals(
            EpisodeCachePolicy.RevalidatePlan.Rebuild,
            EpisodeCachePolicy.revalidatePlan(cached, page(1, 120, 230), record(count = 230)),
        )
        assertEquals(
            EpisodeCachePolicy.RevalidatePlan.Rebuild,
            EpisodeCachePolicy.revalidatePlan(cached, page(1, 60, 240, tab = 60), record(count = 240)),
        )
        assertEquals(
            EpisodeCachePolicy.RevalidatePlan.UseFreshFirstPage,
            EpisodeCachePolicy.revalidatePlan(null, page(1, 120, 240), record(count = 240)),
        )
    }

    @Test
    fun zeroServerTotalFallsBackToRecordCount() {
        val cached = entry(240, listOf(1 to (1..120).map { episode(it.toLong()) }))
        assertEquals(
            EpisodeCachePolicy.RevalidatePlan.Unchanged,
            EpisodeCachePolicy.revalidatePlan(cached, page(1, 120, 0), record(count = 240)),
        )
        val fresh = EpisodeCachePolicy.withFirstPage(12, cached, record(count = 240), page(1, 120, 0), nowMs = 300L)
        assertEquals(240, fresh.total)
    }

    @Test
    fun nextBlockStartWalksContiguousBlocksUntilTotal() {
        assertEquals(1, EpisodeCachePolicy.nextBlockStart(entry(300, emptyList())))
        assertEquals(121, EpisodeCachePolicy.nextBlockStart(entry(300, listOf(1 to emptyList()))))
        assertEquals(241, EpisodeCachePolicy.nextBlockStart(entry(300, listOf(1 to emptyList(), 121 to emptyList()))))
        assertNull(
            EpisodeCachePolicy.nextBlockStart(
                entry(300, listOf(1 to emptyList(), 121 to emptyList(), 241 to emptyList()))
            )
        )
        assertEquals(1, EpisodeCachePolicy.nextBlockStart(entry(300, listOf(121 to emptyList(), 241 to emptyList()))))
        assertNull(EpisodeCachePolicy.nextBlockStart(entry(0, emptyList())))
    }

    @Test
    fun episodesAreOrderedByBlockAndDeduplicated() {
        val cached = entry(
            4,
            listOf(
                121 to listOf(episode(3), episode(4)),
                1 to listOf(episode(1), episode(2), episode(2)),
            ),
        )
        assertEquals(listOf(1L, 2L, 3L, 4L), EpisodeCachePolicy.episodes(cached).map { it.id })
    }

    @Test
    fun blockFetchKeepsOtherBlocksAndUpdatesContentTimestamp() {
        val cached = entry(300, listOf(1 to listOf(episode(1))), contentUpdatedAtMs = 100L)
        val updated = EpisodeCachePolicy.withBlock(cached, page(121, 2, 300), 121, nowMs = 900L)
        assertEquals(listOf(1, 121), updated.blocks.map { it.start })
        assertEquals(900L, updated.contentUpdatedAtMs)
        assertEquals(900L, updated.lastAccessMs)
        assertEquals(300, updated.total)
    }
}
