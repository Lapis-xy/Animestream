'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;
  const esc = AS.esc;

  const EMPTY_ICON_CLOCK = '<svg class="ui-icon" viewBox="0 0 24 24" width="36" height="36" aria-hidden="true"><circle cx="12" cy="12" r="8.5" /><path d="M12 7.5V12l3 2" /></svg>';
  const EMPTY_ICON_TROPHY = '<svg class="ui-icon" viewBox="0 0 24 24" width="36" height="36" aria-hidden="true"><path d="M7 4h10v5a5 5 0 0 1-10 0z" /><path d="M7 5.5H4.5v1A3.5 3.5 0 0 0 8 10" /><path d="M17 5.5h2.5v1A3.5 3.5 0 0 1 16 10" /><path d="M12 14v3.5" /><path d="M8 20.5h8" /><path d="M9.5 17.5h5" /></svg>';
  const EMPTY_ICON_BOOKMARK = '<svg class="ui-icon" viewBox="0 0 24 24" width="36" height="36" aria-hidden="true"><path d="M6.5 3.5h11A1.5 1.5 0 0 1 19 5v15.5l-7-4.4-7 4.4V5a1.5 1.5 0 0 1 1.5-1.5z" /></svg>';

  let built = false;
  let currentTab = 'continue';
  let continueRemoveMode = false;
  let longPressTimer = null;
  let longPressFired = false;

  const TAB_IDS = {
    continue: '#tabContinue',
    plan: '#tabPlan',
    watching: '#tabWatching',
    completed: '#tabCompleted',
  };

  function build() {
    const view = $('#view-list');
    if (!view) return;
    view.innerHTML =
      '<div class="library-header">' +
        '<div><div class="library-eyebrow">ANIMESTREAM · LA TUA RACCOLTA</div>' +
          '<h1 class="list-title">La mia lista</h1><div id="listSummary" class="library-summary"></div></div>' +
        '<button id="btnListRemoveMode" class="btn btn-ghost focusable hidden" type="button">Rimuovi</button>' +
      '</div>' +
      '<div id="libraryStats" class="library-stats">' +
        '<button class="library-stat focusable active" type="button" data-list-tab="continue"><span>Riprendi</span><svg class="library-stat-icon" viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="8.5" /><path d="M12 7.25V12l3 2" /></svg><strong id="statContinue">0</strong><small>episodi in sospeso</small></button>' +
        '<button class="library-stat focusable" type="button" data-list-tab="watching"><span>In visione</span><svg class="library-stat-icon" viewBox="0 0 24 24" aria-hidden="true"><rect x="3" y="4.5" width="18" height="13" rx="2.5" /><path d="M8.5 21h7M12 17.5V21M10 8.5l4 2.25L10 13z" /></svg><strong id="statWatching">0</strong><small>anime attivi</small></button>' +
        '<button class="library-stat focusable" type="button" data-list-tab="plan"><span>Da vedere</span><svg class="library-stat-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M6.5 3.5h11A1.5 1.5 0 0 1 19 5v15.5l-7-4.4-7 4.4V5a1.5 1.5 0 0 1 1.5-1.5z" /></svg><strong id="statPlan">0</strong><small>nella tua lista</small></button>' +
        '<button class="library-stat focusable" type="button" data-list-tab="completed"><span>Conclusi</span><svg class="library-stat-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M7 4h10v5a5 5 0 0 1-10 0z" /><path d="M7 5.5H4.5v1A3.5 3.5 0 0 0 8 10" /><path d="M17 5.5h2.5v1A3.5 3.5 0 0 1 16 10" /><path d="M12 14v3.5" /><path d="M8 20.5h8" /><path d="M9.5 17.5h5" /></svg><strong id="statCompleted">0</strong><small>anime completati</small></button>' +
      '</div>' +
      '<div class="library-section-head"><div><span class="library-section-kicker">LA TUA SELEZIONE</span>' +
        '<h2 id="listSectionTitle">Riprendi la visione</h2></div></div>' +
      '<div id="listTabs" class="library-tabs">' +
        '<button id="tabContinue" class="chip focusable selected" type="button" aria-pressed="true">Continua</button>' +
        '<button id="tabWatching" class="chip focusable" type="button" aria-pressed="false">In visione</button>' +
        '<button id="tabPlan" class="chip focusable" type="button" aria-pressed="false">Da vedere</button>' +
        '<button id="tabCompleted" class="chip focusable" type="button" aria-pressed="false">Conclusi</button>' +
      '</div>' +
      '<div id="listScroll" class="library-scroll">' +
        '<div id="listFeaturedWrap"></div>' +
        '<div id="listMoreHeading" class="library-subheading hidden"><span>Episodi da riprendere</span><span></span></div>' +
        '<div id="listGrid" class="cont-grid"></div>' +
        '<div id="animeGrid" class="hidden"></div>' +
        '<div id="listEmpty" class="hidden"></div>' +
      '</div>';

    for (const key of Object.keys(TAB_IDS)) {
      $(TAB_IDS[key]).addEventListener('click', () => {
        selectTab(key);
      });
    }
    $('#libraryStats').addEventListener('click', (event) => {
      const stat = event.target.closest('.library-stat');
      if (stat) selectTab(stat.getAttribute('data-list-tab'));
    });

    $('#btnListRemoveMode').addEventListener('click', () => {
      const cont = currentContinue();
      if (cont.length === 0) continueRemoveMode = false;
      else continueRemoveMode = !continueRemoveMode;
      refresh();
      const btn = $('#btnListRemoveMode');
      if (btn && AS.isVisible(btn)) AS.focusElement(btn);
    });

    const scroller = $('#listScroll');
    scroller.addEventListener('click', (e) => {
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
        const entry = findContinue(Number(rem.getAttribute('data-remove-episode')));
        if (entry) removeEntry(entry);
        return;
      }
      const featureResume = e.target.closest('.feature-resume');
      if (featureResume) {
        const entry = findContinue(Number(featureResume.getAttribute('data-episode-id')));
        if (entry) AS.home.resumeEntry(entry);
        return;
      }
      const featureRemove = e.target.closest('.feature-remove');
      if (featureRemove) {
        const entry = findContinue(Number(featureRemove.getAttribute('data-episode-id')));
        if (entry) {
          if (continueRemoveMode) removeEntry(entry);
          else openContinueMenu(entry);
        }
        return;
      }
      const cont = e.target.closest('.cont-card');
      if (cont) {
        e.preventDefault();
        const entry = findContinue(Number(cont.getAttribute('data-episode-id')));
        if (!entry) return;
        if (cont.classList.contains('remove-mode')) removeEntry(entry);
        else AS.home.resumeEntry(entry);
        return;
      }
      const card = e.target.closest('.card');
      if (card) {
        const rec = AS.records.get(Number(card.getAttribute('data-anime-id')));
        if (rec && AS.detail) AS.detail.open(rec);
      }
    });

    scroller.addEventListener('contextmenu', (e) => {
      const feature = e.target.closest('.library-featured');
      if (feature) {
        e.preventDefault();
        const entry = findContinue(Number(feature.getAttribute('data-episode-id')));
        if (entry) openContinueMenu(entry);
        return;
      }
      const cont = e.target.closest('.cont-card');
      if (cont) {
        e.preventDefault();
        const entry = findContinue(Number(cont.getAttribute('data-episode-id')));
        if (entry) openContinueMenu(entry);
        return;
      }
      const card = e.target.closest('.card');
      if (card) {
        e.preventDefault();
        const rec = AS.records.get(Number(card.getAttribute('data-anime-id')));
        if (rec) showMoveDialog(rec);
      }
    });

    scroller.addEventListener('pointerdown', (e) => {
      if (e.button !== undefined && e.button !== 0) return;
      const cont = e.target.closest('.cont-card');
      const card = !cont ? e.target.closest('.card') : null;
      if (!cont && !card) return;
      if (cont && e.target.closest('.cont-remove')) return;
      clearTimeout(longPressTimer);
      const episodeId = cont ? Number(cont.getAttribute('data-episode-id')) : null;
      const animeId = card ? Number(card.getAttribute('data-anime-id')) : null;
      longPressTimer = setTimeout(() => {
        if (cont) {
          const entry = findContinue(episodeId);
          if (!entry) return;
          longPressFired = true;
          openContinueMenu(entry);
        } else {
          const rec = AS.records.get(animeId);
          if (!rec) return;
          longPressFired = true;
          showMoveDialog(rec);
        }
      }, 600);
    });
    const cancelLongPress = () => clearTimeout(longPressTimer);
    scroller.addEventListener('pointerup', cancelLongPress);
    scroller.addEventListener('pointercancel', cancelLongPress);
    scroller.addEventListener('pointerleave', cancelLongPress);
    scroller.addEventListener('pointermove', (e) => {
      if (longPressTimer && e.buttons === 0) cancelLongPress();
    });

    view.addEventListener('keydown', (e) => {
      if (e.key !== 'Delete' && e.key !== 'ContextMenu') return;
      const active = e.target;
      const feature = active && active.closest && active.closest('.library-featured');
      if (feature) {
        e.preventDefault();
        e.stopPropagation();
        const entry = findContinue(Number(feature.getAttribute('data-episode-id')));
        if (entry) openContinueMenu(entry);
      } else if (active && active.classList && active.classList.contains('cont-card')) {
        e.preventDefault();
        e.stopPropagation();
        const entry = findContinue(Number(active.getAttribute('data-episode-id')));
        if (entry) openContinueMenu(entry);
      } else if (active && active.classList && active.classList.contains('card')) {
        e.preventDefault();
        e.stopPropagation();
        const rec = AS.records.get(Number(active.getAttribute('data-anime-id')));
        if (rec) showMoveDialog(rec);
      }
    });

    built = true;
  }

  function snapshot() {
    return AS.state.watch || { continue: [], savedAnime: [] };
  }
  function currentContinue() {
    const s = snapshot();
    return Array.isArray(s.continue) ? s.continue : [];
  }
  function savedFor(status) {
    const s = snapshot();
    const list = Array.isArray(s.savedAnime) ? s.savedAnime : [];
    return list.filter((e) => e && e.status === status && e.record).map((e) => e.record);
  }
  function findContinue(episodeId) {
    return currentContinue().find((e) => Number(e.episodeId) === Number(episodeId)) || null;
  }

  function selectTab(key) {
    if (!TAB_IDS[key]) return;
    currentTab = key;
    if (key !== 'continue') continueRemoveMode = false;
    refresh();
  }

  function featuredContinueHtml(entry) {
    const percent = entry.durationMs > 0
      ? Math.max(0, Math.min(100, (entry.positionMs / entry.durationMs) * 100))
      : 0;
    const remaining = AS.remainingLabel(entry.positionMs, entry.durationMs);
    const episode = String(entry.episodeNumber || '').trim();
    const language = AS.langLabel(entry.language);
    return '<section class="library-featured' + (continueRemoveMode ? ' remove-mode' : '') +
      '" data-episode-id="' + esc(entry.episodeId) + '" aria-label="Riprendi ' + esc(entry.title) + '">' +
      '<div class="library-featured-art">' + AS.imgHtml(entry.posterUrl, entry.title) + '</div>' +
      '<div class="library-featured-copy"><span class="feature-kicker"><i></i>' +
        (continueRemoveMode ? 'GESTIONE RAPIDA' : 'CONTINUA A GUARDARE') + '</span>' +
        '<h3>' + esc(entry.title) + '</h3><p class="feature-episode">' +
        'Episodio ' + esc(episode || '?') + (language ? ' <span>·</span> ' + esc(language) : '') + '</p>' +
        '<div class="feature-progress-track"><span style="width:' + percent.toFixed(1) + '%"></span></div>' +
        '<div class="feature-progress-meta"><span>' + esc(AS.continueTime(entry.positionMs, entry.durationMs)) +
        '</span>' + (remaining ? '<span>' + esc(remaining) + '</span>' : '') + '</div>' +
        '<div class="feature-actions"><button class="feature-resume focusable" type="button" data-episode-id="' +
        esc(entry.episodeId) + '">' + (continueRemoveMode ? 'Riprendi comunque' : 'Riprendi episodio') +
        '</button><button class="feature-remove focusable" type="button" data-episode-id="' + esc(entry.episodeId) +
        '">' + (continueRemoveMode ? 'Rimuovi episodio' : 'Gestisci') + '</button></div>' +
      '</div><div class="feature-index">01 <span>/</span> ' + String(currentContinue().length).padStart(2, '0') + '</div>' +
      '</section>';
  }

  function updateColumns() {
    const scroller = $('#listScroll');
    if (!scroller) return;
    const width = scroller.clientWidth || window.innerWidth;
    const contCols = Math.min(6, Math.max(1, Math.floor(width / 260)));
    const savedCols = Math.max(4, Math.floor(width / 160));
    const contGrid = $('#listGrid');
    const animeGrid = $('#animeGrid');
    if (contGrid) contGrid.style.setProperty('--cols', String(contCols));
    if (animeGrid) animeGrid.style.setProperty('--cols-saved', String(savedCols));
  }

  function refresh() {
    if (!built) return;
    updateColumns();
    const cont = currentContinue();
    const plan = savedFor('plan');
    const watching = savedFor('watching');
    const completed = savedFor('completed');

    const tCont = $('#tabContinue');
    const tPlan = $('#tabPlan');
    const tWatch = $('#tabWatching');
    const tComp = $('#tabCompleted');
    tCont.textContent = 'Continua';
    tPlan.textContent = 'Da vedere';
    tWatch.textContent = 'In visione';
    tComp.textContent = 'Conclusi';
    $('#statContinue').textContent = String(cont.length).padStart(2, '0');
    $('#statWatching').textContent = String(watching.length).padStart(2, '0');
    $('#statPlan').textContent = String(plan.length).padStart(2, '0');
    $('#statCompleted').textContent = String(completed.length).padStart(2, '0');
    $('#listSummary').textContent = cont.length
      ? (cont.length === 1 ? '1 episodio da riprendere' : cont.length + ' episodi da riprendere') +
        ' · ' + watching.length + ' anime in visione'
      : watching.length + ' anime in visione · ' + completed.length + ' anime conclusi';
    $('#listSectionTitle').textContent = ({
      continue: 'Riprendi la visione',
      watching: 'I tuoi anime in corso',
      plan: 'La prossima maratona',
      completed: 'La collezione completata',
    })[currentTab];
    for (const key of Object.keys(TAB_IDS)) {
      const el = $(TAB_IDS[key]);
      if (el) {
        el.classList.toggle('selected', key === currentTab);
        el.setAttribute('aria-pressed', key === currentTab ? 'true' : 'false');
      }
      const stat = $('#libraryStats [data-list-tab="' + key + '"]');
      if (stat) stat.classList.toggle('active', key === currentTab);
    }

    const active = document.activeElement;
    let keepCard = null;
    let keepAnime = null;
    if (active && active.classList) {
      if (active.classList.contains('cont-card')) keepCard = active.getAttribute('data-episode-id');
      else if (active.classList.contains('card')) keepAnime = active.getAttribute('data-anime-id');
    }

    const contGrid = $('#listGrid');
    const featuredWrap = $('#listFeaturedWrap');
    const animeGrid = $('#animeGrid');
    const empty = $('#listEmpty');
    const removeBtn = $('#btnListRemoveMode');

    if (currentTab === 'continue') {
      if (cont.length === 0) continueRemoveMode = false;
      contGrid.classList.remove('hidden');
      animeGrid.classList.add('hidden');
      featuredWrap.innerHTML = '';
      $('#listMoreHeading').classList.toggle('hidden', cont.length === 0);
      $('#listMoreHeading span:last-child').textContent = cont.length > 0
        ? (cont.length === 1 ? '1 episodio' : String(cont.length) + ' episodi')
        : '';
      removeBtn.classList.toggle('hidden', cont.length === 0);
      removeBtn.classList.toggle('selected', continueRemoveMode);
      removeBtn.textContent = continueRemoveMode ? 'Fine' : 'Rimuovi';
      contGrid.classList.toggle('hidden', cont.length === 0);
      contGrid.innerHTML = cont
        .map((entry) => {
          let html = AS.continueCardHtml(entry);
          if (continueRemoveMode) {
            html = html.replace('class="cont-card focusable"', 'class="cont-card focusable remove-mode"');
          }
          return html;
        })
        .join('');
      empty.classList.toggle('hidden', cont.length > 0);
      empty.innerHTML = cont.length ? '' :
        '<div class="library-empty-mark">' + EMPTY_ICON_CLOCK + '</div><h3>La prossima visione ti aspetta</h3>' +
        '<p>Quando metti in pausa un episodio, lo ritroverai qui con i tuoi progressi.</p>' +
        '<button class="btn btn-primary focusable" type="button" data-open-search>Esplora gli anime</button>';
    } else {
      featuredWrap.innerHTML = '';
      removeBtn.classList.add('hidden');
      contGrid.classList.add('hidden');
      animeGrid.classList.remove('hidden');
      const list = currentTab === 'plan' ? plan : currentTab === 'watching' ? watching : completed;
      for (const rec of list) AS.rememberRecord(rec);
      animeGrid.innerHTML = list.map((rec) => AS.cardHtml(rec, { listStatus: currentTab })).join('');
      empty.classList.toggle('hidden', list.length > 0);
      empty.innerHTML = list.length ? '' :
        '<div class="library-empty-mark">' + (currentTab === 'completed' ? EMPTY_ICON_TROPHY : EMPTY_ICON_BOOKMARK) + '</div>' +
        '<h3>' + (currentTab === 'plan' ? 'Fai spazio alle nuove storie' : currentTab === 'watching' ? 'Ancora nessuna maratona attiva' : 'La tua collezione inizia da qui') + '</h3>' +
        '<p>' + (currentTab === 'completed' ? 'Gli anime che hai finito appariranno qui.' : 'Aggiungi un anime alla lista e lo ritroverai sempre qui.') + '</p>' +
        '<button class="btn btn-primary focusable" type="button" data-open-search>Scopri un anime</button>';
    }

    const explore = empty.querySelector('[data-open-search]');
    if (explore) explore.addEventListener('click', () => AS.showTab('search'));

    if (keepCard !== null) {
      const again = contGrid.querySelector('.cont-card[data-episode-id="' + keepCard + '"]');
      if (again && AS.isVisible(again)) {
        AS.focusElement(again);
        return;
      }
      if (AS.state.view === 'list') AS.focusDefaultForView('list');
    } else if (keepAnime !== null) {
      const again = animeGrid.querySelector('.card[data-anime-id="' + keepAnime + '"]');
      if (again && AS.isVisible(again)) {
        AS.focusElement(again);
        return;
      }
      if (AS.state.view === 'list') AS.focusDefaultForView('list');
    }

    if (AS.state.view === 'list' && active && active.classList &&
      active.classList.contains('library-stat') && AS.isVisible(active)) {
      AS.focusElement($('#libraryStats [data-list-tab="' + active.getAttribute('data-list-tab') + '"]'));
    }
  }

  async function removeEntry(entry) {
    try {
      const snap = await api.removeContinue(entry.episodeId);
      AS.applyWatch(snap, { silent: true });
      refresh();
      api.requestSync();
      AS.toast('Rimosso da «Continua a guardare»');
    } catch (e) {
      AS.toast('Impossibile rimuovere: ' + (AS.cleanError(e) || 'errore di rete'));
    }
  }

  function openContinueMenu(entry) {
    AS.openDialog({
      title: entry.title + ' · Ep ' + entry.episodeNumber,
      items: [
        { label: 'Riprendi episodio', onClick: () => AS.home.resumeEntry(entry) },
        { label: 'Rimuovi da «Continua a guardare»', onClick: () => removeEntry(entry) },
      ],
      actions: [{ label: 'Annulla', cancel: true }],
    });
  }

  function statusLabel(status) {
    if (status === 'plan') return 'Da vedere';
    if (status === 'watching') return 'In visione';
    if (status === 'completed') return 'Completato';
    return '+ Da vedere';
  }

  async function updateStatus(record, newStatus) {
    try {
      const snap = await api.setAnimeStatus(record, newStatus);
      AS.applyWatch(snap, { silent: true });
      refresh();
      api.requestSync();
      if (newStatus === null) AS.toast('Rimosso dalla lista');
      else AS.toast('Spostato in «' + statusLabel(newStatus) + '»');
    } catch (e) {
      AS.toast('Operazione non riuscita: ' + (AS.cleanError(e) || 'errore di rete'));
    }
  }

  function showMoveDialog(record) {
    AS.openDialog({
      title: record.title,
      items: [
        { label: 'Sposta in «Da vedere»', onClick: () => updateStatus(record, 'plan') },
        { label: 'Sposta in «In visione»', onClick: () => updateStatus(record, 'watching') },
        { label: 'Segna come «Completato»', onClick: () => updateStatus(record, 'completed') },
        { label: 'Rimuovi dalla lista', onClick: () => updateStatus(record, null) },
      ],
      actions: [{ label: 'Annulla', cancel: true }],
    });
  }

  function focusInitial() {
    if (currentTab === 'continue' && currentContinue().length > 0) {
      const card = $('#listGrid .cont-card');
      if (card) return AS.focusElement(card);
    }
    const el = $(TAB_IDS[currentTab]);
    if (el) return AS.focusElement(el);
    return false;
  }

  AS.list = {
    init() {
      if (!built) build();
      updateColumns();
    },
    onShown() {
      if (!built) build();
      refresh();
    },
    onHidden() {},
    refresh,
    focusInitial,
  };

  window.addEventListener('resize', () => {
    if (built) updateColumns();
  });
})();
