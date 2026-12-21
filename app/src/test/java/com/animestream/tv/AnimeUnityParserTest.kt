package com.animestream.tv

import com.animestream.tv.data.AnimeUnityParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser tests against payloads shaped like the live AnimeUnity API (fields, nulls and
 * quirks were observed on the real endpoints).
 */
class AnimeUnityParserTest {

    private val archiveJson = """
    {
      "current_page": 1, "last_page": 3, "total": 61,
      "data": [
        {
          "id": 12, "slug": "one-piece", "title": "One Piece", "title_ja": null, "title_it": null,
          "type": "tv", "season": "fall", "year": 1999, "total_episodes": 0, "episode_runtime": 24,
          "default_status": "ongoing", "score": "9.18", "views": 185489162, "members": 33553, "favorites": 12455,
          "poster_color": "#e49335",
          "images": {"banner": "https://img.animeunity.cv/anime/banner.jpg", "cover": null, "poster": "https://img.animeunity.cv/anime/poster.jpg", "logo": null},
          "image_variants": {"poster": {"160": "https://img/p160.webp", "384": "https://img/p384.webp"}, "banner": {"640": "https://img/b640.webp", "1900": "https://img/b1900.webp"}},
          "next_episode_number": "1181",
          "variants": [
            {"language": "ita", "status": "ongoing", "airing_day": "undefined", "episodes_count": 954},
            {"language": "jpn", "status": "ongoing", "airing_day": "undefined", "episodes_count": 1180}
          ],
          "genres": [{"id": 1, "name": "Action"}, {"id": 2, "name": "Adventure"}],
          "studios": [{"id": 3, "name": "Toei Animation"}],
          "plot": "Monkey D. Rufy e un giovane pirata sognatore.",
          "anilist_id": 21, "mal_id": 21
        },
        {
          "id": 830, "slug": "hackgu-returner", "title": ".hack//G.U. Returner", "title_it": "", "title_ja": null,
          "type": "ova", "season": "fall", "year": 2007, "total_episodes": 1, "score": "6.23",
          "poster_color": "not-a-color",
          "images": {"banner": null, "cover": "https://img.animeunity.cv/anime/cover.jpg", "poster": null},
          "image_variants": {"poster": {}, "banner": {}},
          "next_episode_number": null,
          "variants": [{"language": "jpn", "status": "completed", "episodes_count": 1}],
          "genres": [], "studios": [],
          "plot": "", "anilist_id": null, "mal_id": null
        }
      ]
    }
    """.trimIndent()

    @Test
    fun archivePageCarriesPagination() {
        val page = AnimeUnityParser.parseArchive(archiveJson)
        assertEquals(2, page.items.size)
        assertEquals(1, page.currentPage)
        assertEquals(3, page.lastPage)
        assertEquals(61, page.total)
    }

    @Test
    fun airingSeriesEpisodeCountComesFromNextEpisodeMinusOne() {
        val onePiece = AnimeUnityParser.parseArchive(archiveJson).items[0]
        // total_episodes is 0 while airing; next_episode_number 1181 means 1180 aired.
        assertEquals(1180, onePiece.episodeCount)
        assertTrue(onePiece.dubbed)
        assertEquals(listOf("ita", "jpn"), onePiece.languages)
        assertEquals(listOf("Action", "Adventure"), onePiece.genres)
        assertEquals(listOf("Toei Animation"), onePiece.studios)
        assertEquals(21L, onePiece.anilistId)
        // Smallest poster variant wins; the original banner is preferred for the hero.
        assertEquals("https://img/p384.webp", onePiece.posterUrl)
        assertEquals("https://img.animeunity.cv/anime/banner.jpg", onePiece.bannerUrl)
        assertEquals("#e49335", onePiece.posterColor)
    }

    @Test
    fun finishedSeriesUsesTotalEpisodesAndFallsBackToCoverForMissingBanner() {
        val ova = AnimeUnityParser.parseArchive(archiveJson).items[1]
        assertEquals(1, ova.episodeCount)
        assertFalse(ova.dubbed)
        assertEquals(listOf("jpn"), ova.languages)
        assertNull(ova.anilistId)
        assertEquals("https://img.animeunity.cv/anime/cover.jpg", ova.posterUrl)
        assertEquals("https://img.animeunity.cv/anime/cover.jpg", ova.bannerUrl)
        assertEquals("", ova.posterColor) // invalid colour dropped, never crashes the UI
        assertEquals("OVA", ova.typeLabel())

        val meta = ova.metaLine()
        assertTrue(meta.contains("OVA"))
        assertTrue(meta.contains("Concluso"))
        assertTrue(meta.contains("2007"))
        assertTrue(meta.contains("★ 6.23"))
        assertTrue(meta.contains("1 ep"))
        assertFalse(meta.contains("DUB"))
    }

