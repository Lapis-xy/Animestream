/* AnimeStream desktop renderer: plain DOM, no framework. All network calls go through
 * the preload bridge (window.anime) into the main process; the renderer itself makes
 * no HTTP requests except loading images and the <video> stream, both kept in memory
 * by the non-persistent session. */
(() => {
  'use strict';

  const api = window.anime;
  const $ = (sel, root = document) => root.querySelector(sel);
  const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));

  // ------------------------------------------------------------------ helpers

  const ESC_MAP = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  const esc = (v) => String(v == null ? '' : v).replace(/[&<>"']/g, (c) => ESC_MAP[c]);

  function cleanError(e) {
    const raw = e && e.message ? e.message : String(e || 'errore');
    return raw
      .replace(/^Error invoking remote method '[^']+':\s*(Error:\s*)?/, '')
      .replace(/^Error:\s*/, '');
  }

  function typeLabel(type) {
    switch (String(type || '').toLowerCase()) {
      case 'tv': return 'TV';
      case 'movie': return 'Film';
      case 'ova': return 'OVA';
      case 'special': return 'Special';
      case 'ona': return 'ONA';
      case '': return '';
      default: return String(type).toUpperCase();
    }
  }

  function metaLine(r) {
    const parts = [];
    const tl = typeLabel(r.type);
    if (tl) parts.push(tl);
    const statuses = r.statuses || [];
    if (statuses.includes('ongoing')) parts.push('In corso');
    else if (statuses.includes('completed')) parts.push('Concluso');
    if (r.year) parts.push(r.year);
    if (r.score && r.score !== '0') parts.push('★ ' + r.score);
    if (r.episodeCount > 0) parts.push(r.episodeCount + ' ep');
    if ((r.languages || []).includes('ita')) parts.push('DUB');
    return parts.join('  ·  ');
  }

  function langLabel(lang) {
    switch (String(lang || '').toLowerCase()) {
      case 'ita': return 'ITA';
      case 'jpn': return 'JPN';
      case 'chn': return 'CHN';
      case '': return '';
      default: return String(lang).toUpperCase();
    }
  }

  function formatDuration(ms) {
    if (!(ms > 0)) return '0:00';
    const total = Math.floor(ms / 1000);
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    const ss = String(s).padStart(2, '0');
    return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`;
  }

  function sizeMb(sizeKb) {
    const kb = Number(sizeKb) || 0;
    if (kb <= 0) return '';
    if (kb >= 1024) return `${Math.round(kb / 1024)} MB`;
    return `${kb} KB`;
  }

  // Quality policy (same rules as desktop/src/api.js and the Android client).
  function preferenceNumber(preference) {
    const cleaned = String(preference || '').trim().toLowerCase().replace(/p$/, '');
    if (!cleaned || cleaned === 'auto') return null;
    const n = parseInt(cleaned, 10);
    return Number.isFinite(n) ? n : null;
  }

  function orderForDialog(renditions, preference) {
    const sorted = [...(renditions || [])].sort((a, b) => b.quality - a.quality);
    const wanted = preferenceNumber(preference);
    if (wanted === null) return sorted;
    const preferred = sorted.find((r) => r.quality === wanted);
    if (!preferred) return sorted;
    return [preferred, ...sorted.filter((r) => r.quality !== wanted)];
  }

  function trackFor(episode, edition) {
    if (edition) return episode.videos.find((v) => v.language === edition) || null;
    for (const wanted of ['ita', 'jpn']) {
      const t = episode.videos.find((v) => v.language === wanted);
      if (t) return t;
    }
    return episode.videos[0] || null;
  }

  let toastTimer = null;
  function toast(text, ms = 2600) {
    const t = $('#toast');
    t.textContent = text;
    t.classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.add('hidden'), ms);
  }

  // ------------------------------------------------------------------ state

  const HOME_ROWS = [
    { key: 'trending', title: 'Di tendenza', opts: { sortBy: 'members' } },
    { key: 'latest', title: 'Ultimi aggiunti', opts: { sortBy: 'latest' } },
    { key: 'dub', title: 'Doppiati in italiano', opts: { language: 'ita', sortBy: 'members' } },
    { key: 'ongoing', title: 'In corso', opts: { status: 'ongoing', sortBy: 'members' } },
  ];

  const state = {
    tab: 'home',
    view: 'home',
    info: null,
    watch: { continue: [], watched: [], defaultQuality: 'auto' },
    home: { loaded: false, dom: {}, trending: [], heroIndex: 0, heroTrailer: null, heroToken: 0 },
    search: { query: '', filter: 'all', items: [], token: 0, loaded: false },
    detail: {
      record: null, episodes: [], options: [], edition: null, pairs: [], trailerId: null,
      token: 0, loading: false, error: null,
    },
    player: {
      active: false, req: null, retries: 0, lastSaved: 0, seeked: false,
      loaded: false, loadStartedAt: 0,
      returnTab: 'home', returnDetail: false, hideTimer: null, pulseTimer: null,
    },
    dialog: { open: false, previous: null },
  };

  const recordById = new Map();
  const continueByEpisode = new Map();
  const episodePairs = new Map();

  function remember(items) {
    for (const r of items || []) recordById.set(Number(r.id), r);
  }
  function rebuildContinueIndex() {
    continueByEpisode.clear();
    for (const e of state.watch.continue || []) continueByEpisode.set(Number(e.episodeId), e);
  }

  // ------------------------------------------------------------------ spatial focus

  function isVisible(el) {
    if (!el || !el.isConnected) return false;
    const style = getComputedStyle(el);
    if (style.visibility === 'hidden' || style.display === 'none') return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }

  function focusableIn(root = document) {
    return $$('.focusable', root).filter(isVisible);
  }

  function focusElement(el) {
    if (!el) return;
    el.focus({ preventScroll: true });
    el.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }

  function currentFocusable() {
    const a = document.activeElement;
    return a && a.classList && a.classList.contains('focusable') && isVisible(a) ? a : null;
  }

  function moveFocus(direction, origin = null) {
    let current = origin && isVisible(origin) ? origin : currentFocusable();
    if (!current) {
      const first = focusableIn()[0];
      if (first) focusElement(first);
      return;
    }
    const cr = current.getBoundingClientRect();
    const horizontal = direction === 'left' || direction === 'right';
    let best = null;
    let bestScore = Infinity;
    for (const el of focusableIn()) {
      if (el === current) continue;
      const r = el.getBoundingClientRect();
      let primary;
      let offAxis;
      if (horizontal) {
        primary = direction === 'right' ? r.left - cr.right : cr.left - r.right;
        if (primary < -8) continue;
        const overlap = Math.min(cr.bottom, r.bottom) - Math.max(cr.top, r.top);
        const dy = Math.abs((r.top + r.height / 2) - (cr.top + cr.height / 2));
        offAxis = overlap > 0 ? Math.abs((r.left + r.width / 2) - (cr.left + cr.width / 2)) * 0.02 : dy + 60;
      } else {
        primary = direction === 'down' ? r.top - cr.bottom : cr.top - r.bottom;
        if (primary < -8) continue;
        const overlap = Math.min(cr.right, r.right) - Math.max(cr.left, r.left);
        const dx = Math.abs((r.left + r.width / 2) - (cr.left + cr.width / 2));
        offAxis = overlap > 0 ? dx * 0.02 : dx + 60;
      }
      const score = Math.max(primary, 0) + offAxis * 2;
      if (score < bestScore) {
        bestScore = score;
        best = el;
      }
    }
    if (best) focusElement(best);
  }

  function focusFirstIn(root) {
    if (!root) return;
    const el = focusableIn(root)[0];
    if (el) focusElement(el);
  }

  function focusDefaultForView() {
    if (state.dialog.open || state.player.active) return;
    const view = state.view;
    if (view === 'home') {
      const w = $('#heroWatch');
      if (isVisible(w)) focusElement(w);
      else focusFirstIn($('#view-home'));
      return;
    }
    if (view === 'search') {
      const i = $('#searchInput');
      if (i) i.focus();
      return;
    }
    if (view === 'list') {
      focusFirstIn($('#view-list'));
      return;
    }
    if (view === 'settings') {
      const cur = state.watch.defaultQuality;
      const chip = $(`#qualityChips .chip[data-quality="${cur}"]`) || $('#qualityChips .chip');
      if (chip) focusElement(chip);
      return;
    }
    if (view === 'detail') {
      const w = $('#detailWatch');
      if (isVisible(w)) focusElement(w);
      else focusFirstIn($('#view-detail'));
    }
  }

  function ensureFocus() {
    const a = document.activeElement;
    if (!a || a === document.body || !a.isConnected || !isVisible(a)) focusDefaultForView();
  }

  // ------------------------------------------------------------------ dialog

  function openDialog({ title, sub = '', items }) {
    state.dialog.open = true;
    state.dialog.previous = document.activeElement;
    $('#dialogTitle').textContent = title;
    const body = $('#dialogBody');
    body.innerHTML = '';
    if (sub) {
      const s = document.createElement('div');
      s.className = 'dialog-sub mono';
      s.textContent = sub;
      body.appendChild(s);
    }
    for (const it of items) {
      const btn = document.createElement('button');
      btn.className = 'dialog-item focusable' + (it.primary ? ' primary' : '') + (it.cancel ? ' cancel' : '');
      btn.textContent = it.label;
      btn.addEventListener('click', () => {
        closeDialog(true);
        if (!it.cancel && it.onClick) it.onClick();
      });
      body.appendChild(btn);
    }
    $('#dialog').classList.remove('hidden');
    requestAnimationFrame(() => {
      const first = $('.dialog-item', body);
      if (first) first.focus();
    });
  }

  function closeDialog(restore = true) {
    state.dialog.open = false;
    $('#dialog').classList.add('hidden');
    $('#dialogBody').innerHTML = '';
    if (restore && state.dialog.previous && state.dialog.previous.isConnected && isVisible(state.dialog.previous)) {
      focusElement(state.dialog.previous);
    }
  }

  function handleDialogKey(ev) {
    const items = $$('.dialog-item', $('#dialog')).filter(isVisible);
    if (ev.key === 'Escape' || ev.key === 'Backspace') {
      ev.preventDefault();
      closeDialog(true);
      return;
    }
    if (ev.key === 'ArrowDown' || (ev.key === 'Tab' && !ev.shiftKey)) {
      ev.preventDefault();
      const i = items.indexOf(document.activeElement);
      focusElement(items[(i + 1 + items.length) % items.length] || items[0]);
      return;
    }
    if (ev.key === 'ArrowUp' || (ev.key === 'Tab' && ev.shiftKey)) {
      ev.preventDefault();
      const i = items.indexOf(document.activeElement);
      focusElement(items[(i - 1 + items.length) % items.length] || items[items.length - 1]);
    }
  }

  // ------------------------------------------------------------------ keyboard

  document.addEventListener('keydown', (ev) => {
    if (state.dialog.open) {
      handleDialogKey(ev);
      return;
    }
    if (state.player.active) {
      handlePlayerKey(ev);
      return;
    }
    const active = document.activeElement;
    const isText = active && (active.tagName === 'INPUT' || active.tagName === 'TEXTAREA');
    if (isText) {
      if (ev.key === 'Enter') {
        if (active.id === 'searchInput') {
          ev.preventDefault();
          doSearch();
        }
        return;
      }
      if (ev.key === 'Escape') {
        ev.preventDefault();
        active.blur();
        focusDefaultForView();
        return;
      }
      if (ev.key === 'ArrowDown') {
        ev.preventDefault();
        moveFocus('down', active);
      }
      return; // everything else belongs to the text field
    }
    switch (ev.key) {
      case 'ArrowLeft': ev.preventDefault(); moveFocus('left'); break;
      case 'ArrowRight': ev.preventDefault(); moveFocus('right'); break;
      case 'ArrowUp': ev.preventDefault(); moveFocus('up'); break;
      case 'ArrowDown': ev.preventDefault(); moveFocus('down'); break;
      case 'Enter': {
        const el = currentFocusable();
        if (el && el.tagName !== 'BUTTON' && el.tagName !== 'A' && el.tagName !== 'INPUT') {
          ev.preventDefault();
          el.click();
        }
        break;
      }
      case 'Escape':
      case 'Backspace': {
        ev.preventDefault();
        if (state.view === 'detail') showTab(state.tab);
        else if (state.tab !== 'home') showTab('home');
        break;
      }
      case 'Delete': {
        const el = currentFocusable();
        if (state.tab === 'list' && el && el.dataset && el.dataset.continueEpisode) {
          ev.preventDefault();
          removeContinueEntry(Number(el.dataset.continueEpisode));
        }
        break;
      }
      default: break;
    }
  });

  // ------------------------------------------------------------------ home

  function cardHtml(record) {
    const badgeType = typeLabel(record.type);
    return `<div class="card focusable" tabindex="0" role="button" data-id="${record.id}">
      <div class="poster">
        <img src="${esc(record.posterUrl)}" alt="" loading="lazy" referrerpolicy="no-referrer" />
        ${badgeType ? `<span class="badge badge-type">${esc(badgeType)}</span>` : ''}
        ${record.dubbed ? '<span class="badge badge-dub">DUB</span>' : ''}
        ${record.episodeCount > 0 ? `<span class="badge badge-ep">${record.episodeCount} ep</span>` : ''}
      </div>
      <div class="card-title">${esc(record.title)}</div>
    </div>`;
  }

  function buildHome() {
    $('#view-home').innerHTML = `
      <div class="page-scroll" id="homeScroll">
        <section class="hero" id="hero">
          <img class="hero-img" id="heroImg" alt="" referrerpolicy="no-referrer" />
          <div class="hero-scrim"></div>
          <div class="hero-pager">
            <button class="pager-btn focusable" id="heroPrev" aria-label="Precedente">‹</button>
            <span class="mono hero-dots" id="heroDots">– / –</span>
            <button class="pager-btn focusable" id="heroNext" aria-label="Successivo">›</button>
          </div>
          <div class="hero-content">
            <h1 class="hero-title" id="heroTitle">Caricamento…</h1>
            <div class="hero-meta mono" id="heroMeta"></div>
            <p class="hero-plot hidden" id="heroPlot"></p>
            <div class="hero-actions">
              <button class="btn btn-primary focusable" id="heroWatch">▶&nbsp; Guarda ora</button>
              <button class="btn btn-ghost focusable hidden" id="heroTrailer">Trailer</button>
            </div>
          </div>
        </section>
        <section class="row hidden" id="continueRow">
          <h2 class="row-title">Continua a guardare</h2>
          <div class="track" id="continueTrack"></div>
        </section>
        <div id="homeRows"></div>
      </div>`;
    $('#heroPrev').addEventListener('click', () => moveHero(-1));
    $('#heroNext').addEventListener('click', () => moveHero(1));
    $('#heroWatch').addEventListener('click', () => {
      const r = state.home.trending[state.home.heroIndex];
      if (r) openDetail(r);
    });
    $('#heroTrailer').addEventListener('click', () => {
      if (state.home.heroTrailer) api.openExternal('https://www.youtube.com/watch?v=' + state.home.heroTrailer);
    });
    const container = $('#homeRows');
    state.home.dom = {};
    for (const def of HOME_ROWS) {
      const sec = document.createElement('section');
      sec.className = 'row';
      sec.innerHTML = `<h2 class="row-title">${esc(def.title)}</h2><div class="row-status mono">Caricamento…</div><div class="track"></div>`;
      container.appendChild(sec);
      state.home.dom[def.key] = { status: sec.querySelector('.row-status'), track: sec.querySelector('.track') };
    }
  }

  async function loadHome() {
    state.home.loaded = true;
    HOME_ROWS.forEach((def) => loadHomeRow(def));
  }

  async function loadHomeRow(def) {
    const dom = state.home.dom[def.key];
    if (!dom) return;
    dom.status.textContent = 'Caricamento…';
    dom.status.classList.remove('focusable', 'error');
    dom.status.removeAttribute('tabindex');
    dom.status.onclick = null;
    dom.status.classList.remove('hidden');
    try {
      const page = await api.archive(def.opts || {});
      remember(page.items);
      dom.track.innerHTML = page.items.map(cardHtml).join('');
      dom.status.classList.add('hidden');
      if (def.key === 'trending') applyHero(page.items);
      ensureFocus();
    } catch (e) {
      dom.status.textContent = `⚠ ${cleanError(e)} — premi Invio per riprovare`;
      dom.status.classList.add('focusable', 'error');
      dom.status.tabIndex = 0;
      dom.status.onclick = () => loadHomeRow(def);
    }
  }

  function applyHero(list) {
    state.home.trending = (list || []).filter((r) => r.bannerUrl || r.posterUrl).slice(0, 5);
    state.home.heroIndex = 0;
    showHero();
  }

  function showHero() {
    const item = state.home.trending[state.home.heroIndex];
    if (!item) {
      $('#heroTitle').textContent = 'Nessun contenuto disponibile';
      return;
    }
    const token = ++state.home.heroToken;
    state.home.heroTrailer = null;
    $('#heroTrailer').classList.add('hidden');
    $('#heroImg').src = item.bannerUrl || item.posterUrl || '';
    $('#hero').style.backgroundColor = item.posterColor || '';
    $('#heroTitle').textContent = item.title;
    $('#heroMeta').textContent = metaLine(item);
    const plot = $('#heroPlot');
    plot.textContent = item.plot || '';
    plot.classList.toggle('hidden', !item.plot);
    $('#heroDots').textContent = `${state.home.heroIndex + 1} / ${state.home.trending.length}`;
    if (item.anilistId) {
      api.trailer(item.anilistId).then((yt) => {
        if (token !== state.home.heroToken || !yt) return;
        state.home.heroTrailer = yt;
        const btn = $('#heroTrailer');
        if (btn) btn.classList.remove('hidden');
      }).catch(() => {});
    }
  }

  function moveHero(delta) {
    const t = state.home.trending;
    if (t.length <= 1) return;
    state.home.heroIndex = (state.home.heroIndex + delta + t.length) % t.length;
    showHero();
  }

  function heroTick() {
    if (state.view !== 'home' || document.hidden || !document.hasFocus()) return;
    const t = state.home.trending;
    if (t.length < 2) return;
    const a = document.activeElement;
    if (a && $('#hero') && $('#hero').contains(a)) return;
    state.home.heroIndex = (state.home.heroIndex + 1) % t.length;
    showHero();
  }

  // ------------------------------------------------------------------ continue watching

  function progressPct(e) {
    const dur = Number(e.durationMs) || 0;
    const pos = Number(e.positionMs) || 0;
    if (dur <= 0) return 0;
    return Math.max(0, Math.min(100, Math.round((pos / dur) * 100)));
  }

  function continueCardHtml(e, wide) {
    const pct = progressPct(e);
    return `<div class="cont-card focusable${wide ? ' wide' : ''}" tabindex="0" role="button" data-continue-episode="${e.episodeId}">
      <div class="cont-poster"><img src="${esc(e.posterUrl)}" alt="" referrerpolicy="no-referrer" /></div>
      <div class="cont-body">
        <div class="cont-title">${esc(e.title)}</div>
        <div class="cont-sub mono">Ep ${esc(e.episodeNumber)} · ${e.quality}p · ${pct}%</div>
        <div class="cont-bar"><span style="width:${pct}%"></span></div>
        <div class="cont-hint mono">${wide ? 'Invio: riprendi · Canc: rimuovi' : 'Invio per riprendere'}</div>
      </div>
    </div>`;
  }

  async function refreshWatch() {
    try {
      state.watch = await api.getWatch();
    } catch (e) {
      /* keep the previous snapshot */
    }
    rebuildContinueIndex();
  }

  async function renderContinueRow() {
    await refreshWatch();
    const entries = state.watch.continue || [];
    const row = $('#continueRow');
    if (!row) return;
    row.classList.toggle('hidden', entries.length === 0);
    $('#continueTrack').innerHTML = entries.map((e) => continueCardHtml(e, false)).join('');
  }

  function renderList() {
    const entries = state.watch.continue || [];
    const grid = $('#listGrid');
    if (!grid) return;
    grid.innerHTML = entries.map((e) => continueCardHtml(e, true)).join('');
    $('#listEmpty').classList.toggle('hidden', entries.length > 0);
    ensureFocus();
  }

  async function removeContinueEntry(episodeId) {
    state.watch = await api.removeContinue(episodeId);
    rebuildContinueIndex();
    renderList();
    await renderContinueRow();
    toast('Rimosso da «Continua a guardare»');
  }

  async function resumeEntry(entry) {
    toast(`Avvio Ep ${entry.episodeNumber}…`, 2000);
    try {
      const stream = await api.resolve(entry.videoId, entry.quality);
      startPlayer({
        url: stream.url,
        episodeId: entry.episodeId,
        videoId: entry.videoId,
        quality: stream.quality,
        expiresAtSec: stream.expiresAtSec,
        animeId: entry.animeId,
        slug: entry.slug,
        animeTitle: entry.title,
        posterUrl: entry.posterUrl,
        episodeNumber: entry.episodeNumber,
        language: entry.language,
        positionMs: entry.positionMs,
      });
    } catch (e) {
      toast('Impossibile riprendere: ' + cleanError(e), 4200);
    }
  }

  // ------------------------------------------------------------------ search

  function buildSearch() {
    $('#view-search').innerHTML = `
      <div class="search-head">
        <input id="searchInput" class="input focusable" type="text" placeholder="Cerca un anime…  (Invio per cercare)" autocomplete="off" spellcheck="false" />
        <button id="searchBtn" class="btn btn-primary focusable">Cerca</button>
      </div>
      <div class="search-filters">
        <span class="mono filter-label">MOSTRA:</span>
        <button class="chip focusable selected" data-filter="all">Tutti</button>
        <button class="chip focusable" data-filter="dub">Doppiati (ITA)</button>
        <button class="chip focusable" data-filter="sub">Sottotitolati</button>
      </div>
      <div id="searchStatus" class="search-status mono"></div>
      <div id="searchGrid" class="grid"></div>`;
    $('#searchBtn').addEventListener('click', doSearch);
    $$('.chip[data-filter]', $('#view-search')).forEach((chip) => chip.addEventListener('click', () => {
      state.search.filter = chip.dataset.filter;
      $$('.chip[data-filter]', $('#view-search')).forEach((c) => c.classList.toggle('selected', c === chip));
      doSearch();
    }));
    $('#searchInput').addEventListener('input', () => {
      state.search.query = $('#searchInput').value;
    });
  }

  async function doSearch() {
    const query = ($('#searchInput').value || '').trim();
    state.search.query = query;
    const token = ++state.search.token;
    const filter = state.search.filter;
    const status = $('#searchStatus');
    status.textContent = 'Ricerca in corso…';
    status.classList.remove('focusable', 'error');
    status.removeAttribute('tabindex');
    status.onclick = null;
    try {
      const opts = {};
      if (query) opts.query = query;
      if (filter === 'dub') opts.language = 'ita';
      if (!query) opts.sortBy = 'members';
      const page = await api.archive(opts);
      if (token !== state.search.token) return;
      let items = page.items;
      if (filter === 'sub') items = items.filter((r) => !(r.languages || []).includes('ita'));
      remember(items);
      state.search.items = items;
      $('#searchGrid').innerHTML = items.map(cardHtml).join('');
      status.textContent = items.length === 0
        ? 'Nessun risultato'
        : query
          ? `${items.length} risultati per «${query}»`
          : (filter === 'all' ? `Di tendenza  ·  ${items.length} titoli` : `${items.length} titoli`);
      ensureFocus();
    } catch (e) {
      if (token !== state.search.token) return;
      state.search.items = [];
      $('#searchGrid').innerHTML = '';
      status.textContent = `⚠ ${cleanError(e)} — premi Invio per riprovare`;
      status.classList.add('focusable', 'error');
      status.tabIndex = 0;
      status.onclick = () => doSearch();
    }
  }

  // ------------------------------------------------------------------ list & settings skeletons

  function buildList() {
    $('#view-list').innerHTML = `
      <div class="page-scroll">
        <h1 class="page-title">La mia lista</h1>
        <div class="page-sub mono">Invio: riprendi  ·  Canc: rimuovi</div>
        <div class="list-grid" id="listGrid"></div>
        <div class="empty hidden" id="listEmpty">Non hai ancora niente da riprendere.
Apri un anime dalla Home e scegli un episodio.</div>
      </div>`;
  }

  function buildSettings() {
    $('#view-settings').innerHTML = `
      <div class="page-scroll">
        <div class="settings-wrap">
          <h1 class="page-title" style="margin-left:0;margin-right:0">Impostazioni</h1>
          <div class="section-title">Qualità predefinita</div>
          <div class="section-sub mono">Ordinata per prima nel menu qualità; se non disponibile si usa la più alta.</div>
          <div class="chips-row" id="qualityChips">
            <button class="chip focusable" data-quality="auto">Auto</button>
            <button class="chip focusable" data-quality="1080">1080p</button>
            <button class="chip focusable" data-quality="720">720p</button>
            <button class="chip focusable" data-quality="480">480p</button>
          </div>
          <div class="section-title">Dati locali</div>
          <button class="btn btn-ghost focusable" id="clearBtn">Cancella «Continua a guardare» e cronologia</button>
          <div class="section-title">Informazioni</div>
          <p class="info-text" id="infoText"></p>
        </div>
      </div>`;
    $$('#qualityChips .chip').forEach((chip) => chip.addEventListener('click', async () => {
      state.watch = await api.setDefaultQuality(chip.dataset.quality);
      renderSettings();
      const again = $(`#qualityChips .chip[data-quality="${chip.dataset.quality}"]`);
      if (again) focusElement(again);
    }));
    $('#clearBtn').addEventListener('click', async () => {
      state.watch = await api.clearAll();
      rebuildContinueIndex();
      renderSettings();
      await renderContinueRow();
      toast('Cronologia e «Continua a guardare» cancellati');
    });
  }

  function renderSettings() {
    $$('#qualityChips .chip').forEach((c) => c.classList.toggle('selected', c.dataset.quality === state.watch.defaultQuality));
    const info = state.info;
    const lines = [];
    lines.push(`Sorgente: AnimeUnity (${info ? info.baseUrl : '—'})`);
    lines.push('I video sono in streaming: nessun download, nessun file salvato. Il player tiene in memoria solo un piccolo buffer e lo butta all\'uscita.');
    lines.push('Cache immagini e video: solo in RAM (sessione non persistente). Trailer: si apre nel browser (YouTube).');
    if (info) lines.push(`Versione ${info.version} · Electron ${info.versions.electron} · Chromium ${info.versions.chrome}`);
    const el = $('#infoText');
    if (el) el.textContent = lines.join('\n');
  }

  // ------------------------------------------------------------------ detail

  function openDetail(record) {
    const d = state.detail;
    d.record = record;
    d.episodes = [];
    d.pairs = [];
    d.options = [];
    d.edition = null;
    d.trailerId = null;
    d.error = null;
    d.loading = true;
    d.token++;
    episodePairs.clear();
    state.view = 'detail';
    $$('.view').forEach((v) => v.classList.add('hidden'));
    $('#view-detail').classList.remove('hidden');
    renderDetailSkeleton();
    loadDetailEpisodes(record, d.token);
    loadDetailTrailer(record, d.token);
    requestAnimationFrame(() => {
      const w = $('#detailWatch');
      if (w) w.focus();
    });
  }

  function renderDetailSkeleton() {
    const r = state.detail.record;
    const view = $('#view-detail');
    view.innerHTML = `
      <div class="page-scroll">
        <div class="detail-banner" id="detailBanner">
          <img id="detailBannerImg" alt="" referrerpolicy="no-referrer" />
          <div class="hero-scrim"></div>
        </div>
        <div class="detail-head">
          <img class="detail-poster" id="detailPosterImg" alt="" referrerpolicy="no-referrer" />
          <div class="detail-info">
            <h1 id="detailTitle"></h1>
            <div class="detail-meta mono" id="detailMeta"></div>
            <div class="detail-genres" id="detailGenres"></div>
            <p class="detail-plot" id="detailPlot"></p>
            <div class="hero-actions">
              <button class="btn btn-primary focusable" id="detailWatch">▶&nbsp; Guarda ora</button>
              <button class="btn btn-ghost focusable hidden" id="detailTrailer">Trailer</button>
            </div>
          </div>
        </div>
        <div class="detail-epbar">
          <span class="detail-ep-label" id="detailEpLabel">Episodi</span>
          <button class="chip focusable hidden" id="chipDub">Italiano · DUB</button>
          <button class="chip focusable hidden" id="chipSub">Originale · SUB</button>
          <span class="detail-status mono" id="detailStatus"></span>
        </div>
        <div class="ep-grid" id="epGrid"></div>
        <div class="detail-error hidden" id="detailError">
          <div id="detailErrorText"></div>
          <button class="btn btn-ghost focusable" id="detailRetry" style="margin-top:12px">Riprova</button>
        </div>
      </div>`;
    const banner = $('#detailBannerImg');
    banner.src = r.bannerUrl || r.posterUrl || '';
    $('#detailPosterImg').src = r.posterUrl || '';
    if (r.posterColor) $('#detailBanner').style.backgroundColor = r.posterColor;
    $('#detailTitle').textContent = r.title;
    $('#detailMeta').textContent = metaLine(r);
    const genres = [...(r.genres || []), ...(r.studios || [])].join('  ·  ');
    const genresEl = $('#detailGenres');
    genresEl.textContent = genres;
    genresEl.classList.toggle('hidden', !genres);
    const plot = $('#detailPlot');
    plot.textContent = r.plot || '';
    plot.classList.toggle('hidden', !r.plot);

    setupEditions(r);
    $('#detailWatch').addEventListener('click', startWatching);
    $('#detailTrailer').addEventListener('click', () => {
      if (state.detail.trailerId) api.openExternal('https://www.youtube.com/watch?v=' + state.detail.trailerId);
    });
    $('#chipDub').addEventListener('click', () => selectEdition(state.detail.options[0]));
    $('#chipSub').addEventListener('click', () => selectEdition(state.detail.options[1]));
    $('#detailRetry').addEventListener('click', () => {
      const d = state.detail;
      if (d.error === 'trailer') loadDetailTrailer(d.record, d.token);
      else loadDetailEpisodes(d.record, d.token);
    });
    const grid = $('#epGrid');
    grid.addEventListener('click', (ev) => {
      const btn = ev.target instanceof Element ? ev.target.closest('.ep') : null;
      if (!btn) return;
      const pair = episodePairs.get(Number(btn.dataset.episode));
      if (pair) onEpisodeClick(pair.episode, pair.track);
    });
  }

  function setupEditions(record) {
    const d = state.detail;
    const langs = record.languages || [];
    const hasIta = langs.includes('ita');
    const other = langs.includes('jpn') ? 'jpn' : (langs.find((l) => l !== 'ita') || null);
    const options = [];
    if (hasIta) options.push('ita');
    if (other) options.push(other);
    d.options = options.length > 1 ? options : [];
    d.edition = d.options[0] || null;
    const show = d.options.length > 1;
    $('#chipDub').classList.toggle('hidden', !show);
    $('#chipSub').classList.toggle('hidden', !show);
    updateEditionChips();
  }

  function updateEditionChips() {
    const ed = state.detail.edition;
    const dub = $('#chipDub');
    const sub = $('#chipSub');
    if (dub) dub.classList.toggle('selected', ed === 'ita');
    if (sub) sub.classList.toggle('selected', ed !== null && ed !== 'ita');
  }

  function selectEdition(lang) {
    if (lang === undefined || lang === null) return;
    state.detail.edition = lang;
    updateEditionChips();
    renderDetailEpisodes();
    const first = $('#epGrid .ep');
    if (first) focusElement(first);
  }

  async function loadDetailEpisodes(record, token) {
    const d = state.detail;
    d.loading = true;
    d.error = null;
    const errBox = $('#detailError');
    if (errBox) errBox.classList.add('hidden');
    const st = $('#detailStatus');
    if (st) st.textContent = 'caricamento episodi…';
    try {
      const eps = await api.episodes(record.id, record.episodeCount);
      if (token !== state.detail.token) return;
      d.episodes = eps || [];
      d.loading = false;
      renderDetailEpisodes();
    } catch (e) {
      if (token !== state.detail.token) return;
      d.loading = false;
      d.episodes = [];
      const st2 = $('#detailStatus');
      if (st2) st2.textContent = '';
      showDetailError('episodes', `Impossibile caricare gli episodi.\n${cleanError(e)}`);
    }
  }

  function showDetailError(kind, message) {
    const d = state.detail;
    d.error = kind;
    const box = $('#detailError');
    const txt = $('#detailErrorText');
    if (box) box.classList.remove('hidden');
    if (txt) txt.textContent = message;
    const retry = $('#detailRetry');
    if (retry && !currentFocusable()) focusElement(retry);
  }

  function renderDetailEpisodes() {
    const d = state.detail;
    if (!d.record) return;
    const grid = $('#epGrid');
    if (!grid) return;
    if (d.episodes.length === 0) {
      $('#detailEpLabel').textContent = 'Episodi';
      $('#detailStatus').textContent = '';
      grid.innerHTML = '';
      episodePairs.clear();
      if (!d.loading && d.error !== 'episodes') showDetailError('episodes', 'Nessun episodio disponibile per questo anime.');
      return;
    }
    const errBox = $('#detailError');
    if (errBox && d.error === 'episodes') {
      d.error = null;
      errBox.classList.add('hidden');
    }
    const buildPairs = (edition) => {
      const out = [];
      for (const ep of d.episodes) {
        const t = trackFor(ep, edition);
        if (t) out.push({ episode: ep, track: t });
      }
      return out;
    };
    let pairs = buildPairs(d.edition);
    if (pairs.length === 0 && d.edition !== null) {
      // The chosen edition's language never appears on the tracks: keep the episodes.
      d.edition = null;
      updateEditionChips();
      pairs = buildPairs(null);
    }
    d.pairs = pairs;
    episodePairs.clear();
    for (const p of pairs) episodePairs.set(Number(p.episode.id), p);
    const watched = new Set((state.watch.watched || []).map(Number));
    const inProgress = new Set((state.watch.continue || []).map((e) => Number(e.episodeId)));
    grid.innerHTML = pairs.map((p) => {
      const id = Number(p.episode.id);
      const prefix = watched.has(id) ? '✓  ' : (inProgress.has(id) ? '▶  ' : '');
      return `<button class="ep focusable" data-episode="${id}">${esc(prefix)}Ep ${esc(p.episode.number)} · ${esc(langLabel(p.track.language))}</button>`;
    }).join('');
    $('#detailEpLabel').textContent = `Episodi (${pairs.length})`;
    $('#detailStatus').textContent = d.options.length > 1 && d.edition === 'ita'
      ? 'edizione doppiata'
      : (d.options.length > 1 && d.edition ? 'edizione sottotitolata' : '');
    ensureFocus();
  }

  async function loadDetailTrailer(record, token) {
    if (!record.anilistId) return;
    try {
      const yt = await api.trailer(record.anilistId);
      if (token !== state.detail.token || !yt) return;
      state.detail.trailerId = yt;
      const btn = $('#detailTrailer');
      if (btn) btn.classList.remove('hidden');
    } catch (e) {
      /* best effort: no trailer button */
    }
  }

  async function onEpisodeClick(episode, track) {
    toast('Recupero qualità…', 1500);
    let renditions;
    try {
      renditions = await api.renditions(episode.id, track.id);
    } catch (e) {
      toast('Qualità non disponibili: ' + cleanError(e), 4200);
      return;
    }
    if (!renditions || renditions.length === 0) {
      toast('Nessuna qualità disponibile', 3600);
      return;
    }
    const record = state.detail.record;
    const ordered = orderForDialog(renditions, state.watch.defaultQuality);
    const items = ordered.map((r, index) => {
      const size = sizeMb(r.sizeKb);
      return {
        label: `${r.quality}p${size ? '  ·  ' + size : ''}`,
        primary: index === 0,
        onClick: () => resolveAndPlay(record, episode, track, r.quality),
      };
    });
    items.push({ label: 'Annulla', cancel: true });
    openDialog({
      title: `Qualità · Ep ${episode.number}`,
      sub: `Scegli la resa · traccia ${langLabel(track.language)}`,
      items,
    });
  }

  async function resolveAndPlay(record, episode, track, quality) {
    toast('Avvio dello streaming…', 2000);
    try {
      const stream = await api.resolve(track.id, quality);
      startPlayer({
        url: stream.url,
        episodeId: episode.id,
        videoId: track.id,
        quality: stream.quality,
        expiresAtSec: stream.expiresAtSec,
        animeId: record.id,
        slug: record.slug,
        animeTitle: record.title,
        posterUrl: record.posterUrl,
        episodeNumber: episode.number,
        language: track.language,
        positionMs: 0,
      });
    } catch (e) {
      toast('Avvio non riuscito: ' + cleanError(e), 4200);
    }
  }

  async function startWatching() {
    const d = state.detail;
    const record = d.record;
    if (!record) return;
    await refreshWatch();
    const inProgress = (state.watch.continue || []).find((e) => Number(e.animeId) === Number(record.id));
    if (inProgress) {
      resumeEntry(inProgress);
      return;
    }
    if (d.pairs.length === 0) {
      if (d.episodes.length === 0) loadDetailEpisodes(record, d.token);
      return;
    }
    const watched = new Set((state.watch.watched || []).map(Number));
    const pick = d.pairs.find((p) => !watched.has(Number(p.episode.id))) || d.pairs[0];
    onEpisodeClick(pick.episode, pick.track);
  }

  // ------------------------------------------------------------------ player

  let playerTickTimer = null;

  function startPlayer(req) {
    const p = state.player;
    p.active = true;
    p.req = req;
    p.retries = 0;
    p.lastSaved = 0;
    p.seeked = false;
    p.loaded = false;
    p.loadStartedAt = Date.now();
    p.returnTab = state.tab;
    p.returnDetail = state.view === 'detail';
    if (document.activeElement && document.activeElement.blur) document.activeElement.blur();
    state.view = 'player';
    $('#topbar').classList.add('hidden');
    $('#player').classList.remove('hidden');
    const video = $('#video');
    $('#pTitle').textContent = `${req.animeTitle} — Ep ${req.episodeNumber}`;
    $('#pSub').textContent = `${req.quality}p · ${langLabel(req.language)} · streaming, nessun file salvato`;
    $('#pBarFill').style.width = '0%';
    $('#pTime').textContent = '0:00 / 0:00';
    video.volume = 1;
    video.muted = false;
    video.src = req.url;
    video.load();
    const playPromise = video.play();
    if (playPromise && playPromise.catch) playPromise.catch(() => {});
    showPlayerOverlay();
    clearInterval(playerTickTimer);
    playerTickTimer = setInterval(playerTick, 250);
  }

  function playerTick() {
    const p = state.player;
    if (!p.active) return;
    const video = $('#video');
    // Watchdog: a stalled CDN connection never fires an error, so retry with a fresh URL.
    if (!p.loaded) {
      if (video.readyState >= 2) {
        p.loaded = true;
      } else if (p.req && Date.now() - p.loadStartedAt > 12000) {
        p.loadStartedAt = Date.now();
        handlePlayerError();
        return;
      }
    }
    const cur = video.currentTime || 0;
    const dur = isFinite(video.duration) ? video.duration : 0;
    $('#pTime').textContent = `${formatDuration(cur * 1000)} / ${formatDuration(dur * 1000)}`;
    $('#pBarFill').style.width = (dur > 0 ? Math.min(100, (cur / dur) * 100) : 0) + '%';
    savePlayerProgress(false).catch(() => {});
  }

  async function savePlayerProgress(force = false) {
    const p = state.player;
    const req = p.req;
    const video = $('#video');
    if (!p.active || !req) return;
    const now = Date.now();
    if (!force && now - p.lastSaved < 5000) return;
    const posMs = Math.floor((video.currentTime || 0) * 1000);
    const durMs = isFinite(video.duration) ? Math.floor(video.duration * 1000) : 0;
    if (posMs <= 3000) return;
    if (durMs > 0 && posMs >= durMs - 5000) return; // about to end: 'ended' marks it completed
    p.lastSaved = now;
    state.watch = await api.saveProgress({
      animeId: req.animeId,
      slug: req.slug,
      title: req.animeTitle,
      posterUrl: req.posterUrl,
      episodeId: req.episodeId,
      videoId: req.videoId,
      episodeNumber: req.episodeNumber,
      language: req.language,
      quality: req.quality,
      positionMs: posMs,
      durationMs: durMs,
      updatedAt: now,
    });
  }

  async function leavePlayer({ completed = false } = {}) {
    const p = state.player;
    if (!p.active) return;
    const req = p.req;
    const video = $('#video');
    const wasReturnDetail = p.returnDetail;
    const returnTab = p.returnTab || 'home';
    // Grab position/duration synchronously: once p.active is false the periodic tick stops.
    const posMs = Math.floor((video.currentTime || 0) * 1000);
    const durMs = isFinite(video.duration) ? Math.floor(video.duration * 1000) : 0;
    p.active = false;
    clearInterval(playerTickTimer);
    playerTickTimer = null;
    clearTimeout(p.hideTimer);
    clearTimeout(p.pulseTimer);
    $('#playerPulse').classList.add('hidden');
    try {
      if (req) {
        if (completed) {
          state.watch = await api.complete(req.episodeId);
        } else if (posMs > 3000 && !(durMs > 0 && posMs >= durMs - 5000)) {
          state.watch = await api.saveProgress({
            animeId: req.animeId,
            slug: req.slug,
            title: req.animeTitle,
            posterUrl: req.posterUrl,
            episodeId: req.episodeId,
            videoId: req.videoId,
            episodeNumber: req.episodeNumber,
            language: req.language,
            quality: req.quality,
            positionMs: posMs,
            durationMs: durMs,
            updatedAt: Date.now(),
          });
        }
      }
    } catch (e) {
      /* resume state is best-effort */
    }
    p.req = null;
    video.pause();
    video.removeAttribute('src');
    video.load();
    $('#player').classList.add('hidden');
    $('#player').classList.remove('cursor-hidden');
    $('#topbar').classList.remove('hidden');
    await refreshWatch();
    if (wasReturnDetail && state.detail.record && req && Number(state.detail.record.id) === Number(req.animeId)) {
      state.view = 'detail';
      $$('.view').forEach((v) => v.classList.add('hidden'));
      $('#view-detail').classList.remove('hidden');
      renderDetailEpisodes();
      requestAnimationFrame(() => {
        const first = $('#epGrid .ep');
        if (first) focusElement(first);
        else ensureFocus();
      });
    } else {
      await showTab(returnTab);
    }
  }

  async function handlePlayerError() {
    const p = state.player;
    const req = p.req;
    if (!req) return;
    if (p.retries >= 1) {
      toast('Riproduzione non riuscita', 4200);
      leavePlayer();
      return;
    }
    p.retries++;
    p.loadStartedAt = Date.now();
    const video = $('#video');
    const pos = Math.floor((video.currentTime || 0) * 1000);
    toast("Stream non valido o scaduto: rinnovo l'indirizzo…", 2600);
    try {
      const fresh = await api.resolve(req.videoId, req.quality);
      req.url = fresh.url;
      req.expiresAtSec = fresh.expiresAtSec;
      req.positionMs = pos;
      p.seeked = false;
      p.loaded = false;
      p.loadStartedAt = Date.now();
      video.src = fresh.url;
      video.load();
      const pr = video.play();
      if (pr && pr.catch) pr.catch(() => {});
    } catch (e) {
      toast('Riproduzione non riuscita: ' + cleanError(e), 4200);
      leavePlayer();
    }
  }

  function showPlayerOverlay() {
    const p = state.player;
    if (!p.active) return;
    $('#playerOverlay').classList.remove('faded');
    $('#player').classList.remove('cursor-hidden');
    clearTimeout(p.hideTimer);
    p.hideTimer = setTimeout(() => {
      $('#playerOverlay').classList.add('faded');
      $('#player').classList.add('cursor-hidden');
    }, 4000);
  }

  function pulse(text) {
    const el = $('#playerPulse');
    el.textContent = text;
    el.classList.remove('hidden');
    clearTimeout(state.player.pulseTimer);
    state.player.pulseTimer = setTimeout(() => el.classList.add('hidden'), 800);
  }

  function togglePlay() {
    const video = $('#video');
    if (!state.player.active) return;
    if (video.paused) {
      const pr = video.play();
      if (pr && pr.catch) pr.catch(() => {});
      pulse('▶  Riproduci');
    } else {
      video.pause();
      pulse('⏸  Pausa');
    }
  }

  function seekBy(sec) {
    const video = $('#video');
    if (!state.player.active) return;
    let t = (video.currentTime || 0) + sec;
    if (t < 0) t = 0;
    if (isFinite(video.duration) && t > video.duration - 0.5) t = Math.max(0, video.duration - 0.5);
    video.currentTime = t;
    pulse(sec > 0 ? `»  +${sec}s` : `«  ${sec}s`);
  }

  function changeVolume(delta) {
    const video = $('#video');
    video.volume = Math.min(1, Math.max(0, video.volume + delta));
    if (video.volume > 0) video.muted = false;
    pulse(`Volume ${Math.round(video.volume * 100)}%`);
  }

  function toggleFullscreen() {
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
      return;
    }
    if (document.documentElement.requestFullscreen) document.documentElement.requestFullscreen().catch(() => {});
  }

  function handlePlayerKey(ev) {
    const key = ev.key;
    const video = $('#video');
    if (key === ' ' || key === 'Enter') {
      ev.preventDefault();
      if (!ev.repeat) togglePlay();
    } else if (key === 'ArrowLeft') {
      ev.preventDefault();
      if (!ev.repeat) seekBy(-10);
    } else if (key === 'ArrowRight') {
      ev.preventDefault();
      if (!ev.repeat) seekBy(10);
    } else if (key === 'ArrowUp') {
      ev.preventDefault();
      changeVolume(0.05);
    } else if (key === 'ArrowDown') {
      ev.preventDefault();
      changeVolume(-0.05);
    } else if (key === 'Escape' || key === 'Backspace') {
      ev.preventDefault();
      if (!ev.repeat) leavePlayer();
    } else if (key === 'f' || key === 'F') {
      ev.preventDefault();
      toggleFullscreen();
    } else if (key === 'm' || key === 'M') {
      ev.preventDefault();
      video.muted = !video.muted;
      pulse(video.muted ? 'Muto' : 'Audio attivo');
    }
    showPlayerOverlay();
  }

  function wirePlayerEvents() {
    const video = $('#video');
    video.addEventListener('loadedmetadata', () => {
      const p = state.player;
      const req = p.req;
      if (!p.active || !req || p.seeked) return;
      p.seeked = true;
      p.loaded = true;
      const dur = isFinite(video.duration) ? video.duration * 1000 : 0;
      if (req.positionMs > 5000 && (dur <= 0 || req.positionMs < dur - 3000)) {
        try {
          video.currentTime = req.positionMs / 1000;
        } catch (e) { /* ignore */ }
      }
    });
    video.addEventListener('ended', () => {
      if (!state.player.active) return;
      leavePlayer({ completed: true });
    });
    video.addEventListener('error', () => {
      if (!state.player.active) return;
      handlePlayerError();
    });
    $('#player').addEventListener('mousemove', () => showPlayerOverlay());
    $('#player').addEventListener('click', (ev) => {
      if (ev.target === video) togglePlay();
    });
  }

  // ------------------------------------------------------------------ tabs & init

  async function showTab(tab) {
    state.tab = tab;
    state.view = tab;
    $$('.view').forEach((v) => v.classList.add('hidden'));
    const view = $('#view-' + tab);
    if (view) view.classList.remove('hidden');
    $$('.nav').forEach((b) => b.classList.toggle('selected', b.dataset.tab === tab));
    if (tab === 'home') {
      if (!state.home.loaded) loadHome();
      await renderContinueRow();
    } else if (tab === 'search') {
      if (!state.search.loaded) {
        state.search.loaded = true;
        doSearch();
      }
    } else if (tab === 'list') {
      await refreshWatch();
      renderList();
    } else if (tab === 'settings') {
      await refreshWatch();
      renderSettings();
    }
    requestAnimationFrame(() => {
      if (state.view === tab) focusDefaultForView();
    });
  }

  function onClickDelegated(ev) {
    const target = ev.target instanceof Element ? ev.target : null;
    if (!target) return;
    const card = target.closest('.card[data-id]');
    if (card) {
      const rec = recordById.get(Number(card.dataset.id));
      if (rec) openDetail(rec);
      return;
    }
    const cont = target.closest('[data-continue-episode]');
    if (cont && !state.player.active && !state.dialog.open) {
      const entry = continueByEpisode.get(Number(cont.dataset.continueEpisode));
      if (entry) resumeEntry(entry);
    }
  }

  async function init() {
    buildHome();
    buildSearch();
    buildList();
    buildSettings();
    wirePlayerEvents();
    $$('.nav').forEach((b) => b.addEventListener('click', () => showTab(b.dataset.tab)));
    document.addEventListener('click', onClickDelegated);
    try {
      state.info = await api.info();
    } catch (e) { /* info panel shows placeholders */ }
    await refreshWatch();
    await showTab('home');
    setInterval(heroTick, 9000);
  }

  init().catch((e) => {
    console.error(e);
    toast('Errore di avvio: ' + cleanError(e), 5000);
  });
})();
