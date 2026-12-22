'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;
  const esc = AS.esc;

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
      '<div class="list-header">' +
        '<div class="list-title">La mia lista</div>' +
        '<div id="listHint" class="list-header-hint"></div>' +
      '</div>' +
      '<div id="listTabs">' +
        '<button id="tabContinue" class="chip focusable selected" type="button">Continua</button>' +
        '<button id="tabPlan" class="chip focusable" type="button">Da vedere</button>' +
        '<button id="tabWatching" class="chip focusable" type="button">In visione</button>' +
        '<button id="tabCompleted" class="chip focusable" type="button">Completati</button>' +
        '<button id="btnListRemoveMode" class="btn btn-ghost focusable hidden" type="button">Rimuovi</button>' +
      '</div>' +
      '<div id="listScroll">' +
        '<div id="listGrid" class="cont-grid"></div>' +
        '<div id="animeGrid" class="hidden"></div>' +
        '<div id="listEmpty" class="hidden"></div>' +
      '</div>';

    for (const key of Object.keys(TAB_IDS)) {
      $(TAB_IDS[key]).addEventListener('click', () => {
        currentTab = key;
        if (key !== 'continue') continueRemoveMode = false;
        refresh();
      });
    }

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
      if (active && active.classList && active.classList.contains('cont-card')) {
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

  function updateColumns() {
    const scroller = $('#listScroll');
    if (!scroller) return;
    const width = scroller.clientWidth || window.innerWidth;
    const contCols = Math.min(3, Math.max(2, Math.floor(width / 300)));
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
    tCont.textContent = 'Continua (' + cont.length + ')';
    tPlan.textContent = 'Da vedere (' + plan.length + ')';
    tWatch.textContent = 'In visione (' + watching.length + ')';
    tComp.textContent = 'Completati (' + completed.length + ')';
    for (const key of Object.keys(TAB_IDS)) {
      const el = $(TAB_IDS[key]);
      if (el) el.classList.toggle('selected', key === currentTab);
    }

    const active = document.activeElement;
    let keepCard = null;
    let keepAnime = null;
    if (active && active.classList) {
      if (active.classList.contains('cont-card')) keepCard = active.getAttribute('data-episode-id');
      else if (active.classList.contains('card')) keepAnime = active.getAttribute('data-anime-id');
    }

    const contGrid = $('#listGrid');
    const animeGrid = $('#animeGrid');
    const empty = $('#listEmpty');
    const removeBtn = $('#btnListRemoveMode');
    const hint = $('#listHint');

    if (currentTab === 'continue') {
      if (cont.length === 0) continueRemoveMode = false;
      contGrid.classList.remove('hidden');
      animeGrid.classList.add('hidden');
      removeBtn.classList.toggle('hidden', cont.length === 0);
      removeBtn.classList.toggle('selected', continueRemoveMode);
      removeBtn.textContent = continueRemoveMode ? 'Fine' : 'Rimuovi';
      hint.textContent = continueRemoveMode
        ? 'OK: rimuovi subito  ·  premi «Fine» per uscire'
        : 'OK: riprendi  ·  «Rimuovi» o tieni premuto OK per eliminare';
      contGrid.innerHTML = cont
        .map((entry) => {
          let html = AS.continueCardHtml(entry);
          if (continueRemoveMode) {
            html = html.replace('class="cont-card focusable"', 'class="cont-card focusable remove-mode"');
            html = html.replace('>✕</button>', '>Rimuovi ✕</button>');
          }
          return html;
        })
        .join('');
      empty.classList.toggle('hidden', cont.length > 0);
      empty.textContent = 'Non hai ancora episodi da riprendere.\nApri un anime dalla Home e inizia a guardare.';
    } else {
      removeBtn.classList.add('hidden');
      contGrid.classList.add('hidden');
      animeGrid.classList.remove('hidden');
      hint.textContent = 'OK: apri scheda  ·  tieni premuto OK: sposta o rimuovi';
      const list = currentTab === 'plan' ? plan : currentTab === 'watching' ? watching : completed;
      for (const rec of list) AS.rememberRecord(rec);
      animeGrid.innerHTML = list.map((rec) => AS.cardHtml(rec)).join('');
      empty.classList.toggle('hidden', list.length > 0);
      empty.textContent =
        currentTab === 'plan'
          ? 'Nessun anime in «Da vedere».\nApri una scheda anime e premi «+ Da vedere».'
          : currentTab === 'watching'
            ? 'Nessun anime in «In visione».\nSposta un anime qui dalla scheda o tenendo premuto OK.'
            : 'Nessun anime in «Completati».\nSegna le serie finite dalla scheda anime.';
    }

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
