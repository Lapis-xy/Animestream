'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;
  const esc = AS.esc;

  const ICON_PLAY = '<svg class="ui-icon ui-icon-fill" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true"><path d="M8 5v14l11-7z" /></svg>';
  const ICON_PLUS = '<svg class="ui-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="M12 5v14M5 12h14" /></svg>';
  const ICON_CHECK = '<svg class="ui-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="m5 12.5 4.5 4.5L19 7.5" /></svg>';
  const ICON_CHEVRON_LEFT = '<svg class="ui-icon" viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d="m14.5 6-6 6 6 6" /></svg>';
  const ICON_CHEVRON_RIGHT = '<svg class="ui-icon" viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path d="m9.5 6 6 6-6 6" /></svg>';

  const HERO_INTERVAL_MS = 9000;
  const ROWS = [
    { key: 'latest', title: 'Aggiornati di recente', load: () => api.archive({ sortBy: 'latest' }) },
    { key: 'members', title: 'Di tendenza', trending: true, load: () => api.archive({ sortBy: 'members' }) },
    {
      key: 'dubbed',
      title: 'Doppiati in italiano',
      load: () => api.archive({ language: 'ita', sortBy: 'members' }),
    },
    {
      key: 'ongoing',
      title: 'In corso',
      load: () => api.archive({ status: 'ongoing', sortBy: 'members' }),
    },
  ];

  let built = false;
  let loadedOnce = false;
  let rows = [];
  let heroItems = [];
  let heroIndex = 0;
  let heroTimer = null;
  let removeMode = false;
  let longPressTimer = null;
  let longPressFired = false;

  function build() {
    const view = $('#view-home');
    if (!view) return;
    view.innerHTML =
      '<div id="homeScroll">' +
        '<div class="hero" id="hero">' +
          '<img id="heroImg" class="hero-img" alt="" draggable="false" />' +
          '<div class="hero-scrim-left"></div>' +
          '<div class="hero-scrim-bottom"></div>' +
          '<div class="hero-content">' +
            '<div class="hero-kicker">SELEZIONE DEL MOMENTO</div>' +
            '<div id="heroTitle" class="hero-title">Caricamento…</div>' +
            '<div id="heroGenres" class="hero-genres"></div>' +
            '<div id="heroPlot" class="hero-plot hidden"></div>' +
            '<div class="hero-actions">' +
              '<button id="heroWatch" class="btn-watch focusable" type="button">' + ICON_PLAY + '<span>Guarda ora</span></button>' +
              '<button id="heroAddToList" class="btn-hero-secondary focusable" type="button">' + ICON_PLUS + '<span>Aggiungi alla lista</span></button>' +
              '<span id="heroRating" class="hero-rating hidden"></span>' +
              '<span id="heroMeta" class="hero-meta"></span>' +
            '</div>' +
          '</div>' +
          '<button id="heroPrev" class="hero-arrow hero-prev focusable" type="button" aria-label="Titolo precedente">' + ICON_CHEVRON_LEFT + '</button>' +
          '<button id="heroNext" class="hero-arrow hero-next focusable" type="button" aria-label="Titolo successivo">' + ICON_CHEVRON_RIGHT + '</button>' +
          '<div id="heroDots" class="hero-dots"></div>' +
        '</div>' +
        '<div id="homeContinue" class="home-section continue hidden">' +
          '<div class="section-head">' +
            '<div class="section-title">Continua a guardare</div>' +
            '<button id="btnHomeRemoveMode" class="btn btn-ghost focusable" type="button">Rimuovi</button>' +
          '</div>' +
          '<div class="row-carousel continue-carousel">' +
            '<button type="button" class="row-arrow focusable hidden" data-carousel-arrow="continue" data-direction="-1" aria-label="Scorri a sinistra">' + ICON_CHEVRON_LEFT + '</button>' +
            '<div id="continueTrack" class="cont-track"></div>' +
            '<button type="button" class="row-arrow focusable hidden" data-carousel-arrow="continue" data-direction="1" aria-label="Scorri a destra">' + ICON_CHEVRON_RIGHT + '</button>' +
          '</div>' +
        '</div>' +
        '<div id="homeRows"></div>' +
      '</div>';

    const rowsHost = $('#homeRows');
    let rowsHtml = '';
    for (const def of ROWS) {
      rowsHtml +=
        '<div class="home-section row-section" data-row="' + esc(def.key) + '">' +
          '<div class="section-head">' +
            '<div class="section-title">' + esc(def.title) + '</div>' +
            '<div class="row-status section-status" data-row-status="' + esc(def.key) + '">Caricamento…</div>' +
          '</div>' +
          '<div class="row-carousel">' +
            '<button type="button" class="row-arrow focusable hidden" data-carousel-arrow="' + esc(def.key) + '" data-direction="-1" aria-label="Scorri a sinistra">' + ICON_CHEVRON_LEFT + '</button>' +
            '<div class="row" data-row-track="' + esc(def.key) + '"></div>' +
            '<button type="button" class="row-arrow focusable hidden" data-carousel-arrow="' + esc(def.key) + '" data-direction="1" aria-label="Scorri a destra">' + ICON_CHEVRON_RIGHT + '</button>' +
          '</div>' +
        '</div>';
    }
    rowsHost.innerHTML = rowsHtml;

    rows = ROWS.map((def) => ({
      def,
      items: [],
      loading: false,
      statusEl: rowsHost.querySelector('[data-row-status="' + def.key + '"]'),
      trackEl: rowsHost.querySelector('[data-row-track="' + def.key + '"]'),
    }));
    for (const track of [$('#continueTrack'), ...rows.map((row) => row.trackEl)]) {
      track.addEventListener('scroll', () => updateCarouselArrows(track));
    }

    function handleCarouselArrow(e) {
      const arrow = e.target.closest('.row-arrow');
      if (!arrow) return false;
      const key = arrow.getAttribute('data-carousel-arrow');
      const track = key === 'continue' ? $('#continueTrack') : rows.find((row) => row.def.key === key)?.trackEl;
      if (!track) return true;
      const direction = Number(arrow.getAttribute('data-direction')) || 1;
      track.scrollBy({ left: direction * Math.max(track.clientWidth * 0.8, 320), behavior: 'smooth' });
      return true;
    }
    // Hero interactions.
    const heroWatch = $('#heroWatch');
    heroWatch.addEventListener('click', () => {
      const item = heroItems[heroIndex];
      if (item && AS.detail) AS.detail.open(item);
    });
    heroWatch.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowLeft') {
        e.preventDefault();
        e.stopPropagation();
        moveHero(-1);
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        e.stopPropagation();
        moveHero(1);
      }
    });
    heroWatch.addEventListener('focus', stopHeroTimer);
    heroWatch.addEventListener('blur', () => scheduleHeroTimer());
    $('#heroAddToList').addEventListener('click', addHeroToList);
    $('#heroPrev').addEventListener('click', () => moveHero(-1));
    $('#heroNext').addEventListener('click', () => moveHero(1));
    $('#heroImg').addEventListener('error', () => {
      const item = heroItems[heroIndex];
      const img = $('#heroImg');
      if (item && item.bannerUrl && item.posterUrl && img.getAttribute('src') === item.bannerUrl) {
        img.setAttribute('src', item.posterUrl);
      } else if (img) {
        img.removeAttribute('src');
      }
    });
    $('#heroDots').addEventListener('click', (event) => {
      const dot = event.target.closest('[data-hero-index]');
      if (!dot) return;
      heroIndex = Number(dot.getAttribute('data-hero-index')) || 0;
      showHero();
      scheduleHeroTimer();
    });

    // Retry buttons for row errors.
    rowsHost.addEventListener('click', (e) => {
      const retry = e.target.closest('.row-status.action');
      if (!retry) return;
      const key = retry.getAttribute('data-row-status');
      const row = rows.find((r) => r.def.key === key);
      if (row) loadRow(row);
    });
    rowsHost.addEventListener('keydown', (e) => {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      const retry = e.target.closest('.row-status.action');
      if (!retry) return;
      e.preventDefault();
      e.stopPropagation();
      const key = retry.getAttribute('data-row-status');
      const row = rows.find((r) => r.def.key === key);
      if (row) loadRow(row);
    });

    // Continue row interactions.
    const removeBtn = $('#btnHomeRemoveMode');
    removeBtn.addEventListener('click', () => {
      if (!(AS.state.watch && AS.state.watch.continue && AS.state.watch.continue.length)) {
        removeMode = false;
      } else {
        removeMode = !removeMode;
      }
      applyRemoveMode();
    });

    const viewEl = view;
    viewEl.addEventListener('click', (e) => {
      if (handleCarouselArrow(e)) {
        e.preventDefault();
        e.stopPropagation();
        return;
      }
      if (longPressFired) {
        longPressFired = false;
        e.preventDefault();
        e.stopPropagation();
        return;
      }
      const rem = e.target.closest('.cont-remove');
      if (rem) {
        e.preventDefault();
        e.stopPropagation();
        const id = Number(rem.getAttribute('data-remove-episode'));
        const entry = findEntry(id);
        if (entry) removeEntry(entry);
        return;
      }
      const cont = e.target.closest('.cont-card');
      if (cont) {
        e.preventDefault();
        const id = Number(cont.getAttribute('data-episode-id'));
        const entry = findEntry(id);
        if (!entry) return;
        if (cont.classList.contains('remove-mode')) removeEntry(entry);
        else resumeEntry(entry);
        return;
      }
      const card = e.target.closest('.card');
      if (card) {
        const rec = AS.records.get(Number(card.getAttribute('data-anime-id')));
        if (rec && AS.detail) AS.detail.open(rec);
      }
    });

    viewEl.addEventListener('contextmenu', (e) => {
      const cont = e.target.closest('.cont-card');
      if (!cont) return;
      e.preventDefault();
      const entry = findEntry(Number(cont.getAttribute('data-episode-id')));
      if (entry) openContinueMenu(entry);
    });

    viewEl.addEventListener('pointerdown', (e) => {
      if (e.button !== undefined && e.button !== 0) return;
      const cont = e.target.closest('.cont-card');
      if (!cont || e.target.closest('.cont-remove')) return;
      clearTimeout(longPressTimer);
      const episodeId = Number(cont.getAttribute('data-episode-id'));
      longPressTimer = setTimeout(() => {
        const entry = findEntry(episodeId);
        if (!entry) return;
        longPressFired = true;
        openContinueMenu(entry);
      }, 600);
    });
    const cancelLongPress = () => clearTimeout(longPressTimer);
    viewEl.addEventListener('pointerup', cancelLongPress);
    viewEl.addEventListener('pointercancel', cancelLongPress);
    viewEl.addEventListener('pointerleave', cancelLongPress);
    viewEl.addEventListener('pointermove', (e) => {
      if (longPressTimer && e.buttons === 0) cancelLongPress();
    });

    viewEl.addEventListener('keydown', (e) => {
      if (e.key !== 'Delete' && e.key !== 'ContextMenu') return;
      const cont = e.target.closest && e.target.closest('.cont-card');
      if (!cont) return;
      e.preventDefault();
      e.stopPropagation();
      const entry = findEntry(Number(cont.getAttribute('data-episode-id')));
      if (entry) openContinueMenu(entry);
    });

    built = true;
  }

  function findEntry(episodeId) {
    const snap = AS.state.watch;
    if (!snap || !Array.isArray(snap.continue)) return null;
    return snap.continue.find((e) => Number(e.episodeId) === Number(episodeId)) || null;
  }

  function updateCarouselArrows(track) {
    if (!track) return;
    const overflow = track.scrollWidth > track.clientWidth + 2;
    const max = Math.max(0, track.scrollWidth - track.clientWidth);
    const key = track.id === 'continueTrack'
      ? 'continue'
      : (track.getAttribute('data-row-track') || '');
    const arrows = $$('.row-arrow[data-carousel-arrow="' + key + '"]', $('#view-home'));
    for (const arrow of arrows) {
      arrow.classList.toggle('hidden', !overflow);
      arrow.disabled = !overflow || (Number(arrow.getAttribute('data-direction')) < 0
        ? track.scrollLeft <= 1
        : track.scrollLeft >= max - 1);
    }
  }

  function loadRow(row) {
    if (!row || row.loading) return;
    row.loading = true;
    const st = row.statusEl;
    if (st) {
      st.className = 'row-status section-status';
      st.textContent = 'Caricamento…';
      st.removeAttribute('tabindex');
      st.removeAttribute('role');
      st.style.removeProperty('display');
    }
    if (row.trackEl && row.items.length === 0) {
      row.trackEl.innerHTML = Array.from({ length: 7 }, () => '<div class="poster-skeleton" aria-hidden="true"><div></div><span></span></div>').join('');
    }
    row.def.load()
      .then((page) => {
        row.loading = false;
        const list = page && Array.isArray(page.items) ? page.items : [];
        row.items = list;
        for (const rec of list) AS.rememberRecord(rec);
        if (row.trackEl) {
          row.trackEl.innerHTML = list.length
            ? list.map((rec) => AS.cardHtml(rec)).join('')
            : '<div class="row-empty">Non ci sono titoli da mostrare.</div>';
          row.trackEl.scrollLeft = 0;
          updateCarouselArrows(row.trackEl);
        }
        if (row.statusEl) {
          row.statusEl.className = 'row-status section-status hidden';
          row.statusEl.textContent = '';
          row.statusEl.removeAttribute('tabindex');
        }
        if (row.def.trending) applyHero(list);
        AS.ensureFocus();
      })
      .catch((err) => {
        row.loading = false;
        const msg = AS.cleanError(err) || 'Errore di rete';
        if (row.trackEl && row.items.length === 0) row.trackEl.innerHTML = '';
        if (row.statusEl) {
          row.statusEl.className = 'row-status section-status action focusable';
          row.statusEl.textContent = 'Errore: ' + msg + ' - premi Invio per riprovare';
          row.statusEl.setAttribute('tabindex', '0');
          row.statusEl.setAttribute('role', 'button');
          row.statusEl.style.display = '';
        }
        if (row.def.trending && heroItems.length === 0) {
          const title = $('#heroTitle');
          if (title) title.textContent = 'Nessun contenuto disponibile';
        }
        AS.ensureFocus();
      });
  }

  // ------------------------------------------------------------------ hero
  function applyHero(list) {
    heroItems = (Array.isArray(list) ? list : [])
      .filter((r) => r && (String(r.bannerUrl || '').trim() || String(r.posterUrl || '').trim()))
      .slice(0, 7);
    heroIndex = 0;
    if (heroItems.length === 0) {
      stopHeroTimer();
      for (const it of heroItems) AS.rememberRecord(it);
      const title = $('#heroTitle');
      if (title) title.textContent = 'Nessun contenuto disponibile';
      const meta = $('#heroMeta');
      if (meta) meta.textContent = '';
      const rating = $('#heroRating');
      if (rating) rating.classList.add('hidden');
      const plot = $('#heroPlot');
      if (plot) plot.classList.add('hidden');
      const img = $('#heroImg');
      if (img) {
        img.removeAttribute('src');
        img.style.visibility = '';
      }
      const dots = $('#heroDots');
      if (dots) dots.innerHTML = '';
      return;
    }
    for (const it of heroItems) AS.rememberRecord(it);
    showHero();
    scheduleHeroTimer();
  }

  function showHero() {
    const item = heroItems[heroIndex];
    if (!item) return;
    const title = $('#heroTitle');
    if (title) title.textContent = item.title || 'Sconosciuto';
    const genres = $('#heroGenres');
    if (genres) {
      const tags = Array.isArray(item.genres) ? item.genres.slice(0, 3) : [];
      genres.innerHTML = tags.map((genre) => '<span>' + esc(genre) + '</span>').join('');
      genres.classList.toggle('hidden', tags.length === 0);
    }
    const score = String(item.score || '').trim();
    const rating = $('#heroRating');
    if (rating) {
      if (score && score !== '0' && score !== '0.0') {
        rating.textContent = '★ ' + score;
        rating.classList.remove('hidden');
      } else {
        rating.classList.add('hidden');
      }
    }
    const meta = $('#heroMeta');
    if (meta) meta.textContent = AS.metaLine(item, { includeScore: false });
    updateHeroListButton(item);
    const plot = $('#heroPlot');
    if (plot) {
      if (String(item.plot || '').trim()) {
        plot.textContent = item.plot;
        plot.classList.remove('hidden');
      } else {
        plot.textContent = '';
        plot.classList.add('hidden');
      }
    }
    const hero = $('#hero');
    if (hero && /^#[0-9a-fA-F]{6}$/.test(String(item.posterColor || ''))) {
      hero.style.backgroundColor = item.posterColor;
    }
    const img = $('#heroImg');
    if (img) {
      const url = String(item.bannerUrl || '').trim() || String(item.posterUrl || '').trim();
      if (url) {
        if (img.getAttribute('src') !== url) img.setAttribute('src', url);
        img.style.visibility = '';
      } else {
        img.removeAttribute('src');
      }
    }
    renderHeroDots();
  }

  function renderHeroDots() {
    const dots = $('#heroDots');
    if (!dots) return;
    if (heroItems.length <= 1) {
      dots.innerHTML = '';
      return;
    }
    let html = '';
    for (let i = 0; i < heroItems.length; i++) {
      html += '<button class="hero-dot focusable' + (i === heroIndex ? ' active' : '') +
        '" type="button" data-hero-index="' + i + '" aria-label="Vai al titolo ' + (i + 1) +
        '" aria-current="' + (i === heroIndex ? 'true' : 'false') + '"></button>';
    }
    dots.innerHTML = html;
  }

  function updateHeroListButton(item) {
    const button = $('#heroAddToList');
    if (!button || !item) return;
    const saved = AS.state.watch && Array.isArray(AS.state.watch.savedAnime)
      ? AS.state.watch.savedAnime.find((entry) => Number(entry.animeId) === Number(item.id))
      : null;
    button.innerHTML = saved
      ? ICON_CHECK + '<span>Gestisci in lista</span>'
      : ICON_PLUS + '<span>Aggiungi alla lista</span>';
    button.classList.toggle('in-list', !!saved);
  }

  async function addHeroToList() {
    const item = heroItems[heroIndex];
    if (!item) return;
    const saved = AS.state.watch && Array.isArray(AS.state.watch.savedAnime)
      ? AS.state.watch.savedAnime.find((entry) => Number(entry.animeId) === Number(item.id))
      : null;
    if (saved) {
      AS.showTab('list');
      return;
    }
    try {
      AS.applyWatch(await api.setAnimeStatus(item, 'plan'));
      updateHeroListButton(item);
      api.requestSync();
      AS.toast('Aggiunto a «La mia lista»');
    } catch (error) {
      AS.toast('Impossibile aggiungere alla lista: ' + (AS.cleanError(error) || 'errore di rete'));
    }
  }

  function moveHero(delta) {
    if (heroItems.length <= 1) return;
    heroIndex = (heroIndex + delta + heroItems.length) % heroItems.length;
    showHero();
    scheduleHeroTimer();
  }

  function stopHeroTimer() {
    clearTimeout(heroTimer);
    heroTimer = null;
  }

  function scheduleHeroTimer() {
    stopHeroTimer();
    if (heroItems.length <= 1 || AS.state.view !== 'home') return;
    const watch = $('#heroWatch');
    if (document.activeElement === watch) return;
    heroTimer = setTimeout(() => {
      heroTimer = null;
      if (AS.state.view !== 'home') return;
      if (heroItems.length > 1 && document.activeElement !== $('#heroWatch')) {
        heroIndex = (heroIndex + 1) % heroItems.length;
        showHero();
      }
      scheduleHeroTimer();
    }, HERO_INTERVAL_MS);
  }

  // ------------------------------------------------------------------ continue
  function applyRemoveMode() {
    const track = $('#continueTrack');
    if (track) {
      $$('.cont-card', track).forEach((card) => card.classList.toggle('remove-mode', removeMode));
      AS.updateRemoveButtons(track);
    }
    const btn = $('#btnHomeRemoveMode');
    if (btn) {
      btn.textContent = removeMode ? 'Fine' : 'Rimuovi';
      btn.classList.toggle('selected', removeMode);
    }
  }

  function refreshContinue() {
    if (!built) return;
    const snap = AS.state.watch;
    const entries = snap && Array.isArray(snap.continue) ? snap.continue : [];
    if (entries.length === 0) removeMode = false;
    const section = $('#homeContinue');
    const track = $('#continueTrack');
    if (!section || !track) return;
    section.classList.toggle('hidden', entries.length === 0);
    const active = document.activeElement;
    const focusedCard = active && active.classList && active.classList.contains('cont-card') ? active : null;
    const focusedId = focusedCard ? Number(focusedCard.getAttribute('data-episode-id')) : null;

    track.innerHTML = entries.map((entry) => AS.continueCardHtml(entry)).join('');
    track.scrollLeft = 0;
    updateCarouselArrows(track);
    applyRemoveMode();

    if (focusedId !== null) {
      const again = track.querySelector('.cont-card[data-episode-id="' + focusedId + '"]');
      if (again) AS.focusElement(again);
      else if (AS.state.view === 'home') AS.focusDefaultForView('home');
    }
  }

  async function removeEntry(entry, opts) {
    try {
      const snap = await api.removeContinue(entry.episodeId);
      AS.applyWatch(snap, { silent: true });
      refreshContinue();
      api.requestSync();
      if (!(opts && opts.noToast)) AS.toast('Rimosso da «Continua a guardare»');
    } catch (e) {
      AS.toast('Impossibile rimuovere: ' + (AS.cleanError(e) || 'errore di rete'));
    }
  }

  function openContinueMenu(entry) {
    AS.openDialog({
      title: entry.title + ' · Ep ' + entry.episodeNumber,
      items: [
        { label: 'Riprendi episodio', onClick: () => resumeEntry(entry) },
        { label: 'Rimuovi da «Continua a guardare»', onClick: () => removeEntry(entry) },
      ],
      actions: [{ label: 'Annulla', cancel: true }],
    });
  }

  async function resumeEntry(entry) {
    AS.toast('Avvio Ep ' + entry.episodeNumber + '…');
    let stream;
    try {
      stream = await api.resolve(entry.videoId, entry.quality);
    } catch (e) {
      AS.toast('Impossibile riprendere: ' + (AS.cleanError(e) || 'errore di rete'));
      return;
    }
    if (!AS.player) return;
    const saved = (AS.state.watch && Array.isArray(AS.state.watch.savedAnime) ? AS.state.watch.savedAnime : [])
      .find((item) => Number(item.animeId) === Number(entry.animeId));
    const record = AS.records.get(Number(entry.animeId)) || (saved && saved.record) || null;
    AS.player.open(
      {
        stream,
        episodeId: entry.episodeId,
        videoId: entry.videoId,
        rendition: { quality: stream.quality || entry.quality, sizeKb: 0 },
        animeId: entry.animeId,
        title: entry.title,
        posterUrl: entry.posterUrl,
        episodeNumber: entry.episodeNumber,
        language: entry.language,
        positionMs: entry.positionMs,
        malId: entry.malId || (record && record.malId) || 0,
        episodeCount: record ? record.episodeCount : 0,
        record,
      },
      { fromDetail: false }
    );
  }

  // ------------------------------------------------------------------ lifecycle
  AS.home = {
    init() {
      if (!built) build();
    },
    onShown() {
      if (!built) build();
      refreshContinue();
      updateHeroListButton(heroItems[heroIndex]);
      if (!loadedOnce) {
        loadedOnce = true;
        for (const row of rows) loadRow(row);
      }
      scheduleHeroTimer();
    },
    onHidden() {
      stopHeroTimer();
    },
    refreshContinue,
    resumeEntry,
    removeEntry,
  };
})();
