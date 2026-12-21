package com.animestream.tv

import com.animestream.tv.data.AniSkipApi
import com.animestream.tv.data.AniSkipParser
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.RemovedContinueEntry
import com.animestream.tv.data.SkipIntervalType
import com.animestream.tv.data.SyncMergePolicy
import com.animestream.tv.data.SyncPayload
import com.animestream.tv.data.SyncPayloadCodec
import com.animestream.tv.util.Format
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AniSkipAndFormatTest {

    @Test
    fun parseValidIntervalsAndOrderByStart() {
        val json = """
            {
              "found": true,
              "results": [
                {"skipType": "ed", "interval": {"startTime": 1320.5, "endTime": 1410.0}},
                {"skipType": "recap", "interval": {"startTime": 0.0, "endTime": 60.0}},
                {"skipType": "op", "interval": {"startTime": 85.2, "endTime": 175.4}}
              ]
            }
        """.trimIndent()
        val parsed = AniSkipParser.parse(json)
        assertEquals(3, parsed.size)
        assertEquals(SkipIntervalType.RECAP, parsed[0].type)
        assertEquals(SkipIntervalType.OP, parsed[1].type)
        assertEquals(85_200L, parsed[1].startMs)
        assertEquals(175_400L, parsed[1].endMs)
        assertEquals(SkipIntervalType.ED, parsed[2].type)
    }

    @Test
    fun parseIgnoresNotFoundAndMalformedAndTinyIntervals() {
        assertTrue(AniSkipParser.parse("""{"found":false,"results":[]}""").isEmpty())
        assertTrue(AniSkipParser.parse("not json").isEmpty())
        assertTrue(
            AniSkipParser.parse(
                """{"found":true,"results":[{"skipType":"op","interval":{"startTime":10,"endTime":10.5}}]}"""
            ).isEmpty()
        )
    }

    @Test
    fun findActiveIntervalRespectsFlags() {
        val json = """
            {
              "found": true,
              "results": [
                {"skipType": "recap", "interval": {"startTime": 0, "endTime": 60}},
                {"skipType": "op", "interval": {"startTime": 85, "endTime": 175}},
                {"skipType": "ed", "interval": {"startTime": 1300, "endTime": 1390}}
              ]
            }
        """.trimIndent()
        val list = AniSkipParser.parse(json)
        assertNull(AniSkipParser.findActiveInterval(list, 30_000L, includeEd = false, includeRecap = false))
        assertEquals(
            SkipIntervalType.RECAP,
            AniSkipParser.findActiveInterval(list, 30_000L, includeEd = false, includeRecap = true)?.type,
        )
        assertEquals(
            SkipIntervalType.OP,
            AniSkipParser.findActiveInterval(list, 90_000L, includeEd = false, includeRecap = false)?.type,
        )
        assertNull(AniSkipParser.findActiveInterval(list, 1_310_000L, includeEd = false, includeRecap = true))
        assertEquals(
            SkipIntervalType.ED,
            AniSkipParser.findActiveInterval(list, 1_310_000L, includeEd = true, includeRecap = false)?.type,
        )
    }

    @Test
    fun parseEpisodeNumberHandlesEdgeCases() {
        assertEquals(1, AniSkipParser.parseEpisodeNumber("1"))
        assertEquals(12, AniSkipParser.parseEpisodeNumber(" 12 "))
        assertEquals(3, AniSkipParser.parseEpisodeNumber("3.0"))
        assertNull(AniSkipParser.parseEpisodeNumber("12.5"))
        assertNull(AniSkipParser.parseEpisodeNumber("0"))
        assertNull(AniSkipParser.parseEpisodeNumber("SP1"))
        assertNull(AniSkipParser.parseEpisodeNumber(""))
    }

    @Test
    fun fetchSkipTimesUsesExpectedQueryAndHandles404() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"found":true,"results":[{"skipType":"op","interval":{"startTime":90,"endTime":180}}]}""")
        )
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"found":false}"""))
        server.start()
        try {
            val client = OkHttpClient()
            val ok = AniSkipApi.fetchSkipTimes(
                malId = 40748L,
                episodeNumber = 1,
                episodeLengthSec = 1420.5,
                httpClient = client,
                baseUrlOverride = server.url("/v2/skip-times").toString(),
            )
            assertEquals(1, ok.size)
            assertEquals(90_000L, ok[0].startMs)
            assertEquals(180_000L, ok[0].endMs)
            val req = server.takeRequest()
            assertEquals("/v2/skip-times/40748/1?types=op&types=ed&types=recap&episodeLength=1420.50", req.path)

            val missing = AniSkipApi.fetchSkipTimes(
                malId = 40748L,
                episodeNumber = 2,
                episodeLengthSec = 0.0,
                httpClient = client,
                baseUrlOverride = server.url("/v2/skip-times").toString(),
            )
            assertTrue(missing.isEmpty())
            assertNotNull(server.takeRequest())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun formatContinueTimeAndRemaining() {
        assertEquals("12:34 / 24:10", Format.continueTime(754_000L, 1_450_000L))
        assertEquals("5:00", Format.continueTime(300_000L, 0L))
        assertEquals("12m rim.", Format.remainingLabel(754_000L, 1_450_000L))
        assertEquals("45s rim.", Format.remainingLabel(1_405_000L, 1_450_000L))
        assertEquals("1h 05m rim.", Format.remainingLabel(600_000L, 4_500_000L))
        assertEquals("", Format.remainingLabel(1_450_000L, 1_450_000L))
        assertEquals("", Format.remainingLabel(10_000L, 0L))
    }

    @Test
    fun removedContinueTombstoneWinsOverOlderProgressAndLosesToNewer() {
        val older = ContinueEntry(
            animeId = 1, slug = "a", title = "A", posterUrl = "",
            episodeId = 100, videoId = 200, episodeNumber = "1",
            language = "ita", quality = 1080, positionMs = 50_000, durationMs = 1_400_000,
            updatedAt = 1_000L,
        )
        val local = SyncPayload(removedContinue = listOf(RemovedContinueEntry(100L, 2_000L)))
        val remote = SyncPayload(continueEntries = listOf(older), updatedAtMs = 1_000L)
        val merged = SyncMergePolicy.merge(local, remote)
        assertTrue(merged.continueEntries.isEmpty())
        assertEquals(1, merged.removedContinue.size)
        val roundTripped = SyncPayloadCodec.decode(SyncPayloadCodec.encode(merged))!!
        assertEquals(merged, roundTripped)

        // Watching the episode again with a newer timestamp restores it cleanly.
        val rewatched = older.copy(updatedAt = 3_000L)
        val mergedAfterRewatch = SyncMergePolicy.merge(merged, SyncPayload(continueEntries = listOf(rewatched)))
        assertEquals(listOf(100L), mergedAfterRewatch.continueEntries.map { it.episodeId })
    }
}
