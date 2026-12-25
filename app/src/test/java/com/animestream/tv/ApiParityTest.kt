package com.animestream.tv

import com.animestream.tv.data.AniListApi
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ResolvedStream
import com.animestream.tv.data.StreamProbeResult
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AniListApiTest {

    @Test
    fun parsesOnlyAnimePrequelSequelRelationsWithTitleFallback() {
        val json = """
        {"data":{"Media":{"relations":{"edges":[
          {"relationType":"SEQUEL","node":{"id":2,"idMal":22,"type":"ANIME","format":"TV","seasonYear":2000,"title":{"english":"Sequel EN","romaji":"Sequel JP","native":"続編"}}},
          {"relationType":"PREQUEL","node":{"id":1,"idMal":11,"type":"MANGA","title":{"english":"Manga"}}},
          {"relationType":"SIDE_STORY","node":{"id":3,"type":"ANIME","title":{"english":"Side"}}},
          {"relationType":"PREQUEL","node":{"id":4,"type":"ANIME","title":{"english":null,"romaji":"Prequel JP","native":"前編"}}},
          {"relationType":"SEQUEL","node":{"id":5,"type":"ANIME","title":{"english":"","romaji":"","native":"Native Only"}}},
          {"relationType":"SEQUEL","node":{"id":2,"type":"ANIME","title":{"english":"Duplicate"}}},
          {"relationType":"SEQUEL","node":{"id":0,"type":"ANIME","title":{"english":"Invalid"}}}
        ]}}}}}
        """.trimIndent()
        val seasons = AniListApi.parseAnimeSeasons(json)
        assertEquals(listOf(2L, 4L, 5L), seasons.map { it.id })
        assertEquals("Sequel EN", seasons[0].title)
        assertEquals(22L, seasons[0].malId)
        assertEquals("SEQUEL", seasons[0].relationType)
        assertEquals("TV", seasons[0].format)
        assertEquals(2000, seasons[0].seasonYear)
        assertEquals("Prequel JP", seasons[1].title)
        assertEquals("Native Only", seasons[2].title)
        assertEquals("PREQUEL", seasons[1].relationType)

        assertTrue(AniListApi.parseAnimeSeasons("""{"data":{"Media":{"relations":{"edges":[]}}}}""").isEmpty())
    }
}

class AnimeUnityStreamResolutionTest {

    private val okStream = ResolvedStream(
        url = "https://cdn.example/720p.mp4?token=t",
        quality = 720,
        expiresAtSec = 1L,
        filename = "Ep.mp4",
    )

    @Test
    fun probeStreamAcceptsRangeVideoResponseAndRejectsWrongTypeOrStatus() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val url = server.url("/video.mp4").toString()
            server.enqueue(
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("0123456789")
            )
            val ok = AnimeUnityApi.probeStream(url)
            assertTrue(ok.ok)
            assertEquals(206, ok.status)
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("bytes=0-1023", request.getHeader("Range"))
            assertEquals("*/*", request.getHeader("Accept"))
            assertEquals("https://animeunity.cv/", request.getHeader("Referer"))

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setHeader("Content-Type", "text/html")
                    .setBody("<html>edge error page</html>")
            )
            assertFalse(AnimeUnityApi.probeStream(url).ok)

            server.enqueue(MockResponse().setResponseCode(200).setBody("data"))
            val emptyType = AnimeUnityApi.probeStream(url)
            assertTrue(emptyType.ok)
            assertEquals(200, emptyType.status)

            server.enqueue(
                MockResponse().setResponseCode(503)
                    .setHeader("Content-Type", "video/mp4")
            )
            val bad = AnimeUnityApi.probeStream(url)
            assertFalse(bad.ok)
            assertEquals(503, bad.status)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun resolvePlayableRetriesOnlyRetryableStatuses() = runTest {
        var resolves = 0
        var probes = 0
        val statuses = ArrayDeque(listOf(503, 0))
        val result = AnimeUnityApi.resolvePlayable(
            videoId = 1L,
            quality = 720,
            attempts = 4,
            resolveStream = { _, _ ->
                resolves++
                okStream
            },
            streamProbe = { _ ->
                probes++
                if (statuses.isNotEmpty()) {
                    val status = statuses.removeFirst()
                    if (status == 0) StreamProbeResult(false, 0, "", "timeout")
                    else StreamProbeResult(false, status, "")
                } else {
                    StreamProbeResult(true, 206, "video/mp4")
                }
            },
        )
        assertEquals(okStream, result)
        assertEquals(3, resolves) // 503 probe, network probe, successful retry
        assertEquals(3, probes)

        var resolveAttempts = 0
        val recovered = AnimeUnityApi.resolvePlayable(
            videoId = 1L,
            quality = 720,
            attempts = 4,
            resolveStream = { _, _ ->
                resolveAttempts++
                if (resolveAttempts == 1) throw AnimeUnityApi.ApiHttpException("busy", 503)
                okStream
            },
            streamProbe = { StreamProbeResult(true, 206, "video/mp4") },
        )
        assertEquals(okStream, recovered)
        assertEquals(2, resolveAttempts)

        var notFoundAttempts = 0
        val error = try {
            AnimeUnityApi.resolvePlayable(
                videoId = 1L,
                quality = 720,
                attempts = 4,
                resolveStream = { _, _ ->
                    notFoundAttempts++
                    throw AnimeUnityApi.ApiHttpException("missing", 404)
                },
                streamProbe = { StreamProbeResult(true, 200, "video/mp4") },
            )
            null
        } catch (e: IOException) {
            e
        }
        assertTrue(error != null)
        assertEquals("Stream non disponibile al momento (HTTP 404). Riprova tra qualche secondo.", error!!.message)
        assertEquals(1, notFoundAttempts)
    }

    @Test
    fun resolvePlayableExhaustsFourAttemptsOnRetryableFailures() = runTest {
        var resolves = 0
        val error = try {
            AnimeUnityApi.resolvePlayable(
                videoId = 1L,
                quality = 720,
                attempts = 4,
                resolveStream = { _, _ ->
                    resolves++
                    okStream
                },
                streamProbe = { StreamProbeResult(false, 502, "") },
            )
            null
        } catch (e: IOException) {
            e
        }
        assertEquals(4, resolves)
        assertEquals("Stream non disponibile al momento (HTTP 502). Riprova tra qualche secondo.", error!!.message)
    }
}
