package com.animestream.tv

import com.animestream.tv.data.AnimeRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The record travels from Home/Search to the detail screen as JSON in an Intent extra. */
class RecordCodecTest {

    private val record = AnimeRecord(
        id = 2791,
        slug = "jujutsu-kaisen",
        title = "Jujutsu Kaisen",
        type = "tv",
        year = "2020",
        score = "8.64",
        plot = "Yuuji Itadori mangia un dito maledetto.",
        genres = listOf("Action", "Supernatural"),
        studios = listOf("MAPPA"),
        posterUrl = "https://img/poster.webp",
        bannerUrl = "https://img/banner.jpg",
        posterColor = "#e45d5d",
        languages = listOf("ita", "jpn"),
        statuses = listOf("completed"),
        episodeCount = 24,
        anilistId = 113415,
        malId = 40748,
    )

    @Test
    fun roundTripKeepsEveryField() {
        val copy = AnimeRecord.fromJson(record.toJson())
        assertEquals(record, copy)
        assertTrue(copy.dubbed)
        assertEquals(24, copy.episodeCount)
        assertEquals(113415L, copy.anilistId)
        assertEquals(40748L, copy.malId)
    }

    @Test
    fun nullIdsSurviveTheRoundTrip() {
        val withoutIds = record.copy(anilistId = null, malId = null, posterColor = "", plot = "")
        val copy = AnimeRecord.fromJson(withoutIds.toJson())
        assertEquals(withoutIds, copy)
        assertNull(copy.anilistId)
        assertNull(copy.malId)
        assertEquals("", copy.posterColor)
    }
}
