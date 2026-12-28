package com.animestream.tv

import android.content.Intent
import android.view.View
import android.widget.TextView
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.ListStatus
import com.animestream.tv.data.WatchStore
import com.animestream.tv.ui.DetailActivity
import com.animestream.tv.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Robolectric checks for the 1.9.0 Detail, List and Settings additions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UiParitySmokeTest {

    @Before
    fun setUp() {
        WatchStore.resetForTests()
        WatchStore.init(RuntimeEnvironment.getApplication())
        WatchStore.clearAll()
    }

    @After
    fun tearDown() {
        WatchStore.clearAll()
    }

    private fun record(id: Long, title: String, banner: String = "") = AnimeRecord(
        id = id,
        slug = "slug-$id",
        title = title,
        type = "tv",
        year = "2020",
        score = "8.0",
        plot = "Trama",
        genres = listOf("Action"),
        studios = listOf("Studio"),
        posterUrl = "",
        bannerUrl = banner,
        posterColor = "#112233",
        languages = listOf("ita", "jpn"),
        statuses = listOf("ongoing"),
        episodeCount = 24,
        anilistId = 1L,
        malId = id,
    )

    @Test
    fun detailLayoutHasEpisodeSearchFiltersAndHardwareBack() {
        val intent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra(DetailActivity.EXTRA_RECORD, record(10, "Senza banner").toJson())
        val activity = Robolectric.buildActivity(DetailActivity::class.java, intent).setup().get()

        val banner = activity.findViewById<View>(R.id.imgBanner)
        assertEquals(View.GONE, banner.visibility)
        assertNotNull(activity.findViewById<View>(R.id.etEpisodeSearch))
        assertNotNull(activity.findViewById<View>(R.id.tvEpisodeSummary))
        assertNotNull(activity.findViewById<View>(R.id.tvEpisodeEmpty))
        assertEquals("Tutti", activity.findViewById<TextView>(R.id.chipEpAll).text.toString())
        assertTrue(activity.findViewById<View>(R.id.chipEpAll).isSelected)

        // Fire TV uses the hardware Back key: no on-screen back chip steals a D-pad stop.
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)
    }

    @Test
    fun listShowsSummaryStatsSectionTitlesAndEmptyStates() {
        WatchStore.saveProgress(
            ContinueEntry(
                animeId = 12,
                slug = "one-piece",
                title = "One Piece",
                posterUrl = "",
                episodeId = 101,
                videoId = 1001,
                episodeNumber = "1",
                language = "ita",
                quality = 1080,
                positionMs = 60_000L,
                durationMs = 1_400_000L,
                updatedAt = 1_000L,
            )
        )
        WatchStore.setAnimeStatus(record(20, "In corso"), ListStatus.WATCHING)
        WatchStore.setAnimeStatus(record(21, "Da vedere"), ListStatus.PLAN)
        WatchStore.setAnimeStatus(record(22, "Finito"), ListStatus.COMPLETED)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<View>(R.id.btnNavList).performClick()

        assertEquals("01", activity.findViewById<TextView>(R.id.statContinue).text.toString())
        assertEquals("02", activity.findViewById<TextView>(R.id.statWatching).text.toString())
        assertEquals("01", activity.findViewById<TextView>(R.id.statPlan).text.toString())
        assertEquals("01", activity.findViewById<TextView>(R.id.statCompleted).text.toString())
        assertEquals(
            "1 episodio da riprendere · 2 anime in visione",
            activity.findViewById<TextView>(R.id.tvListSummary).text.toString(),
        )
        assertEquals(
            "Riprendi la visione",
            activity.findViewById<TextView>(R.id.tvListSectionTitle).text.toString(),
        )
        assertEquals(
            "1 episodio",
            activity.findViewById<TextView>(R.id.tvContinueCount).text.toString(),
        )
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.continueSubheadingRow).visibility)
        val statCard = activity.findViewById<View>(R.id.statCardContinue)
        assertFalse(statCard.isFocusable)
        assertFalse(statCard.isClickable)

        activity.findViewById<View>(R.id.tabPlan).performClick()
        assertEquals(
            "La prossima maratona",
            activity.findViewById<TextView>(R.id.tvListSectionTitle).text.toString(),
        )
        assertEquals(View.GONE, activity.findViewById<View>(R.id.continueSubheadingRow).visibility)
        assertEquals(
            "OK: apri scheda  ·  tieni premuto OK: sposta o rimuovi",
            activity.findViewById<TextView>(R.id.tvListHint).text.toString(),
        )
    }

    @Test
    fun listEmptyTabShowsDesktopCopyAndCtaOpensSearch() {
        WatchStore.setAnimeStatus(record(20, "In corso"), ListStatus.WATCHING)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<View>(R.id.btnNavList).performClick()
        activity.findViewById<View>(R.id.tabPlan).performClick()

        val empty = activity.findViewById<View>(R.id.listEmpty)
        assertEquals(View.VISIBLE, empty.visibility)
        assertEquals(
            "Fai spazio alle nuove storie",
            activity.findViewById<TextView>(R.id.tvListEmptyTitle).text.toString(),
        )
        assertEquals(
            "Aggiungi un anime alla lista e lo ritroverai sempre qui.",
            activity.findViewById<TextView>(R.id.tvListEmptyCopy).text.toString(),
        )
        val cta = activity.findViewById<TextView>(R.id.btnListEmptyCta)
        assertEquals("Scopri un anime", cta.text.toString())
        cta.performClick()
        assertTrue(activity.findViewById<View>(R.id.btnNavSearch).isSelected)
        assertFalse(activity.findViewById<View>(R.id.btnNavList).isSelected)
    }

    @Test
    fun settingsVolumeBoostAndNextEpisodeChipsUpdate() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<View>(R.id.btnNavSettings).performClick()

        val boost = activity.findViewById<TextView>(R.id.chipVolumeBoost)
        assertEquals("Boost 150%: Off", boost.text.toString())
        boost.performClick()
        assertEquals("Boost 150%: On", boost.text.toString())
        assertTrue(boost.isSelected)
        assertTrue(WatchStore.volumeBoostEnabled())
        boost.performClick()
        assertEquals("Boost 150%: Off", boost.text.toString())
        assertFalse(WatchStore.volumeBoostEnabled())

        val nextManual = activity.findViewById<TextView>(R.id.chipNextManual)
        val nextAuto = activity.findViewById<TextView>(R.id.chipNextAuto)
        val endingStart = activity.findViewById<TextView>(R.id.chipNextAtEndingStart)
        val endingEnd = activity.findViewById<TextView>(R.id.chipNextAtEndingEnd)
        assertEquals("Richiedi OK", nextManual.text.toString())
        assertEquals("Automatico · preavviso 5s", nextAuto.text.toString())
        assertEquals("All’inizio dell’ending", endingStart.text.toString())
        assertEquals("Alla fine dell’ending", endingEnd.text.toString())
        assertTrue(nextManual.isSelected)
        assertFalse(nextAuto.isSelected)
        assertTrue(endingEnd.isSelected)

        nextAuto.performClick()
        assertTrue(nextAuto.isSelected)
        assertFalse(nextManual.isSelected)
        assertTrue(WatchStore.autoPlayNext())
        endingStart.performClick()
        assertTrue(endingStart.isSelected)
        assertFalse(endingEnd.isSelected)
        assertEquals(WatchStore.AUTO_NEXT_ENDING_START, WatchStore.autoNextTiming())
    }
}
