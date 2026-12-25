package com.animestream.tv

import com.animestream.tv.util.BitmapSizePolicy
import com.animestream.tv.util.ImageCachePolicy
import com.animestream.tv.util.PlaybackPolicy
import com.animestream.tv.util.PlayerBufferPolicy
import com.animestream.tv.util.StreamFormat
import com.animestream.tv.util.StreamMirrorPolicy
import com.animestream.tv.util.StreamUriPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPolicyTest {

    @Test
    fun imageCacheIsOneEighthOfTheHeapWithFloorAndCap() {
        val mb = 1024 * 1024
        assertEquals(16 * mb, ImageCachePolicy.cacheSizeBytes(memoryClassMb = 64))   // 8 MB -> 16 MB floor
        assertEquals(16 * mb, ImageCachePolicy.cacheSizeBytes(memoryClassMb = 0, fallbackHeapBytes = 0L))
        assertEquals(32 * mb, ImageCachePolicy.cacheSizeBytes(memoryClassMb = 256))
        assertEquals(40 * mb, ImageCachePolicy.cacheSizeBytes(memoryClassMb = 320))
        assertEquals(64 * mb, ImageCachePolicy.cacheSizeBytes(memoryClassMb = 1024)) // 128 MB -> 64 MB cap
        assertEquals(32 * mb, ImageCachePolicy.cacheSizeBytes(memoryClassMb = 0, fallbackHeapBytes = 256L * mb))
    }

    @Test
    fun inSampleSizeMatchesTheRealTargetSize() {
        // Poster card 136x190dp at 3x (408x570) from a 1500x2250 source -> halve once.
        assertEquals(2, BitmapSizePolicy.calculateInSampleSize(1500, 2250, 408, 570))
        // Detail poster 86x120dp at 2x (172x240) from 384x550 -> halve once.
        assertEquals(2, BitmapSizePolicy.calculateInSampleSize(384, 550, 172, 240))
        // Hero banner: 1900 px wide is not enough to halve a 1920 px target.
        assertEquals(1, BitmapSizePolicy.calculateInSampleSize(1900, 800, 1920, 540))
        // Square target halves twice.
        assertEquals(4, BitmapSizePolicy.calculateInSampleSize(200, 200, 50, 50))
        // Only one axis constrained: the other is free.
        assertEquals(2, BitmapSizePolicy.calculateInSampleSize(100, 100, 50, 0))
        // Unknown requests / invalid source never upscale or crash.
        assertEquals(1, BitmapSizePolicy.calculateInSampleSize(100, 100, 0, 0))
        assertEquals(1, BitmapSizePolicy.calculateInSampleSize(0, 100, 50, 50))
    }

    @Test
    fun bufferProfileSwitchesAtTwoGigabytes() {
        val gb = 1024L * 1024L * 1024L
        assertEquals(PlayerBufferPolicy.CONSERVATIVE, PlayerBufferPolicy.profileForRam(0L))
        assertEquals(PlayerBufferPolicy.CONSERVATIVE, PlayerBufferPolicy.profileForRam(gb))
        assertEquals(PlayerBufferPolicy.CONSERVATIVE, PlayerBufferPolicy.profileForRam(1536L * 1024L * 1024L))
        assertEquals(PlayerBufferPolicy.CONSERVATIVE, PlayerBufferPolicy.profileForRam((gb * 3) / 2 + 1))
        assertEquals(PlayerBufferPolicy.HIGH_MEMORY, PlayerBufferPolicy.profileForRam(2L * gb))
        assertEquals(PlayerBufferPolicy.HIGH_MEMORY, PlayerBufferPolicy.profileForRam(4L * gb))

        assertEquals(24 * 1024 * 1024, PlayerBufferPolicy.CONSERVATIVE.targetBufferBytes)
        assertEquals(15_000, PlayerBufferPolicy.CONSERVATIVE.minBufferMs)
        assertEquals(30_000, PlayerBufferPolicy.CONSERVATIVE.maxBufferMs)
        assertEquals(64 * 1024 * 1024, PlayerBufferPolicy.HIGH_MEMORY.targetBufferBytes)
        assertEquals(45_000, PlayerBufferPolicy.HIGH_MEMORY.minBufferMs)
        assertEquals(60_000, PlayerBufferPolicy.HIGH_MEMORY.maxBufferMs)
    }
}

class StreamFormatTest {

    @Test
    fun hlsIsDetectedFromThePathIgnoringQueryAndCase() {
        assertTrue(StreamFormat.isHls("https://cdn.example/master.m3u8?token=abc&expires=1"))
        assertTrue(StreamFormat.isHls("https://cdn.example/live/MASTER.M3U8#frag"))
        assertFalse(StreamFormat.isHls("https://cdn.example/video/1080p.mp4?next=.m3u8"))
        assertFalse(StreamFormat.isHls("https://cdn.example/video.mp4"))
        assertEquals(StreamFormat.MIME_HLS, StreamFormat.mimeTypeFor("https://cdn.example/x.m3u8?t=1"))
        assertNull(StreamFormat.mimeTypeFor("https://cdn.example/x.mp4?t=1"))
    }

    @Test
    fun onlyTheSignedMediaResourceIsRewritten() {
        val current = "https://cdn.example/download/1/2/1080p.mp4?token=new&expires=200"
        assertTrue(
            StreamUriPolicy.sameResource(
                "https://cdn.example/download/1/2/1080p.mp4?token=old&expires=100",
                current,
            )
        )
        assertFalse(StreamUriPolicy.sameResource("https://cdn.example/download/1/2/segment_001.ts?token=old", current))
        assertFalse(StreamUriPolicy.sameResource("https://other.cdn/1/2/1080p.mp4?token=old", current))
        assertTrue(StreamUriPolicy.sameResource("not a url?a=1", "not a url?b=2"))
        assertFalse(StreamUriPolicy.sameResource("not a url/a?x=1", "not a url/b?x=1"))
    }

