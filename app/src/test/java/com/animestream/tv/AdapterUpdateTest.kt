package com.animestream.tv

import android.app.Application
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.Episode
import com.animestream.tv.data.VideoTrack
import com.animestream.tv.data.WatchStore
import com.animestream.tv.ui.AnimeCardAdapter
import com.animestream.tv.ui.ContinueAdapter
import com.animestream.tv.ui.EpisodeAdapter
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies that list refreshes use targeted DiffUtil / marker notifications instead of a
 * full notifyDataSetChanged (which would rebind hundreds of cells and disturb focus).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AdapterUpdateTest {

    private lateinit var app: Application

    private class RecordingObserver : RecyclerView.AdapterDataObserver() {
        var fullChanges = 0
        var inserted = 0
        var changed = 0
        var removed = 0

        override fun onChanged() {
            fullChanges++
        }

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
            changed += itemCount
        }

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
            changed += itemCount
        }

        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            inserted += itemCount
        }

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            removed += itemCount
        }

        fun resetCounters() {
            fullChanges = 0
            inserted = 0
            changed = 0
            removed = 0
        }
    }

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        WatchStore.resetForTests()
        WatchStore.init(app)
        WatchStore.clearAll()
    }

    private fun episode(id: Long, language: String = "ita") =
        Episode(id, id.toString(), listOf(VideoTrack(id * 10, language, 1400)))

    private fun record(id: Long, title: String = "Anime $id") = AnimeRecord(
        id = id, slug = "s$id", title = title, type = "tv", year = "2020", score = "8",
        plot = "p", genres = emptyList(), studios = emptyList(),
        posterUrl = "https://img/$id.jpg", bannerUrl = "https://img/b$id.jpg",
        posterColor = "", languages = listOf("ita"), statuses = listOf("completed"),
        episodeCount = 12, anilistId = null, malId = null,
    )

    private fun continueEntry(episodeId: Long, positionMs: Long) = ContinueEntry(
        animeId = 1, slug = "s", title = "t", posterUrl = "p",
        episodeId = episodeId, videoId = episodeId * 10, episodeNumber = episodeId.toString(),
        language = "ita", quality = 720, positionMs = positionMs, durationMs = 10_000L,
        updatedAt = 1_000L,
    )

    @Test
    fun episodeAdapterUsesTargetedMarkerNotificationsInsteadOfFullRebind() {
        val adapter = EpisodeAdapter { _, _ -> }
        val observer = RecordingObserver()
        adapter.registerAdapterDataObserver(observer)
        val items = listOf(101L, 102L, 103L).map { id -> episode(id).let { it to it.videos[0] } }

        adapter.submit(items)
        assertEquals(3, adapter.itemCount)
        assertEquals(0, observer.fullChanges)
        assertEquals(3, observer.inserted)

        // No state change -> no notifications at all.
        observer.resetCounters()
        adapter.refreshWatchState()
        assertEquals(0, observer.fullChanges)
        assertEquals(0, observer.changed)

        // One episode becomes "in progress": only that cell is rebound.
        WatchStore.saveProgress(continueEntry(102, positionMs = 5_000L))
        adapter.refreshWatchState()
        assertEquals(0, observer.fullChanges)
        assertEquals(1, observer.changed)

        // Same list submitted again (e.g. cache revalidation) -> no notifications.
        observer.resetCounters()
        adapter.submit(items)
        assertEquals(0, observer.fullChanges)
        assertEquals(0, observer.changed + observer.inserted + observer.removed)

        // Edition switch changes one track: one remove + one insert, never a full rebind.
        observer.resetCounters()
        val jpn = episode(101, "jpn")
        val switched = listOf(jpn to VideoTrack(999, "jpn", 1400)) + items.drop(1)
        adapter.submit(switched)
        assertEquals(0, observer.fullChanges)
        assertEquals(1, observer.removed)
        assertEquals(1, observer.inserted)
        assertEquals(3, adapter.itemCount)

        // Lazy append of a new block touches only the new range.
        observer.resetCounters()
        val more = listOf(104L, 105L).map { id -> episode(id).let { it to it.videos[0] } }
        adapter.append(more)
        assertEquals(0, observer.fullChanges)
        assertEquals(2, observer.inserted)
        assertEquals(5, adapter.itemCount)
    }

    @Test
    fun animeCardAdapterDiffsByIdAndAppendsWithoutFullRebind() {
        val adapter = AnimeCardAdapter(isGrid = false) { }
        val observer = RecordingObserver()
        adapter.registerAdapterDataObserver(observer)
        val a = record(1)
        val b = record(2)

        adapter.submit(listOf(a, b))
        assertEquals(0, observer.fullChanges)
        assertEquals(2, observer.inserted)

        observer.resetCounters()
        adapter.submit(listOf(a, b))
        assertEquals(0, observer.changed + observer.inserted + observer.removed)

        adapter.submit(listOf(a, b.copy(title = "changed")))
        assertEquals(0, observer.fullChanges)
        assertEquals(1, observer.changed)

        observer.resetCounters()
        adapter.append(listOf(b.copy(title = "changed"), record(3)))
        assertEquals(0, observer.fullChanges)
        assertEquals(1, observer.inserted) // duplicate id skipped
        assertEquals(3, adapter.itemCount)
    }

    @Test
    fun continueAdapterDiffsByEpisodeAndOnlyRebindsChangedProgress() {
        val adapter = ContinueAdapter(gridMode = false, onClick = {}, onRemove = {})
        val observer = RecordingObserver()
        adapter.registerAdapterDataObserver(observer)
        val e1 = continueEntry(1, positionMs = 1_000L)
        val e2 = continueEntry(2, positionMs = 2_000L)

        adapter.submit(listOf(e1, e2))
        assertEquals(0, observer.fullChanges)
        assertEquals(2, observer.inserted)

        observer.resetCounters()
        adapter.submit(listOf(e1.copy(positionMs = 5_000L), e2))
        assertEquals(0, observer.fullChanges)
        assertEquals(1, observer.changed)

        observer.resetCounters()
        adapter.submit(listOf(e2))
        assertEquals(0, observer.fullChanges)
        assertEquals(1, observer.removed)
    }
}
