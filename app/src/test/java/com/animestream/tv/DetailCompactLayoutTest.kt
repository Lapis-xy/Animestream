package com.animestream.tv

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.ui.DetailActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Keeps the episode grid reachable without page scrolling on short TV viewports. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class DetailCompactLayoutTest {

    @Test
    fun episodeFiltersAndOneFullEpisodeRowFitOnShortTvViewport() {
        val record = AnimeRecord(
            id = 12,
            slug = "one-piece",
            title = "One Piece: un titolo molto lungo che occupa due righe",
            type = "tv",
            year = "1999",
            score = "9.18",
            plot = "Monkey D. Rufy e un giovane pirata sognatore che vuole diventare il re dei pirati. " +
                "Questa trama è abbastanza lunga da occupare più righe sul dettaglio.",
            genres = listOf("Action", "Adventure"),
            studios = listOf("Toei Animation"),
            posterUrl = "",
            bannerUrl = "",
            posterColor = "#e49335",
            languages = listOf("ita", "jpn"),
            statuses = listOf("ongoing"),
            episodeCount = 1180,
            anilistId = 0L,
            malId = 21,
        )
        val intent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra(DetailActivity.EXTRA_RECORD, record.toJson())
        val activity = Robolectric.buildActivity(DetailActivity::class.java, intent).setup().get()
        val density = activity.resources.displayMetrics.density

        // Worst case: the season strip is visible above the episode panel.
        val season = activity.findViewById<View>(R.id.seasonSection)
        season.visibility = View.VISIBLE
        val track = activity.findViewById<ViewGroup>(R.id.seasonTrack)
        track.addView(
            View(activity),
            LinearLayout.LayoutParams((140 * density).toInt(), (52 * density).toInt()),
        )

        val root = activity.findViewById<View>(R.id.detailRoot)
        val width = activity.resources.displayMetrics.widthPixels
        val height = activity.resources.displayMetrics.heightPixels
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, width, height)

        val filters = activity.findViewById<View>(R.id.episodeFilters)
        val grid = activity.findViewById<View>(R.id.rvEpisodes)
        assertTrue("episode filters must stay inside the viewport", filters.bottom <= height)
        assertTrue(
            "episode grid must fit at least one 78dp episode card, was ${grid.height}px",
            grid.height >= (80 * density).toInt(),
        )
    }
}
