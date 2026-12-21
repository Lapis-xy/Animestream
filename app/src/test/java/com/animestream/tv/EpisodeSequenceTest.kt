package com.animestream.tv

import com.animestream.tv.data.Episode
import com.animestream.tv.data.EpisodeSequence
import com.animestream.tv.data.PagingPolicy
import com.animestream.tv.data.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeSequenceTest {

    private val episodes = listOf(
        Episode(101, "1", listOf(VideoTrack(1001, "ita", 1400), VideoTrack(1002, "jpn", 1400))),
        Episode(102, "2", listOf(VideoTrack(1003, "jpn", 1400))),
        Episode(103, "3", listOf(VideoTrack(1004, "ita", 1400))),
    )

    @Test
    fun nextEpisodeUsesTheRequestedEditionWhenAvailable() {
        val next = EpisodeSequence.nextAfter(episodes, 101, "jpn")
        assertEquals(102L, next?.episode?.id)
        assertEquals("jpn", next?.track?.language)
    }

    @Test
    fun missingEditionFallsBackToDefaultLanguagePreference() {
        // Ep 2 has only Japanese: an Italian viewer still gets the next episode, in Japanese.
        val next = EpisodeSequence.nextAfter(episodes, 101, "ita")
        assertEquals(102L, next?.episode?.id)
        assertEquals("jpn", next?.track?.language)

        // Ep 3 has only Italian: a Japanese viewer falls back to the default (Italian first).
        val back = EpisodeSequence.nextAfter(episodes, 102, "jpn")
        assertEquals(103L, back?.episode?.id)
        assertEquals("ita", back?.track?.language)
    }

    @Test
    fun lastOrUnknownEpisodeHasNoSuccessor() {
        assertNull(EpisodeSequence.nextAfter(episodes, 103, null))
        assertNull(EpisodeSequence.nextAfter(episodes, 999, null))
        assertNull(EpisodeSequence.nextAfter(emptyList(), 101, null))
    }
}

class PagingPolicyTest {

    @Test
    fun loadsWhenTheLastVisibleRowIsWithinThePrefetchDistance() {
        assertTrue(PagingPolicy.shouldLoadMore(lastVisibleItem = 24, itemCount = 30, loading = false, hasMore = true))
        assertTrue(PagingPolicy.shouldLoadMore(lastVisibleItem = 29, itemCount = 30, loading = false, hasMore = true))
        assertFalse(PagingPolicy.shouldLoadMore(lastVisibleItem = 23, itemCount = 30, loading = false, hasMore = true))
    }

    @Test
    fun neverLoadsWhileBusyWithoutMorePagesOrWithoutItems() {
        assertFalse(PagingPolicy.shouldLoadMore(29, 30, loading = true, hasMore = true))
        assertFalse(PagingPolicy.shouldLoadMore(29, 30, loading = false, hasMore = false))
        assertFalse(PagingPolicy.shouldLoadMore(-1, 0, loading = false, hasMore = true))
        assertFalse(PagingPolicy.shouldLoadMore(0, 0, loading = false, hasMore = true))
    }

    @Test
    fun prefetchDistanceIsConfigurableForLongEpisodeGrids() {
        assertTrue(PagingPolicy.shouldLoadMore(108, 120, loading = false, hasMore = true, prefetchDistance = 12))
        assertFalse(PagingPolicy.shouldLoadMore(107, 120, loading = false, hasMore = true, prefetchDistance = 12))
    }
}
