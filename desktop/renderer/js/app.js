'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const $$ = AS.$$;

  async function showTab(tab) {
    if (tab === 'detail' || tab === 'player') return;
    if (AS.state.player && AS.state.player.active) return;
    const old = AS.state.view;
    if (old && AS[old] && AS[old].onHidden) AS[old].onHidden();
    AS.state.tab = tab;
    AS.state.view = tab;
    $('#topbar').classList.remove('hidden');
    $('#player').classList.add('hidden');
    $('#view-detail').classList.add('hidden');
    for (const el of $$('.view')) el.classList.add('hidden');
    const view = $('#view-' + tab);
    if (view) view.classList.remove('hidden');
    $$('.nav').forEach((el) => el.classList.toggle('selected', el.getAttribute('data-tab') === tab));
    $('#accountChip').classList.toggle('selected', tab === 'settings');
    const module = AS[tab];
    if (module && module.onShown) module.onShown();
    AS.ensureFocus();
  }

  function clock() {
    const d = new Date();
    const hh = String(d.getHours()).padStart(2, '0');
    const mm = String(d.getMinutes()).padStart(2, '0');
    $('#clock').textContent = hh + ':' + mm;
  }

  function openDetail(record) {
    AS.detail.open(record);
  }

  function returnFromPlayer(fromDetail) {
    AS.state.view = fromDetail ? 'detail' : (AS.state.tab || 'home');
    $('#topbar').classList.remove('hidden');
    if (fromDetail) {
      $('#view-detail').classList.remove('hidden');
      AS.detail.refreshWatchMarks();
      AS.detail.focusInitial();
    } else {
      showTab(AS.state.tab || 'home');
    }
  }

  function onKeyDown(e) {
    if (AS.handleDialogKey(e)) return;
    if (AS.state.player && AS.state.player.active) {
      if (AS.player.onKeyDown(e)) return;
    }
    if (AS.state.view === 'detail' && (e.key === 'Escape' || e.key === 'Backspace')) {
      e.preventDefault();
      AS.detail.close();
      return;
    }
    if (!AS.state.dialog.open && e.key === 'Escape' && AS.state.view !== 'home') {
      e.preventDefault();
      showTab('home');
      return;
    }
    const target = e.target;
    if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA')) return;
    if (e.defaultPrevented) return;
    if (e.key === 'ArrowLeft') { e.preventDefault(); AS.spatialMove('left'); }
    else if (e.key === 'ArrowRight') { e.preventDefault(); AS.spatialMove('right'); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); AS.spatialMove('up'); }
    else if (e.key === 'ArrowDown') { e.preventDefault(); AS.spatialMove('down'); }
  }

  async function init() {
    document.body.classList.add('sidebar-app');
    $$('.nav[data-tab]').forEach((el) => el.addEventListener('click', () => showTab(el.getAttribute('data-tab'))));
    $('#accountChip').addEventListener('click', () => showTab('settings'));
    window.addEventListener('keydown', onKeyDown);
    window.addEventListener('wheel', AS.onWheel, { passive: false });
    window.addEventListener('resize', () => {
      if (AS.search && AS.search.updateColumns) AS.search.updateColumns();
      if (AS.list && AS.list.refresh) AS.list.refresh();
    });

    try { AS.applyWatch(await api.getWatch()); } catch (e) {}
    try { AS.applyAccount(await api.accountState()); } catch (e) {}
    try { AS.state.info = await api.info(); } catch (e) {}

    if (AS.home) AS.home.init();
    if (AS.search) AS.search.init();
    if (AS.list) AS.list.init();
    if (AS.settings) AS.settings.init();
    if (AS.player) AS.player.initEvents();

    api.onStateChanged((account) => {
      AS.applyAccount(account);
      AS.refreshWatchFromIpc();
    });

    clock();
    setInterval(clock, 30000);
    showTab('home');
  }

  AS.showTab = showTab;
  AS.openDetail = openDetail;
  AS.returnFromPlayer = returnFromPlayer;
  document.addEventListener('DOMContentLoaded', init);
})();
