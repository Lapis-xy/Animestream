package com.animestream.tv

import android.content.Intent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.WatchStore
import com.animestream.tv.ui.DetailActivity
import com.animestream.tv.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * JVM smoke tests with Robolectric: the activities actually inflate their layouts, wire
 * the view binding and react to clicks. Network coroutines are posted to the paused main
 * looper and never run, so nothing here touches the network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UiSmokeTest {

    @Test
    fun mainActivityShowsHomeAndNavSwitchesTabs() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val navHome = activity.findViewById<View>(R.id.btnNavHome)
        val navSearch = activity.findViewById<View>(R.id.btnNavSearch)
        val navList = activity.findViewById<View>(R.id.btnNavList)
        val navSettings = activity.findViewById<View>(R.id.btnNavSettings)
        assertNotNull(navHome)
        assertTrue(navHome.isSelected)

        navSearch.performClick()
        assertTrue(navSearch.isSelected)
        assertFalse(navHome.isSelected)

        navList.performClick()
        assertTrue(navList.isSelected)

        navSettings.performClick()
        assertTrue(navSettings.isSelected)

        navHome.performClick()
        assertTrue(navHome.isSelected)
        assertFalse(navSettings.isSelected)
    }

    @Test
    fun detailActivityShowsHeaderAndEditionChips() {
        val record = AnimeRecord(
            id = 12,
            slug = "one-piece",
            title = "One Piece",
            type = "tv",
            year = "1999",
            score = "9.18",
            plot = "Monkey D. Rufy e un giovane pirata sognatore.",
            genres = listOf("Action", "Adventure"),
            studios = listOf("Toei Animation"),
            posterUrl = "",
            bannerUrl = "",
            posterColor = "#e49335",
            languages = listOf("ita", "jpn"),
            statuses = listOf("ongoing"),
            episodeCount = 1180,
            anilistId = 21,
            malId = 21,
        )
        val intent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra(DetailActivity.EXTRA_RECORD, record.toJson())
        val activity = Robolectric.buildActivity(DetailActivity::class.java, intent).setup().get()

        val title = activity.findViewById<TextView>(R.id.tvTitle).text.toString()
        assertEquals("One Piece", title)
        val meta = activity.findViewById<TextView>(R.id.tvMeta).text.toString()
        assertTrue(meta.contains("TV"))
        assertTrue(meta.contains("In corso"))
        assertTrue(meta.contains("DUB"))

        // Both editions exist: two chips, Italian selected by default.
        val chipDub = activity.findViewById<View>(R.id.chipEditionDub)
        val chipSub = activity.findViewById<View>(R.id.chipEditionSub)
        assertEquals(View.VISIBLE, chipDub.visibility)
        assertEquals(View.VISIBLE, chipSub.visibility)
        assertTrue(chipDub.isSelected)
        assertFalse(chipSub.isSelected)

        // A single-language anime has nothing to choose.
        val single = record.copy(id = 830, title = "Solo Giapponese", languages = listOf("jpn"))
        val singleIntent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra(DetailActivity.EXTRA_RECORD, single.toJson())
        val singleActivity = Robolectric.buildActivity(DetailActivity::class.java, singleIntent).setup().get()
        assertEquals(View.GONE, singleActivity.findViewById<View>(R.id.chipEditionDub).visibility)
        assertEquals(View.GONE, singleActivity.findViewById<View>(R.id.chipEditionSub).visibility)
    }

    @Test
    fun returningToHomeRefreshesContinueWatchingRow() {
        val app = RuntimeEnvironment.getApplication()
        WatchStore.init(app)
        WatchStore.clearAll()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val row = activity.findViewById<View>(R.id.rowContinue)
        assertEquals(View.GONE, row.visibility)

        // Simulates the player saving progress while Detail/Player is in front.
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
        assertEquals(View.GONE, row.visibility)

        // Back from Detail/Player resumes MainActivity: the row must appear without
        // having to switch tabs or restart the app.
        controller.pause().resume()
        assertEquals(View.VISIBLE, row.visibility)
        WatchStore.clearAll()
    }

    @Test
    fun searchQuerySurvivesTabSwitch() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<View>(R.id.btnNavSearch).performClick()
        val query = activity.findViewById<EditText>(R.id.etQuery)
        query.setText("one piece")
        activity.findViewById<View>(R.id.btnNavHome).performClick()
        activity.findViewById<View>(R.id.btnNavSearch).performClick()
        assertEquals("one piece", query.text.toString())
    }

    @Test
    fun settingsShowsVersionAndQualityChips() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<View>(R.id.btnNavSettings).performClick()
        val info = activity.findViewById<TextView>(R.id.tvInfo)
        assertTrue(info.text.toString().contains("Versione"))
        assertNotNull(activity.findViewById<View>(R.id.chipAuto))
        assertNotNull(activity.findViewById<View>(R.id.chipSkipButton))
        assertNotNull(activity.findViewById<View>(R.id.btnEditAvatar))
    }
}
