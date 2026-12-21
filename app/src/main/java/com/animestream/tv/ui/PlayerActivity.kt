package com.animestream.tv.ui

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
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
import com.animestream.tv.R
import com.animestream.tv.data.AniSkipApi
import com.animestream.tv.data.AniSkipParser
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.EpisodeRepository
import com.animestream.tv.data.HttpClient
import com.animestream.tv.data.QualityPolicy
import com.animestream.tv.data.SkipInterval
import com.animestream.tv.data.SkipMode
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
 * VLC-inspired pure streaming player for Fire TV.
 *
 * - Controls auto-hide reliably while playing (fixing the old bug where focus trapped the bar).
 * - Bottom bar includes VLC orange seekbar, -10s / Play-Pause / +10s, Next Episode, Skip Intro
 *   (+85s), and a gear button to switch stream quality in-place without leaving the video.
 * - Remote shortcuts: OK = play/pause (or activate focused control), ◀ ▶ = ±10s (hold ▶ = +85s),
 *   ▼/▲ = reveal/navigate controls, Back = hide controls or exit.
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
    private var overlayVisible = false
    private var qualityDialogOpen = false
    private var isScrubbingTouch = false
    private var dpadScrubTargetMs: Long? = null
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekDeadlineMs = 0L
    private var lastKnownPositionMs = 0L

    private enum class AutoPlayState { IDLE, SEARCHING, COUNTDOWN }
    private var autoPlayState = AutoPlayState.IDLE
    private var autoPlaySecondsLeft = 0
    private var autoPlayImmediate = false
    private var pendingNext: PlayerRequest? = null
    private var nextJob: Job? = null

    private var skipJob: Job? = null
    private var skipFetchedForEpisodeId: Long = -1L
    private var skipIntervals: List<SkipInterval> = emptyList()
    private var activeSkipInterval: SkipInterval? = null
    private val autoSkippedKeys = HashSet<String>()
    private val dismissedSkipKeys = HashSet<String>()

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
        if (qualityDialogOpen || autoPlayState != AutoPlayState.IDLE) return@Runnable
        if (isScrubbingTouch || dpadScrubTargetMs != null) return@Runnable
        if (player?.isPlaying == false) return@Runnable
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
        wireControls()

        refresher = StreamRefresher(req)

        val headers = mapOf(
            "User-Agent" to AnimeUnityApi.USER_AGENT,
            "Referer" to AnimeUnityApi.baseUrl + "/",
            "Origin" to AnimeUnityApi.baseUrl,
        )
        val httpFactory = OkHttpDataSource.Factory(HttpClient.media)
            .setDefaultRequestProperties(headers)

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
                        val dur = exo.duration
                        if (!started && autoPlayState == AutoPlayState.IDLE) {
                            started = true
                            if (req.positionMs > 5_000 && (dur <= 0 || req.positionMs < dur - 3_000)) {
                                performSeekTo(req.positionMs, dur)
                            }
                        }
                        if (dur > 0 && autoPlayState == AutoPlayState.IDLE) {
                            maybeFetchSkipTimes(dur)
                        }
                    }
                    Player.STATE_ENDED -> onEpisodeEnded()
                }
                updateProgress()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseIcon(isPlaying)
                updateProgress()
                if (isPlaying) scheduleHideOverlay(AUTO_HIDE_MS) else handler.removeCallbacks(hideOverlay)
            }

            override fun onPlayerError(error: PlaybackException) {
                val pos = pendingSeekTargetMs
                    ?: dpadScrubTargetMs
                    ?: exo.currentPosition.takeIf { it > 0L }
                    ?: lastKnownPositionMs
                if (!retried) {
                    retried = true
                    Toast.makeText(this@PlayerActivity, "Indirizzo scaduto o stream non valido: lo rinnovo…", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val fresh = withContext(Dispatchers.IO) { refresher.refreshNow() }
                        pendingSeekTargetMs = pos.takeIf { it > 0L }
                        pendingSeekDeadlineMs = SystemClock.uptimeMillis() + PENDING_SEEK_HOLD_MS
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

        b.overlayNext.visibility = View.GONE

        onBackPressedDispatcher.addCallback(this) {
            when {
                autoPlayState != AutoPlayState.IDLE -> cancelAutoPlay()
                overlayVisible -> setOverlayVisible(false)
                b.btnFloatingSkip.visibility == View.VISIBLE && activeSkipInterval != null -> {
                    activeSkipInterval?.let { dismissedSkipKeys.add(skipKey(it)) }
                    hideFloatingSkip()
                }
                else -> finish()
            }
        }

        // Start with focus on root so Android doesn't pin focus on a bottom-bar button.
        b.playerRoot.requestFocus()
        exo.setMediaSource(createMediaSource(req.url))
        exo.prepare()
        exo.playWhenReady = true

        showOverlay(autoHideMs = AUTO_HIDE_MS)
    }

    private fun wireControls() {
        b.seekBar.isFocusable = true
        b.seekBar.isClickable = true
        b.seekBar.setOnKeyListener { _, keyCode, event ->
            handleSeekBarKey(keyCode, event)
        }
        b.seekBar.setOnFocusChangeListener { _, hasFocus ->
            b.seekRow.isSelected = hasFocus
            if (hasFocus && overlayVisible) {
                scheduleHideOverlay(CONTROL_HIDE_MS)
            } else if (!hasFocus) {
                commitDpadScrub()
            }
        }
        b.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isScrubbingTouch = true
                dpadScrubTargetMs = null
                handler.removeCallbacks(hideOverlay)
            }

            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || !isScrubbingTouch) return
                val dur = player?.duration ?: return
                if (dur <= 0L) return
                val maxTarget = maxScrubTarget(dur)
                val target = ((progress.toLong() * dur) / 1000L).coerceIn(0L, maxTarget)
                b.tvElapsed.text = Format.duration(target)
                pulse(Format.continueTime(target, dur))
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isScrubbingTouch = false
                val exo = player ?: return
                val dur = exo.duration
                if (dur > 0L && seekBar != null) {
                    val target = ((seekBar.progress.toLong() * dur) / 1000L).coerceIn(0L, maxScrubTarget(dur))
                    performSeekTo(target, dur)
                    pulse(Format.continueTime(target, dur))
                }
                if (overlayVisible) scheduleHideOverlay(CONTROL_HIDE_MS)
            }
        })

        val controls = listOf(
            b.btnSkipIntro,
            b.btnRewind,
            b.btnPlayPause,
            b.btnForward,
            b.btnNextEpisode,
            b.btnQuality,
        )
        for (v in controls) {
            v.tvFocus(1.06f, false)
            v.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && overlayVisible) scheduleHideOverlay(CONTROL_HIDE_MS)
            }
        }

        b.btnSkipIntro.setOnClickListener {
            skipIntro()
            scheduleHideOverlay(AUTO_HIDE_MS)
        }
        b.btnRewind.setOnClickListener {
            seekBy(-SEEK_STEP_MS)
            scheduleHideOverlay(CONTROL_HIDE_MS)
        }
        b.btnPlayPause.setOnClickListener {
            togglePlay()
        }
        b.btnForward.setOnClickListener {
            seekBy(SEEK_STEP_MS)
            scheduleHideOverlay(CONTROL_HIDE_MS)
        }
        b.btnNextEpisode.setOnClickListener {
            jumpToNextEpisode()
        }
        b.btnQuality.setOnClickListener {
            openQualityPicker()
        }
        b.btnFloatingSkip.tvFocus(1.06f, true)
        b.btnFloatingSkip.setOnClickListener {
            activateActiveSkip()
        }
    }

    private fun controlViews(): List<View> = listOf(
        b.btnSkipIntro,
        b.btnRewind,
        b.btnPlayPause,
        b.btnForward,
        b.btnNextEpisode,
        b.btnQuality,
    )

    private fun isControlFocused(): Boolean = controlViews().any { it.isFocused }

    override fun onStart() {
        super.onStart()
        if (!::req.isInitialized) return
        handler.post(progressTick)
        handler.postDelayed(saveTick, 5_000)
        if (overlayVisible) scheduleHideOverlay(AUTO_HIDE_MS)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(progressTick)
        handler.removeCallbacks(saveTick)
        handler.removeCallbacks(autoPlayTick)
        handler.removeCallbacks(hideOverlay)
        if (!::req.isInitialized) return
        if (autoPlayState != AutoPlayState.IDLE) {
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
        skipJob?.cancel()
        handler.removeCallbacksAndMessages(null)
        if (::b.isInitialized) b.playerView.player = null
        player?.release()
        player = null
    }

    // ------------------------------------------------------------------ // HEADER / SOURCES

    private fun bindHeader() {
        b.tvTitle.text =
            if (req.episodeNumber.isNotBlank()) "${req.animeTitle} — Ep ${req.episodeNumber}" else req.animeTitle
        val lang = Format.langLabel(req.language)
        b.tvSub.text = buildString {
            if (lang.isNotEmpty()) append("$lang · ")
            append("Streaming")
        }
        b.tvQualityBadge.text = "${req.quality}p"
        b.tvQualityBtn.text = "${req.quality}p"
    }

    private fun updatePlayPauseIcon(isPlaying: Boolean) {
        b.btnPlayPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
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

    // ------------------------------------------------------------------ // QUALITY PICKER

    private fun openQualityPicker() {
        if (qualityDialogOpen) return
        val exo = player ?: return
        qualityDialogOpen = true
        handler.removeCallbacks(hideOverlay)
        pulse("Carico qualità…")
        lifecycleScope.launch {
            val renditions = try {
                AnimeUnityApi.renditions(req.episodeId, req.videoId)
            } catch (e: CancellationException) {
                qualityDialogOpen = false
                throw e
            } catch (e: Exception) {
                qualityDialogOpen = false
                Toast.makeText(
                    this@PlayerActivity,
                    "Qualità non disponibili: ${e.message ?: "errore di rete"}",
                    Toast.LENGTH_LONG,
                ).show()
                scheduleHideOverlay(AUTO_HIDE_MS)
                return@launch
            }
            if (renditions.isEmpty()) {
                qualityDialogOpen = false
                Toast.makeText(this@PlayerActivity, "Nessuna qualità alternativa disponibile", Toast.LENGTH_SHORT).show()
                scheduleHideOverlay(AUTO_HIDE_MS)
                return@launch
            }
            val ordered = QualityPolicy.orderForDialog(renditions, req.quality.toString())
            val labels = ordered.map { r ->
                val mb = Format.sizeMb(r.sizeKb)
                val currentMark = if (r.quality == req.quality) "  (attiva)" else ""
                val base = if (mb.isEmpty()) "${r.quality}p" else "${r.quality}p  ·  $mb"
                base + currentMark
            }.toTypedArray()

            AlertDialog.Builder(this@PlayerActivity)
                .setTitle("Qualità video")
                .setItems(labels) { _, which ->
                    val chosen = ordered[which].quality
                    if (chosen != req.quality) {
                        switchQuality(chosen, exo.currentPosition.coerceAtLeast(0L))
                    }
                }
                .setOnDismissListener {
                    qualityDialogOpen = false
                    scheduleHideOverlay(AUTO_HIDE_MS)
                }
                .setNegativeButton("Annulla", null)
                .show()
        }
    }

    private fun switchQuality(quality: Int, resumePosMs: Long) {
        val exo = player ?: return
        pulse("Cambio a ${quality}p…")
        lifecycleScope.launch {
            val stream = try {
                AnimeUnityApi.resolve(req.videoId, quality)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(
                    this@PlayerActivity,
                    "Cambio qualità non riuscito: ${e.message ?: "errore"}",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            req = req.copy(
                url = stream.url,
                quality = stream.quality,
                expiresAtSec = stream.expiresAtSec,
                positionMs = resumePosMs,
            )
            refresher = StreamRefresher(req)
            started = false
            retried = false
            dpadScrubTargetMs = null
            pendingSeekTargetMs = resumePosMs.takeIf { it > 0L }
            pendingSeekDeadlineMs = SystemClock.uptimeMillis() + PENDING_SEEK_HOLD_MS
            bindHeader()
            exo.setMediaSource(createMediaSource(req.url))
            exo.prepare()
            exo.seekTo(resumePosMs)
            exo.playWhenReady = true
            pulse("${stream.quality}p")
            showOverlay(AUTO_HIDE_MS)
        }
    }

    private fun jumpToNextEpisode() {
        if (autoPlayState != AutoPlayState.IDLE) return
        autoPlayState = AutoPlayState.SEARCHING
        autoPlayImmediate = true
        pendingNext = null
        dpadScrubTargetMs = null
        pendingSeekTargetMs = null
        handler.removeCallbacks(hideOverlay)
        hideFloatingSkip()
        setOverlayVisible(false)
        b.tvNextTitle.text = "Episodio successivo"
        b.tvNextSub.text = "Caricamento…"
        b.tvNextHint.text = "Indietro: annulla"
        b.overlayNext.visibility = View.VISIBLE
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
                hideNextOverlay()
                autoPlayState = AutoPlayState.IDLE
                Toast.makeText(this@PlayerActivity, "Nessun episodio successivo", Toast.LENGTH_SHORT).show()
                showOverlay(AUTO_HIDE_MS)
                return@launch
            }
            pendingNext = next
            launchPendingNext()
        }
    }

    // ------------------------------------------------------------------ // INPUT

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!::req.isInitialized) return super.onKeyDown(keyCode, event)
        if (qualityDialogOpen) return super.onKeyDown(keyCode, event)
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
                else -> super.onKeyDown(keyCode, event)
            }
        }

        // When the seekbar is focused, Left/Right scrubs smoothly, Down returns to buttons,
        // and Up hides the player overlay.
        if (overlayVisible && b.seekBar.isFocused) {
            if (handleSeekBarKey(keyCode, event)) return true
        }

        // If a VLC bottom-bar control has focus, keep overlay alive and let D-pad navigate it.
        // Pressing UP moves focus onto the seekbar instead of closing the overlay immediately.
        if (overlayVisible && isControlFocused()) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                -> {
                    scheduleHideOverlay(CONTROL_HIDE_MS)
                    return super.onKeyDown(keyCode, event)
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.repeatCount == 0) {
                        scheduleHideOverlay(CONTROL_HIDE_MS)
                        b.seekBar.requestFocus()
                    }
                    return true
                }
            }
            scheduleHideOverlay(CONTROL_HIDE_MS)
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> {
                if (event.repeatCount == 0) {
                    if (!overlayVisible && b.btnFloatingSkip.visibility == View.VISIBLE && activeSkipInterval != null) {
                        activateActiveSkip()
                    } else {
                        togglePlay()
                    }
                }
                return true
            }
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
                if (event.repeatCount == 0) rightKeyDownAt = SystemClock.uptimeMillis()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (event.repeatCount == 0) skipIntro()
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                showOverlay(autoHideMs = CONTROL_HIDE_MS)
                b.btnPlayPause.requestFocus()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (event.repeatCount == 0) {
                    showOverlay(autoHideMs = CONTROL_HIDE_MS)
                    b.seekBar.requestFocus()
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                player?.play()
                showOverlay(autoHideMs = AUTO_HIDE_MS)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                player?.pause()
                showOverlay(autoHideMs = AUTO_HIDE_MS)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!::req.isInitialized) return super.onKeyUp(keyCode, event)
        if (overlayVisible && b.seekBar.isFocused && handleSeekBarKey(keyCode, event)) {
            return true
        }
        if (!qualityDialogOpen &&
            autoPlayState == AutoPlayState.IDLE &&
            !(overlayVisible && (isControlFocused() || b.seekBar.isFocused)) &&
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
            showOverlay(autoHideMs = null)
        } else {
            exo.play()
            pulse("▶  Riproduci")
            showOverlay(autoHideMs = AUTO_HIDE_MS)
        }
    }

    private fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val dur = exo.duration
        val base = dpadScrubTargetMs ?: pendingSeekTargetMs ?: exo.currentPosition.coerceAtLeast(0L)
        var target = (base + deltaMs).coerceAtLeast(0L)
        if (dur > 0L) target = target.coerceAtMost(maxScrubTarget(dur))
        performSeekTo(target, dur)
        pulse(if (deltaMs > 0) "»  +${deltaMs / 1000}s" else "«  ${deltaMs / 1000}s")
        showOverlay(autoHideMs = AUTO_HIDE_MS)
    }

    private fun skipIntro() {
        val interval = activeSkipInterval
        if (interval != null) {
            activateActiveSkip()
            return
        }
        val exo = player ?: return
        val base = pendingSeekTargetMs ?: exo.currentPosition
        val target = PlaybackPolicy.skipIntroTarget(base, exo.duration)
        performSeekTo(target, exo.duration)
        pulse("⏭  +${PlaybackPolicy.SKIP_INTRO_MS / 1000}s")
        clearControlFocus()
        showOverlay(autoHideMs = AUTO_HIDE_MS)
    }

    private fun activateActiveSkip() {
        val exo = player ?: return
        val interval = activeSkipInterval ?: return
        val dur = exo.duration
        val target = if (dur > 0) interval.endMs.coerceAtMost(maxScrubTarget(dur)) else interval.endMs
        dismissedSkipKeys.add(skipKey(interval))
        autoSkippedKeys.add(skipKey(interval))
        performSeekTo(target, dur)
        hideFloatingSkip()
        pulse(interval.type.skippedPulse)
        clearControlFocus()
        if (overlayVisible) scheduleHideOverlay(AUTO_HIDE_MS)
    }

    private fun skipKey(interval: SkipInterval): String =
        "${req.episodeId}:${interval.type.apiValue}:${interval.startMs}"

    private fun maybeFetchSkipTimes(durationMs: Long) {
        val episodeId = req.episodeId
        if (skipFetchedForEpisodeId == episodeId) return
        if (WatchStore.skipMode() == SkipMode.OFF) {
            skipFetchedForEpisodeId = episodeId
            return
        }
        val malId = req.malId
        val epNum = AniSkipParser.parseEpisodeNumber(req.episodeNumber) ?: return
        if (malId <= 0L) return
        skipFetchedForEpisodeId = episodeId
        skipJob?.cancel()
        val currentEpId = episodeId
        val lengthSec = if (durationMs > 0L) durationMs / 1000.0 else 0.0
        skipJob = lifecycleScope.launch {
            val found = AniSkipApi.fetchSkipTimes(malId, epNum, lengthSec)
            if (req.episodeId == currentEpId) {
                skipIntervals = found
                updateSkipUi(player?.currentPosition ?: 0L)
            }
        }
    }

    private fun resetSkipState() {
        skipJob?.cancel()
        skipJob = null
        skipFetchedForEpisodeId = -1L
        skipIntervals = emptyList()
        activeSkipInterval = null
        autoSkippedKeys.clear()
        dismissedSkipKeys.clear()
        hideFloatingSkip()
        b.btnSkipIntro.text = "Salta sigla +85s"
    }

    private fun hideFloatingSkip() {
        b.btnFloatingSkip.visibility = View.GONE
    }

    private fun positionFloatingSkip(overlayShown: Boolean) {
        val density = resources.displayMetrics.density
        val targetY = if (overlayShown) -98f * density else 0f
        b.btnFloatingSkip.animate().cancel()
        b.btnFloatingSkip.animate().translationY(targetY).setDuration(110).start()
    }

    private fun updateSkipUi(positionMs: Long) {
        val mode = WatchStore.skipMode()
        if (mode == SkipMode.OFF || autoPlayState != AutoPlayState.IDLE || skipIntervals.isEmpty()) {
            activeSkipInterval = null
            hideFloatingSkip()
            b.btnSkipIntro.text = "Salta sigla +85s"
            return
        }
        val active = AniSkipParser.findActiveInterval(
            intervals = skipIntervals,
            positionMs = positionMs,
            includeEd = WatchStore.skipIncludeEd(),
            includeRecap = WatchStore.skipIncludeRecap(),
        )
        activeSkipInterval = active
        if (active == null) {
            hideFloatingSkip()
            b.btnSkipIntro.text = "Salta sigla +85s"
            return
        }
        b.btnSkipIntro.text = "${active.type.buttonLabel} ⏭"
        val key = skipKey(active)
        if (mode == SkipMode.AUTO) {
            hideFloatingSkip()
            if (autoSkippedKeys.add(key)) {
                val exo = player ?: return
                val dur = exo.duration
                val target = if (dur > 0) active.endMs.coerceAtMost(dur) else active.endMs
                exo.seekTo(target)
                pulse(active.type.skippedPulse)
            }
            return
        }
        // BUTTON mode
        if (dismissedSkipKeys.contains(key)) {
            hideFloatingSkip()
            return
        }
        b.btnFloatingSkip.text = "OK  ·  ${active.type.buttonLabel}  ⏭"
        if (b.btnFloatingSkip.visibility != View.VISIBLE) {
            positionFloatingSkip(overlayVisible)
            b.btnFloatingSkip.alpha = 0f
            b.btnFloatingSkip.visibility = View.VISIBLE
            b.btnFloatingSkip.animate().alpha(1f).setDuration(150).start()
        }
    }

    /**
     * Intercepts remote/keyboard keys directly on the SeekBar BEFORE AbsSeekBar.onKeyDown()
     * can consume Left/Right with its internal 5% visual-only increment (which never called
     * exo.seekTo() and made the bar snap back to 0:00 on the next progress tick).
     */
    private fun handleSeekBarKey(keyCode: Int, event: KeyEvent): Boolean {
        if (!overlayVisible) return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    scrubWithDpad(-1, event.repeatCount)
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    scrubWithDpad(1, event.repeatCount)
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                -> {
                    if (event.repeatCount == 0) {
                        if (dpadScrubTargetMs != null) commitDpadScrub()
                        else togglePlay()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    commitDpadScrub()
                    scheduleHideOverlay(CONTROL_HIDE_MS)
                    b.btnPlayPause.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.repeatCount == 0) {
                        commitDpadScrub()
                        setOverlayVisible(false)
                    }
                    true
                }
                else -> false
            }
            KeyEvent.ACTION_UP -> when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                -> {
                    commitDpadScrub()
                    scheduleHideOverlay(CONTROL_HIDE_MS)
                    true
                }
                else -> false
            }
            else -> false
        }
    }

    private fun maxScrubTarget(durMs: Long): Long =
        if (durMs > 3_000L) durMs - 2_000L else durMs.coerceAtLeast(0L)

    private fun performSeekTo(targetMs: Long, durMs: Long) {
        val exo = player ?: return
        val clamped = if (durMs > 0L) targetMs.coerceIn(0L, maxScrubTarget(durMs)) else targetMs.coerceAtLeast(0L)
        pendingSeekTargetMs = clamped
        pendingSeekDeadlineMs = SystemClock.uptimeMillis() + PENDING_SEEK_HOLD_MS
        lastKnownPositionMs = clamped
        b.tvElapsed.text = Format.duration(clamped)
        if (durMs > 0L) {
            b.seekBar.progress = ((clamped * 1000L) / durMs).toInt().coerceIn(0, 1000)
        }
        exo.seekTo(clamped)
    }

    private fun scrubWithDpad(direction: Int, repeatCount: Int) {
        val exo = player ?: return
        val dur = exo.duration
        if (dur <= 0L) return
        val step = when {
            repeatCount >= 16 -> 60_000L
            repeatCount >= 8 -> 30_000L
            repeatCount >= 3 -> 20_000L
            else -> SEEK_STEP_MS
        }
        val base = dpadScrubTargetMs ?: pendingSeekTargetMs ?: exo.currentPosition.coerceAtLeast(0L)
        val target = (base + direction * step).coerceIn(0L, maxScrubTarget(dur))
        dpadScrubTargetMs = target
        b.seekBar.progress = ((target * 1000L) / dur).toInt().coerceIn(0, 1000)
        b.tvElapsed.text = Format.duration(target)
        val arrow = if (direction > 0) "»" else "«"
        pulse("$arrow  ${Format.continueTime(target, dur)}")
        handler.removeCallbacks(hideOverlay)
    }

    private fun commitDpadScrub() {
        val target = dpadScrubTargetMs ?: return
        dpadScrubTargetMs = null
        val exo = player ?: return
        performSeekTo(target, exo.duration)
        if (overlayVisible) scheduleHideOverlay(CONTROL_HIDE_MS)
    }

    private fun clearControlFocus() {
        dpadScrubTargetMs = null
        isScrubbingTouch = false
        if (b.seekBar.isFocused) b.seekBar.clearFocus()
        b.seekRow.isSelected = false
        for (v in controlViews()) {
            if (v.isFocused) v.clearFocus()
        }
        b.playerRoot.requestFocus()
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
        dpadScrubTargetMs = null
        pendingSeekTargetMs = null
        handler.removeCallbacks(autoPlayTick)
        handler.removeCallbacks(hideOverlay)
        hideFloatingSkip()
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
        pendingSeekTargetMs = null
        pendingSeekDeadlineMs = 0L
        lastKnownPositionMs = 0L
        resetSkipState()
        bindHeader()
        clearControlFocus()
        exo.setMediaSource(createMediaSource(req.url))
        exo.prepare()
        exo.playWhenReady = true
        showOverlay(AUTO_HIDE_MS)
    }

    // ------------------------------------------------------------------ // OVERLAY

    private fun showOverlay(autoHideMs: Long? = AUTO_HIDE_MS) {
        setOverlayVisible(true)
        if (autoHideMs != null && player?.isPlaying != false) {
            scheduleHideOverlay(autoHideMs)
        } else {
            handler.removeCallbacks(hideOverlay)
        }
    }

    private fun scheduleHideOverlay(delayMs: Long) {
        handler.removeCallbacks(hideOverlay)
        if (qualityDialogOpen || autoPlayState != AutoPlayState.IDLE) return
        handler.postDelayed(hideOverlay, delayMs)
    }

    private fun setOverlayVisible(visible: Boolean) {
        overlayVisible = visible
        b.overlayTop.animate().cancel()
        b.overlayBottom.animate().cancel()
        positionFloatingSkip(visible)
        if (visible) {
            b.overlayTop.visibility = View.VISIBLE
            b.overlayBottom.visibility = View.VISIBLE
            b.overlayTop.animate().alpha(1f).setDuration(100).start()
            b.overlayBottom.animate().alpha(1f).setDuration(100).start()
        } else {
            commitDpadScrub()
            clearControlFocus()
            b.overlayTop.animate().alpha(0f).setDuration(120).withEndAction {
                if (!overlayVisible) b.overlayTop.visibility = View.GONE
            }.start()
            b.overlayBottom.animate().alpha(0f).setDuration(120).withEndAction {
                if (!overlayVisible) b.overlayBottom.visibility = View.GONE
            }.start()
        }
    }

    private fun pulse(text: String) {
        b.tvPulse.text = text
        b.tvPulse.visibility = View.VISIBLE
        b.tvPulse.alpha = 1f
        handler.removeCallbacks(hidePulse)
        handler.postDelayed(hidePulse, 850)
    }

    private fun updateProgress() {
        val exo = player ?: return
        val rawPos = exo.currentPosition.coerceAtLeast(0L)
        if (rawPos > 0L) lastKnownPositionMs = rawPos
        val dur = exo.duration
        val pending = pendingSeekTargetMs
        val effectivePos = if (pending != null) {
            val settled = kotlin.math.abs(rawPos - pending) <= 2_500L
            val expired = SystemClock.uptimeMillis() >= pendingSeekDeadlineMs &&
                exo.playbackState == Player.STATE_READY
            if (settled || expired) {
                pendingSeekTargetMs = null
                rawPos
            } else {
                pending
            }
        } else {
            rawPos
        }
        b.tvDuration.text = if (dur > 0) Format.duration(dur) else "00:00"
        if (!isScrubbingTouch && dpadScrubTargetMs == null) {
            b.tvElapsed.text = Format.duration(effectivePos)
            if (dur > 0) {
                b.seekBar.progress = ((effectivePos * 1000L) / dur).toInt().coerceIn(0, 1000)
            }
        }
        if (dur > 0) {
            b.seekBar.secondaryProgress = ((exo.bufferedPosition.coerceAtLeast(0) * 1000L) / dur).toInt().coerceIn(0, 1000)
        }
        updateSkipUi(effectivePos)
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
                malId = req.malId,
            )
        )
    }

    private companion object {
        const val SEEK_STEP_MS = 10_000L
        const val PENDING_SEEK_HOLD_MS = 3_500L
        const val AUTO_PLAY_SECONDS = 5
        const val AUTO_HIDE_MS = 1_800L
        const val CONTROL_HIDE_MS = 2_800L
    }
}
