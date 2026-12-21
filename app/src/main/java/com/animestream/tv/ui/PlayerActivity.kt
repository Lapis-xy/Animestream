package com.animestream.tv.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.EpisodeRepository
import com.animestream.tv.data.HttpClient
import com.animestream.tv.data.QualityPolicy
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ActivityPlayerBinding
import com.animestream.tv.util.Format
import com.animestream.tv.util.PlaybackPolicy
import com.animestream.tv.util.PlayerBufferPolicy
import com.animestream.tv.util.StreamFormat
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure streaming playback: the signed MP4/HLS is read by ExoPlayer with an adaptive
 * in-memory buffer (24 MB on < 2 GB RAM devices, 64 MB on >= 2 GB) and nothing is ever
 * written to storage. The overlay is custom-made for a TV remote: OK = play/pause,
 * ◀ ▶ = ±10 s (hold ▶ = skip intro +85 s), ▼ focuses "Salta sigla", Back = exit.
 * At the end of an episode a 5-second countdown starts the next one (OK = now, Back = cancel).
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private lateinit var b: ActivityPlayerBinding
    private lateinit var req: PlayerRequest
    private lateinit var refresher: StreamRefresher
    private var player: ExoPlayer? = null
    private var mediaSourceFor: ((String) -> MediaSource)? = null
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var completed = false
    private var retried = false
    private var lastSavedAt = 0L
    private var rightKeyDownAt = 0L

    private enum class AutoPlayState { IDLE, SEARCHING, COUNTDOWN }
    private var autoPlayState = AutoPlayState.IDLE
    private var autoPlaySecondsLeft = 0
    private var autoPlayImmediate = false
    private var pendingNext: PlayerRequest? = null
    private var nextJob: Job? = null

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

    private val hideOverlay = Runnable {
        if (b.btnSkipIntro.isFocused) return@Runnable
        setOverlayVisible(false)
    }
    private val hidePulse = Runnable { b.tvPulse.visibility = View.GONE }

    private val autoPlayTick = object : Runnable {
        override fun run() {
            if (autoPlayState != AutoPlayState.COUNTDOWN) return
            autoPlaySecondsLeft--
            if (autoPlaySecondsLeft <= 0) {
                launchPendingNext()
                return
            }
            updateNextOverlay()
            handler.postDelayed(this, 1_000)
        }
    }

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
        bindHeader()

        refresher = StreamRefresher(req)

        // One OkHttp pool + legacy TLS stack for API and media; headers are cheap insurance.
        val headers = mapOf(
            "User-Agent" to AnimeUnityApi.USER_AGENT,
            "Referer" to AnimeUnityApi.baseUrl + "/",
            "Origin" to AnimeUnityApi.baseUrl,
        )
        val httpFactory = OkHttpDataSource.Factory(HttpClient.media)
            .setDefaultRequestProperties(headers)

        // Rewrites only the signed stream URI when its signature is about to expire; HLS
        // segment requests keep their own URIs.
        val resolvingFactory = ResolvingDataSource.Factory(httpFactory) { spec ->
            spec.withUri(refresher.resolveUri(spec.uri))
        }
        val hlsFactory = HlsMediaSource.Factory(resolvingFactory)
        val progressiveFactory = ProgressiveMediaSource.Factory(resolvingFactory)
        mediaSourceFor = { url ->
            val item = MediaItem.Builder()
                .setUri(url)
                .apply { StreamFormat.mimeTypeFor(url)?.let { setMimeType(it) } }
                .build()
            if (StreamFormat.isHls(url)) hlsFactory.createMediaSource(item)
            else progressiveFactory.createMediaSource(item)
        }

        val profile = PlayerBufferPolicy.profileForRam(readTotalRamBytes())
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                profile.minBufferMs,
                profile.maxBufferMs,
                profile.bufferForPlaybackMs,
                profile.bufferForRebufferMs,
            )
            .setTargetBufferBytes(profile.targetBufferBytes)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .build()
        player = exo
        b.playerView.player = exo

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        if (!started && autoPlayState == AutoPlayState.IDLE) {
                            started = true
                            val dur = exo.duration
                            if (req.positionMs > 5_000 && (dur <= 0 || req.positionMs < dur - 3_000)) {
                                exo.seekTo(req.positionMs)
                            }
                        }
                    }
                    Player.STATE_ENDED -> onEpisodeEnded()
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
                        exo.setMediaSource(createMediaSource(fresh))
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

        b.seekBar.isFocusable = false
        b.seekBar.isClickable = false
        b.btnSkipIntro.tvFocus(1.04f, false)
        b.btnSkipIntro.setOnClickListener { skipIntro() }
        b.overlayNext.visibility = View.GONE

        onBackPressedDispatcher.addCallback(this) {
            if (autoPlayState != AutoPlayState.IDLE) cancelAutoPlay() else finish()
        }

        exo.setMediaSource(createMediaSource(req.url))
        exo.prepare()
        exo.playWhenReady = true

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
        handler.removeCallbacks(autoPlayTick)
        if (!::req.isInitialized) return
        if (autoPlayState != AutoPlayState.IDLE) {
            // Leaving the player during the transition cancels autoplay and closes the player.
            nextJob?.cancel()
            autoPlayState = AutoPlayState.IDLE
            pendingNext = null
            hideNextOverlay()
            saveProgress(force = true)
            finish()
            return
        }
        saveProgress(force = true)
        SyncManager.requestSync()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        nextJob?.cancel()
        handler.removeCallbacksAndMessages(null)
        if (::b.isInitialized) b.playerView.player = null
        player?.release()
        player = null
    }

    // ------------------------------------------------------------------ // HEADER / SOURCES

    private fun bindHeader() {
        b.tvTitle.text =
            if (req.episodeNumber.isNotBlank()) "${req.animeTitle} — Ep ${req.episodeNumber}" else req.animeTitle
        b.tvSub.text = buildString {
            append("${req.quality}p")
            val lang = Format.langLabel(req.language)
            if (lang.isNotEmpty()) append(" · $lang")
            append(" · streaming, nessun file salvato")
        }
    }

    private fun createMediaSource(url: String): MediaSource =
        mediaSourceFor?.invoke(url) ?: throw IllegalStateException("Media source non inizializzata")

    private fun readTotalRamBytes(): Long = try {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (am == null) {
            0L
        } else {
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.totalMem
        }
    } catch (t: Throwable) {
        0L
    }

    // ------------------------------------------------------------------ // INPUT

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!::req.isInitialized) return super.onKeyDown(keyCode, event)
        if (autoPlayState != AutoPlayState.IDLE) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                -> {
                    if (event.repeatCount == 0) requestNextImmediately()
                    true
                }
                // Volume and other system keys keep working during the countdown.
                else -> super.onKeyDown(keyCode, event)
            }
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            -> {
                // When the skip-intro pill has focus, let the view itself handle OK (click).
                if (b.btnSkipIntro.isFocused &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        keyCode == KeyEvent.KEYCODE_ENTER ||
                        keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                ) {
                    return false
                }
                if (event.repeatCount == 0) togglePlay()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (event.repeatCount == 0) seekBy(-SEEK_STEP_MS)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (event.repeatCount == 0) rightKeyDownAt = SystemClock.uptimeMillis()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (event.repeatCount == 0) skipIntro()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (b.btnSkipIntro.isFocused) b.btnSkipIntro.clearFocus()
                showOverlay()
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                showOverlay()
                handler.removeCallbacks(hideOverlay)
                if (!b.btnSkipIntro.isFocused) b.btnSkipIntro.requestFocus()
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

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!::req.isInitialized) return super.onKeyUp(keyCode, event)
        if (autoPlayState == AutoPlayState.IDLE &&
            (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        ) {
            val downAt = rightKeyDownAt
            rightKeyDownAt = 0L
            if (downAt > 0L) {
                val held = SystemClock.uptimeMillis() - downAt
                if (PlaybackPolicy.isLongPress(held)) skipIntro() else seekBy(SEEK_STEP_MS)
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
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

    private fun skipIntro() {
        val exo = player ?: return
        val target = PlaybackPolicy.skipIntroTarget(exo.currentPosition, exo.duration)
        exo.seekTo(target)
        pulse("⏭  +${PlaybackPolicy.SKIP_INTRO_MS / 1000}s")
        b.btnSkipIntro.clearFocus()
        showOverlay()
    }

    // ------------------------------------------------------------------ // AUTOPLAY NEXT

    private fun onEpisodeEnded() {
        if (autoPlayState != AutoPlayState.IDLE || !::req.isInitialized) return
        completed = true
        WatchStore.markCompleted(req.episodeId)
        SyncManager.requestSync()
        autoPlayState = AutoPlayState.SEARCHING
        autoPlayImmediate = false
        pendingNext = null
        handler.removeCallbacks(autoPlayTick)
        handler.removeCallbacks(hideOverlay)
        b.btnSkipIntro.clearFocus()
        setOverlayVisible(false)
        b.tvNextTitle.text = "Fine episodio"
        b.tvNextSub.text = "Cerco il prossimo episodio…"
        b.tvNextHint.text = "OK: avvia subito · Indietro: annulla"
        b.overlayNext.visibility = View.VISIBLE
        b.overlayNext.alpha = 1f
        val current = req
        nextJob = lifecycleScope.launch {
            val next = try {
                resolveNextRequest(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (autoPlayState == AutoPlayState.IDLE) return@launch
            if (next == null) {
                cancelAutoPlay()
                return@launch
            }
            pendingNext = next
            if (autoPlayImmediate) launchPendingNext() else startCountdown()
        }
    }

    /** Resolves the next episode of the same anime/edition, with renditions and signed URL. */
    private suspend fun resolveNextRequest(current: PlayerRequest): PlayerRequest? {
        val next = EpisodeRepository.nextEpisode(current.animeId, current.episodeId, current.language)
            ?: return null
        val renditions = AnimeUnityApi.renditions(next.episode.id, next.track.id)
        if (renditions.isEmpty()) return null
        val quality = renditions.firstOrNull { it.quality == current.quality }?.quality
            ?: QualityPolicy.pickPreferred(renditions, WatchStore.defaultQuality())?.quality
            ?: return null
        val stream = AnimeUnityApi.resolve(next.track.id, quality)
        return current.copy(
            url = stream.url,
            episodeId = next.episode.id,
            videoId = next.track.id,
            quality = stream.quality,
            expiresAtSec = stream.expiresAtSec,
            episodeNumber = next.episode.number,
            language = next.track.language,
            positionMs = 0L,
        )
    }

    private fun startCountdown() {
        autoPlayState = AutoPlayState.COUNTDOWN
        autoPlaySecondsLeft = AUTO_PLAY_SECONDS
        updateNextOverlay()
        handler.removeCallbacks(autoPlayTick)
        handler.postDelayed(autoPlayTick, 1_000)
    }

    private fun updateNextOverlay() {
        val next = pendingNext
        b.tvNextTitle.text =
            if (next != null && next.episodeNumber.isNotBlank()) "Prossimo episodio · Ep ${next.episodeNumber}"
            else "Prossimo episodio"
        b.tvNextSub.text = "Inizio tra ${autoPlaySecondsLeft}s"
        b.tvNextHint.text = "OK: avvia ora · Indietro: annulla"
    }

    private fun requestNextImmediately() {
        autoPlayImmediate = true
        if (pendingNext != null) {
            launchPendingNext()
        } else {
            b.tvNextSub.text = "Avvio immediato appena pronto…"
        }
    }

    private fun launchPendingNext() {
        val next = pendingNext ?: return
        handler.removeCallbacks(autoPlayTick)
        autoPlayState = AutoPlayState.IDLE
        pendingNext = null
        hideNextOverlay()
        playRequest(next)
    }

    private fun cancelAutoPlay() {
        nextJob?.cancel()
        nextJob = null
        handler.removeCallbacks(autoPlayTick)
        autoPlayState = AutoPlayState.IDLE
        pendingNext = null
        hideNextOverlay()
        finish()
    }

    private fun hideNextOverlay() {
        handler.removeCallbacks(autoPlayTick)
        b.overlayNext.visibility = View.GONE
    }

    private fun playRequest(next: PlayerRequest) {
        val exo = player ?: return
        req = next
        refresher = StreamRefresher(req)
        started = false
        completed = false
        retried = false
        lastSavedAt = 0L
        bindHeader()
        b.btnSkipIntro.clearFocus()
        exo.setMediaSource(createMediaSource(req.url))
        exo.prepare()
        exo.playWhenReady = true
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
            b.btnSkipIntro.clearFocus()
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
        const val AUTO_PLAY_SECONDS = 5
    }
}
