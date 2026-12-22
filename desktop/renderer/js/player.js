'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;

  const AUTO_PLAY_SECONDS = 5;
  const AUTO_HIDE_MS = 1800;
  const CONTROL_HIDE_MS = 2800;
  const SEEK_STEP_MS = 10000;
  const SKIP_INTRO_MS = 85000;

  let active = false;
  let request = null;
  let fromDetail = false;
  let timer = null;
  let hideTimer = null;
  let cursorTimer = null;
  let pulseTimer = null;
  let saveTimer = null;
  let watchdogTimer = null;
  let scrubStart = null;
  let pointerScrub = null;
  let errorCount = 0;
  let pendingSeek = null;
  let pendingPosition = null;
  let autoplay = null;
  let nextRequest = null;
  let longTimer = null;
  let longFired = false;
  let skipTimes = [];
  let skipFetched = false;
  let skipUsed = new Set();
  let floatingSkip = null;

  function formatTime(ms) { return AS.formatDuration(Math.max(Number(ms) || 0, 0)); }
  function video() { return $('#video'); }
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
    if (!active || !request || !video()) return;
    const v = video();
    const pos = Number(v.currentTime) * 1000;
    const dur = Number(v.duration) * 1000;
    if (!force && !(pos > 0)) return;
    if (force && pos <= 0) return;
    try {
      await api.saveProgress({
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
      });
    } catch (e) {}
  }

  function togglePlay() {
    const v = video();
    if (!v) return;
    if (v.paused) {
      v.play().catch(() => {});
      pulse('▶  Riproduci');
    } else {
      v.pause();
      pulse('⏸  Pausa');
    }
    showOverlay();
  }

  function seekBy(deltaMs) {
    const v = video();
    if (!v) return;
    const dur = Number(v.duration) || 0;
    const max = dur > 3 ? dur - 2 : dur;
    v.currentTime = Math.max(0, Math.min(max, v.currentTime + deltaMs / 1000));
    pendingSeek = v.currentTime * 1000;
    pulse(deltaMs >= 0 ? '»  +' + Math.round(deltaMs / 1000) + 's' : '«  ' + Math.round(deltaMs / 1000) + 's');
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

  function startPointerScrub(e) {
    if (!active || e.button !== 0 || !(Number(video().duration) > 0)) return;
    e.preventDefault();
    const v = video();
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
    pulse(formatTime(Number(video().currentTime) * 1000), 700);
  }

  function changeVolume(delta) {
    const v = video();
    if (!v) return;
    v.muted = false;
    v.volume = Math.max(0, Math.min(1, v.volume + delta));
    pulse('Volume ' + Math.round(v.volume * 100) + '%');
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

  function episodeNumber() {
    const n = parseFloat(String(request ? request.episodeNumber : '').replace(/[^0-9.]/g, ''));
    return Number.isFinite(n) ? n : 0;
  }

  async function fetchAniSkip() {
    if (skipFetched) return;
    skipFetched = true;
    const watch = AS.state.watch || {};
    if (watch.skipMode === 'off') return;
    if (!request || !(Number(request.malId) > 0) || !(episodeNumber() > 0)) return;
    try {
      const len = Number(video().duration) || 0;
      const times = await api.fetchSkipTimes(Number(request.malId), episodeNumber(), len);
      skipTimes = Array.isArray(times) ? times : [];
    } catch (e) { skipTimes = []; }
  }

  function activeSkipForPosition(pos) {
    const watch = AS.state.watch || {};
    for (const s of skipTimes) {
      const type = String(s.type || '').toLower;
      if (type === 'op' || type === 'intro') {
        if (watch.skipMode === 'off') continue;
      } else if (type === 'ed' || type === 'ending') {
        if (!watch.skipIncludeEd) continue;
      } else if (type === 'recap') {
        if (watch.skipIncludeRecap === false) continue;
      }
      const start = Number(s.startTime) * 1000;
      const end = Number(s.endTime) * 1000;
      if (pos >= start - 2000 && pos <= end) return s;
    }
    return null;
  }

  function labelForSkip(s) {
    const t = String(s.type || '').toLowerCase();
    if (t === 'ed' || t === 'ending') return 'Ending';
    if (t === 'recap') return 'Recap';
    return 'Sigla';
  }

  function activateActiveSkip(s) {
    if (!s) return;
    const key = s.startTime + ':' + s.endTime + ':' + s.type;
    if (skipUsed.has(key)) return;
    const v = video();
    const dur = Number(v.duration) * 1000 || 0;
    const max = dur > 3000 ? dur - 2000 : dur;
    v.currentTime = Math.max(Number(v.currentTime) * 1000, Math.min(max, Number(s.endTime) * 1000)) / 1000;
    skipUsed.add(key);
    const label = labelForSkip(s);
    pulse('⏭  ' + label + ' saltata' + (label === 'Ending' ? '' : ''));
  }

  function updateFloatingSkip() {
    if (!active) return;
    const watch = AS.state.watch || {};
    if (watch.skipMode === 'off') { $('#btnFloatingSkip').classList.add('hidden'); floatingSkip = null; return; }
    const v = video();
    const pos = Number(v.currentTime) * 1000;
    const s = activeSkipForPosition(pos);
    const manualActive = pos < (Number(v.duration) * 1000 - 5000);
    if (watch.skipMode === 'button' && s) {
      floatingSkip = s;
      const label = labelForSkip(s);
      const btn = $('#btnFloatingSkip');
      btn.textContent = 'OK  ·  ' + label + '  ⏭';
      btn.classList.remove('hidden');
    } else if (watch.skipMode === 'auto' && s) {
      activateActiveSkip(s);
    } else {
      $('#btnFloatingSkip').classList.add('hidden');
      floatingSkip = null;
    }
  }

  async function openNextEpisode(manual) {
    if (nextRequest) return;
    nextRequest = true;
    $('#overlayNext').classList.remove('hidden');
    $('#nextTitle').textContent = manual ? 'Episodio successivo' : 'Fine episodio';
    $('#nextSub').textContent = manual ? 'Caricamento…' : 'Cerco il prossimo episodio…';
    $('#nextHint').textContent = manual ? 'Indietro: annulla' : 'OK: avvia subito · Indietro: annulla';
    try {
      const next = await api.playerNextEpisode(request.animeId, request.episodeId, request.language);
      if (!next) {
        $('#overlayNext').classList.add('hidden');
        nextRequest = null;
        AS.toast('Nessun episodio successivo');
        return;
      }
      const track = AS.trackFor(next, request.language);
      if (!track) throw new Error('Traccia non disponibile');
      const renditions = await api.renditions(next.id, track.id);
      if (!renditions || renditions.length === 0) throw new Error('nessuna resa');
      const pref = (AS.state.watch && AS.state.watch.defaultQuality) || 'auto';
      const picked = AS.pickPreferred(renditions, pref);
      const resolved = await api.resolve(track.id, picked.quality);
      if (!resolved) throw new Error('errore di rete');
      $('#nextTitle').textContent = 'Prossimo episodio · Ep ' + (next.number || '');
      let seconds = AUTO_PLAY_SECONDS;
      $('#nextSub').textContent = 'Inizio tra ' + seconds + 's';
      $('#nextHint').textContent = 'OK: avvia ora · Indietro: annulla';
      clearInterval(timer);
      timer = setInterval(() => {
        seconds--;
        $('#nextSub').textContent = 'Inizio tra ' + Math.max(0, seconds) + 's';
        if (seconds <= 0) startNext(next, track, picked, resolved);
      }, 1000);
    } catch (e) {
      $('#overlayNext').classList.add('hidden');
      nextRequest = null;
      AS.toast('Avvio non riuscito: ' + (AS.cleanError(e) || 'errore di rete'));
    }
  }

  function startNext(next, track, rendition, stream) {
    clearInterval(timer);
    timer = null;
    $('#overlayNext').classList.add('hidden');
    request = {
      ...request,
      episodeId: next.id,
      episodeNumber: next.number,
      videoId: track.id,
      language: track.language,
      rendition,
      stream,
    };
    loadStream(stream, true);
  }

  function loadStream(stream, resetSkip) {
    const v = video();
    if (resetSkip) { skipFetched = false; skipTimes = []; skipUsed = new Set(); }
    v.src = stream.url;
    $('#pTitle').textContent = request.title || '';
    $('#pSub').textContent = 'Ep ' + (request.episodeNumber || '') + '  ·  ' + AS.langLabel(request.language);
    $('#pQualityLabel').textContent = request.rendition ? request.rendition.quality + 'p' : 'Auto';
    v.load();
    v.play().catch(() => {});
  }

  function open(req, opts) {
    if (active) leave(false);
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
    errorCount = 0;
    pendingSeek = null;
    pendingPosition = req.positionMs && req.positionMs > 5000 ? req.positionMs : null;
    nextRequest = null;
    skipFetched = false;
    skipTimes = [];
    skipUsed = new Set();
    floatingSkip = null;
    $('#overlayNext').classList.add('hidden');
    loadStream(req.stream, true);
    showOverlay();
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
      request.rendition = r;
      request.stream = stream;
      $('#pQualityLabel').textContent = r.quality + 'p';
      loadStream(stream, false);
      video().addEventListener('loadedmetadata', () => { video().currentTime = pos; }, { once: true });
      pulse(r.quality + 'p');
    } catch (e) { AS.toast('Cambio qualità non riuscito: ' + (AS.cleanError(e) || 'errore')); }
  }

  function leave(restoreDetail) {
    if (!active) return;
    clearInterval(timer);
    clearTimeout(saveTimer);
    clearTimeout(hideTimer);
    clearTimeout(cursorTimer);
    clearTimeout(watchdogTimer);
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
    if (e.key.toLowerCase() === 'm') { e.preventDefault(); video().muted = !video().muted; pulse(video().muted ? 'Volume 0%' : 'Volume ' + Math.round(video().volume * 100) + '%'); return true; }
    return false;
  }
  function startNextIfReady() {
    if (nextRequest) {
      // The countdown timer is tied to a resolved next stream; timer handler already owns start.
      clearInterval(timer);
      const sub = $('#nextSub').textContent;
      if (/Inizio tra/.test(sub)) {
        // No cached start closure in this fallback; leave the countdown running.
      }
    }
  }

  function onWheel(e) {
    if (!active) return;
    const dx = Number(e.deltaX) || 0;
    const dy = Number(e.deltaY) || 0;
    if (e.shiftKey || Math.abs(dx) > Math.abs(dy)) seekBy(dx || (dy > 0 ? 10000 : -10000));
    else changeVolume(dy > 0 ? -0.05 : 0.05);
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
      updateFloatingSkip();
      if (AS.state.watch && AS.state.watch.skipMode === 'auto') {
        const s = activeSkipForPosition(Number(v.currentTime) * 1000);
        if (s) activateActiveSkip(s);
      }
    });
    v.addEventListener('play', () => { $('#iconPlay').classList.add('hidden'); $('#iconPause').classList.remove('hidden'); });
    v.addEventListener('pause', () => { $('#iconPlay').classList.remove('hidden'); $('#iconPause').classList.add('hidden'); });
    v.addEventListener('ended', () => {
      if (request) api.complete(request.episodeId).catch(() => {});
      openNextEpisode(false);
    });
    v.addEventListener('error', () => {
      const code = v.error ? v.error.code : '';
      if (errorCount++ === 0 && pendingSeek === null) {
        AS.toast('Indirizzo scaduto o stream non valido: lo rinnovo…');
        retryStream();
      } else AS.toast(code ? 'Riproduzione non riuscita (' + code + ')' : 'Riproduzione non riuscita');
    });
    v.addEventListener('click', togglePlay);
    $('#player').addEventListener('mousemove', showOverlay);
    $('#player').addEventListener('mousemove', revealCursor);
    $('#player').addEventListener('pointerdown', revealCursor);
    $('#btnPlayPause').addEventListener('click', togglePlay);
    $('#btnRewind').addEventListener('click', () => seekBy(-SEEK_STEP_MS));
    $('#btnForward').addEventListener('click', () => seekBy(SEEK_STEP_MS));
    $('#btnNextEpisode').addEventListener('click', () => openNextEpisode(true));
    $('#btnQuality').addEventListener('click', qualitySwitch);
    $('#btnFullscreen').addEventListener('click', toggleFullscreen);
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
    $('#seekBar').addEventListener('pointerup', endPointerScrub);
    $('#seekBar').addEventListener('pointercancel', endPointerScrub);
    document.addEventListener('fullscreenchange', updateFullscreenButton);
    updateFullscreenButton();
  }

  async function retryStream() {
    if (!request) return;
    try {
      const pos = pendingSeek !== null ? pendingSeek : (video().currentTime * 1000);
      const stream = await api.resolve(request.videoId, request.rendition.quality);
      pendingSeek = pos;
      request.stream = stream;
      video().src = stream.url;
      video().load();
      video().addEventListener('loadedmetadata', () => { video().currentTime = pos / 1000; }, { once: true });
    } catch (e) { leave(true); AS.toast('Avvio non riuscito: ' + (AS.cleanError(e) || 'errore di rete')); }
  }

  AS.player = { open, isActive: () => active, onKeyDown, onKeyUp: () => false, onWheel, leave: () => leave(true), initEvents };
})();
