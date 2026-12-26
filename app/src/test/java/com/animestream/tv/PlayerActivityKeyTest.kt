package com.animestream.tv

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import com.animestream.tv.data.Episode
import com.animestream.tv.data.EpisodeBlock
import com.animestream.tv.data.EpisodeCache
import com.animestream.tv.data.EpisodeCacheEntry
import com.animestream.tv.data.EpisodeCacheStore
import com.animestream.tv.data.VideoTrack
import com.animestream.tv.ui.PlayerActivity
import com.animestream.tv.ui.PlayerRequest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Robolectric coverage for the TV remote handling in [PlayerActivity].
 *
 * The media request is parked on a MockWebServer response that never arrives during the
 * test, so ExoPlayer stays in buffering and never calls onPlayerError (which would trigger
 * a real URL refresh against AnimeUnity). Next-episode lookup is served by a cache entry
 * whose current episode is the last one, so no network is touched either.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerActivityKeyTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        EpisodeCache.resetForTests()
        EpisodeCache.initForTests(EpisodeCacheStore(File(temp.root, "episodes")))
        EpisodeCache.save(
            EpisodeCacheEntry(
                animeId = 12,
                record = null,
                total = 101,
                tabSize = 120,
                blocks = listOf(
                    EpisodeBlock(1, listOf(Episode(101, "1", listOf(VideoTrack(1001, "ita", 1400)))))
                ),
                contentUpdatedAtMs = 1_000L,
                lastAccessMs = 1_000L,
            )
        )
        server = MockWebServer()
        // Keeps the media request pending for the whole test: no playback error, no retry.
        server.enqueue(MockResponse().setHeadersDelay(30, TimeUnit.SECONDS))
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        EpisodeCache.resetForTests()
    }

    private fun launch(): ActivityController<PlayerActivity> {
        val request = PlayerRequest(
            url = server.url("/video.mp4").toString(),
            episodeId = 101,
            videoId = 1001,
            quality = 720,
            expiresAtSec = Long.MAX_VALUE / 1000,
            animeId = 12,
            slug = "one-piece",
            animeTitle = "One Piece",
            posterUrl = "",
            episodeNumber = "1",
            language = "ita",
            positionMs = 0L,
        )
        return Robolectric.buildActivity(PlayerActivity::class.java, request.toIntent(app)).setup()
    }

    private fun down(activity: PlayerActivity, keyCode: Int, repeat: Int = 0): Boolean {
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, repeat)
        return activity.onKeyDown(keyCode, event)
    }

    private fun up(activity: PlayerActivity, keyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
        return activity.onKeyUp(keyCode, event)
    }

    private fun close(controller: ActivityController<PlayerActivity>) {
        controller.pause().stop().destroy()
    }

    @Test
    fun skipForwardKeyShowsTheSkipIntroPulse() {
        val controller = launch()
        val activity = controller.get()
        assertTrue(down(activity, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD))
        assertEquals("⏭  +85s", activity.findViewById<TextView>(R.id.tvPulse).text.toString())
        close(controller)
    }

    @Test
    fun mediaNextStartsTheNextEpisodeTransitionInsteadOfSkippingIntro() {
        val controller = launch()
        val activity = controller.get()
        assertTrue(down(activity, KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.overlayNext).visibility)
        close(controller)
    }

    @Test
    fun dpadDownFocusesPlayPauseAndUpMovesToSeekBar() {
        val controller = launch()
        val activity = controller.get()
        val playPause = activity.findViewById<View>(R.id.btnPlayPause)
        val seekBar = activity.findViewById<View>(R.id.seekBar)
        assertTrue(down(activity, KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(playPause.isFocused)
        assertTrue(down(activity, KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(seekBar.isFocused)
        close(controller)
    }

    @Test
    fun rightKeyTapSeeksTenSecondsAndLongPressSkipsIntro() {
        val controller = launch()
        val activity = controller.get()
        val pulse = activity.findViewById<TextView>(R.id.tvPulse)

        assertTrue(down(activity, KeyEvent.KEYCODE_DPAD_RIGHT))
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        assertTrue(up(activity, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("+10s", pulse.text.toString())

        assertTrue(down(activity, KeyEvent.KEYCODE_DPAD_RIGHT))
        ShadowSystemClock.advanceBy(Duration.ofMillis(700))
        assertTrue(up(activity, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("⏭  +85s", pulse.text.toString())
        close(controller)
    }

    @Test
    fun overlayDoesNotAutoHideWhilePlaybackIsNotRunning() {
        val controller = launch()
        val activity = controller.get()
        val overlay = activity.findViewById<View>(R.id.overlayBottom)
        assertEquals(View.VISIBLE, overlay.visibility)
        assertTrue(down(activity, KeyEvent.KEYCODE_DPAD_UP))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(View.VISIBLE, overlay.visibility)
        close(controller)
    }

    @Test
    fun hidingOverlayFocusesPlayPauseBeforeReturningToRoot() {
        val controller = launch()
        val activity = controller.get()
        val playPause = activity.findViewById<View>(R.id.btnPlayPause)
        val seekBar = activity.findViewById<View>(R.id.seekBar)
        val overlay = activity.findViewById<View>(R.id.overlayBottom)
        val root = activity.findViewById<View>(R.id.playerRoot)

        assertTrue(down(activity, KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(playPause.isFocused)
        assertTrue(down(activity, KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(seekBar.isFocused)

        assertTrue(down(activity, KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(playPause.isFocused)
        assertFalse(seekBar.isFocused)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        assertEquals(View.GONE, overlay.visibility)
        assertTrue(root.isFocused)
        assertFalse(seekBar.isFocused)
        close(controller)
    }
}
