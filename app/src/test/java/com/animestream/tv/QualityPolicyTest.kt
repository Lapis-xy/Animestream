package com.animestream.tv

import com.animestream.tv.data.QualityPolicy
import com.animestream.tv.data.Rendition
import com.animestream.tv.data.StreamExpiry
import com.animestream.tv.util.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityPolicyTest {

    private val renditions = listOf(
        Rendition(480, 98605),
        Rendition(1080, 254824),
        Rendition(720, 148975),
    )

    @Test
    fun autoPrefersTheHighestQuality() {
        assertEquals(1080, QualityPolicy.pickPreferred(renditions, "auto")?.quality)
        assertEquals(1080, QualityPolicy.pickPreferred(renditions, "")?.quality)
    }

    @Test
    fun preferredQualityWinsWhenAvailable() {
        assertEquals(720, QualityPolicy.pickPreferred(renditions, "720")?.quality)
        assertEquals(480, QualityPolicy.pickPreferred(renditions, "480p")?.quality)
    }

    @Test
    fun missingPreferenceFallsBackToTheHighest() {
        assertEquals(1080, QualityPolicy.pickPreferred(renditions, "360")?.quality)
        assertNull(QualityPolicy.pickPreferred(emptyList(), "720"))
    }

    @Test
    fun dialogPutsThePreferredQualityFirstThenDescending() {
        assertEquals(listOf(1080, 720, 480), QualityPolicy.orderForDialog(renditions, "auto").map { it.quality })
        assertEquals(listOf(720, 1080, 480), QualityPolicy.orderForDialog(renditions, "720").map { it.quality })
        assertEquals(listOf(480, 1080, 720), QualityPolicy.orderForDialog(renditions, "480p").map { it.quality })
        // Not available: plain descending order, nothing invented.
        assertEquals(listOf(1080, 720, 480), QualityPolicy.orderForDialog(renditions, "360").map { it.quality })
    }
}

class StreamExpiryTest {

    @Test
    fun refreshesOnlyWithinTheSafetyMargin() {
        val expires = 1_000_000L
        assertFalse(StreamExpiry.needsRefresh(expires, expires - 86_400L))
        assertFalse(StreamExpiry.needsRefresh(expires, expires - StreamExpiry.REFRESH_MARGIN_SEC - 1))
        assertTrue(StreamExpiry.needsRefresh(expires, expires - StreamExpiry.REFRESH_MARGIN_SEC))
        assertTrue(StreamExpiry.needsRefresh(expires, expires + 10))
    }

    @Test
    fun unknownExpiryNeverForcesARefresh() {
        assertFalse(StreamExpiry.needsRefresh(0L, 5_000_000_000L))
    }
}

class FormatTest {

    @Test
    fun durationsAreMinutesOrHours() {
        assertEquals("0:00", Format.duration(0))
        assertEquals("0:05", Format.duration(5_000))
        assertEquals("1:23", Format.duration(83_000))
        assertEquals("1:02:05", Format.duration(3_725_000))
    }

    @Test
    fun sizesArriveInKilobytesAndPrintAsMegabytes() {
        assertEquals("256 MB", Format.sizeMb(262_207))
        assertEquals("512 KB", Format.sizeMb(512))
        assertEquals("", Format.sizeMb(0))
    }

    @Test
    fun languageLabels() {
        assertEquals("ITA", Format.langLabel("ita"))
        assertEquals("JPN", Format.langLabel("jpn"))
        assertEquals("CHN", Format.langLabel("chn"))
        assertEquals("", Format.langLabel(""))
        assertEquals("FRA", Format.langLabel("fra"))
    }
}
