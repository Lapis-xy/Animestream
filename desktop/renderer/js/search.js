'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;
  const esc = AS.esc;

  let built = false;
  let loadedOnce = false;

  const state = {
    filter: 'all',
    token: 0,
    currentQuery: '',
    currentPage: 1,
    lastPage: 1,
    loading: false,
    loadingMore: false,
    items: [],
    retryAction: null,
    lastRetryAt: 0,
  };

  function build() {
    const view = $('#view-search');
    if (!view) return;
    view.innerHTML =
      '<div id="searchHeader">' +
        '<input id="searchInput" class="input focusable" type="text" spellcheck="false" autocomplete="off" ' +
          'placeholder="Cerca un anime…  (premi OK per la tastiera)" />' +
        '<button id="btnSearch" class="btn btn-primary focusable" type="button">Cerca</button>' +
      '</div>' +
      '<div id="searchFilters">' +
        '<span class="filter-label">MOSTRA:</span>' +
        '<button id="chipAll" class="chip focusable selected" type="button">Tutti</button>' +
        '<button id="chipDub" class="chip focusable" type="button">Doppiati (ITA)</button>' +
        '<button id="chipSub" class="chip focusable" type="button">Sottotitolati</button>' +
      '</div>' +
      '<div id="searchStatus" class="mono"></div>' +
      '<div id="searchProgressWrap"><div id="searchProgress" class="hidden"><div id="searchProgressFill"></div></div></div>' +
      '<div id="searchScroll" data-scroll-key="search"><div id="searchGrid"></div></div>';

    $('#btnSearch').addEventListener('click', () => doSearch());
    $('#searchInput').addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        e.preventDefault();
        e.stopPropagation();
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
    const cols = Math.max(2, Math.floor(width / 156));
    grid.style.setProperty('--cols', String(cols));
  }

  function rememberAll(items) {
    for (const rec of items) AS.rememberRecord(rec);
  }

  function setFilter(newFilter) {
    state.filter = newFilter;
    const map = { all: '#chipAll', dub: '#chipDub', sub: '#chipSub' };
    for (const key of Object.keys(map)) {
      const el = $(map[key]);
      if (el) el.classList.toggle('selected', key === newFilter);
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
    grid.innerHTML = state.items.map((rec) => AS.cardHtml(rec)).join('');
  }

  function appendCards(newItems) {
    const grid = $('#searchGrid');
    if (!grid || newItems.length === 0) return;
    const active = document.activeElement;
    const focusedCard = active && active.classList && active.classList.contains('card') ? active : null;
    const focusedId = focusedCard ? focusedCard.getAttribute('data-anime-id') : null;
    grid.insertAdjacentHTML('beforeend', newItems.map((rec) => AS.cardHtml(rec)).join(''));
    if (focusedId !== null) {
      const again = grid.querySelector('.card[data-anime-id="' + focusedId + '"]');
      if (again && document.activeElement !== again) AS.focusElement(again);
    }
  }

  function updateStatus(query, count) {
    setStatusAction(null);
    const status = $('#searchStatus');
    if (!status) return;
    let text;
    if (count === 0 && state.currentPage >= state.lastPage) text = 'Nessun risultato';
    else if (!query && state.filter === 'all') text = 'Di tendenza  ·  ' + count + ' titoli';
    else if (!query) text = count + ' titoli';
    else text = count + ' risultati per «' + query + '»';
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
      renderGrid();
      const scroller = $('#searchScroll');
      if (scroller) scroller.scrollTop = 0;
      state.currentPage = Math.max(Number(page.currentPage) || 1, 1);
      state.lastPage = Math.max(Number(page.lastPage) || state.currentPage, state.currentPage);
      updateStatus(query, state.items.length);
      if (items.length === 0 && state.currentPage < state.lastPage) loadNextPage();
    } else {
      state.items = [];
      renderGrid();
      const msg = AS.cleanError(result.error) || 'Errore di rete';
      if (status) status.textContent = '⚠ ' + msg + ' — premi Invio per riprovare';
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
      appendCards(fresh);
      state.currentPage = Math.max(Number(page.currentPage) || next, next);
      state.lastPage = Math.max(Number(page.lastPage) || state.currentPage, state.currentPage);
      updateStatus(query, state.items.length);
      if (raw.length === 0 && state.currentPage < state.lastPage) loadNextPage();
    } else {
      const msg = AS.cleanError(result.error) || 'Errore di rete';
      const status = $('#searchStatus');
      if (status) {
        status.textContent =
          '⚠ ' + msg + ' · ' + state.items.length + ' titoli — premi Invio per riprovare';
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
