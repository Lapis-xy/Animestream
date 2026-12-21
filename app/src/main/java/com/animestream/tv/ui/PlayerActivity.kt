package com.animestream.tv.ui

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ActivityPlayerBinding
import com.animestream.tv.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure streaming playback: the signed MP4 is read by ExoPlayer with a small in-memory
 * buffer and nothing is ever written to storage. The overlay is custom-made for a TV
 * remote: OK = play/pause, ◀ ▶ = ±10s, Back = exit (saving the resume position).
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private lateinit var b: ActivityPlayerBinding
    private lateinit var req: PlayerRequest
    private lateinit var refresher: StreamRefresher
    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var completed = false
    private var retried = false
    private var lastSavedAt = 0L

    private val progressTick = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }

    private val saveTick = object : Runnable {
        override fun run() {
            saveProgress(force = false)
            handler.postDelayed(this, 5_000)
        }
    }

    private val hideOverlay = Runnable { setOverlayVisible(false) }
    private val hidePulse = Runnable { b.tvPulse.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)
        val parsed = PlayerRequest.fromIntent(intent)
        if (parsed == null) {
            finish()
            return
        }
        req = parsed
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        b.tvTitle.text =
            if (req.episodeNumber.isNotBlank()) "${req.animeTitle} — Ep ${req.episodeNumber}" else req.animeTitle
        b.tvSub.text = buildString {
            append("${req.quality}p")
            val lang = Format.langLabel(req.language)
            if (lang.isNotEmpty()) append(" · $lang")
            append(" · streaming, nessun file salvato")
        }

        refresher = StreamRefresher(req)

        // A plain browser-like request is enough for the CDN; headers are cheap insurance.
        val headers = mapOf(
            "User-Agent" to AnimeUnityApi.USER_AGENT,
            "Referer" to AnimeUnityApi.baseUrl + "/",
            "Origin" to AnimeUnityApi.baseUrl,
        )
        val httpFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setAllowCrossProtocolRedirects(true)

        // Rewrites the URL before each request, refreshing the signature when it is about to expire.
        val resolvingFactory = ResolvingDataSource.Factory(httpFactory) { spec ->
            spec.withUri(Uri.parse(refresher.ensureFresh()))
        }

        // Low-RAM profile: 15–30 s of buffer, 24 MB cap, nothing on disk.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 30_000, 2_500, 5_000)
            .setTargetBufferBytes(24 * 1024 * 1024)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolvingFactory))
            .setLoadControl(loadControl)
            .build()
        player = exo
        b.playerView.player = exo

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        if (!started) {
                            started = true
                            val dur = exo.duration
                            if (req.positionMs > 5_000 && (dur <= 0 || req.positionMs < dur - 3_000)) {
                                exo.seekTo(req.positionMs)
                            }
                        }
                    }
                    Player.STATE_ENDED -> {
                        completed = true
                        WatchStore.markCompleted(req.episodeId)
                        finish()
                    }
                }
                updateProgress()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateProgress()
                if (isPlaying) scheduleHideOverlay()
            }

            override fun onPlayerError(error: PlaybackException) {
                val pos = exo.currentPosition
                if (!retried) {
                    retried = true
                    Toast.makeText(this@PlayerActivity, "Indirizzo scaduto o stream non valido: lo rinnovo…", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val fresh = withContext(Dispatchers.IO) { refresher.refreshNow() }
                        exo.setMediaItem(MediaItem.fromUri(fresh))
                        exo.prepare()
                        exo.seekTo(pos)
                        exo.playWhenReady = true
                    }
                } else {
                    Toast.makeText(this@PlayerActivity, "Riproduzione non riuscita (${error.errorCodeName})", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        })

        exo.setMediaItem(MediaItem.fromUri(req.url))
        exo.prepare()
        exo.playWhenReady = true

        b.seekBar.isFocusable = false
        b.seekBar.isClickable = false
        showOverlay()
    }

    override fun onStart() {
        super.onStart()
        if (!::req.isInitialized) return
        handler.post(progressTick)
        handler.postDelayed(saveTick, 5_000)
        showOverlay()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(progressTick)
        handler.removeCallbacks(saveTick)
        if (!::req.isInitialized) return
        saveProgress(force = true)
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        if (::b.isInitialized) b.playerView.player = null
        player?.release()
        player = null
    }

    // ------------------------------------------------------------------ // INPUT

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!::req.isInitialized) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            -> {
                if (event.repeatCount == 0) togglePlay()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (event.repeatCount == 0) seekBy(-SEEK_STEP_MS)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (event.repeatCount == 0) seekBy(SEEK_STEP_MS)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                showOverlay()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                player?.play()
                showOverlay()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                player?.pause()
                showOverlay()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun togglePlay() {
        val exo = player ?: return
        if (exo.isPlaying) {
            exo.pause()
            pulse("⏸  Pausa")
        } else {
            exo.play()
            pulse("▶  Riproduci")
        }
        showOverlay()
    }

    private fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val dur = exo.duration
        var target = (exo.currentPosition + deltaMs).coerceAtLeast(0)
        if (dur > 0) target = target.coerceAtMost(dur)
        exo.seekTo(target)
        pulse(if (deltaMs > 0) "»  +${deltaMs / 1000}s" else "«  ${deltaMs / 1000}s")
        showOverlay()
    }

    // ------------------------------------------------------------------ // OVERLAY

    private fun showOverlay() {
        setOverlayVisible(true)
        scheduleHideOverlay()
    }

    private fun scheduleHideOverlay() {
        handler.removeCallbacks(hideOverlay)
        handler.postDelayed(hideOverlay, 4_000)
    }

    private fun setOverlayVisible(visible: Boolean) {
        b.overlay.animate().cancel()
        if (visible) {
            b.overlay.visibility = View.VISIBLE
            b.overlay.animate().alpha(1f).setDuration(150).start()
        } else {
            b.overlay.animate().alpha(0f).setDuration(250).withEndAction {
                b.overlay.visibility = View.GONE
            }.start()
        }
    }

    private fun pulse(text: String) {
        b.tvPulse.text = text
        b.tvPulse.visibility = View.VISIBLE
        b.tvPulse.alpha = 1f
        handler.removeCallbacks(hidePulse)
        handler.postDelayed(hidePulse, 800)
    }

    private fun updateProgress() {
        val exo = player ?: return
        val pos = exo.currentPosition.coerceAtLeast(0)
        val dur = exo.duration
        b.tvTime.text = if (dur > 0) "${Format.duration(pos)} / ${Format.duration(dur)}" else Format.duration(pos)
        if (dur > 0) b.seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
    }

    // ------------------------------------------------------------------ // RESUME STATE

    private fun saveProgress(force: Boolean) {
        val exo = player ?: return
        if (completed) return
        val now = System.currentTimeMillis()
        if (!force && now - lastSavedAt < 5_000) return
        lastSavedAt = now
        val pos = exo.currentPosition
        if (pos <= 3_000) return
        val dur = exo.duration
        if (dur > 0 && pos >= dur - 5_000) {
            completed = true
            WatchStore.markCompleted(req.episodeId)
            return
        }
        WatchStore.saveProgress(
            ContinueEntry(
                animeId = req.animeId,
                slug = req.slug,
                title = req.animeTitle,
                posterUrl = req.posterUrl,
                episodeId = req.episodeId,
                videoId = req.videoId,
                episodeNumber = req.episodeNumber,
                language = req.language,
                quality = req.quality,
                positionMs = pos,
                durationMs = if (dur > 0) dur else 0L,
                updatedAt = now,
            )
        )
    }

    private companion object {
        const val SEEK_STEP_MS = 10_000L
    }
}
