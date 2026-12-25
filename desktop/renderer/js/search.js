'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;
  const esc = AS.esc;

  let built = false;
  let loadedOnce = false;
  let searchTimer = null;

  const state = {
    filter: 'all',
    token: 0,
    currentQuery: '',
    currentPage: 1,
    lastPage: 1,
    loading: false,
    loadingMore: false,
    items: [],
    advancedFilters: { genre: '', year: '', studio: '', sort: '' },
    retryAction: null,
    lastRetryAt: 0,
  };

  function build() {
    const view = $('#view-search');
    if (!view) return;
    view.innerHTML =
      '<div id="searchHeader">' +
        '<div class="search-field"><svg class="ui-icon" viewBox="0 0 24 24" width="19" height="19" aria-hidden="true">' +
          '<circle cx="10.5" cy="10.5" r="6.5" /><path d="m15.5 15.5 4.5 4.5" />' +
        '</svg><input id="searchInput" class="input focusable" type="text" spellcheck="false" autocomplete="off" ' +
          'placeholder="Cerca un anime…" />' +
          '<button id="btnClearSearch" class="search-clear hidden focusable" type="button" aria-label="Cancella ricerca"><svg class="ui-icon" viewBox="0 0 24 24" width="15" height="15" aria-hidden="true"><path d="m6 6 12 12M18 6 6 18" /></svg></button></div>' +
        '<button id="btnSearch" class="btn search-submit focusable" type="button"><svg class="ui-icon" viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">' +
          '<circle cx="10.5" cy="10.5" r="6.5" /><path d="m15.5 15.5 4.5 4.5" />' +
        '</svg>Cerca</button>' +
      '</div>' +
      '<div id="searchFilters">' +
        '<span class="filter-label">MOSTRA:</span>' +
        '<button id="chipAll" class="chip focusable selected" type="button" aria-pressed="true">Tutti</button>' +
        '<button id="chipDub" class="chip focusable" type="button" aria-pressed="false">Doppiati (ITA)</button>' +
        '<button id="chipSub" class="chip focusable" type="button" aria-pressed="false">Sottotitolati</button>' +
        '<button id="btnAdvancedFilters" class="chip advanced-toggle focusable" type="button" aria-expanded="false" aria-controls="advancedSearch">' +
          'Filtri avanzati <span aria-hidden="true"><svg class="ui-icon" viewBox="0 0 24 24" width="12" height="12"><path d="m6 9 6 6 6-6" /></svg></span></button>' +
      '</div>' +
      '<div id="advancedSearch" class="advanced-search hidden">' +
        '<label>Genere<select id="filterGenre" class="focusable"><option value="">Tutti</option></select></label>' +
        '<label>Anno<select id="filterYear" class="focusable"><option value="">Tutti</option></select></label>' +
        '<label>Studio<select id="filterStudio" class="focusable"><option value="">Tutti</option></select></label>' +
        '<label>Ordina per<select id="filterSort" class="focusable">' +
          '<option value="">Rilevanza</option><option value="title">Titolo A–Z</option>' +
          '<option value="year">Anno più recente</option><option value="score">Voto più alto</option></select></label>' +
        '<button id="resetAdvancedFilters" class="btn btn-ghost focusable" type="button">Azzera filtri</button>' +
      '</div>' +
      '<div id="searchStatus" class="mono"></div>' +
      '<div id="searchProgressWrap"><div id="searchProgress" class="hidden"><div id="searchProgressFill"></div></div></div>' +
      '<div id="searchScroll" data-scroll-key="search"><div id="searchGrid"></div></div>';

    $('#btnSearch').addEventListener('click', () => {
      clearTimeout(searchTimer);
      doSearch();
    });
    $('#searchInput').addEventListener('input', scheduleSearch);
    $('#btnClearSearch').addEventListener('click', () => {
      const input = $('#searchInput');
      input.value = '';
      syncClearButton();
      input.focus();
      scheduleSearch();
    });
    $('#searchInput').addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        e.preventDefault();
        e.stopPropagation();
        clearTimeout(searchTimer);
        doSearch();
      } else if (e.key === 'ArrowDown') {
        e.preventDefault();
        e.stopPropagation();
        AS.focusElement($('#chipAll'));
      }
    });
    $('#chipAll').addEventListener('click', () => setFilter('all'));
    $('#chipDub').addEventListener('click', () => setFilter('dub'));
    $('#chipSub').addEventListener('click', () => setFilter('sub'));
    $('#btnAdvancedFilters').addEventListener('click', () => {
      const expanded = $('#btnAdvancedFilters').getAttribute('aria-expanded') === 'true';
      $('#btnAdvancedFilters').setAttribute('aria-expanded', expanded ? 'false' : 'true');
      $('#advancedSearch').classList.toggle('hidden', expanded);
    });
    for (const key of ['genre', 'year', 'studio', 'sort']) {
      $('#filter' + key[0].toUpperCase() + key.slice(1)).addEventListener('change', (event) => {
        state.advancedFilters[key] = event.currentTarget.value;
        renderGrid();
        updateStatus(state.currentQuery, state.items.length);
      });
    }
    $('#resetAdvancedFilters').addEventListener('click', () => {
      state.advancedFilters = { genre: '', year: '', studio: '', sort: '' };
      for (const id of ['filterGenre', 'filterYear', 'filterStudio', 'filterSort']) $('#' + id).value = '';
      renderGrid();
      updateStatus(state.currentQuery, state.items.length);
    });

    const status = $('#searchStatus');
    status.addEventListener('click', () => {
      if (state.retryAction) state.retryAction();
    });
    status.addEventListener('keydown', (e) => {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      if (!state.retryAction) return;
      e.preventDefault();
      e.stopPropagation();
      state.retryAction();
    });

    const grid = $('#searchGrid');
    grid.addEventListener('click', (e) => {
      const suggestion = e.target.closest('[data-search-suggestion]');
      if (suggestion) {
        const input = $('#searchInput');
        input.value = suggestion.getAttribute('data-search-suggestion') || '';
        syncClearButton();
        scheduleSearch();
        input.focus();
        return;
      }
      if (e.target.closest('[data-load-more]')) {
        loadNextPage();
        return;
      }
      const card = e.target.closest('.card');
      if (!card) return;
      const rec = AS.records.get(Number(card.getAttribute('data-anime-id')));
      if (rec && AS.detail) AS.detail.open(rec);
    });
    grid.addEventListener('keydown', (e) => {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      const card = e.target.closest('.card');
      if (!card) return;
      e.preventDefault();
      e.stopPropagation();
      const rec = AS.records.get(Number(card.getAttribute('data-anime-id')));
      if (rec && AS.detail) AS.detail.open(rec);
    });

    const scroller = $('#searchScroll');
    scroller.addEventListener(
      'scroll',
      () => {
        AS.pageScrolled(scroller, false);
      },
      { passive: true }
    );

    built = true;
    updateColumns();
  }

  function updateColumns() {
    const scroller = $('#searchScroll');
    const grid = $('#searchGrid');
    if (!scroller || !grid) return;
    const width = scroller.clientWidth || window.innerWidth;
    const cols = Math.max(2, Math.floor((width + 4) / 106));
    grid.style.setProperty('--cols', String(cols));
  }

  function rememberAll(items) {
    for (const rec of items) AS.rememberRecord(rec);
  }

  function setFilter(newFilter) {
    clearTimeout(searchTimer);
    state.filter = newFilter;
    const map = { all: '#chipAll', dub: '#chipDub', sub: '#chipSub' };
    for (const key of Object.keys(map)) {
      const el = $(map[key]);
      if (el) {
        el.classList.toggle('selected', key === newFilter);
        el.setAttribute('aria-pressed', key === newFilter ? 'true' : 'false');
      }
    }
    doSearch();
  }

  function setStatusAction(action) {
    state.retryAction = typeof action === 'function' ? action : null;
    const status = $('#searchStatus');
    if (!status) return;
    status.classList.toggle('action', !!state.retryAction);
    status.classList.toggle('focusable', !!state.retryAction);
    if (state.retryAction) status.setAttribute('tabindex', '0');
    else status.setAttribute('tabindex', '-1');
  }

  function setProgress(visible) {
    const p = $('#searchProgress');
    if (p) p.classList.toggle('hidden', !visible);
  }

  function scheduleSearch() {
    clearTimeout(searchTimer);
    state.token++;
    syncClearButton();
    const status = $('#searchStatus');
    if (status) status.textContent = 'Ricerca in corso…';
    setStatusAction(null);
    setProgress(true);
    searchTimer = setTimeout(() => {
      searchTimer = null;
      doSearch();
    }, 250);
  }

  function syncClearButton() {
    const clear = $('#btnClearSearch');
    const input = $('#searchInput');
    if (clear && input) clear.classList.toggle('hidden', !input.value);
  }

  async function fetchPage(query, page) {
    let result;
    if (query) {
      result = await api.archive({
        query,
        language: state.filter === 'dub' ? 'ita' : null,
        page,
      });
    } else if (state.filter === 'dub') {
      result = await api.archive({ language: 'ita', sortBy: 'members', page });
    } else {
      result = await api.archive({ sortBy: 'members', page });
    }
    const items = result && Array.isArray(result.items) ? result.items : [];
    const filtered = state.filter === 'sub' ? items.filter((it) => !AS.isDubbed(it)) : items;
    return { ...result, items: filtered };
  }

  function renderGrid() {
    const grid = $('#searchGrid');
    if (!grid) return;
    const items = filteredItems();
    const more = state.currentPage < state.lastPage
      ? '<div class="search-more"><button class="btn btn-ghost focusable" type="button" data-load-more>Carica altri risultati</button></div>'
      : '';
    grid.innerHTML = items.length
      ? items.map((rec) => AS.cardHtml(rec)).join('') + more
      : '<div class="search-empty"><span class="search-empty-mark"><svg class="ui-icon" viewBox="0 0 24 24" width="40" height="40" aria-hidden="true"><circle cx="10.5" cy="10.5" r="6.5" /><path d="m15.5 15.5 4.5 4.5" /><path d="m8.5 8.5 4 4M12.5 8.5l-4 4" /></svg></span><strong>' +
        (state.items.length ? 'Nessun anime corrisponde ai filtri selezionati' : 'Nessun risultato trovato') +
        '</strong><span>Prova a modificare la ricerca o dai un’occhiata a questi titoli:</span>' +
        '<div class="search-suggestions">' +
          ['One Piece', 'Naruto', 'Demon Slayer'].map((title) =>
            '<button class="chip focusable" type="button" data-search-suggestion="' + esc(title) + '">' + esc(title) + '</button>'
          ).join('') +
        '</div></div>' + more;
  }

  function appendCards() {
    const grid = $('#searchGrid');
    if (!grid) return;
    const active = document.activeElement;
    const focusedCard = active && active.classList && active.classList.contains('card') ? active : null;
    const focusedId = focusedCard ? focusedCard.getAttribute('data-anime-id') : null;
    populateAdvancedFilters();
    renderGrid();
    if (focusedId !== null) {
      const again = grid.querySelector('.card[data-anime-id="' + focusedId + '"]');
      if (again && document.activeElement !== again) AS.focusElement(again);
    }
  }

  function filteredItems() {
    const filters = state.advancedFilters;
    const items = state.items.filter((record) =>
      (!filters.genre || record.genres.includes(filters.genre)) &&
      (!filters.year || String(record.year) === filters.year) &&
      (!filters.studio || record.studios.includes(filters.studio))
    );
    if (filters.sort === 'title') items.sort((a, b) => a.title.localeCompare(b.title, 'it'));
    else if (filters.sort === 'year') items.sort((a, b) => (Number(b.year) || 0) - (Number(a.year) || 0));
    else if (filters.sort === 'score') items.sort((a, b) => (Number(b.score) || 0) - (Number(a.score) || 0));
    return items;
  }

  function populateAdvancedFilters() {
    const fields = [
      { key: 'genre', id: '#filterGenre', values: (record) => record.genres },
      { key: 'year', id: '#filterYear', values: (record) => record.year ? [String(record.year)] : [] },
      { key: 'studio', id: '#filterStudio', values: (record) => record.studios },
    ];
    for (const field of fields) {
      const select = $(field.id);
      if (!select) continue;
      const values = [...new Set(state.items.flatMap(field.values))].sort((a, b) => a.localeCompare(b, 'it'));
      const current = state.advancedFilters[field.key];
      select.innerHTML = '<option value="">Tutti</option>' + values
        .map((value) => '<option value="' + esc(value) + '">' + esc(value) + '</option>')
        .join('');
      if (values.includes(current)) select.value = current;
      else state.advancedFilters[field.key] = '';
    }
  }

  function updateStatus(query, count) {
    setStatusAction(null);
    const status = $('#searchStatus');
    if (!status) return;
    let text;
    if (count === 0 && state.currentPage >= state.lastPage) text = 'Nessun risultato';
    else if (!query && state.filter === 'all' && !Object.values(state.advancedFilters).some(Boolean)) {
      text = 'TENDENZA  ·  ' + count + ' titoli';
    }
    else if (!query) text = count + ' titoli';
    else text = count + ' risultati per «' + query + '»';
    if (Object.values(state.advancedFilters).some(Boolean)) {
      text = filteredItems().length + ' risultati filtrati · ' + count + ' titoli caricati';
    }
    status.textContent = text;
  }

  async function doSearch() {
    const input = $('#searchInput');
    const query = input ? input.value.trim() : '';
    const token = ++state.token;
    state.currentQuery = query;
    state.currentPage = 1;
    state.lastPage = 1;
    state.loading = true;
    state.loadingMore = false;
    setProgress(true);
    const status = $('#searchStatus');
    if (status) status.textContent = 'Ricerca in corso…';
    setStatusAction(null);

    let result;
    try {
      result = { ok: true, page: await fetchPage(query, 1) };
    } catch (e) {
      result = { ok: false, error: e };
    }
    if (token !== state.token) return;
    state.loading = false;
    setProgress(false);
    if (result.ok) {
      const page = result.page;
      const items = page.items || [];
      rememberAll(items);
      const seen = new Set();
      state.items = [];
      for (const it of items) {
        const id = Number(it.id);
        if (seen.has(id)) continue;
        seen.add(id);
        state.items.push(it);
      }
      state.currentPage = Math.max(Number(page.currentPage) || 1, 1);
      state.lastPage = Math.max(Number(page.lastPage) || state.currentPage, state.currentPage);
      populateAdvancedFilters();
      renderGrid();
      const scroller = $('#searchScroll');
      if (scroller) scroller.scrollTop = 0;
      updateStatus(query, state.items.length);
      if (items.length === 0 && state.currentPage < state.lastPage) loadNextPage();
    } else {
      state.items = [];
      renderGrid();
      const msg = AS.cleanError(result.error) || 'Errore di rete';
      if (status) status.textContent = 'Errore: ' + msg + ' - premi Invio per riprovare';
      setStatusAction(() => doSearch());
    }
  }

  async function loadNextPage() {
    if (state.loading || state.loadingMore) return;
    if (state.currentPage >= state.lastPage) return;
    const token = state.token;
    const next = state.currentPage + 1;
    const query = state.currentQuery;
    state.loadingMore = true;
    let result;
    try {
      result = { ok: true, page: await fetchPage(query, next) };
    } catch (e) {
      result = { ok: false, error: e };
    }
    state.loadingMore = false;
    if (token !== state.token) return;
    if (result.ok) {
      const page = result.page;
      const raw = page.items || [];
      const seen = new Set(state.items.map((it) => Number(it.id)));
      const fresh = [];
      for (const it of raw) {
        const id = Number(it.id);
        if (seen.has(id)) continue;
        seen.add(id);
        fresh.push(it);
      }
      rememberAll(fresh);
      state.items = state.items.concat(fresh);
      state.currentPage = Math.max(Number(page.currentPage) || next, next);
      state.lastPage = Math.max(Number(page.lastPage) || state.currentPage, state.currentPage);
      appendCards();
      updateStatus(query, state.items.length);
      if (raw.length === 0 && state.currentPage < state.lastPage) loadNextPage();
    } else {
      const msg = AS.cleanError(result.error) || 'Errore di rete';
      const status = $('#searchStatus');
      if (status) {
        status.textContent =
          'Errore: ' + msg + ' - ' + state.items.length + ' titoli - premi Invio per riprovare';
      }
      setStatusAction(() => loadNextPage());
    }
  }

  function onScroll(fromWheel) {
    const scroller = $('#searchScroll');
    if (!scroller) return;
    if (!AS.nearBottom(scroller, 300)) return;
    if (state.retryAction) {
      const now = Date.now();
      if (now - state.lastRetryAt < 700) return;
      state.lastRetryAt = now;
      const action = state.retryAction;
      action();
      return;
    }
    if (state.currentPage < state.lastPage) loadNextPage();
  }

  function onShown() {
    if (!built) build();
    updateColumns();
    syncClearButton();
    if (!loadedOnce) {
      loadedOnce = true;
      doSearch();
    }
  }

  AS.search = {
    init() {
      if (!built) build();
    },
    onShown,
    onHidden() {},
    onScroll,
    updateColumns,
  };

  window.addEventListener('resize', () => {
    if (built) updateColumns();
  });
})();
