package com.animestream.tv.ui

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.media.audiofx.LoudnessEnhancer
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
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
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
import com.animestream.tv.data.AniListApi
import com.animestream.tv.data.AniSkipApi
import com.animestream.tv.data.AniSkipParser
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.EpisodeRepository
import com.animestream.tv.data.HttpClient
import com.animestream.tv.data.ListStatus
import com.animestream.tv.data.QualityPolicy
import com.animestream.tv.data.SkipInterval
import com.animestream.tv.data.SkipIntervalType
import com.animestream.tv.data.SkipMode
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ActivityPlayerBinding
import com.animestream.tv.util.Format
import com.animestream.tv.util.PlaybackPolicy
import com.animestream.tv.util.PlayerBufferPolicy
import com.animestream.tv.util.PlayerKeyPolicy
import com.animestream.tv.util.StreamFormat
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * VLC-inspired pure streaming player for Fire TV, ported from the 1.9.0 desktop client.
 *
 * - Controls auto-hide reliably while playing, stay visible while paused or scrubbing.
 * - Bottom bar includes VLC orange seekbar, -10s / Play-Pause / +10s, Next Episode, Skip Intro
 *   (+85s), volume mute / down / up (up to 150% when "Boost volume" is enabled in Settings),
 *   and a gear button to switch stream quality in-place without leaving the video.
 * - Ending shortcuts from AniSkip mark the episode watched at the start of the ending and show
 *   the orange next-episode prompt there (hidden again when rewinding before the ending); movies
 *   are marked watched in their final 15 seconds. Auto-play starts a 5 second countdown at the
 *   start or at the end of the ending depending on the user's preference.
 * - Remote shortcuts: OK = play/pause (or start the next episode when its prompt is visible),
 *   ◀ ▶ = ±10s (hold ▶ = +85s), ▼/▲ = reveal/navigate controls, Back = hide controls or exit.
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
    private var lastSavedAt = 0L
    private var progressSaveScheduled = false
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
    private var autoPlayImmediate = false
    private var pendingNext: PlayerRequest? = null
    private var nextJob: Job? = null
    private var nextRequestPending = false
    private var resumeOnStart = false
    private var endingPromptShown = false
    private var overlayEndingPrompt = false
    private var autoNextCountdownTriggered = false
    private var countdownDeadlineMs = 0L

    /** Background resolution of the next episode, started near the end of the current one. */
    private var prefetchJob: Job? = null
    private var prefetchedForEpisodeId = -1L
    private var prefetchedNext: PlayerRequest? = null

    private var skipJob: Job? = null
    private var skipFetchedForEpisodeId: Long = -1L
    private var skipIntervals: List<SkipInterval> = emptyList()
    private var activeSkipInterval: SkipInterval? = null
    private val autoSkippedKeys = HashSet<String>()
    private val dismissedSkipKeys = HashSet<String>()
    private var siblingCleanupJob: Job? = null

    // Stream/seek recovery (mirrors desktop same-quality retry -> lower-quality fallback).
    private var sameQualityRetryAttempted = false
    private var streamErrorShown = false
    private var recoveryInProgress = false
    private var fallbackQualities: ArrayDeque<Int>? = null
    private var streamRecoveryResetAtPos = 0L
    private var seekRecoveryTargetMs: Long? = null
    private var seekRecoveryAttempts = 0

    // Volume: 0..1 directly on ExoPlayer, >1 through a LoudnessEnhancer up to 150%.
    private var volumeLevel = 1.0f
    private var lastAudibleVolume = 1.0f
    private var muted = false
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var loudnessSessionId = Int.MIN_VALUE
    private var audioGainError: String? = null

    private val progressTick = object : Runnable {
        override fun run() {
            updateProgress()
            onTimeProgress()
            handler.postDelayed(this, 500)
        }
    }

    private val saveProgressRunnable = Runnable {
        progressSaveScheduled = false
        saveProgress(force = false)
    }

    private val hideOverlay = Runnable {
        if (qualityDialogOpen || autoPlayState != AutoPlayState.IDLE) return@Runnable
        if (isScrubbingTouch || dpadScrubTargetMs != null) return@Runnable
        if (player?.isPlaying == false) return@Runnable
        setOverlayVisible(false)
    }

    private val hidePulse = Runnable { b.tvPulse.visibility = View.GONE }

    private val nextCountdownTick = Runnable { updateNextCountdown() }

    private val streamRecoveryResetTick = Runnable {
        val exo = player ?: return@Runnable
        if (exo.playbackState == Player.STATE_READY && exo.isPlaying &&
            exo.currentPosition - streamRecoveryResetAtPos >= STREAM_STABLE_STEP_MS
        ) {
            sameQualityRetryAttempted = false
            streamErrorShown = false
        }
    }

    private val seekRecoveryTick = Runnable {
        seekRecoveryTick()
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
        // The media client is resolved lazily on ExoPlayer's loader thread, so opening the
        // player never builds the TLS stack on the main thread.
        val lazyMediaCalls = object : okhttp3.Call.Factory {
            override fun newCall(request: okhttp3.Request): okhttp3.Call = HttpClient.media.newCall(request)
        }
        val httpFactory = OkHttpDataSource.Factory(lazyMediaCalls)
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

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .build()
        player = exo
        b.playerView.player = exo

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        val dur = exo.duration
                        if (!started) {
                            started = true
                            if (pendingSeekTargetMs == null &&
                                req.positionMs > 5_000L &&
                                (dur <= 0L || req.positionMs < dur - 3_000L)
                            ) {
                                performSeekTo(req.positionMs, dur)
                            }
                        }
                        if (dur > 0L) {
                            maybeFetchSkipTimes(dur)
                            maybePrefetchNext(dur)
                        }
                        if (pendingSeekTargetMs != null &&
                            abs(exo.currentPosition - pendingSeekTargetMs!!) <= SEEK_SETTLE_TOLERANCE_MS
                        ) {
                            pendingSeekTargetMs = null
                            cancelSeekRecovery()
                        }
                        promptForNextAtEnding(exo.currentPosition.coerceAtLeast(0L))
                    }
                    Player.STATE_ENDED -> onEpisodeEnded()
                }
                updateProgress()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseIcon(isPlaying)
                updateProgress()
                if (isPlaying) {
                    scheduleHideOverlay(AUTO_HIDE_MS)
                    scheduleStreamRecoveryReset()
                    cancelSeekRecovery()
                } else {
                    handler.removeCallbacks(hideOverlay)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                applyVolumeLevel()
                updateVolumeControl()
            }

            override fun onPlayerError(error: PlaybackException) {
                handlePlayerError(error)
            }
        })

        b.overlayNext.visibility = View.GONE
        b.btnNextStart.isEnabled = false
        b.btnNextStart.alpha = DISABLED_ALPHA
        b.btnNextStart.setOnClickListener { requestNextImmediately() }

        onBackPressedDispatcher.addCallback(this) {
            when {
                autoPlayState != AutoPlayState.IDLE || nextRequestPending -> cancelAutoPlay()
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
        volumeLevel = volumeLevel.coerceAtMost(maxVolume())
        lastAudibleVolume = lastAudibleVolume.coerceIn(0f, maxVolume())
        applyVolumeLevel()
        updateVolumeControl()
        exo.setMediaSource(createMediaSource(req.url))
        exo.prepare()
        exo.playWhenReady = true

        clearSiblingSeasonProgress(req)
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

        for (v in controlViews()) {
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
        b.btnMute.setOnClickListener {
            toggleMute()
            if (overlayVisible) scheduleHideOverlay(CONTROL_HIDE_MS)
        }
        b.btnVolumeDown.setOnClickListener {
            changeVolume(-VOLUME_STEP)
            if (overlayVisible) scheduleHideOverlay(CONTROL_HIDE_MS)
        }
        b.btnVolumeUp.setOnClickListener {
            changeVolume(VOLUME_STEP)
            if (overlayVisible) scheduleHideOverlay(CONTROL_HIDE_MS)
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
        b.btnMute,
        b.btnVolumeDown,
        b.btnVolumeUp,
        b.btnQuality,
    )

    private fun isControlFocused(): Boolean = controlViews().any { it.isFocused }

    override fun onStart() {
        super.onStart()
        if (!::req.isInitialized) return
        handler.removeCallbacks(progressTick)
        handler.post(progressTick)
        if (resumeOnStart && autoPlayState == AutoPlayState.IDLE) {
            resumeOnStart = false
            // Coming back from background: resume only if playback was running when we left.
            player?.play()
        }
        if (overlayVisible) scheduleHideOverlay(AUTO_HIDE_MS)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(progressTick)
        handler.removeCallbacks(saveProgressRunnable)
        progressSaveScheduled = false
        handler.removeCallbacks(nextCountdownTick)
        handler.removeCallbacks(hideOverlay)
        handler.removeCallbacks(streamRecoveryResetTick)
        handler.removeCallbacks(seekRecoveryTick)
        if (!::req.isInitialized) return
        if (autoPlayState != AutoPlayState.IDLE || nextRequestPending) {
            nextJob?.cancel()
            nextJob = null
            nextRequestPending = false
            autoPlayState = AutoPlayState.IDLE
            pendingNext = null
            clearNextCountdown()
            autoNextCountdownTriggered = false
            autoPlayImmediate = false
            hideNextOverlay()
            saveProgress(force = true)
            finish()
            return
        }
        val wasPlaying = player?.playWhenReady == true
        saveProgress(force = true)
        SyncManager.requestSync()
        resumeOnStart = wasPlaying && player?.playbackState != Player.STATE_ENDED
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        nextJob?.cancel()
        prefetchJob?.cancel()
        skipJob?.cancel()
        siblingCleanupJob?.cancel()
        releaseLoudnessEnhancer()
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

    // ------------------------------------------------------------------ // VOLUME

    private fun isVolumeBoostEnabled(): Boolean = WatchStore.volumeBoostEnabled()

    private fun maxVolume(): Float = if (isVolumeBoostEnabled()) MAX_VOLUME else 1f

    private fun errorText(e: Throwable?): String? =
        e?.let { it.localizedMessage?.takeIf { msg -> msg.isNotBlank() } ?: it.message?.takeIf { msg -> msg.isNotBlank() } }

    private fun ensureLoudnessEnhancer(): Boolean {
        if (!isVolumeBoostEnabled()) {
            audioGainError = "boost volume disattivato"
            return false
        }
        if (loudnessEnhancer != null && loudnessSessionId != Int.MIN_VALUE) return true
        val sessionId = player?.audioSessionId ?: 0
        if (sessionId == 0 || sessionId == C.AUDIO_SESSION_ID_UNSET) {
            audioGainError = "sessione audio non pronta"
            return false
        }
        releaseLoudnessEnhancer()
        return try {
            val enhancer = LoudnessEnhancer(sessionId)
            loudnessEnhancer = enhancer
            loudnessSessionId = sessionId
            audioGainError = null
            true
        } catch (t: Throwable) {
            audioGainError = errorText(t) ?: "errore audio"
            false
        }
    }

    private fun releaseLoudnessEnhancer() {
        try {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
        } catch (_: Throwable) {
        }
        loudnessEnhancer = null
        loudnessSessionId = Int.MIN_VALUE
    }

    private fun applyVolumeLevel() {
        val exo = player ?: return
        val max = maxVolume()
        if (volumeLevel > max) volumeLevel = max
        if (lastAudibleVolume > max) lastAudibleVolume = max
        val effective = if (muted) 0f else min(volumeLevel, max)
        if (effective > 1.0f) {
            if (ensureLoudnessEnhancer()) {
                exo.volume = 1f
                val gainMb = (2000.0 * log10(effective.toDouble())).toInt()
                try {
                    loudnessEnhancer?.setTargetGain(gainMb)
                    loudnessEnhancer?.enabled = true
                } catch (t: Throwable) {
                    audioGainError = errorText(t) ?: "errore audio"
                    try {
                        loudnessEnhancer?.enabled = false
                    } catch (_: Throwable) {
                    }
                    exo.volume = 1f
                }
            } else {
                exo.volume = 1f
            }
        } else {
            try {
                loudnessEnhancer?.enabled = false
            } catch (_: Throwable) {
            }
            exo.volume = effective.coerceIn(0f, 1f)
        }
    }

    private fun changeVolume(delta: Float) {
        val requested = (volumeLevel + delta).coerceIn(0f, maxVolume())
        if (requested > 1.0f && !ensureLoudnessEnhancer()) {
            Toast.makeText(
                this,
                "Volume oltre il 100% non disponibile: ${audioGainError ?: "errore audio"}",
                Toast.LENGTH_SHORT,
            ).show()
            updateVolumeControl()
            return
        }
        volumeLevel = min(maxVolume(), requested)
        muted = volumeLevel <= 0f
        if (volumeLevel > 0f) lastAudibleVolume = volumeLevel
        applyVolumeLevel()
        updateVolumeControl()
        pulse("Volume ${Math.round(volumeLevel * 100)}%")
    }

    private fun toggleMute() {
        if (muted || volumeLevel <= 0f) {
            if (volumeLevel <= 0f) {
                volumeLevel = min(if (lastAudibleVolume > 0f) lastAudibleVolume else 1f, maxVolume())
            }
            muted = false
        } else {
            lastAudibleVolume = volumeLevel
            muted = true
        }
        applyVolumeLevel()
        updateVolumeControl()
        pulse(if (muted) "Volume 0%" else "Volume ${Math.round(volumeLevel * 100)}%")
    }

    private fun updateVolumeControl() {
        val silent = muted || volumeLevel <= 0f
        b.btnMute.setImageResource(if (silent) R.drawable.ic_volume_off else R.drawable.ic_volume_on)
        b.btnMute.contentDescription = if (silent) "Attiva audio" else "Disattiva audio"
        b.btnMute.isSelected = !silent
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
            dpadScrubTargetMs = null
            resetSeekRecovery()
            pendingSeekTargetMs = resumePosMs.takeIf { it > 0L }
            pendingSeekDeadlineMs = SystemClock.uptimeMillis() + PENDING_SEEK_HOLD_MS
            // The prefetched next episode may have been resolved at the old quality.
            prefetchJob?.cancel()
            prefetchJob = null
            prefetchedForEpisodeId = -1L
            prefetchedNext = null
            resetStreamRecovery()
            bindHeader()
            exo.setMediaSource(createMediaSource(req.url))
            exo.prepare()
            exo.seekTo(resumePosMs)
            if (resumePosMs > 0L) scheduleSeekRecovery(resumePosMs)
            exo.playWhenReady = true
            pulse("${stream.quality}p")
            showOverlay(AUTO_HIDE_MS)
        }
    }

    // ------------------------------------------------------------------ // NEXT EPISODE / ENDING PROMPT

    private fun autoNextTimingLabel(): String =
        if (WatchStore.autoNextTiming() == WatchStore.AUTO_NEXT_ENDING_START) "all’inizio dell’ending"
        else "alla fine dell’ending"

    private fun clearNextCountdown() {
        handler.removeCallbacks(nextCountdownTick)
        countdownDeadlineMs = 0L
    }

    private fun resetAutoNextCountdown() {
        clearNextCountdown()
        autoNextCountdownTriggered = false
        autoPlayImmediate = false
        if (autoPlayState == AutoPlayState.COUNTDOWN) {
            autoPlayState = if (nextRequestPending) AutoPlayState.SEARCHING else AutoPlayState.IDLE
        }
    }

    private fun startAutoNextCountdown() {
        if (autoNextCountdownTriggered) return
        autoNextCountdownTriggered = true
        clearNextCountdown()
        autoPlayState = AutoPlayState.COUNTDOWN
        countdownDeadlineMs = SystemClock.uptimeMillis() + AUTO_PLAY_SECONDS * 1000L
        updateNextCountdown()
    }

    private fun updateNextCountdown() {
        if (!::req.isInitialized || countdownDeadlineMs <= 0L) return
        val now = SystemClock.uptimeMillis()
        val remaining = ceil(max(0L, countdownDeadlineMs - now) / 1000.0).toInt()
        b.tvNextTitle.text = "Prossimo episodio"
        b.tvNextSub.text = when {
            remaining > 0 -> "Avvio automatico tra $remaining ${if (remaining == 1) "secondo" else "secondi"}"
            else -> "Avvio in corso…"
        }
        b.tvNextHint.text =
            if (pendingNext != null) "Premi OK per avviare subito"
            else "Il prossimo episodio è in preparazione"
        if (remaining <= 0) {
            clearNextCountdown()
            when {
                pendingNext != null -> launchPendingNext()
                nextRequestPending -> {
                    autoPlayImmediate = true
                    b.tvNextSub.text = "Avvio automatico appena pronto"
                }
                else -> {
                    autoPlayState = AutoPlayState.IDLE
                    openNextEpisode(manual = false, fromEnding = endingPromptShown)
                }
            }
            return
        }
        handler.removeCallbacks(nextCountdownTick)
        handler.postDelayed(nextCountdownTick, min(1000L, max(0L, countdownDeadlineMs - now)))
    }

    private fun promptForNextAtEnding(positionMs: Long) {
        if (!::req.isInitialized || isMoviePlayback()) return
        val ending = skipIntervals.firstOrNull { it.type == SkipIntervalType.ED } ?: return
        val timingStart = WatchStore.autoNextTiming() == WatchStore.AUTO_NEXT_ENDING_START
        val autoStartMs = if (timingStart) ending.startMs else ending.endMs
        if (WatchStore.autoPlayNext()) {
            if (positionMs < autoStartMs && autoNextCountdownTriggered) resetAutoNextCountdown()
            if (positionMs >= autoStartMs) startAutoNextCountdown()
        }
        if (positionMs < ending.startMs) {
            if (endingPromptShown) {
                endingPromptShown = false
                resetAutoNextCountdown()
                hideNextOverlay()
                if (!autoNextCountdownTriggered) autoPlayState = AutoPlayState.IDLE
            }
            return
        }
        if (!endingPromptShown) {
            endingPromptShown = true
            if (!completed) completeEpisode()
            openNextEpisode(manual = false, fromEnding = true)
        }
        if (pendingNext != null || nextRequestPending) {
            if (b.overlayNext.visibility != View.VISIBLE) {
                if (pendingNext != null && countdownDeadlineMs <= 0L) {
                    showNextReadyText(fromEnding = true)
                } else {
                    showNextLoadingText(manual = false, fromEnding = true)
                }
                showNextOverlay(ending = true)
            }
        }
    }

    private fun showNextLoadingText(manual: Boolean, fromEnding: Boolean) {
        b.tvNextTitle.text = if (manual) "Episodio successivo" else "Prossimo episodio"
        b.tvNextSub.text = "Caricamento…"
        b.tvNextHint.text =
            if (fromEnding && WatchStore.autoPlayNext()) "Premi OK per anticipare · Automatico ${autoNextTimingLabel()}"
            else "Premi OK per avviare · Se non scegli, continua a guardare"
        b.btnNextStart.isEnabled = false
        b.btnNextStart.alpha = DISABLED_ALPHA
    }

    private fun showNextReadyText(fromEnding: Boolean) {
        val next = pendingNext
        b.tvNextTitle.text =
            if (next != null && next.episodeNumber.isNotBlank()) "Prossimo episodio · Ep ${next.episodeNumber}"
            else "Prossimo episodio"
        b.tvNextSub.text = "Pronto da riprodurre"
        b.tvNextHint.text =
            if (fromEnding && WatchStore.autoPlayNext()) "Premi OK per anticipare · Partirà ${autoNextTimingLabel()}"
            else "Premi OK per iniziare · Nessun avvio automatico"
        b.btnNextStart.isEnabled = true
        b.btnNextStart.alpha = 1f
    }

    private fun showNextOverlay(ending: Boolean) {
        overlayEndingPrompt = ending
        b.overlayNext.setBackgroundResource(if (ending) R.drawable.bg_next_ending else R.drawable.bg_next_overlay)
        b.btnNextStart.setBackgroundResource(
            if (ending) R.drawable.bg_next_start_ending else R.drawable.bg_next_start
        )
        b.btnNextStart.setTextColor(
            if (ending) 0xFF211306.toInt() else 0xFFFFFFFF.toInt()
        )
        b.overlayNext.visibility = View.VISIBLE
    }

    private fun jumpToNextEpisode() {
        if (!::req.isInitialized) return
        if (nextRequestPending || pendingNext != null || autoPlayState != AutoPlayState.IDLE) {
            requestNextImmediately()
        } else {
            openNextEpisode(manual = true, fromEnding = false)
        }
    }

    private fun openNextEpisode(manual: Boolean, fromEnding: Boolean) {
        if (!::req.isInitialized) return
        if (nextRequestPending) {
            showNextLoadingText(manual, fromEnding)
            showNextOverlay(fromEnding)
            if (manual) requestNextImmediately()
            return
        }
        if (pendingNext != null) {
            if (countdownDeadlineMs <= 0L) showNextReadyText(fromEnding)
            showNextOverlay(fromEnding)
            if (manual) requestNextImmediately()
            return
        }
        val current = req
        nextRequestPending = true
        if (manual) autoPlayImmediate = true
        autoPlayState = AutoPlayState.SEARCHING
        dpadScrubTargetMs = null
        pendingSeekTargetMs = null
        resetSeekRecovery()
        hideFloatingSkip()
        setOverlayVisible(false)
        showNextLoadingText(manual, fromEnding)
        showNextOverlay(fromEnding)
        val prefetched = prefetchedNext?.takeIf { prefetchedForEpisodeId == current.episodeId }
        nextJob?.cancel()
        nextJob = lifecycleScope.launch {
            var failure: Exception? = null
            var next: PlayerRequest? = null
            try {
                next = if (prefetched != null) {
                    prefetched
                } else {
                    val inFlightPrefetch = prefetchJob?.takeIf {
                        it.isActive && prefetchedForEpisodeId == current.episodeId
                    }
                    if (inFlightPrefetch != null) {
                        inFlightPrefetch.join()
                        prefetchedNext?.takeIf { prefetchedForEpisodeId == current.episodeId }
                            ?: resolveNextRequest(current)
                    } else {
                        resolveNextRequest(current)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
            nextRequestPending = false
            if (req.episodeId != current.episodeId || req.animeId != current.animeId ||
                isFinishing || isDestroyed
            ) return@launch
            if (next == null) {
                clearNextCountdown()
                autoNextCountdownTriggered = false
                autoPlayImmediate = false
                if (autoPlayState == AutoPlayState.SEARCHING || autoPlayState == AutoPlayState.COUNTDOWN) {
                    autoPlayState = AutoPlayState.IDLE
                }
                pendingNext = null
                hideNextOverlay()
                val msg = if (failure != null) {
                    "Avvio non riuscito: ${errorText(failure) ?: "errore di rete"}"
                } else {
                    "Nessun episodio successivo"
                }
                Toast.makeText(this@PlayerActivity, msg, Toast.LENGTH_SHORT).show()
                return@launch
            }
            pendingNext = next
            if (countdownDeadlineMs > 0L) {
                autoPlayState = AutoPlayState.COUNTDOWN
                updateNextCountdown()
            } else {
                if (autoPlayState == AutoPlayState.SEARCHING) autoPlayState = AutoPlayState.IDLE
                if (endingPromptShown || manual || b.overlayNext.visibility == View.VISIBLE) {
                    showNextReadyText(fromEnding)
                    showNextOverlay(fromEnding)
                }
            }
            if (autoPlayImmediate) launchPendingNext()
        }
    }

    private fun requestNextImmediately() {
        if (!::req.isInitialized) return
        autoPlayImmediate = true
        clearNextCountdown()
        if (pendingNext != null) {
            launchPendingNext()
            return
        }
        if (nextRequestPending) {
            autoPlayState = AutoPlayState.SEARCHING
            b.tvNextTitle.text = "Prossimo episodio"
            b.tvNextSub.text = "Caricamento… Ti avvio appena pronto"
            b.tvNextHint.text = "Il prossimo episodio è in preparazione"
            b.btnNextStart.isEnabled = false
            b.btnNextStart.alpha = DISABLED_ALPHA
            return
        }
        if (endingPromptShown || b.overlayNext.visibility == View.VISIBLE) {
            openNextEpisode(manual = false, fromEnding = overlayEndingPrompt)
        } else {
            openNextEpisode(manual = true, fromEnding = false)
        }
    }

    private fun launchPendingNext() {
        val next = pendingNext ?: return
        clearNextCountdown()
        autoNextCountdownTriggered = false
        autoPlayImmediate = false
        autoPlayState = AutoPlayState.IDLE
        pendingNext = null
        nextRequestPending = false
        nextJob = null
        hideNextOverlay()
        if (!completed) completeEpisode()
        playRequest(next)
    }

    private fun cancelAutoPlay() {
        nextJob?.cancel()
        nextJob = null
        nextRequestPending = false
        pendingNext = null
        clearNextCountdown()
        autoNextCountdownTriggered = false
        autoPlayImmediate = false
        autoPlayState = AutoPlayState.IDLE
        hideNextOverlay()
        finish()
    }

    private fun hideNextOverlay() {
        b.overlayNext.visibility = View.GONE
        b.btnNextStart.isEnabled = false
        b.btnNextStart.alpha = DISABLED_ALPHA
    }

    private fun onEpisodeEnded() {
        if (!::req.isInitialized) return
        if (!completed) completeEpisode()
        dpadScrubTargetMs = null
        pendingSeekTargetMs = null
        handler.removeCallbacks(hideOverlay)
        hideFloatingSkip()
        if (WatchStore.autoPlayNext()) {
            if (!nextRequestPending && pendingNext == null) {
                endingPromptShown = true
                openNextEpisode(manual = false, fromEnding = false)
            }
            startAutoNextCountdown()
        } else if (!endingPromptShown || b.overlayNext.visibility != View.VISIBLE) {
            endingPromptShown = true
            openNextEpisode(manual = false, fromEnding = false)
        }
    }

    private suspend fun resolveNextRequest(current: PlayerRequest): PlayerRequest? {
        val next = EpisodeRepository.nextEpisode(current.animeId, current.episodeId, current.language)
            ?: return null
        val renditions = AnimeUnityApi.renditions(next.episode.id, next.track.id)
        if (renditions.isEmpty()) return null
        val pref = WatchStore.defaultQuality()
        val preferred = if (pref == "auto") current.quality else null
        val quality = QualityPolicy.pickPreferred(renditions, preferred?.toString() ?: pref)?.quality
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

    /** Resolves the next episode in background near the end of the current one. */
    private fun maybePrefetchNext(durationMs: Long) {
        val exo = player ?: return
        if (!::req.isInitialized || completed || autoPlayState != AutoPlayState.IDLE) return
        val current = req
        if (prefetchJob?.isActive == true) return
        val alreadyAttempted = prefetchedForEpisodeId == current.episodeId
        if (!PlaybackPolicy.shouldPrefetchNext(exo.currentPosition, durationMs, alreadyAttempted)) return
        prefetchedForEpisodeId = current.episodeId
        prefetchedNext = null
        prefetchJob = lifecycleScope.launch {
            val next = try {
                resolveNextRequest(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (req.episodeId == current.episodeId && next != null) {
                prefetchedNext = next
            }
        }
    }

    private fun maybePrefetchNext() {
        val exo = player ?: return
        maybePrefetchNext(exo.duration)
    }

    private fun playRequest(next: PlayerRequest) {
        val exo = player ?: return
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchedForEpisodeId = -1L
        prefetchedNext = null
        siblingCleanupJob?.cancel()
        siblingCleanupJob = null
        resumeOnStart = false
        req = next
        refresher = StreamRefresher(req)
        started = false
        completed = false
        lastSavedAt = 0L
        resetSeekRecovery()
        progressSaveScheduled = false
        rightKeyDownAt = 0L
        pendingSeekTargetMs = null
        pendingSeekDeadlineMs = 0L
        lastKnownPositionMs = 0L
        dpadScrubTargetMs = null
        endingPromptShown = false
        overlayEndingPrompt = false
        autoNextCountdownTriggered = false
        autoPlayImmediate = false
        nextRequestPending = false
        pendingNext = null
        nextJob = null
        clearNextCountdown()
        autoPlayState = AutoPlayState.IDLE
        hideNextOverlay()
        resetStreamRecovery()
        resetSkipState()
        bindHeader()
        clearControlFocus()
        handler.removeCallbacks(saveProgressRunnable)
        exo.setMediaSource(createMediaSource(req.url))
        exo.prepare()
        exo.seekTo(0L)
        exo.playWhenReady = true
        applyVolumeLevel()
        updateVolumeControl()
        showOverlay(AUTO_HIDE_MS)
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
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PLAY,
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

        // Dedicated remote keys: MEDIA_NEXT = next episode, MEDIA_SKIP_FORWARD = skip intro.
        when (PlayerKeyPolicy.actionFor(keyCode)) {
            PlayerKeyPolicy.Action.NEXT_EPISODE -> {
                if (event.repeatCount == 0) jumpToNextEpisode()
                return true
            }
            PlayerKeyPolicy.Action.SKIP_INTRO -> {
                if (event.repeatCount == 0) skipIntro()
                return true
            }
            else -> Unit
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> {
                if (event.repeatCount == 0) {
                    if (b.overlayNext.visibility == View.VISIBLE) {
                        requestNextImmediately()
                    } else if (b.btnFloatingSkip.visibility == View.VISIBLE && activeSkipInterval != null) {
                        activateActiveSkip()
                    } else {
                        togglePlay()
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            -> {
                if (event.repeatCount == 0) {
                    if (b.overlayNext.visibility == View.VISIBLE) requestNextImmediately() else togglePlay()
                }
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
            b.overlayNext.visibility != View.VISIBLE &&
            !(overlayVisible && (isControlFocused() || b.seekBar.isFocused)) &&
            (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        ) {
            val downAt = rightKeyDownAt
            rightKeyDownAt = 0L
            if (downAt > 0L) {
                val held = SystemClock.uptimeMillis() - downAt
                when (PlayerKeyPolicy.rightKeyRelease(held)) {
                    PlayerKeyPolicy.Action.SKIP_INTRO -> skipIntro()
                    else -> seekBy(SEEK_STEP_MS)
                }
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun togglePlay() {
        val exo = player ?: return
        if (exo.isPlaying) {
            exo.pause()
            pulse("Pausa")
            showOverlay(autoHideMs = null)
        } else {
            exo.play()
            pulse("Riproduci")
            showOverlay(autoHideMs = AUTO_HIDE_MS)
        }
    }

    private fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val dur = exo.duration
        val base = dpadScrubTargetMs ?: pendingSeekTargetMs ?: exo.currentPosition.coerceAtLeast(0L)
        var target = (base + deltaMs).coerceAtLeast(0L)
        if (dur > 0L) target = target.coerceAtMost(maxScrubTarget(dur))
        resetSeekRecovery()
        performSeekTo(target, dur)
        val seconds = abs(deltaMs) / 1000
        pulse(if (deltaMs >= 0) "+${seconds}s" else "-${seconds}s")
        showOverlay(autoHideMs = AUTO_HIDE_MS)
    }

    private fun skipIntro() {
        val exo = player ?: return
        val base = pendingSeekTargetMs ?: exo.currentPosition
        val target = PlaybackPolicy.skipIntroTarget(base, exo.duration)
        resetSeekRecovery()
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
        resetSeekRecovery()
        performSeekTo(target, dur)
        hideFloatingSkip()
        pulse(interval.type.skippedPulse)
        clearControlFocus()
        if (overlayVisible) scheduleHideOverlay(AUTO_HIDE_MS)
    }

    private fun skipKey(interval: SkipInterval): String =
        "${req.episodeId}:${interval.type.apiValue}:${interval.startMs}"

    private fun isMoviePlayback(): Boolean =
        req.record()?.type?.equals("movie", ignoreCase = true) == true

    private fun episodeNumberValue(raw: String): Double {
        val cleaned = raw.replace(Regex("[^0-9.]"), "")
        return cleaned.toDoubleOrNull() ?: 0.0
    }

    private fun maybeFetchSkipTimes(durationMs: Long) {
        val episodeId = req.episodeId
        if (skipFetchedForEpisodeId == episodeId) return
        skipFetchedForEpisodeId = episodeId
        if (isMoviePlayback()) return
        val malId = req.malId
        if (malId <= 0L) return
        val epNum = AniSkipParser.parseEpisodeNumber(req.episodeNumber) ?: return
        skipJob?.cancel()
        val currentEpId = episodeId
        val lengthSec = if (durationMs > 0L) durationMs / 1000.0 else 0.0
        skipJob = lifecycleScope.launch {
            val found = AniSkipApi.fetchSkipTimes(malId, epNum, lengthSec)
            if (req.episodeId == currentEpId) {
                skipIntervals = found
                val pos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                updateSkipUi(pos)
                promptForNextAtEnding(pos)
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
        if (mode == SkipMode.OFF || skipIntervals.isEmpty()) {
            activeSkipInterval = null
            hideFloatingSkip()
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
            return
        }
        val key = skipKey(active)
        if (mode == SkipMode.AUTO) {
            hideFloatingSkip()
            // At the ending start the desktop keeps the ending visible for the next prompt.
            if (endingPromptShown && active.type == SkipIntervalType.ED) return
            if (autoSkippedKeys.add(key)) {
                val exo = player ?: return
                val dur = exo.duration
                val target = if (dur > 0) active.endMs.coerceAtMost(maxScrubTarget(dur)) else active.endMs
                resetSeekRecovery()
                performSeekTo(target, dur)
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
        scheduleSeekRecovery(clamped)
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
        resetSeekRecovery()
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
        // While the controls fade out, keep focus on play/pause instead of the seekbar;
        // once the bar is gone the animation end action returns focus to the player root.
        if (!b.btnPlayPause.requestFocus()) b.playerRoot.requestFocus()
    }

    // ------------------------------------------------------------------ // COMPLETION

    private fun completeEpisode() {
        if (!::req.isInitialized || completed) return
        completed = true
        handler.removeCallbacks(saveProgressRunnable)
        progressSaveScheduled = false
        val completedReq = req
        try {
            WatchStore.markCompleted(completedReq.episodeId)
            val record = completedReq.record()
            val epNum = episodeNumberValue(completedReq.episodeNumber)
            val statuses = record?.statuses?.map { it.lowercase() } ?: emptyList()
            if (record != null && "completed" in statuses && "ongoing" !in statuses &&
                record.episodeCount > 0 && epNum >= record.episodeCount
            ) {
                WatchStore.setAnimeStatus(record, ListStatus.COMPLETED)
            }
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Impossibile aggiornare la cronologia: ${errorText(e) ?: "errore"}",
                Toast.LENGTH_SHORT,
            ).show()
        }
        SyncManager.requestSync()
    }

    /** Mirrors desktop player.js clearSiblingSeasonProgress: only the season being watched stays. */
    private fun clearSiblingSeasonProgress(playerRequest: PlayerRequest) {
        val record = playerRequest.record() ?: return
        val anilistId = record.anilistId ?: 0L
        val animeId = playerRequest.animeId
        if (anilistId <= 0L || animeId <= 0L) return
        val entries = WatchStore.continueEntries()
        if (entries.none { it.animeId != animeId }) return
        val requestEpisodeId = playerRequest.episodeId
        siblingCleanupJob?.cancel()
        siblingCleanupJob = lifecycleScope.launch {
            try {
                val seasons = AniListApi.animeSeasons(anilistId)
                if (req.episodeId != requestEpisodeId || seasons.isEmpty()) return@launch
                val anilistIds = seasons.map { it.id }.filter { it > 0L }.toSet()
                val malIds = seasons.mapNotNull { it.malId }.filter { it > 0L }.toSet()
                val relatedAnimeIds = HashSet<Long>()
                for (saved in WatchStore.savedAnimeEntries()) {
                    val savedRecord = saved.toRecord() ?: continue
                    val savedAnilist = savedRecord.anilistId ?: 0L
                    val savedMal = savedRecord.malId ?: 0L
                    if (savedAnilist in anilistIds || savedMal in malIds) {
                        if (saved.animeId > 0L && saved.animeId != animeId) relatedAnimeIds.add(saved.animeId)
                    }
                }
                val currentEntries = WatchStore.continueEntries()
                for (entry in currentEntries) {
                    if (entry.animeId != animeId && entry.malId in malIds) relatedAnimeIds.add(entry.animeId)
                }
                val toRemove = currentEntries
                    .filter { it.animeId != animeId && it.animeId in relatedAnimeIds }
                    .map { it.animeId }
                    .toSet()
                var removed = 0
                for (siblingAnimeId in toRemove) {
                    removed += WatchStore.removeContinueByAnime(siblingAnimeId)
                }
                if (removed > 0) SyncManager.requestSync()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (::req.isInitialized && req.episodeId == requestEpisodeId) {
                    Toast.makeText(
                        this@PlayerActivity,
                        "Impossibile aggiornare le altre stagioni: ${errorText(e) ?: "errore di rete"}",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    // ------------------------------------------------------------------ // SEEK WATCHDOG

    private fun cancelSeekRecovery() {
        handler.removeCallbacks(seekRecoveryTick)
        seekRecoveryTargetMs = null
    }

    private fun resetSeekRecovery() {
        cancelSeekRecovery()
        seekRecoveryAttempts = 0
    }

    private fun scheduleSeekRecovery(targetMs: Long?) {
        if (!::req.isInitialized || isScrubbingTouch) return
        val exo = player ?: return
        seekRecoveryTargetMs = targetMs ?: exo.currentPosition.coerceAtLeast(0L)
        handler.removeCallbacks(seekRecoveryTick)
        handler.postDelayed(seekRecoveryTick, SEEK_RECOVERY_MS)
    }

    private fun seekRecoveryTick() {
        val exo = player ?: return
        if (!::req.isInitialized || recoveryInProgress) return
        val stalled = pendingSeekTargetMs != null ||
            dpadScrubTargetMs != null ||
            (exo.playWhenReady && exo.playbackState != Player.STATE_READY)
        if (!stalled) {
            seekRecoveryTargetMs = null
            return
        }
        if (seekRecoveryAttempts > 0) {
            Toast.makeText(
                this,
                "La ricerca è ancora bloccata. Prova a selezionare di nuovo il punto.",
                Toast.LENGTH_LONG,
            ).show()
            seekRecoveryTargetMs = null
            return
        }
        seekRecoveryAttempts++
        val failedReq = req
        val positionMs = pendingSeekTargetMs ?: seekRecoveryTargetMs ?: exo.currentPosition.coerceAtLeast(0L)
        val resumePlayback = exo.playWhenReady
        recoveryInProgress = true
        Toast.makeText(this, "Ricerca bloccata: aggiorno il flusso…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                refreshStreamAtPosition(failedReq, positionMs, resumePlayback)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isSameEpisode(failedReq)) {
                    Toast.makeText(
                        this@PlayerActivity,
                        "Ripresa della ricerca non riuscita: ${errorText(e) ?: "errore di rete"}",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            } finally {
                recoveryInProgress = false
            }
        }
    }

    private suspend fun refreshStreamAtPosition(
        failedReq: PlayerRequest,
        positionMs: Long,
        resumePlayback: Boolean,
    ) {
        val stream = withContext(Dispatchers.IO) {
            AnimeUnityApi.resolve(failedReq.videoId, failedReq.quality)
        }
        if (!isSameEpisode(failedReq)) return
        req = req.copy(
            url = stream.url,
            quality = stream.quality,
            expiresAtSec = stream.expiresAtSec,
            positionMs = positionMs.coerceAtLeast(0L),
        )
        refresher = StreamRefresher(req)
        bindHeader()
        reloadStream(stream.url, positionMs, resumePlayback)
    }

    // ------------------------------------------------------------------ // STREAM RECOVERY

    private fun cancelStreamRecoveryReset() {
        handler.removeCallbacks(streamRecoveryResetTick)
    }

    private fun resetStreamRecovery() {
        cancelStreamRecoveryReset()
        sameQualityRetryAttempted = false
        streamErrorShown = false
        recoveryInProgress = false
        fallbackQualities = null
    }

    private fun scheduleStreamRecoveryReset() {
        cancelStreamRecoveryReset()
        streamRecoveryResetAtPos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        handler.postDelayed(streamRecoveryResetTick, STREAM_STABLE_RESET_MS)
    }

    private fun showPlaybackError(message: String) {
        if (streamErrorShown) return
        streamErrorShown = true
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun isSameEpisode(failedReq: PlayerRequest): Boolean =
        ::req.isInitialized && !isFinishing && !isDestroyed &&
            req.episodeId == failedReq.episodeId &&
            req.animeId == failedReq.animeId &&
            req.videoId == failedReq.videoId

    private fun html5ErrorCode(error: PlaybackException): Int = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        -> 2
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        -> 4
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        -> 3
        else -> if (error.errorCodeName.contains("TIMEOUT")) 2 else 0
    }

    private fun playbackErrorMessage(code: Int, detail: String? = null): String {
        val message = when (code) {
            4 -> "La sorgente non è compatibile o il video non è valido. Prova un’altra traccia o qualità."
            3 -> "Lo stream è danneggiato o non può essere decodificato. Prova un’altra qualità."
            2 -> "Errore di rete durante il caricamento dello stream. Verifica la connessione e riprova."
            1 -> "Caricamento dello stream interrotto."
            else -> "Riproduzione non riuscita" + (if (code != 0) " ($code)" else "") + "."
        }
        return if (!detail.isNullOrBlank()) "$message Dettaglio: $detail" else message
    }

    private fun reloadStream(url: String, positionMs: Long, resumePlayback: Boolean) {
        val exo = player ?: return
        cancelStreamRecoveryReset()
        cancelSeekRecovery()
        dpadScrubTargetMs = null
        pendingSeekTargetMs = positionMs.takeIf { it > 0L }
        pendingSeekDeadlineMs = SystemClock.uptimeMillis() + PENDING_SEEK_HOLD_MS
        lastKnownPositionMs = positionMs.coerceAtLeast(0L)
        started = false
        exo.setMediaSource(createMediaSource(url))
        exo.prepare()
        if (positionMs > 0L) {
            exo.seekTo(positionMs)
            b.tvElapsed.text = Format.duration(positionMs)
            scheduleSeekRecovery(positionMs)
        }
        exo.playWhenReady = resumePlayback
        if (resumePlayback) exo.play()
    }

    private fun handlePlayerError(error: PlaybackException) {
        if (!::req.isInitialized || recoveryInProgress || streamErrorShown) return
        cancelStreamRecoveryReset()
        val failedReq = req
        val code = html5ErrorCode(error)
        val detail = errorText(error)
        val pos = pendingSeekTargetMs
            ?: dpadScrubTargetMs
            ?: player?.currentPosition?.takeIf { it > 0L }
            ?: lastKnownPositionMs
        if (!sameQualityRetryAttempted) {
            sameQualityRetryAttempted = true
            recoveryInProgress = true
            Toast.makeText(this, "Errore dello stream: rinnovo il collegamento…", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                try {
                    val stream = withContext(Dispatchers.IO) {
                        AnimeUnityApi.resolve(failedReq.videoId, failedReq.quality)
                    }
                    if (!isSameEpisode(failedReq)) return@launch
                    req = req.copy(
                        url = stream.url,
                        quality = stream.quality,
                        expiresAtSec = stream.expiresAtSec,
                    )
                    refresher = StreamRefresher(req)
                    bindHeader()
                    reloadStream(stream.url, pos, resumePlayback = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isSameEpisode(failedReq)) return@launch
                    if (code == 4) {
                        val result = tryLowerQualityRecovery(failedReq, pos, errorText(e))
                        if (!result.first) {
                            showPlaybackError(playbackErrorMessage(4, result.second ?: errorText(e)))
                        }
                    } else {
                        showPlaybackError(
                            "Rinnovo del collegamento non riuscito: ${errorText(e) ?: "errore di rete"}"
                        )
                    }
                } finally {
                    recoveryInProgress = false
                }
            }
            return
        }

        if (code == 4) {
            recoveryInProgress = true
            lifecycleScope.launch {
                try {
                    val result = tryLowerQualityRecovery(failedReq, pos, null)
                    if (!result.first) showPlaybackError(playbackErrorMessage(4, result.second))
                } finally {
                    recoveryInProgress = false
                }
            }
            return
        }
        showPlaybackError(playbackErrorMessage(code, detail))
    }

    private suspend fun tryLowerQualityRecovery(
        failedReq: PlayerRequest,
        fallbackPos: Long,
        initialDetail: String?,
    ): Pair<Boolean, String?> {
        var lastError: String? = initialDetail
        var queue = fallbackQualities
        if (queue == null) {
            queue = ArrayDeque()
            try {
                val renditions = withContext(Dispatchers.IO) {
                    AnimeUnityApi.renditions(failedReq.episodeId, failedReq.videoId)
                }
                if (!isSameEpisode(failedReq)) return true to null
                val currentQuality = failedReq.quality
                for (rendition in renditions.filter { it.quality < currentQuality }.sortedByDescending { it.quality }) {
                    queue.add(rendition.quality)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = errorText(e)
            }
            fallbackQualities = queue
        }
        while (queue.isNotEmpty()) {
            val renditionQuality = queue.removeFirst()
            try {
                val stream = withContext(Dispatchers.IO) {
                    AnimeUnityApi.resolve(failedReq.videoId, renditionQuality)
                }
                if (!isSameEpisode(failedReq)) return true to null
                val pos = pendingSeekTargetMs
                    ?: fallbackPos.takeIf { it > 0L }
                    ?: (player?.currentPosition?.coerceAtLeast(0L) ?: 0L)
                Toast.makeText(this, "Provo a riprodurre a ${renditionQuality}p…", Toast.LENGTH_SHORT).show()
                req = req.copy(
                    url = stream.url,
                    quality = stream.quality,
                    expiresAtSec = stream.expiresAtSec,
                )
                refresher = StreamRefresher(req)
                bindHeader()
                reloadStream(stream.url, pos, resumePlayback = true)
                return true to null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = errorText(e)
            }
        }
        return false to lastError
    }

    // ------------------------------------------------------------------ // TIME / PROGRESS

    private fun onTimeProgress() {
        val exo = player ?: return
        if (!::req.isInitialized) return
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val dur = exo.duration
        if (!completed && isMoviePlayback() && dur > 0L && (dur - pos) <= MOVIE_COMPLETION_LEAD_MS) {
            completeEpisode()
        }
        promptForNextAtEnding(pos)
        updateSkipUi(pos)
        maybePrefetchNext(dur)
        maybeScheduleProgressSave(pos)
    }

    private fun maybeScheduleProgressSave(positionMs: Long) {
        if (completed || positionMs <= 0L || progressSaveScheduled) return
        val now = System.currentTimeMillis()
        if (lastSavedAt == 0L || now - lastSavedAt >= PROGRESS_SAVE_MS) {
            progressSaveScheduled = true
            handler.removeCallbacks(saveProgressRunnable)
            handler.postDelayed(saveProgressRunnable, PROGRESS_SAVE_DELAY_MS)
        }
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
                if (!overlayVisible) {
                    b.overlayBottom.visibility = View.GONE
                    // Once the bar is really gone the focused pause button loses its window;
                    // keep the root as the fallback target until the next reveal.
                    b.playerRoot.requestFocus()
                }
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
            val settled = abs(rawPos - pending) <= 2_500L
            val expired = SystemClock.uptimeMillis() >= pendingSeekDeadlineMs &&
                exo.playbackState == Player.STATE_READY
            if (settled || expired) {
                pendingSeekTargetMs = null
                if (exo.playbackState == Player.STATE_READY) cancelSeekRecovery()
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
    }

    // ------------------------------------------------------------------ // RESUME STATE

    private fun saveProgress(force: Boolean) {
        val exo = player ?: return
        if (completed) return
        val pos = exo.currentPosition
        if (!force && !(pos > 0L)) return
        if (force && pos <= 0L) return
        if (force) {
            handler.removeCallbacks(saveProgressRunnable)
            progressSaveScheduled = false
        }
        val now = System.currentTimeMillis()
        lastSavedAt = now
        val dur = exo.duration
        try {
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
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Progresso non salvato: ${errorText(e) ?: "errore di rete"}",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private companion object {
        const val SEEK_STEP_MS = 10_000L
        const val PENDING_SEEK_HOLD_MS = 3_500L
        const val SEEK_SETTLE_TOLERANCE_MS = 2_500L
        const val SEEK_RECOVERY_MS = 8_000L
        const val AUTO_PLAY_SECONDS = 5
        const val AUTO_HIDE_MS = 1_800L
        const val CONTROL_HIDE_MS = 2_800L
        const val PROGRESS_SAVE_MS = 15_000L
        const val PROGRESS_SAVE_DELAY_MS = 1_200L
        const val MOVIE_COMPLETION_LEAD_MS = 15_000L
        const val STREAM_STABLE_RESET_MS = 30_000L
        const val STREAM_STABLE_STEP_MS = 5_000L
        const val MAX_VOLUME = 1.5f
        const val VOLUME_STEP = 0.05f
        const val DISABLED_ALPHA = 0.45f
    }
}
