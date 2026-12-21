package com.animestream.tv

import com.animestream.tv.data.AnimeUnityApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * End-to-end check of the real client code against the live AnimeUnity API:
 * catalogue -> episodes -> renditions -> signed MP4 URL -> CDN range probe.
 * Skipped automatically when the machine has no network.
 */
class LiveAnimeUnityTest {

    @Test
    fun archiveEpisodesRenditionsAndSignedUrlWorkEndToEnd(): Unit = runBlocking {
        val page = try {
            AnimeUnityApi.archive(sortBy = "members")
        } catch (e: Exception) {
            assumeTrue("Rete non disponibile: $e", false)
            return@runBlocking
        }
        assertTrue(page.items.isNotEmpty())
        val record = page.items.firstOrNull { it.episodeCount in 1..24 } ?: page.items.first()
        assertTrue(record.title.isNotBlank())
        assertNotNull("anilist_id atteso per il trailer", record.anilistId)

        val episodes = AnimeUnityApi.episodes(record.id, record.episodeCount)
        assertTrue("Nessun episodio per ${record.title}", episodes.isNotEmpty())
        val episode = episodes.first()
        val track = episode.trackFor(null) ?: episode.videos.firstOrNull()
        assertNotNull(track)

        val renditions = AnimeUnityApi.renditions(episode.id, track!!.id)
        assertTrue(renditions.isNotEmpty())
        for ((a, b) in renditions.zipWithNext()) {
            assertTrue("rendition non ordinate: $a prima di $b", a.quality >= b.quality)
        }

        val quality = renditions.maxByOrNull { it.quality }!!.quality
        val stream = AnimeUnityApi.resolve(track.id, quality)
        assertTrue(stream.url.startsWith("https://"))
        assertEquals(quality, stream.quality)
        assertTrue(stream.expiresAtSec > System.currentTimeMillis() / 1000)
        assertTrue(stream.filename.endsWith(".mp4", ignoreCase = true))

        val conn = (URL(stream.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", AnimeUnityApi.USER_AGENT)
            setRequestProperty("Range", "bytes=0-2047")
        }
        try {
            val code = conn.responseCode
            assertTrue("Il CDN ha risposto $code", code == 206 || code == 200)
            assertTrue(conn.contentType.orEmpty().startsWith("video/"))
            val sample = conn.inputStream.use { it.readBytes() }
            assertTrue(sample.isNotEmpty())
        } finally {
            conn.disconnect()
        }
        println(
            "LIVE OK: ${record.title} · ep ${episode.number} (${track.language}) -> ${quality}p · " +
                "${stream.filename} · expires=${stream.expiresAtSec}"
        )
    }
}