    @Test
    fun metaLineMarksDubbedAiringSeries() {
        val meta = AnimeUnityParser.parseArchive(archiveJson).items[0].metaLine()
        assertTrue(meta.contains("TV"))
        assertTrue(meta.contains("In corso"))
        assertTrue(meta.contains("DUB"))
        assertFalse(meta.contains("Concluso"))
    }

    @Test
    fun episodesParseTracksAndPerEpisodeChoice() {
        val json = """
        {"episodes":[
          {"id":42171,"number":1,"seq_number_start":1,"videos":[
            {"id":63456,"language":"ita","runtime":1435},
            {"id":48279,"language":"jpn","runtime":1435}]},
          {"id":42172,"number":"2","videos":[{"id":48280,"language":"jpn","runtime":1435}]},
          {"id":42173,"number":"3","videos":[{"id":60001,"language":"chn","runtime":1435}]}
        ],"start":1,"tab_size":120,"total":24,"offset":0}
        """.trimIndent()
        val page = AnimeUnityParser.parseEpisodes(json)
        assertEquals(3, page.episodes.size)
        assertEquals(120, page.tabSize)
        assertEquals(24, page.total)

        val first = page.episodes[0]
        assertEquals("1", first.number)
        assertEquals(63456L, first.trackFor("ita")?.id)
        assertEquals(48279L, first.trackFor("jpn")?.id)
        assertNull(first.trackFor("chn"))
        // No edition chosen -> Italian first (reference client behaviour).
        assertEquals(63456L, first.trackFor(null)?.id)
        assertEquals("2", page.episodes[1].number)
        assertEquals(48280L, page.episodes[1].trackFor(null)?.id)
        assertEquals(60001L, page.episodes[2].trackFor(null)?.id)
    }

    @Test
    fun downloadsMustContainTheRequestedVideo() {
        val json = """
        [{"id":48279,"language":"jpn","renditions":[{"quality":480,"size":102439},{"quality":720,"size":154500},{"quality":1080,"size":262207}]},
         {"id":63456,"language":"ita","renditions":[{"quality":480,"size":98605},{"quality":720,"size":148975},{"quality":1080,"size":254824}]}]
        """.trimIndent()
        val renditions = AnimeUnityParser.parseDownloads(json, 63456)
        assertEquals(listOf(1080, 720, 480), renditions.map { it.quality })
        assertEquals(254824L, renditions[0].sizeKb)
        assertEquals(148975L, renditions[1].sizeKb)

        val wrongId = runCatching { AnimeUnityParser.parseDownloads(json, 99999) }.exceptionOrNull()
        assertTrue(wrongId is IllegalStateException)
    }

    @Test
    fun resolvedLocationCarriesQualityExpiryAndDecodedFilename() {
        val url = "https://au-d1-02.vix-content.net/download/2/3/d6/d6b/1080p.mp4?token=abc123&expires=1797933716&filename=JujutsuKaisen_Ep_01_ITA.mp4"
        val stream = AnimeUnityParser.parseResolvedLocation(url, fallbackQuality = 720)
        assertEquals(url, stream?.url)
        assertEquals(1080, stream?.quality)
        assertEquals(1797933716L, stream?.expiresAtSec)
        assertEquals("JujutsuKaisen_Ep_01_ITA.mp4", stream?.filename)

        val encoded = "https://cdn.example/download/480p.mp4?token=t&expires=100&filename=Jujutsu%20Kaisen_Ep_01.mp4"
        val decoded = AnimeUnityParser.parseResolvedLocation(encoded, fallbackQuality = 1080)
        assertEquals("Jujutsu Kaisen_Ep_01.mp4", decoded?.filename)
        assertEquals(480, decoded?.quality)

        assertNull(AnimeUnityParser.parseResolvedLocation("not-a-url", 720))
        // No quality in the path -> the requested one stands.
        val noQuality = AnimeUnityParser.parseResolvedLocation("https://cdn.example/video.mp4?expires=5", 720)
        assertEquals(720, noQuality?.quality)
        assertEquals(5L, noQuality?.expiresAtSec)
    }

    @Test
    fun queryParamsDecodeKeysAndValues() {
        val params = AnimeUnityParser.queryParams("https://x/y.mp4?a=1&filename=Ep%2001.mp4&empty=")
        assertEquals("1", params["a"])
        assertEquals("Ep 01.mp4", params["filename"])
        assertEquals("", params["empty"])
        assertTrue(AnimeUnityParser.queryParams("https://x/y").isEmpty())
    }
}
