'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;
  const esc = AS.esc;

  let built = false;
  let record = null;
  let entry = null;
  let episodes = [];
  let edition = null;
  let editions = [];
  let busy = false;
  let lastScrollLoad = 0;
  let originTab = 'home';
  let originFocus = null;
  let seasonLoadToken = 0;
  let episodeFilter = 'all';
  let episodeQuery = '';

  function build() {
    const view = $('#view-detail');
    if (!view) return;
    view.innerHTML =
      '<div id="detailScroll">' +
        '<div id="detailBanner" class="detail-banner"><img id="detailBannerImg" alt="" /><div class="detail-banner-shade"></div><button id="detailBack" class="detail-back focusable" type="button" aria-label="Torna indietro"><svg class="ui-icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="m14.5 6-6 6 6 6" /></svg> Indietro</button></div>' +
        '<div id="detailHead" class="detail-head">' +
          '<div id="detailPoster" class="detail-poster"><img id="detailPosterImg" alt="" /></div>' +
          '<div class="detail-info">' +
            '<div id="detailTitle" class="detail-title"></div>' +
            '<div id="detailMeta" class="detail-meta"></div>' +
            '<div id="detailGenres" class="detail-genres"></div>' +
            '<div id="detailPlot" class="detail-plot"></div>' +
            '<div class="detail-actions">' +
              '<button id="detailWatch" class="btn-watch focusable" type="button">Continua</button>' +
              '<button id="detailStatus" class="btn btn-ghost focusable" type="button">Aggiungi alla lista</button>' +
              '<div id="detailStatusText" class="detail-status"></div>' +
            '</div>' +
          '</div>' +
        '</div>' +
        '<div id="detailEditionRow" class="detail-editions hidden">' +
          '<button id="detailChipDub" class="chip focusable" type="button" aria-pressed="false">Doppiati</button>' +
          '<button id="detailChipSub" class="chip focusable" type="button" aria-pressed="false">Sottotitolati</button>' +
        '</div>' +
        '<div id="detailSeasons" class="detail-seasons hidden">' +
          '<div class="season-heading"><span>La saga</span><span id="detailSeasonStatus" class="detail-season-status"></span>' +
            '<div class="season-arrows"><button id="seasonPrev" class="season-arrow focusable" type="button" aria-label="Stagioni precedenti"><svg class="ui-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="m14.5 6-6 6 6 6" /></svg></button>' +
            '<button id="seasonNext" class="season-arrow focusable" type="button" aria-label="Stagioni successive"><svg class="ui-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="m9.5 6 6 6-6 6" /></svg></button></div></div>' +
          '<div id="detailSeasonTrack" class="detail-season-track"></div>' +
        '</div>' +
        '<div class="episode-panel-head"><div><span class="episode-kicker">IL TUO PROSSIMO PASSO</span>' +
          '<h2>Episodi</h2><span id="episodeSummary" class="episode-summary"></span></div>' +
          '<input id="episodeSearch" class="input episode-search focusable" type="search" placeholder="Cerca numero…" aria-label="Cerca episodio per numero" />' +
        '</div>' +
        '<div id="episodeFilters" class="episode-filters">' +
          '<button class="chip focusable selected" type="button" data-episode-filter="all">Tutti</button>' +
          '<button class="chip focusable" type="button" data-episode-filter="unwatched">Da guardare</button>' +
          '<button class="chip focusable" type="button" data-episode-filter="watched">Visti</button>' +
        '</div>' +
        '<div class="detail-grid-wrap">' +
          '<div id="epGrid" class="ep-grid"></div>' +
          '<div id="overlayProgress" class="busy-overlay hidden" tabindex="0"><span class="busy-spinner"></span><span id="overlayProgressText" class="busy-text"></span></div>' +
          '<div id="detailError" class="detail-error hidden"><div id="detailErrorText" class="detail-error-text"></div><button id="detailRetry" class="btn btn-primary focusable" type="button">Riprova</button></div>' +
        '</div>' +
      '</div>';
    $('#detailBack').addEventListener('click', close);
    $('#detailChipDub').addEventListener('click', () => setEdition('ita'));
    $('#detailChipSub').addEventListener('click', () => setEdition(editions.find((x) => x !== 'ita') || 'jpn'));
    $('#detailStatus').addEventListener('click', openStatusDialog);
    $('#detailWatch').addEventListener('click', () => watchRecord());
    $('#seasonPrev').addEventListener('click', () => scrollSeasons(-1));
    $('#seasonNext').addEventListener('click', () => scrollSeasons(1));
    $('#episodeSearch').addEventListener('input', (event) => {
      episodeQuery = event.currentTarget.value.trim().toLowerCase();
      renderEpisodes();
    });
    $('#episodeFilters').addEventListener('click', (event) => {
      const button = event.target.closest('[data-episode-filter]');
      if (button) setEpisodeFilter(button.getAttribute('data-episode-filter'));
    });
    $('#detailSeasonTrack').addEventListener('click', (event) => {
      const button = event.target.closest('.season-card');
      if (button && button.getAttribute('data-current') !== 'true') {
        const selected = seasonRecords[Number(button.getAttribute('data-season-index'))];
        if (selected) openSeason(selected);
      }
    });
    $('#detailRetry').addEventListener('click', retryDetail);
    $('#detailScroll').addEventListener('scroll', () => onScroll(false));
    $('#epGrid').addEventListener('click', (e) => {
      const el = e.target.closest('.ep');
      if (el) episodeClicked(Number(el.getAttribute('data-episode-id')));
    });
    built = true;
  }

  function flatten() {
    const seen = new Set();
    const out = [];
    const blocks = entry && Array.isArray(entry.blocks) ? [...entry.blocks].sort((a, b) => a.start - b.start) : [];
    for (const block of blocks) for (const ep of block.episodes || []) if (!seen.has(ep.id)) { seen.add(ep.id); out.push(ep); }
    episodes = out;
  }

  function setupEdition() {
    const langs = new Set();
    for (const ep of episodes) for (const v of ep.videos || []) if (v.language) langs.add(String(v.language).toLowerCase());
    editions = [...langs];
    const hasIta = langs.has('ita');
    const chipRow = $('#detailEditionRow');
    chipRow.classList.toggle('hidden', editions.length <= 1);
    if (!hasIta) edition = editions.find((x) => x !== 'ita') || editions[0] || null;
    else if (edition && langs.has(edition)) edition = edition;
    else edition = 'ita';
    $('#detailChipDub').classList.toggle('selected', edition === 'ita');
    $('#detailChipSub').classList.toggle('selected', edition !== 'ita');
    $('#detailChipDub').setAttribute('aria-pressed', edition === 'ita' ? 'true' : 'false');
    $('#detailChipSub').setAttribute('aria-pressed', edition !== 'ita' ? 'true' : 'false');
  }

  function setEdition(lang) {
    if (!editions.includes(lang)) return;
    edition = lang;
    $('#detailChipDub').classList.toggle('selected', edition === 'ita');
    $('#detailChipSub').classList.toggle('selected', edition !== 'ita');
    $('#detailChipDub').setAttribute('aria-pressed', edition === 'ita' ? 'true' : 'false');
    $('#detailChipSub').setAttribute('aria-pressed', edition !== 'ita' ? 'true' : 'false');
    renderEpisodes();
  }

  function renderEpisodes() {
    const grid = $('#epGrid');
    if (!grid) return;
    const snap = AS.state.watch || {};
    const watched = new Set(Array.isArray(snap.watched) ? snap.watched.map(Number) : []);
    const cont = Array.isArray(snap.continue) ? snap.continue : [];
    const watchedCount = episodes.filter((ep) => watched.has(Number(ep.id))).length;
    const currentCount = entry && Number(entry.total) > 0 ? Number(entry.total) : episodes.length;
    const remainingCount = Math.max(0, episodes.length - watchedCount);
    $('#episodeSummary').textContent = episodes.length < currentCount
      ? episodes.length + ' episodi caricati · ' + currentCount + ' totali'
      : currentCount + ' episodi';
    const filtered = episodes.filter((ep) => {
      const isWatched = watched.has(Number(ep.id));
      if (episodeFilter === 'watched' && !isWatched) return false;
      if (episodeFilter === 'unwatched' && isWatched) return false;
      return !episodeQuery || String(ep.number || '').toLowerCase().includes(episodeQuery);
    });
    const filters = $('#episodeFilters');
    for (const button of filters.querySelectorAll('[data-episode-filter]')) {
      const filter = button.getAttribute('data-episode-filter');
      button.classList.toggle('selected', filter === episodeFilter);
      if (filter === 'all') button.textContent = 'Tutti · ' + episodes.length;
      else if (filter === 'watched') button.textContent = 'Visti · ' + watchedCount;
      else button.textContent = 'Da guardare · ' + remainingCount;
    }
    grid.innerHTML = filtered.map((ep) => {
      const track = AS.trackFor(ep, edition);
      const isWatched = watched.has(Number(ep.id));
      const isInProgress = cont.some((x) => Number(x.episodeId) === Number(ep.id));
      const num = String(ep.number || '').trim();
      const status = isWatched ? 'Visto' : isInProgress ? 'Riprendi' : track ? 'Disponibile' : 'Non disponibile';
      return '<button type="button" class="ep focusable' + (isWatched ? ' watched' : '') +
        (isInProgress ? ' in-progress' : '') + (!track ? ' unavailable' : '') +
        '" data-episode-id="' + esc(ep.id) + '"' + (!track ? ' disabled' : '') +
        ' aria-label="Episodio ' + esc(num || '?') + ' · ' + esc(status) + '">' +
        '<span class="ep-num">' + esc(num || '?') + '</span>' +
        '<span class="ep-state">' + esc(status) + '</span>' +
        (track ? '<span class="ep-lang">' + esc(AS.langLabel(track.language)) + '</span>' : '') +
        '</button>';
    }).join('') || '<div class="episode-empty">Nessun episodio corrisponde a questi filtri.</div>';
  }

  function setEpisodeFilter(filter) {
    if (!['all', 'unwatched', 'watched'].includes(filter)) return;
    episodeFilter = filter;
    renderEpisodes();
  }

  function renderCachedStatus(status) {
    $('#detailStatusText').textContent = status || '';
  }

  async function open(rec) {
    if (!built) build();
    originTab = AS.state.tab || 'home';
    originFocus = document.activeElement && document.activeElement !== document.body ? document.activeElement : null;
    record = AS.rememberRecord(rec && rec.title ? rec : (rec && AS.records.get(Number(rec.id))) || rec);
    if (!record) return;
    const immediateTitle = $('#detailTitle');
    if (immediateTitle) immediateTitle.textContent = record.title || '';
    entry = null;
    episodes = [];
    edition = null;
    episodeFilter = 'all';
    episodeQuery = '';
    if ($('#episodeSearch')) $('#episodeSearch').value = '';
    seasonLoadToken++;
    AS.state.view = 'detail';
    $('#topbar').classList.remove('hidden');
    $('#view-detail').classList.remove('hidden');
    for (const v of $$('.tabbed')) v.classList.add('hidden');
    $('#view-home').classList.add('hidden');
    $('#detailTitle').textContent = record.title || '';
    $('#detailMeta').textContent = AS.metaLine(record);
    $('#detailGenres').textContent = Array.isArray(record.genres) ? record.genres.join('  ·  ') : '';
    $('#detailPlot').textContent = record.plot || '';
    loadSeasonStrip(record);
    $('#detailPosterImg').src = record.posterUrl || '';
    const bannerImg = $('#detailBannerImg');
    if (record.bannerUrl) bannerImg.src = record.bannerUrl;
    else bannerImg.removeAttribute('src');
    $('#detailScroll').scrollTop = 0;
    $('#epGrid').innerHTML = '';
    $('#detailError').classList.add('hidden');
    showBusy('Caricamento episodi…');
    try {
      const page = await Promise.race([
        api.episodePage(record.id, 1),
        new Promise((resolve) => setTimeout(() => resolve(null), 8000)),
      ]);
      const direct = page && Array.isArray(page.episodes) ? page.episodes : [];
      if (direct.length > 0) {
        entry = { animeId: record.id, record, total: page.total || direct.length, tabSize: page.tabSize || Math.max(direct.length, 1), blocks: [{ start: 1, episodes: direct }] };
        episodes = direct;
        setupEdition();
        renderEpisodes();
        $('#detailError').classList.add('hidden');
      } else {
        showDetailError('Nessun episodio disponibile per questo anime.');
      }
    } catch (e) {
      showDetailError('Impossibile caricare gli episodi.\n' + (AS.cleanError(e) || 'Errore di rete'));
    } finally {
      hideBusy();
      AS.focusElement($('#detailWatch'));
    }
    // SWR cache work stays behind the immediately usable episode grid.
    Promise.resolve(api.detailCached(record.id)).then((cached) => {
      if (!cached || episodes.length > 0) return;
      entry = cached;
      flatten();
      setupEdition();
      renderEpisodes();
      renderCachedStatus('offline · dati in cache');
    }).catch(() => {});
    Promise.resolve(api.detailRevalidate(record)).then((result) => {
      if (!result || !result.entry) return;
      entry = result.entry;
      flatten();
      setupEdition();
      renderEpisodes();
      if (result.tailFailed) renderCachedStatus('altri episodi non caricati · scorri per riprovare');
      else renderCachedStatus(entry && entry.blocks && entry.blocks.length ? '' : 'aggiornamento non riuscito · riapri la scheda per riprovare');
    }).catch(() => {
      if (episodes.length === 0) showDetailError('aggiornamento non riuscito · riapri la scheda per riprovare');
    });
  }

  let seasonRecords = [];

  function scrollSeasons(direction) {
    const track = $('#detailSeasonTrack');
    if (track) track.scrollBy({ left: direction * Math.max(track.clientWidth * 0.75, 240), behavior: 'smooth' });
  }

  function renderSeasonStrip(record, related) {
    const strip = $('#detailSeasons');
    const status = $('#detailSeasonStatus');
    const track = $('#detailSeasonTrack');
    const prequels = related.filter((item) => item.relationType === 'PREQUEL');
    const sequels = related.filter((item) => item.relationType === 'SEQUEL');
    const yearOf = (item) => Number(item.seasonYear || item.year) || 0;
    prequels.sort((a, b) => (yearOf(a) || Infinity) - (yearOf(b) || Infinity));
    sequels.sort((a, b) => (yearOf(a) || Infinity) - (yearOf(b) || Infinity));
    seasonRecords = [
      ...prequels,
      { id: record.id, title: record.title, year: Number(record.year) || 0, record, current: true },
      ...sequels,
    ];
    status.textContent = '';
    strip.classList.remove('hidden');
    track.innerHTML = seasonRecords.map((season, index) => {
      const label = season.current ? 'Stai guardando' : 'Stagione ' + (index + 1);
      const year = Number(season.seasonYear || season.year) || 0;
      return '<button type="button" class="season-card focusable' + (season.current ? ' current' : '') +
        '" data-season-index="' + index + '" data-current="' + (season.current ? 'true' : 'false') + '"' +
        (season.current ? ' disabled aria-current="true"' : '') + '>' +
        '<span class="season-card-label">' + esc(label) + '</span><span class="season-card-title">' +
        esc(season.title) + '</span>' + (year ? '<span class="season-card-year">' + esc(year) + '</span>' : '') +
        '</button>';
    }).join('');
  }

  async function loadSeasonStrip(currentRecord) {
    const strip = $('#detailSeasons');
    const status = $('#detailSeasonStatus');
    const track = $('#detailSeasonTrack');
    const token = ++seasonLoadToken;
    seasonRecords = [];
    track.innerHTML = '';
    if (!(Number(currentRecord.anilistId) > 0)) {
      strip.classList.add('hidden');
      return;
    }
    strip.classList.remove('hidden');
    status.textContent = 'Caricamento stagioni…';
    try {
      const related = await api.animeSeasons(currentRecord.anilistId);
      if (token !== seasonLoadToken || record !== currentRecord) return;
      if (!Array.isArray(related) || related.length === 0) {
        strip.classList.add('hidden');
        return;
      }
      renderSeasonStrip(currentRecord, related);
    } catch (error) {
      if (token !== seasonLoadToken || record !== currentRecord) return;
      status.textContent = 'Stagioni non disponibili';
      track.innerHTML = '';
    }
  }

  async function openSeason(season) {
    const titles = [season.title].filter(Boolean);
    try {
      for (const title of titles) {
        const page = await api.archive({ query: title, page: 1 });
        const items = Array.isArray(page && page.items) ? page.items : [];
        const match = (Number(season.malId) > 0 && items.find((item) => Number(item.malId) === Number(season.malId))) ||
          items.find((item) => String(item.title || '').trim().toLowerCase() === String(title).trim().toLowerCase());
        if (match) {
          AS.detail.open(match);
          return;
        }
      }
      AS.toast('Questa stagione non è presente nel catalogo');
    } catch (error) {
      AS.toast('Impossibile aprire la stagione: ' + (AS.cleanError(error) || 'errore di rete'));
    }
  }

  function showBusy(text) { busy = true; $('#overlayProgressText').textContent = text || ''; $('#overlayProgress').classList.remove('hidden'); }
  function hideBusy() { busy = false; $('#overlayProgress').classList.add('hidden'); }
  function showDetailError(text) { $('#detailErrorText').textContent = text; $('#detailError').classList.remove('hidden'); AS.focusElement($('#detailRetry')); }
  async function retryDetail() {
    if (!record) return;
    showBusy('Riprovo…');
    try {
      const result = await api.detailRevalidate(record);
      if (result && result.entry) { entry = result.entry; flatten(); setupEdition(); renderEpisodes(); $('#detailError').classList.add('hidden'); }
      else showDetailError('Nessun episodio disponibile per questo anime.');
    } catch (e) { showDetailError('Impossibile caricare gli episodi.\n' + (AS.cleanError(e) || 'Errore di rete')); }
    finally { hideBusy(); }
  }

  async function onScroll(fromWheel) {
    if (!record || !entry || busy) return;
    if (!AS.nearBottom($('#detailScroll'), 320)) return;
    const now = Date.now();
    if (now - lastScrollLoad < 350) return;
    lastScrollLoad = now;
    const tab = Math.max(Number(entry.tabSize) || 120, 1);
    const loaded = new Set(entry.blocks.map((b) => b.start));
    let next = null;
    for (let start = 1; start <= entry.total; start += tab) if (!loaded.has(start)) { next = start; break; }
    if (next === null) return;
    showBusy('Caricamento episodi…');
    try { entry = await api.detailLoadBlock(record.id, next); flatten(); setupEdition(); renderEpisodes(); renderCachedStatus(''); }
    catch (e) { renderCachedStatus('altri episodi non caricati · scorri per riprovare'); AS.toast(AS.cleanError(e) || 'Errore di rete'); }
    finally { hideBusy(); }
  }

  async function watchRecord() {
    if (!record) return;
    if (episodes.length === 0) { retryDetail(); return; }
    const snap = AS.state.watch || {};
    const cont = Array.isArray(snap.continue) ? snap.continue : [];
    const watched = new Set(Array.isArray(snap.watched) ? snap.watched : []);
    const mine = cont.filter((x) => Number(x.animeId) === Number(record.id));
    const ep = mine.length ? episodes.find((x) => Number(x.id) === Number(mine[0].episodeId)) : null;
    const target = ep || episodes.find((x) => !watched.has(Number(x.id))) || episodes[0];
    if (target) episodeClicked(Number(target.id));
  }

  async function episodeClicked(episodeId) {
    if (busy) return;
    const ep = episodes.find((x) => Number(x.id) === episodeId);
    const track = ep && AS.trackFor(ep, edition);
    if (!ep || !track) { AS.toast('Nessun episodio disponibile'); return; }
    showBusy('Recupero qualità…');
    try {
      const renditions = await api.renditions(ep.id, track.id);
      hideBusy();
      if (!renditions || renditions.length === 0) { AS.toast('Qualità non disponibili: nessuna resa'); return; }
      const pref = (AS.state.watch && AS.state.watch.defaultQuality) || 'auto';
      const fixed = AS.preferenceNumber(pref);
      const chosen = fixed !== null ? AS.pickPreferred(renditions, pref) : null;
      if (chosen) resolveAndPlay(ep, track, chosen);
      else openQualityDialog(ep, track, renditions);
    } catch (e) { hideBusy(); AS.toast('Qualità non disponibili: ' + (AS.cleanError(e) || 'nessuna resa')); }
  }

  function openQualityDialog(ep, track, renditions) {
    const items = AS.orderForDialog(renditions, 'auto').map((r) => ({
      label: r.quality + 'p  ·  ' + AS.sizeMb(r.sizeKb),
      primary: false,
      onClick: () => resolveAndPlay(ep, track, r),
    }));
    AS.openDialog({
      title: 'Qualità · Ep ' + (ep.number || ''),
      items,
      actions: [{ label: 'Annulla', cancel: true }],
    });
  }

  async function resolveAndPlay(ep, track, rendition) {
    showBusy('Avvio dello streaming…');
    try {
      const stream = await api.resolve(track.id, rendition.quality);
      if (!stream) throw new Error('errore di rete');
      hideBusy();
      AS.player.open({
        animeId: record.id,
        malId: record.malId,
        episodeCount: record.episodeCount,
        record,
        episodeId: ep.id,
        episodeNumber: ep.number,
        language: track.language,
        videoId: track.id,
        rendition,
        stream,
        title: record.title,
        posterUrl: record.posterUrl,
      }, { fromDetail: true });
    } catch (e) { hideBusy(); AS.toast('Avvio non riuscito: ' + (AS.cleanError(e) || 'errore di rete')); }
  }

  function openStatusDialog() {
    if (!record) return;
    const snap = AS.state.watch || {};
    const found = (snap.savedAnime || []).find((x) => Number(x.animeId) === Number(record.id));
    const status = found ? found.status : null;
    AS.openDialog({
      title: 'Gestisci anime',
      items: [
        { label: 'Da vedere', primary: status === 'plan', onClick: () => setStatus('plan') },
        { label: 'In visione', primary: status === 'watching', onClick: () => setStatus('watching') },
        { label: 'Completato', primary: status === 'completed', onClick: () => setStatus('completed') },
        ...(status ? [{ label: 'Rimuovi dalla lista', danger: true, onClick: () => setStatus('removed') }] : []),
        ...((snap.continue || []).some((x) => Number(x.animeId) === Number(record.id)) ? [{ label: 'Rimuovi da «Continua a guardare»', danger: true, onClick: removeContinue }] : []),
      ],
      actions: [{ label: 'Annulla', cancel: true }],
    });
  }

  async function setStatus(status) {
    try {
      const snap = await api.setAnimeStatus(record, status);
      AS.applyWatch(snap);
      AS.toast(status === 'removed' ? 'Rimosso dalla lista' : 'Salvato in «' + ({ plan: 'Da vedere', watching: 'In visione', completed: 'Completato' }[status]) + '»');
    } catch (e) { AS.toast('Operazione non riuscita'); }
  }
  async function removeContinue() {
    try { await api.removeContinueByAnime(record.id); AS.toast('Rimosso da «Continua a guardare»'); }
    catch (e) { AS.toast('Operazione non riuscita'); }
  }

  function close() {
    if (AS.state.view !== 'detail') return;
    AS.state.view = originTab;
    $('#view-detail').classList.add('hidden');
    $('#topbar').classList.remove('hidden');
    if (AS.showTab) AS.showTab(originTab);
    if (originFocus && originFocus.isConnected && AS.isVisible(originFocus)) AS.focusElement(originFocus);
  }
  function refreshWatchMarks() { renderEpisodes(); }
  AS.detail = { open, close, refreshWatchMarks, onScroll, focusInitial: () => AS.focusElement($('#detailWatch')) };
})();