    @Test
    fun skipIntroJumpsEightyFiveSecondsAndClampsToDuration() {
        assertEquals(85_000L, PlaybackPolicy.SKIP_INTRO_MS)
        assertEquals(185_000L, PlaybackPolicy.skipIntroTarget(100_000L, 1_440_000L))
        assertEquals(1_440_000L, PlaybackPolicy.skipIntroTarget(1_400_000L, 1_440_000L))
        assertEquals(87_000L, PlaybackPolicy.skipIntroTarget(2_000L, 0L))
        assertEquals(85_000L, PlaybackPolicy.skipIntroTarget(0L, 0L))
        assertEquals(85_000L, PlaybackPolicy.skipIntroTarget(-10_000L, 0L))
        assertFalse(PlaybackPolicy.isLongPress(599L))
        assertTrue(PlaybackPolicy.isLongPress(600L))
        assertTrue(PlaybackPolicy.isLongPress(1_200L, thresholdMs = 1_000L))
    }
}

class PrefetchPolicyTest {

    @Test
    fun prefetchStartsInTheLastThirtySecondsOrFinalTenPercent() {
        val duration = 1_440_000L
        assertFalse(PlaybackPolicy.shouldPrefetchNext(0L, duration, alreadyPrefetched = false))
        assertFalse(PlaybackPolicy.shouldPrefetchNext(duration / 2, duration, alreadyPrefetched = false))
        assertFalse(PlaybackPolicy.shouldPrefetchNext(1_295_000L, duration, alreadyPrefetched = false))
        assertTrue(PlaybackPolicy.shouldPrefetchNext(1_296_000L, duration, alreadyPrefetched = false))
        assertTrue(PlaybackPolicy.shouldPrefetchNext(duration - 30_000L, duration, alreadyPrefetched = false))
        assertTrue(PlaybackPolicy.shouldPrefetchNext(duration - 1_000L, duration, alreadyPrefetched = false))
    }

    @Test
    fun prefetchNeverRunsTwiceOrForUnknownAndEndedStreams() {
        assertFalse(PlaybackPolicy.shouldPrefetchNext(1_430_000L, 1_440_000L, alreadyPrefetched = true))
        assertFalse(PlaybackPolicy.shouldPrefetchNext(1_430_000L, 0L, alreadyPrefetched = false))
        assertFalse(PlaybackPolicy.shouldPrefetchNext(-1L, 1_440_000L, alreadyPrefetched = false))
        assertFalse(PlaybackPolicy.shouldPrefetchNext(1_440_000L, 1_440_000L, alreadyPrefetched = false))
        assertFalse(PlaybackPolicy.shouldPrefetchNext(1_500_000L, 1_440_000L, alreadyPrefetched = false))
    }

    @Test
    fun shortEpisodesPrefetchOnlyNearTheirEnd() {
        assertFalse(PlaybackPolicy.shouldPrefetchNext(10_000L, 60_000L, alreadyPrefetched = false))
        assertTrue(PlaybackPolicy.shouldPrefetchNext(35_000L, 60_000L, alreadyPrefetched = false))
        assertTrue(PlaybackPolicy.shouldPrefetchNext(55_000L, 60_000L, alreadyPrefetched = false))
    }
}

class StreamMirrorPolicyTest {

    private val url =
        "https://au-d1-04.vix-content.net/download/2/3/1080p.mp4?token=abc&expires=100&filename=Ep%2001.mp4"

    @Test
    fun mirrorUrlsKeepSignedPathAndQueryAndRotatePastTheCurrentHost() {
        val mirrors = StreamMirrorPolicy.mirrorUrls(url)
        assertEquals(4, mirrors.size)
        assertFalse(mirrors.any { it.contains("au-d1-04") })
        assertTrue(mirrors.first().startsWith("https://au-d1-05.vix-content.net/"))
        assertTrue(mirrors.all { it.endsWith("/download/2/3/1080p.mp4?token=abc&expires=100&filename=Ep%2001.mp4") })
        assertEquals(5, (mirrors + url).map { java.net.URI(it).host }.toSet().size)
    }

    @Test
    fun nonMirrorOrMalformedUrlsAreLeftAlone() {
        assertTrue(StreamMirrorPolicy.mirrorUrls("https://cdn.example/video.mp4?token=1").isEmpty())
        assertTrue(StreamMirrorPolicy.isMirrorHost("au-d1-03.vix-content.net"))
        assertFalse(StreamMirrorPolicy.isMirrorHost("evil.example"))
        assertEquals(
            "https://cdn.example/v.mp4?x=1",
            StreamMirrorPolicy.rotateTo("https://cdn.example/v.mp4?x=1", "au-d1-01.vix-content.net"),
        )
    }

    @Test
    fun rotateToMovesASignedUrlToAnotherMirror() {
        val rotated = StreamMirrorPolicy.rotateTo(url, "au-d1-02.vix-content.net")
        assertEquals(
            "https://au-d1-02.vix-content.net/download/2/3/1080p.mp4?token=abc&expires=100&filename=Ep%2001.mp4",
            rotated,
        )
        // A non-mirror target is ignored.
        assertEquals(url, StreamMirrorPolicy.rotateTo(url, "evil.example"))
    }
}
