'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;

  const AUTO_HIDE_MS = 1800;
  const CONTROL_HIDE_MS = 2800;
  const PROGRESS_SAVE_INTERVAL_MS = 15000;
  const SEEK_STEP_MS = 10000;
  const SKIP_INTRO_MS = 85000;
  const MAX_VOLUME = 1.5;
  const AUTO_NEXT_COUNTDOWN_SECONDS = 5;
  const MOVIE_COMPLETION_LEAD_MS = 15 * 1000;
  const STREAM_STABLE_RESET_MS = 30 * 1000;

  let active = false;
  let request = null;
  let fromDetail = false;
  let hideTimer = null;
  let cursorTimer = null;
  let pulseTimer = null;
  let saveTimer = null;
  let lastProgressSavedAt = 0;
  let watchdogTimer = null;
  let seekRecoveryTargetMs = null;
  let seekRecoveryAttempts = 0;
  let scrubStart = null;
  let pointerScrub = null;
  let seekPreviewVideo = null;
  let seekPreviewSource = '';
  let seekPreviewReady = false;
  let seekPreviewTime = null;
  let seekPreviewTimer = null;
  let sameQualityRetryAttempted = false;
  let streamErrorShown = false;
  let streamRecoveryResetTimer = null;
  let fallbackQualities = null;
  let recoveryInProgress = false;
  let pendingSeek = null;
  let pendingPosition = null;
  let episodeCompleted = false;
  let autoplay = null;
  let nextRequest = null;
  let startNextWhenReady = false;
  let nextCountdownTimer = null;
  let nextCountdownDeadline = 0;
  let autoNextCountdownTriggered = false;
  let volumeLevel = 1;
  let lastAudibleVolume = 1;
  let audioContext = null;
  let mediaSource = null;
  let volumeGain = null;
  let audioGainError = null;
  let longTimer = null;
  let longFired = false;
  let skipTimes = [];
  let skipFetched = false;
  let skipUsed = new Set();
  let floatingSkip = null;
  let nextPlayback = null;
  let endingPromptShown = false;
  function formatTime(ms) { return AS.formatDuration(Math.max(Number(ms) || 0, 0)); }
  function video() { return $('#video'); }
  function isMoviePlayback() {
    return String(request && request.record && request.record.type || '').toLowerCase() === 'movie';
  }
  function pulse(text, ms) {
    const el = $('#playerPulse');
    el.textContent = text;
    el.classList.remove('hidden');
    clearTimeout(pulseTimer);
    pulseTimer = setTimeout(() => el.classList.add('hidden'), ms || 850);
  }

  function showOverlay() {
    $('#overlayTop').classList.remove('inert');
    $('#overlayBottom').classList.remove('inert');
    if (floatingSkip) $('#btnFloatingSkip').classList.add('shifted');
    clearTimeout(hideTimer);
    hideTimer = setTimeout(hideOverlay, CONTROL_HIDE_MS);
  }

  function revealCursor() {
    const player = $('#player');
    player.classList.add('ui-visible');
    clearTimeout(cursorTimer);
    cursorTimer = setTimeout(() => player.classList.remove('ui-visible'), 1500);
  }
  function hideOverlay() {
    const el = document.activeElement;
    if (el && el.closest && el.closest('#overlayTop, #overlayBottom')) {
      if ($('#player')) $('#player').focus({ preventScroll: true });
    }
    $('#overlayTop').classList.add('inert');
    $('#overlayBottom').classList.add('inert');
    $('#btnFloatingSkip').classList.remove('shifted');
  }

  function updateProgress() {
    if (!active) return;
    const v = video();
    if (!v) return;
    const dur = Number(v.duration) * 1000 || 0;
    const pos = Number(v.currentTime) * 1000 || 0;
    $('#pElapsed').textContent = formatTime(pos);
    $('#pDuration').textContent = formatTime(dur);
    const pct = dur > 0 ? Math.max(0, Math.min(100, pos / dur * 100)) : 0;
    $('#pBarFill').style.width = pct + '%';
    $('#seekThumb').style.left = pct + '%';
    try {
      if (v.buffered.length) {
        const bp = dur > 0 ? v.buffered.end(v.buffered.length - 1) / (dur / 1000) * 100 : 0;
        $('#seekBuffered').style.width = Math.max(0, Math.min(100, bp)) + '%';
      }
    } catch (e) {}
  }

  async function saveProgress(force) {
    if (!active || !request || !video() || episodeCompleted) return;
    const v = video();
    const pos = Number(v.currentTime) * 1000;
    const dur = Number(v.duration) * 1000;
    if (!force && !(pos > 0)) return;
    if (force && pos <= 0) return;
    lastProgressSavedAt = Date.now();
    try {
      const snapshot = await api.saveProgress({
        animeId: request.animeId,
        slug: '',
        title: request.title,
        posterUrl: request.posterUrl || '',
        bannerUrl: '',
        episodeId: request.episodeId,
        episodeNumber: request.episodeNumber,
        videoId: request.videoId,
        language: request.language,
        quality: request.rendition ? request.rendition.quality : 0,
        positionMs: Math.max(0, pos),
        durationMs: dur > 0 ? dur : 0,
        updatedAt: Date.now(),
        malId: request.malId || (request.record && request.record.malId) || 0,
        record: request.record || null,
      });
      AS.applyWatch(snapshot);
    } catch (e) {
      AS.toast('Progresso non salvato: ' + (AS.cleanError(e) || 'errore di rete'));
    }
  }

  async function clearSiblingSeasonProgress(playerRequest) {
    const record = playerRequest && playerRequest.record;
    const anilistId = Number(record && record.anilistId) || 0;
    const animeId = Number(playerRequest && playerRequest.animeId) || 0;
    const watch = AS.state.watch || {};
    const entries = Array.isArray(watch.continue) ? watch.continue : [];
    if (!anilistId || !animeId || !entries.some((entry) => Number(entry.animeId) !== animeId)) return;

    try {
      const seasons = await api.animeSeasons(anilistId);
      if (!active || request !== playerRequest || !Array.isArray(seasons) || seasons.length === 0) return;
      const anilistIds = new Set(seasons.map((season) => Number(season.id)).filter((id) => id > 0));
      const malIds = new Set(seasons.map((season) => Number(season.malId)).filter((id) => id > 0));
      const savedAnime = Array.isArray(watch.savedAnime) ? watch.savedAnime : [];
      const relatedAnimeIds = new Set(savedAnime
        .filter((saved) => {
          const savedRecord = saved && saved.record;
          return savedRecord && (
            anilistIds.has(Number(savedRecord.anilistId)) ||
            malIds.has(Number(savedRecord.malId))
          );
        })
        .map((saved) => Number(saved.animeId))
        .filter((id) => id > 0 && id !== animeId));
      for (const entry of entries) {
        if (Number(entry.animeId) !== animeId && malIds.has(Number(entry.malId))) {
          relatedAnimeIds.add(Number(entry.animeId));
        }
      }
      const toRemove = new Set(entries
        .filter((entry) => Number(entry.animeId) !== animeId && relatedAnimeIds.has(Number(entry.animeId)))
        .map((entry) => Number(entry.animeId)));
      for (const siblingAnimeId of toRemove) {
        const result = await api.removeContinueByAnime(siblingAnimeId);
        if (result && result.state) AS.applyWatch(result.state, { silent: true });
      }
      if (toRemove.size > 0) {
        if (AS.home) AS.home.refreshContinue();
        api.requestSync();
      }
    } catch (error) {
      if (active && request === playerRequest) {
        AS.toast('Impossibile aggiornare le altre stagioni: ' + (AS.cleanError(error) || 'errore di rete'));
      }
    }
  }

  function togglePlay() {
    const v = video();
    if (!v) return;
    if (v.paused) {
      v.play().catch(() => {});
      pulse('Riproduci');
    } else {
      v.pause();
      pulse('Pausa');
    }
    showOverlay();
  }

  function seekBy(deltaMs) {
    const v = video();
    if (!v) return;
    const dur = Number(v.duration) || 0;
    const max = dur > 3 ? dur - 2 : dur;
    resetSeekRecovery();
    v.currentTime = Math.max(0, Math.min(max, v.currentTime + deltaMs / 1000));
    pendingSeek = v.currentTime * 1000;
    scheduleSeekRecovery(pendingSeek);
    pulse((deltaMs >= 0 ? '+' : '-') + Math.abs(Math.round(deltaMs / 1000)) + 's');
    showOverlay();
  }

  function seekToPointer(clientX) {
    const bar = $('#seekBar');
    const v = video();
    const rect = bar.getBoundingClientRect();
    const duration = Number(v.duration);
    if (!(duration > 0) || rect.width <= 0) return;
    const ratio = Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
    const max = duration > 3 ? duration - 2 : duration;
    v.currentTime = Math.min(duration * ratio, max);
    pendingSeek = v.currentTime * 1000;
    updateProgress();
  }

  function resetSeekRecovery() {
    clearTimeout(watchdogTimer);
    watchdogTimer = null;
    seekRecoveryTargetMs = null;
    seekRecoveryAttempts = 0;
  }

  function resetStreamRecovery() {
    clearTimeout(streamRecoveryResetTimer);
    streamRecoveryResetTimer = null;
    sameQualityRetryAttempted = false;
    streamErrorShown = false;
  }

  function scheduleStreamRecoveryReset() {
    clearTimeout(streamRecoveryResetTimer);
    const startedAt = Number(video().currentTime) || 0;
    streamRecoveryResetTimer = setTimeout(() => {
      streamRecoveryResetTimer = null;
      const v = video();
      if (active && !v.paused && v.readyState >= 2 && Number(v.currentTime) - startedAt >= 5) {
        sameQualityRetryAttempted = false;
        streamErrorShown = false;
      }
    }, STREAM_STABLE_RESET_MS);
  }

  function showPlaybackError(message) {
    if (streamErrorShown) return;
    streamErrorShown = true;
    AS.toast(message);
  }

  function scheduleSeekRecovery(targetMs) {
    if (!active || !request || pointerScrub || recoveryInProgress) return;
    const v = video();
    const target = targetMs === null || targetMs === undefined ? NaN : Number(targetMs);
    seekRecoveryTargetMs = Number.isFinite(target)
      ? Math.max(0, target)
      : Number(v.currentTime) * 1000;
    clearTimeout(watchdogTimer);
    watchdogTimer = setTimeout(async () => {
      watchdogTimer = null;
      if (!active || !request || recoveryInProgress) return;
      const current = video();
      const stalled = current.seeking || (!current.paused && current.readyState < 3);
      if (!stalled) {
        seekRecoveryTargetMs = null;
        return;
      }
      if (seekRecoveryAttempts > 0) {
        AS.toast('La ricerca è ancora bloccata. Prova a selezionare di nuovo il punto.');
        seekRecoveryTargetMs = null;
        return;
      }
      seekRecoveryAttempts++;
      const failedRequest = request;
      const positionMs = pendingSeek !== null ? pendingSeek : seekRecoveryTargetMs;
      const resumePlayback = !current.paused;
      recoveryInProgress = true;
      AS.toast('Ricerca bloccata: aggiorno il flusso…');
      try {
        await refreshStreamAtPosition(failedRequest, positionMs, resumePlayback);
      } catch (error) {
        if (active && request === failedRequest) {
          AS.toast('Ripresa della ricerca non riuscita: ' + (AS.cleanError(error) || 'errore di rete'));
        }
      } finally {
        recoveryInProgress = false;
      }
    }, 8000);
  }

  function resetSeekPreview(source) {
    clearTimeout(seekPreviewTimer);
    seekPreviewTimer = null;
    seekPreviewSource = source || '';
    seekPreviewReady = false;
    seekPreviewTime = null;
    $('#seekPreview').classList.add('hidden');
    if (seekPreviewVideo) {
      seekPreviewVideo.pause();
      seekPreviewVideo.removeAttribute('src');
      seekPreviewVideo.load();
    }
  }

  function renderSeekPreview() {
    seekPreviewTimer = null;
    const preview = seekPreviewVideo;
    if (!preview || !seekPreviewReady || seekPreviewTime === null || preview.seeking) return;
    if (Math.abs(preview.currentTime - seekPreviewTime) > 0.15) {
      try {
        preview.currentTime = seekPreviewTime;
      } catch (e) {
        $('#seekPreview').classList.remove('loading');
        $('#seekPreview').classList.add('unavailable');
      }
      return;
    }
    if (preview.readyState < 2) return;
    $('#seekPreview').classList.remove('loading', 'unavailable');
  }

  function scheduleSeekPreview(time) {
    seekPreviewTime = time;
    clearTimeout(seekPreviewTimer);
    seekPreviewTimer = setTimeout(renderSeekPreview, 100);
  }

  function ensureSeekPreviewVideo() {
    if (!seekPreviewSource) return;
    if (!seekPreviewVideo) {
      const preview = $('#seekPreviewFrame');
      preview.preload = 'metadata';
      preview.muted = true;
      preview.playsInline = true;
      preview.addEventListener('loadedmetadata', () => {
        if (preview !== seekPreviewVideo || preview.src !== seekPreviewSource) return;
        seekPreviewReady = true;
        if (seekPreviewTime !== null) scheduleSeekPreview(seekPreviewTime);
      });
      preview.addEventListener('loadeddata', () => {
        if (preview === seekPreviewVideo && preview.src === seekPreviewSource &&
          seekPreviewTime !== null) renderSeekPreview();
      });
      preview.addEventListener('seeked', () => {
        if (preview !== seekPreviewVideo || preview.src !== seekPreviewSource ||
          seekPreviewTime === null) return;
        scheduleSeekPreview(seekPreviewTime);
      });
      preview.addEventListener('error', () => {
        if (preview !== seekPreviewVideo || preview.src !== seekPreviewSource) return;
        seekPreviewReady = false;
        $('#seekPreview').classList.remove('loading');
        $('#seekPreview').classList.add('unavailable');
      });
      seekPreviewVideo = preview;
    }
    if (seekPreviewVideo.src !== seekPreviewSource) {
      seekPreviewVideo.src = seekPreviewSource;
      seekPreviewVideo.load();
    }
  }

  function showSeekPreview(e) {
    if (!active || pointerScrub) return;
    const duration = Number(video().duration);
    const bar = $('#seekBar');
    const rect = bar.getBoundingClientRect();
    if (!(duration > 0) || rect.width <= 0) return;
    const offset = Math.max(0, Math.min(rect.width, e.clientX - rect.left));
    const ratio = offset / rect.width;
    const box = $('#seekPreview');
    box.classList.remove('hidden', 'unavailable');
    box.classList.add('loading');
    const halfWidth = Math.min(box.offsetWidth / 2, rect.width / 2);
    const center = Math.max(halfWidth, Math.min(rect.width - halfWidth, offset));
    box.style.left = center + 'px';
    $('#seekPreviewTime').textContent = formatTime(ratio * duration * 1000);
    ensureSeekPreviewVideo();
    scheduleSeekPreview(Math.max(0, Math.min(duration, ratio * duration)));
  }

  function hideSeekPreview() {
    if (pointerScrub) return;
    $('#seekPreview').classList.add('hidden');
  }

  function startPointerScrub(e) {
    if (!active || e.button !== 0 || !(Number(video().duration) > 0)) return;
    e.preventDefault();
    const v = video();
    resetSeekRecovery();
    resetSeekPreview(seekPreviewSource);
    pointerScrub = { pointerId: e.pointerId, wasPlaying: !v.paused };
    scrubStart = Number(v.currentTime) * 1000;
    if (pointerScrub.wasPlaying) v.pause();
    e.currentTarget.setPointerCapture(e.pointerId);
    seekToPointer(e.clientX);
    revealCursor();
    showOverlay();
  }

  function movePointerScrub(e) {
    if (!pointerScrub || e.pointerId !== pointerScrub.pointerId) return;
    e.preventDefault();
    seekToPointer(e.clientX);
    revealCursor();
    showOverlay();
  }

  function endPointerScrub(e) {
    if (!pointerScrub || e.pointerId !== pointerScrub.pointerId) return;
    e.preventDefault();
    seekToPointer(e.clientX);
    const wasPlaying = pointerScrub.wasPlaying;
    pointerScrub = null;
    scrubStart = null;
    if (e.currentTarget.hasPointerCapture(e.pointerId)) e.currentTarget.releasePointerCapture(e.pointerId);
    if (wasPlaying) video().play().catch(() => {});
    scheduleSeekRecovery(pendingSeek);
    pulse(formatTime(Number(video().currentTime) * 1000), 700);
  }

  function isVolumeBoostEnabled() {
    return !!((AS.state.watch || {}).volumeBoostEnabled);
  }

  function maxVolume() {
    return isVolumeBoostEnabled() && volumeGain ? MAX_VOLUME : 1;
  }

  function ensureAudioGain() {
    if (volumeGain) return true;
    if (mediaSource) return false;
    const AudioContextConstructor = window.AudioContext || window.webkitAudioContext;
    if (!AudioContextConstructor) {
      audioGainError = 'AudioContext non supportato';
      return false;
    }
    const v = video();
    v.crossOrigin = 'anonymous';
    try {
      audioContext = new AudioContextConstructor();
      mediaSource = audioContext.createMediaElementSource(v);
      volumeGain = audioContext.createGain();
      mediaSource.connect(volumeGain);
      volumeGain.connect(audioContext.destination);
      v.volume = 1;
      applyVolumeLevel();
      audioContext.resume().catch((error) => {
        AS.toast('Attivazione volume esteso non riuscita: ' + (AS.cleanError(error) || 'errore audio'));
      });
      audioGainError = null;
      return true;
    } catch (error) {
      audioGainError = AS.cleanError(error) || 'errore audio';
      if (audioContext && mediaSource) {
        mediaSource.disconnect();
        mediaSource.connect(audioContext.destination);
        volumeGain = null;
        audioContext.resume().catch(() => {});
      } else if (audioContext) {
        audioContext.close().catch(() => {});
        audioContext = null;
      }
      return false;
    }
  }

  function applyVolumeLevel() {
    const v = video();
    const level = Math.min(volumeLevel, isVolumeBoostEnabled() ? MAX_VOLUME : 1);
    if (volumeGain && audioContext) {
      volumeGain.gain.setTargetAtTime(level, audioContext.currentTime, 0.015);
      v.volume = 1;
    } else {
      v.volume = Math.min(1, level);
    }
  }

  function changeVolume(delta) {
    const v = video();
    if (!v) return;
    const requestedLevel = Math.max(0, Math.min(isVolumeBoostEnabled() ? MAX_VOLUME : 1, volumeLevel + delta));
    if (requestedLevel > 1 && !volumeGain && !ensureAudioGain()) {
      AS.toast('Volume oltre il 100% non disponibile: ' + (audioGainError || 'errore audio'));
      updateVolumeControl();
      return;
    }
    volumeLevel = Math.min(maxVolume(), requestedLevel);
    v.muted = volumeLevel === 0;
    if (volumeLevel > 0) lastAudibleVolume = volumeLevel;
    applyVolumeLevel();
    updateVolumeControl();
    pulse('Volume ' + Math.round(volumeLevel * 100) + '%');
  }

  function updateVolumeControl() {
    const v = video();
    const slider = $('#volumeSlider');
    const button = $('#btnMute');
    if (!v || !slider || !button) return;
    const max = maxVolume();
    const previousLevel = volumeLevel;
    slider.max = String(max);
    volumeLevel = Math.min(volumeLevel, max);
    if (volumeLevel !== previousLevel) applyVolumeLevel();
    slider.value = String(v.muted ? 0 : volumeLevel);
    const silent = v.muted || volumeLevel === 0;
    slider.style.setProperty('--volume-level', Math.round(silent ? 0 : volumeLevel / max * 100) + '%');
    $('#iconVolume').classList.toggle('hidden', silent);
    $('#iconVolumeMuted').classList.toggle('hidden', !silent);
    if (!silent) lastAudibleVolume = volumeLevel;
    button.setAttribute('aria-label', silent ? 'Attiva audio' : 'Disattiva audio');
    button.setAttribute('aria-pressed', silent ? 'true' : 'false');
  }

  function toggleMute() {
    const v = video();
    if (!v) return;
    if (v.muted || volumeLevel === 0) {
      if (volumeLevel === 0) volumeLevel = Math.min(lastAudibleVolume || 1, maxVolume());
      v.muted = false;
    } else {
      lastAudibleVolume = volumeLevel;
      v.muted = true;
    }
    applyVolumeLevel();
    updateVolumeControl();
    pulse(v.muted ? 'Volume 0%' : 'Volume ' + Math.round(volumeLevel * 100) + '%');
  }

  function updateFullscreenButton() {
    const fullscreen = document.fullscreenElement === $('#player');
    const button = $('#btnFullscreen');
    if (!button) return;
    button.setAttribute('aria-pressed', fullscreen ? 'true' : 'false');
    button.setAttribute('aria-label', fullscreen ? 'Esci da schermo intero' : 'Schermo intero');
    button.title = fullscreen ? 'Esci da schermo intero' : 'Schermo intero';
    $('#iconFullscreenEnter').classList.toggle('hidden', fullscreen);
    $('#iconFullscreenExit').classList.toggle('hidden', !fullscreen);
  }

  async function toggleFullscreen() {
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      else await $('#player').requestFullscreen();
    } catch (e) {
      AS.toast('Schermo intero non disponibile: ' + (AS.cleanError(e) || 'errore'));
    }
  }

  function episodeNumber(value) {
    const raw = value === undefined ? (request ? request.episodeNumber : '') : value;
    const n = parseFloat(String(raw).replace(/[^0-9.]/g, ''));
    return Number.isFinite(n) ? n : 0;
  }

  async function fetchAniSkip() {
    if (skipFetched) return;
    skipFetched = true;
    if (!request || isMoviePlayback() || !(Number(request.malId) > 0) || !(episodeNumber() > 0)) return;
    const playerRequest = request;
    const malId = Number(request.malId);
    const number = episodeNumber();
    try {
      const len = Number(video().duration) || 0;
      const times = await api.fetchSkipTimes(malId, number, len);
      if (!active || request !== playerRequest) return;
      skipTimes = Array.isArray(times) ? times.filter((time) =>
        time && Number.isFinite(Number(time.startMs)) && Number.isFinite(Number(time.endMs)) &&
        Number(time.endMs) > Number(time.startMs)
      ) : [];
      updateFloatingSkip();
      promptForNextAtEnding(Number(video().currentTime) * 1000);
    } catch (e) {
      if (active && request === playerRequest) skipTimes = [];
    }
  }

  function promptForNextAtEnding(positionMs) {
    if (!active || !request || isMoviePlayback()) return;
    const ending = skipTimes.find((interval) => {
      const type = String(interval.type || '').toLowerCase();
      return (type === 'ed' || type === 'ending') &&
        Number.isFinite(Number(interval.startMs)) && Number.isFinite(Number(interval.endMs));
    });
    if (!ending) return;
    const watch = AS.state.watch || {};
    const timing = watch.autoNextTiming === 'ending-start' ? 'ending-start' : 'ending-end';
    const autoStartMs = timing === 'ending-start' ? Number(ending.startMs) : Number(ending.endMs);
    if (watch.autoPlayNext) {
      if (positionMs < autoStartMs && autoNextCountdownTriggered) resetAutoNextCountdown();
      if (positionMs >= autoStartMs) startNextCountdown();
    }
    if (positionMs < Number(ending.startMs)) {
      if (endingPromptShown) {
        endingPromptShown = false;
        resetAutoNextCountdown();
        $('#overlayNext').classList.add('hidden');
      }
      return;
    }
    if (!endingPromptShown) {
      endingPromptShown = true;
      if (!episodeCompleted) completeEpisode();
      openNextEpisode(false, true);
    }
    if (nextRequest || nextPlayback) {
      $('#overlayNext').classList.add('ending-prompt');
      $('#overlayNext').classList.remove('hidden');
    }
  }

  function activeSkipForPosition(pos) {
    for (const s of skipTimes) {
      if (!skipEnabled(s)) continue;
      const start = Number(s.startMs);
      const end = Number(s.endMs);
      if (pos >= start && pos <= end) return s;
    }
    return null;
  }

  function skipEnabled(interval) {
    const watch = AS.state.watch || {};
    const type = String(interval.type || '').toLowerCase();
    if (type === 'op' || type === 'intro') return watch.skipMode !== 'off';
    if (type === 'ed' || type === 'ending') return !!watch.skipIncludeEd;
    if (type === 'recap') return watch.skipIncludeRecap !== false;
    return false;
  }

  function labelForSkip(s) {
    const t = String(s.type || '').toLowerCase();
    if (t === 'ed' || t === 'ending') return 'Ending';
    if (t === 'recap') return 'Recap';
    return 'Sigla';
  }

  function activateActiveSkip(s) {
    if (!s) return;
    const key = s.startMs + ':' + s.endMs + ':' + s.type;
    if (skipUsed.has(key)) return;
    const v = video();
    const dur = Number(v.duration) * 1000 || 0;
    const max = dur > 3000 ? dur - 2000 : dur;
    v.currentTime = Math.max(Number(v.currentTime) * 1000, Math.min(max, Number(s.endMs))) / 1000;
    skipUsed.add(key);
    const label = labelForSkip(s);
    pulse(label + ' saltata');
  }

  function updateFloatingSkip() {
    if (!active) return;
    const watch = AS.state.watch || {};
    if (watch.skipMode === 'off') { $('#btnFloatingSkip').classList.add('hidden'); floatingSkip = null; return; }
    const v = video();
    const pos = Number(v.currentTime) * 1000;
    const current = activeSkipForPosition(pos);
    if (watch.skipMode === 'button' && current) {
      floatingSkip = current;
      const label = labelForSkip(current);
      const btn = $('#btnFloatingSkip');
      btn.textContent = 'Salta ' + label;
      btn.title = 'Salta ' + label;
      btn.classList.toggle('shifted', !$('#overlayBottom').classList.contains('inert'));
      btn.classList.remove('hidden');
    } else if (watch.skipMode === 'auto' && current) {
      const type = String(current.type || '').toLowerCase();
      if (!(endingPromptShown && (type === 'ed' || type === 'ending'))) activateActiveSkip(current);
    } else {
      $('#btnFloatingSkip').classList.add('hidden');
      floatingSkip = null;
    }
  }

  function clearNextCountdown() {
    clearTimeout(nextCountdownTimer);
    nextCountdownTimer = null;
    nextCountdownDeadline = 0;
  }

  function resetAutoNextCountdown() {
    clearNextCountdown();
    autoNextCountdownTriggered = false;
    startNextWhenReady = false;
  }

  function updateNextCountdown() {
    if (!active || !nextCountdownDeadline) return;
    const remaining = Math.max(0, Math.ceil((nextCountdownDeadline - Date.now()) / 1000));
    $('#nextTitle').textContent = 'Prossimo episodio';
    $('#nextSub').textContent = remaining
      ? 'Avvio automatico tra ' + remaining + (remaining === 1 ? ' secondo' : ' secondi')
      : 'Avvio in corso…';
    $('#nextHint').textContent = nextPlayback
      ? 'Premi OK per avviare subito'
      : 'Il prossimo episodio è in preparazione';
    if (remaining === 0) {
      clearNextCountdown();
      if (nextPlayback) startNextIfReady();
      else if (nextRequest) {
        startNextWhenReady = true;
        $('#nextSub').textContent = 'Avvio automatico appena pronto';
      } else {
        openNextEpisode(false, false, true);
      }
      return;
    }
    nextCountdownTimer = setTimeout(updateNextCountdown, Math.min(1000, nextCountdownDeadline - Date.now()));
  }

  function startNextCountdown() {
    if (autoNextCountdownTriggered) return;
    autoNextCountdownTriggered = true;
    clearNextCountdown();
    nextCountdownDeadline = Date.now() + AUTO_NEXT_COUNTDOWN_SECONDS * 1000;
    updateNextCountdown();
  }

  function autoNextTimingLabel() {
    return (AS.state.watch || {}).autoNextTiming === 'ending-start'
      ? 'all’inizio dell’ending'
      : 'alla fine dell’ending';
  }

  async function openNextEpisode(manual, fromEnding, startWhenReady) {
    if (nextRequest) {
      if (manual || startWhenReady) startNextIfReady();
      return;
    }
    const currentRequest = request;
    nextRequest = true;
    nextPlayback = null;
    startNextWhenReady = !!manual || !!startWhenReady;
    $('#overlayNext').classList.toggle('ending-prompt', !!fromEnding);
    $('#overlayNext').classList.remove('hidden');
    $('#nextTitle').textContent = manual ? 'Episodio successivo' : 'Prossimo episodio';
    $('#nextSub').textContent = 'Caricamento…';
    $('#nextHint').textContent = fromEnding && (AS.state.watch || {}).autoPlayNext
      ? 'Premi OK per anticipare · Automatico ' + autoNextTimingLabel()
      : 'Premi OK per avviare · Se non scegli, continua a guardare';
    $('#btnNextStart').disabled = true;
    try {
      const nextResult = await api.playerNextEpisode(
        currentRequest.animeId,
        currentRequest.episodeId,
        currentRequest.language
      );
      if (!active || request !== currentRequest) return;
      const next = nextResult && nextResult.episode;
      if (!next) {
        clearNextCountdown();
        $('#overlayNext').classList.add('hidden');
        nextRequest = null;
        nextPlayback = null;
        startNextWhenReady = false;
        $('#btnNextStart').disabled = true;
        AS.toast('Nessun episodio successivo');
        return;
      }
      const track = nextResult.track || AS.trackFor(next, currentRequest.language);
      if (!track) throw new Error('Traccia non disponibile');
      const renditions = await api.renditions(next.id, track.id);
      if (!active || request !== currentRequest) return;
      if (!renditions || renditions.length === 0) throw new Error('nessuna resa');
      const pref = (AS.state.watch && AS.state.watch.defaultQuality) || 'auto';
      const qualityPref = pref === 'auto' && currentRequest.rendition
        ? currentRequest.rendition.quality
        : pref;
      const picked = AS.pickPreferred(renditions, qualityPref);
      const resolved = await api.resolve(track.id, picked.quality);
      if (!active || request !== currentRequest) return;
      if (!resolved) throw new Error('errore di rete');
      $('#nextTitle').textContent = 'Prossimo episodio · Ep ' + (next.number || '');
      nextPlayback = () => startNext(next, track, picked, resolved);
      if (nextCountdownDeadline) {
        updateNextCountdown();
      } else {
        $('#nextSub').textContent = 'Pronto da riprodurre';
        $('#nextHint').textContent = fromEnding && (AS.state.watch || {}).autoPlayNext
          ? 'Premi OK per anticipare · Partirà ' + autoNextTimingLabel()
          : 'Premi OK per iniziare · Nessun avvio automatico';
      }
      $('#btnNextStart').disabled = false;
      if (startNextWhenReady) startNextIfReady();
    } catch (e) {
      if (!active || request !== currentRequest) return;
      clearNextCountdown();
      $('#overlayNext').classList.add('hidden');
      nextRequest = null;
      nextPlayback = null;
      startNextWhenReady = false;
      $('#btnNextStart').disabled = true;
      AS.toast('Avvio non riuscito: ' + (AS.cleanError(e) || 'errore di rete'));
    }
  }

  function startNext(next, track, rendition, stream) {
    const v = video();
    v.pause();
    resetSeekRecovery();
    clearNextCountdown();
    autoNextCountdownTriggered = false;
    $('#overlayNext').classList.add('hidden');
    nextRequest = null;
    nextPlayback = null;
    startNextWhenReady = false;
    $('#btnNextStart').disabled = true;
    if (!episodeCompleted) completeEpisode();
    request = {
      ...request,
      episodeId: next.id,
      episodeNumber: next.number,
      videoId: track.id,
      language: track.language,
      positionMs: null,
      rendition,
      stream,
    };
    resetStreamRecovery();
    fallbackQualities = null;
    recoveryInProgress = false;
    clearTimeout(saveTimer);
    saveTimer = null;
    lastProgressSavedAt = 0;
    pendingSeek = null;
    pendingPosition = null;
    episodeCompleted = false;
    endingPromptShown = false;
    loadStream(stream, true);
  }

  function loadStream(stream, resetSkip) {
    const v = video();
    if (resetSkip) { skipFetched = false; skipTimes = []; skipUsed = new Set(); }
    resetSeekPreview(stream.url);
    if (isVolumeBoostEnabled() || mediaSource) v.setAttribute('crossorigin', 'anonymous');
    else v.removeAttribute('crossorigin');
    v.src = stream.url;
    $('#pTitle').textContent = request.title || '';
    $('#pSub').textContent = 'Ep ' + (request.episodeNumber || '') + '  ·  ' + AS.langLabel(request.language);
    $('#pQualityLabel').textContent = request.rendition ? request.rendition.quality + 'p' : 'Auto';
    v.load();
    v.play().catch(() => {});
  }

  function open(req, opts) {
    if (active) leave(false);
    resetSeekRecovery();
    clearNextCountdown();
    autoNextCountdownTriggered = false;
    request = req;
    fromDetail = !!(opts && opts.fromDetail);
    active = true;
    AS.state.player.active = true;
    AS.state.view = 'player';
    $('#topbar').classList.add('hidden');
    $$('.tabbed').forEach((el) => el.classList.add('hidden'));
    $('#view-detail').classList.add('hidden');
    $('#view-home').classList.add('hidden');
    $('#player').classList.remove('hidden');
    revealCursor();
    $('#player').focus({ preventScroll: true });
    if (isVolumeBoostEnabled() && !ensureAudioGain()) {
      AS.toast('Boost audio non disponibile: ' + (audioGainError || 'errore audio'));
    }
    volumeLevel = Math.min(volumeLevel, maxVolume());
    lastAudibleVolume = Math.min(lastAudibleVolume, isVolumeBoostEnabled() ? MAX_VOLUME : 1);
    applyVolumeLevel();
    pendingSeek = null;
    pendingPosition = req.positionMs && req.positionMs > 5000 ? req.positionMs : null;
    episodeCompleted = false;
    resetStreamRecovery();
    fallbackQualities = null;
    recoveryInProgress = false;
    nextRequest = null;
    nextPlayback = null;
    startNextWhenReady = false;
    endingPromptShown = false;
    lastProgressSavedAt = 0;
    skipFetched = false;
    skipTimes = [];
    skipUsed = new Set();
    floatingSkip = null;
    clearSiblingSeasonProgress(req);
    $('#overlayNext').classList.add('hidden');
    loadStream(req.stream, true);
    showOverlay();
    updateVolumeControl();
  }

  async function qualitySwitch() {
    if (!request) return;
    pulse('Carico qualità…');
    try {
      const renditions = await api.renditions(request.episodeId, request.videoId);
      if (!renditions || renditions.length === 0) { AS.toast('Nessuna qualità alternativa disponibile'); return; }
      const items = AS.orderForDialog(renditions, request.rendition ? request.rendition.quality : 'auto').map((r) => ({
        label: r.quality + 'p  ·  ' + AS.sizeMb(r.sizeKb) + (request.rendition && Number(r.quality) === Number(request.rendition.quality) ? '  (attiva)' : ''),
        active: request.rendition && Number(r.quality) === Number(request.rendition.quality),
        onClick: () => switchQuality(r),
      }));
      AS.openDialog({ title: 'Qualità video', items, actions: [{ label: 'Annulla', cancel: true }] });
    } catch (e) { AS.toast('Qualità non disponibili: ' + (AS.cleanError(e) || 'errore di rete')); }
  }

  async function switchQuality(r) {
    pulse('Cambio a ' + r.quality + 'p…');
    try {
      const stream = await api.resolve(request.videoId, r.quality);
      const pos = video().currentTime;
      resetSeekRecovery();
      request.rendition = r;
      request.stream = stream;
      resetStreamRecovery();
      fallbackQualities = null;
      recoveryInProgress = false;
      $('#pQualityLabel').textContent = r.quality + 'p';
      loadStream(stream, false);
      video().addEventListener('loadedmetadata', () => { video().currentTime = pos; }, { once: true });
      pulse(r.quality + 'p');
    } catch (e) { AS.toast('Cambio qualità non riuscito: ' + (AS.cleanError(e) || 'errore')); }
  }

  function leave(restoreDetail) {
    if (!active) return;
    resetSeekPreview('');
    clearNextCountdown();
    autoNextCountdownTriggered = false;
    resetStreamRecovery();
    nextPlayback = null;
    nextRequest = null;
    startNextWhenReady = false;
    $('#overlayNext').classList.add('hidden');
    clearTimeout(saveTimer);
    clearTimeout(hideTimer);
    clearTimeout(cursorTimer);
    resetSeekRecovery();
    saveProgress(true);
    api.requestSync();
    const playerElement = $('#player');
    if (document.fullscreenElement === playerElement) {
      try {
        const exit = document.exitFullscreen();
        if (exit && typeof exit.catch === 'function') {
          exit.catch((e) => AS.toast('Impossibile uscire da schermo intero: ' + (AS.cleanError(e) || 'errore')));
        }
      } catch (e) {
        AS.toast('Impossibile uscire da schermo intero: ' + (AS.cleanError(e) || 'errore'));
      }
    }
    const v = video();
    try { v.pause(); v.removeAttribute('src'); v.load(); } catch (e) {}
    active = false;
    AS.state.player.active = false;
    playerElement.classList.add('hidden');
    playerElement.classList.remove('ui-visible');
    if (AS.state.player.watchDirty) AS.refreshWatchFromIpc();
    AS.state.player.watchDirty = false;
    if (restoreDetail !== false && AS.returnFromPlayer) AS.returnFromPlayer(fromDetail);
  }

  function onKeyDown(e) {
    if (!active) return false;
    if (AS.state.dialog.open) return false;
    if (e.key === 'Escape' || e.key === 'Backspace') { e.preventDefault(); e.stopPropagation(); leave(true); return true; }
    if (e.key === 'F11' || e.key.toLowerCase() === 'f') {
      e.preventDefault();
      toggleFullscreen();
      return true;
    }
    if (e.key === 'ArrowUp') { e.preventDefault(); changeVolume(0.05); return true; }
    if (e.key === 'ArrowDown') { e.preventDefault(); changeVolume(-0.05); return true; }
    if (e.key === 'ArrowLeft') { e.preventDefault(); seekBy(-SEEK_STEP_MS); return true; }
    if (e.key === 'ArrowRight') {
      e.preventDefault();
      seekBy(SEEK_STEP_MS);
      return true;
    }
    if (e.key === ' ' || e.key === 'Enter') {
      e.preventDefault();
      if (!$('#overlayNext').classList.contains('hidden')) { startNextIfReady(); return true; }
      if (!$('#overlayBottom').classList.contains('inert') && floatingSkip) activateActiveSkip(floatingSkip);
      else togglePlay();
      return true;
    }
    if (e.key.toLowerCase() === 'm') { e.preventDefault(); toggleMute(); return true; }
    return false;
  }
  function startNextIfReady() {
    clearNextCountdown();
    if (nextPlayback) {
      const play = nextPlayback;
      nextPlayback = null;
      play();
    } else if (nextRequest) {
      startNextWhenReady = true;
      $('#nextSub').textContent = 'Caricamento… Ti avvio appena pronto';
    }
  }

  function onWheel(e) {
    if (!active) return;
    const dx = Number(e.deltaX) || 0;
    const dy = Number(e.deltaY) || 0;
    if (e.shiftKey || Math.abs(dx) > Math.abs(dy)) seekBy(dx || (dy > 0 ? 10000 : -10000));
    else changeVolume(dy > 0 ? -0.05 : 0.05);
  }

  async function completeEpisode() {
    if (!request || episodeCompleted) return;
    const completedRequest = request;
    episodeCompleted = true;
    clearTimeout(saveTimer);
    saveTimer = null;
    try {
      AS.applyWatch(await api.complete(completedRequest.episodeId));
      const record = completedRequest.record;
      const episode = episodeNumber(completedRequest.episodeNumber);
      const count = Number(completedRequest.episodeCount || (record && record.episodeCount)) || 0;
      const statuses = record && Array.isArray(record.statuses)
        ? record.statuses.map((status) => String(status).toLowerCase())
        : [];
      const completed = statuses.includes('completed') && !statuses.includes('ongoing');
      if (completed && count > 0 && episode >= count) {
        AS.applyWatch(await api.setAnimeStatus(record, 'completed'));
      }
    } catch (e) {
      AS.toast('Impossibile aggiornare la cronologia: ' + (AS.cleanError(e) || 'errore'));
    }
  }

  function initEvents() {
    const v = video();
    v.addEventListener('loadedmetadata', async () => {
      updateProgress();
      if (pendingPosition && pendingPosition > 5000) {
        v.currentTime = pendingPosition / 1000;
        pendingPosition = null;
      }
      fetchAniSkip();
    });
    v.addEventListener('timeupdate', () => {
      updateProgress();
      const positionMs = Number(v.currentTime) * 1000;
      if (!episodeCompleted && isMoviePlayback() && Number(v.duration) > 0 &&
        (Number(v.duration) - Number(v.currentTime)) * 1000 <= MOVIE_COMPLETION_LEAD_MS) {
        completeEpisode();
      }
      promptForNextAtEnding(positionMs);
      updateFloatingSkip();
      if (active && Number(v.currentTime) > 0 && saveTimer === null &&
        (lastProgressSavedAt === 0 || Date.now() - lastProgressSavedAt >= PROGRESS_SAVE_INTERVAL_MS)) {
        saveTimer = setTimeout(() => {
          saveTimer = null;
          saveProgress(false);
        }, 1200);
      }
      if (AS.state.watch && AS.state.watch.skipMode === 'auto') {
        const s = activeSkipForPosition(Number(v.currentTime) * 1000);
        const type = s && String(s.type || '').toLowerCase();
        if (s && !(endingPromptShown && (type === 'ed' || type === 'ending'))) activateActiveSkip(s);
      }
    });
    v.addEventListener('play', () => { $('#iconPlay').classList.add('hidden'); $('#iconPause').classList.remove('hidden'); });
    v.addEventListener('pause', () => { $('#iconPlay').classList.remove('hidden'); $('#iconPause').classList.add('hidden'); });
    v.addEventListener('seeking', () => {
      if (pointerScrub) return;
      scheduleSeekRecovery(pendingSeek !== null ? pendingSeek : Number(v.currentTime) * 1000);
    });
    v.addEventListener('seeked', () => {
      if (pointerScrub) return;
      pendingSeek = null;
      if (v.paused) {
        clearTimeout(watchdogTimer);
        watchdogTimer = null;
        seekRecoveryTargetMs = null;
      } else {
        scheduleSeekRecovery(Number(v.currentTime) * 1000);
      }
    });
    v.addEventListener('waiting', () => {
      if (seekRecoveryTargetMs !== null || v.seeking) {
        scheduleSeekRecovery(pendingSeek !== null ? pendingSeek : Number(v.currentTime) * 1000);
      }
    });
    v.addEventListener('stalled', () => {
      if (seekRecoveryTargetMs !== null || v.seeking) {
        scheduleSeekRecovery(pendingSeek !== null ? pendingSeek : Number(v.currentTime) * 1000);
      }
    });
    v.addEventListener('playing', () => {
      clearTimeout(watchdogTimer);
      watchdogTimer = null;
      seekRecoveryTargetMs = null;
      scheduleStreamRecoveryReset();
    });
    v.addEventListener('ended', () => {
      if (!episodeCompleted) completeEpisode();
      if ((AS.state.watch || {}).autoPlayNext) {
        if (!nextRequest && !nextPlayback) {
          endingPromptShown = true;
          openNextEpisode(false);
        }
        startNextCountdown();
      } else if (!endingPromptShown || $('#overlayNext').classList.contains('hidden')) {
        endingPromptShown = true;
        openNextEpisode(false);
      }
    });
    v.addEventListener('volumechange', updateVolumeControl);
    v.addEventListener('error', () => { handleVideoError(); });
    v.addEventListener('click', togglePlay);
    $('#player').addEventListener('mousemove', showOverlay);
    $('#player').addEventListener('mousemove', revealCursor);
    $('#player').addEventListener('pointerdown', revealCursor);
    $('#btnPlayPause').addEventListener('click', togglePlay);
    $('#btnRewind').addEventListener('click', () => seekBy(-SEEK_STEP_MS));
    $('#btnForward').addEventListener('click', () => seekBy(SEEK_STEP_MS));
    $('#btnNextEpisode').addEventListener('click', () => openNextEpisode(true));
    $('#btnNextStart').addEventListener('click', startNextIfReady);
    $('#btnQuality').addEventListener('click', qualitySwitch);
    $('#btnFullscreen').addEventListener('click', toggleFullscreen);
    $('#btnMute').addEventListener('click', toggleMute);
    $('#volumeSlider').addEventListener('input', (e) => {
      const requestedLevel = Math.max(0, Math.min(isVolumeBoostEnabled() ? MAX_VOLUME : 1, Number(e.currentTarget.value)));
      if (requestedLevel > 1 && !volumeGain && !ensureAudioGain()) {
        AS.toast('Volume oltre il 100% non disponibile: ' + (audioGainError || 'errore audio'));
      }
      volumeLevel = Math.min(maxVolume(), requestedLevel);
      video().muted = volumeLevel === 0;
      if (volumeLevel > 0) lastAudibleVolume = volumeLevel;
      applyVolumeLevel();
      updateVolumeControl();
    });
    $('#volumeSlider').addEventListener('keydown', (e) => {
      if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;
      e.stopPropagation();
      changeVolume(e.key === 'ArrowRight' ? 0.05 : -0.05);
    });
    $('#btnPlayerBack').addEventListener('click', () => leave(true));
    $('#btnFloatingSkip').addEventListener('click', () => { if (floatingSkip) activateActiveSkip(floatingSkip); });
    $('#btnSkipIntro').addEventListener('click', () => seekBy(SKIP_INTRO_MS));
    $('#seekRow').addEventListener('keydown', (e) => {
      if (e.key === 'ArrowLeft') { e.preventDefault(); seekBy(-SEEK_STEP_MS); }
      else if (e.key === 'ArrowRight') { e.preventDefault(); seekBy(SEEK_STEP_MS); }
      else if (e.key === 'ArrowDown') { e.preventDefault(); togglePlay(); }
      else if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); saveProgress(true); }
    });
    $('#seekBar').addEventListener('pointerdown', startPointerScrub);
    $('#seekBar').addEventListener('pointermove', movePointerScrub);
    $('#seekBar').addEventListener('pointermove', showSeekPreview);
    $('#seekBar').addEventListener('pointerup', endPointerScrub);
    $('#seekBar').addEventListener('pointercancel', endPointerScrub);
    $('#seekBar').addEventListener('pointerleave', hideSeekPreview);
    document.addEventListener('fullscreenchange', updateFullscreenButton);
    updateFullscreenButton();
    updateVolumeControl();
  }

  async function retryStream() {
    if (!request) return;
    const failedRequest = request;
    const pos = pendingSeek !== null
      ? pendingSeek
      : (pendingPosition || Number(video().currentTime) * 1000);
    return refreshStreamAtPosition(failedRequest, pos, true);
  }

  async function refreshStreamAtPosition(failedRequest, positionMs, resumePlayback) {
    const stream = await api.resolve(failedRequest.videoId, failedRequest.rendition.quality);
    if (!active || request !== failedRequest) return;
    failedRequest.stream = stream;
    loadRecoveredStream(stream, positionMs, resumePlayback);
  }

  async function handleVideoError() {
    if (!active || !request || recoveryInProgress || streamErrorShown) return;
    clearTimeout(streamRecoveryResetTimer);
    streamRecoveryResetTimer = null;
    const failedRequest = request;
    const code = video().error ? video().error.code : 0;
    if (!sameQualityRetryAttempted) {
      sameQualityRetryAttempted = true;
      recoveryInProgress = true;
      AS.toast('Errore dello stream: rinnovo il collegamento…');
      try {
        await retryStream();
      } catch (error) {
        if (code === 4) {
          const recovery = await tryLowerQualityRecovery(failedRequest);
          if (recovery.recovered) return;
          showPlaybackError(playbackErrorMessage(code, recovery.error || error));
        } else {
          showPlaybackError('Rinnovo del collegamento non riuscito: ' + (AS.cleanError(error) || 'errore di rete'));
        }
      } finally {
        recoveryInProgress = false;
      }
      return;
    }

    if (code === 4) {
      recoveryInProgress = true;
      try {
        const recovery = await tryLowerQualityRecovery(failedRequest);
        if (!recovery.recovered) showPlaybackError(playbackErrorMessage(code, recovery.error));
      } finally {
        recoveryInProgress = false;
      }
      return;
    }

    showPlaybackError(playbackErrorMessage(code));
  }

  async function tryLowerQualityRecovery(failedRequest) {
    let lastError = null;
    if (fallbackQualities === null) {
      fallbackQualities = [];
      try {
        const renditions = await api.renditions(failedRequest.episodeId, failedRequest.videoId);
        if (!active || request !== failedRequest) return { recovered: true, error: null };
        const currentQuality = Number(failedRequest.rendition && failedRequest.rendition.quality) || 0;
        fallbackQualities = renditions
          .filter((rendition) => Number(rendition.quality) < currentQuality)
          .sort((a, b) => Number(b.quality) - Number(a.quality));
      } catch (error) {
        lastError = error;
      }
    }

    while (fallbackQualities && fallbackQualities.length > 0) {
      const rendition = fallbackQualities.shift();
      try {
        const stream = await api.resolve(failedRequest.videoId, rendition.quality);
        if (!active || request !== failedRequest) return { recovered: true, error: null };
        const pos = pendingSeek !== null
          ? pendingSeek
          : (pendingPosition || Number(video().currentTime) * 1000);
        failedRequest.rendition = rendition;
        failedRequest.stream = stream;
        $('#pQualityLabel').textContent = rendition.quality + 'p';
        AS.toast('Provo a riprodurre a ' + rendition.quality + 'p…');
        loadRecoveredStream(stream, pos);
        return { recovered: true, error: null };
      } catch (error) {
        lastError = error;
      }
    }
    return { recovered: false, error: lastError };
  }

  function loadRecoveredStream(stream, positionMs, resumePlayback) {
    const v = video();
    clearTimeout(watchdogTimer);
    watchdogTimer = null;
    resetSeekPreview(stream.url);
    if (isVolumeBoostEnabled() || mediaSource) v.setAttribute('crossorigin', 'anonymous');
    else v.removeAttribute('crossorigin');
    pendingPosition = null;
    pendingSeek = positionMs > 0 ? positionMs : null;
    v.addEventListener('loadedmetadata', () => {
      if (positionMs > 0) v.currentTime = positionMs / 1000;
      if (resumePlayback !== false) v.play().catch(() => {});
    }, { once: true });
    v.src = stream.url;
    v.load();
  }

  function playbackErrorMessage(code, cause) {
    let message;
    if (code === 4) {
      message = 'La sorgente non è compatibile o il video non è valido. Prova un’altra traccia o qualità.';
    } else if (code === 3) {
      message = 'Lo stream è danneggiato o non può essere decodificato. Prova un’altra qualità.';
    } else if (code === 2) {
      message = 'Errore di rete durante il caricamento dello stream. Verifica la connessione e riprova.';
    } else if (code === 1) {
      message = 'Caricamento dello stream interrotto.';
    } else {
      message = 'Riproduzione non riuscita' + (code ? ' (' + code + ')' : '') + '.';
    }
    const detail = cause ? AS.cleanError(cause) : '';
    return detail ? message + ' Dettaglio: ' + detail : message;
  }

  AS.player = { open, isActive: () => active, onKeyDown, onKeyUp: () => false, onWheel, leave: () => leave(true), initEvents };
})();
