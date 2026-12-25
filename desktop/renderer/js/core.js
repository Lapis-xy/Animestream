'use strict';

(function () {
  const AS = (window.AS = window.AS || {});
  const api = window.anime;
  AS.api = api;

  // ------------------------------------------------------------------ DOM helpers
  AS.$ = (sel, root) => (root || document).querySelector(sel);
  AS.$$ = (sel, root) => Array.from((root || document).querySelectorAll(sel));
  const $ = AS.$;
  const $$ = AS.$$;

  AS.esc = function (value) {
    return String(value === null || value === undefined ? '' : value)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  };
  const esc = AS.esc;

  AS.cleanError = function (err) {
    let msg = '';
    if (err && typeof err === 'object' && err.message !== undefined) msg = String(err.message);
    else if (typeof err === 'string') msg = err;
    msg = msg.replace(/^Error invoking remote method '[^']+':\s*/i, '');
    msg = msg.replace(/^(?:Error|TypeError|RangeError):\s*/i, '');
    return msg.trim();
  };

  // ------------------------------------------------------------------ formatting
  AS.typeLabel = function (type) {
    const t = String(type || '').toLowerCase();
    switch (t) {
      case 'tv': return 'TV';
      case 'movie': return 'Film';
      case 'ova': return 'OVA';
      case 'special': return 'Special';
      case 'ona': return 'ONA';
      case '': return '';
      default: return t.toUpperCase();
    }
  };

  AS.isDubbed = function (record) {
    return !!(record && Array.isArray(record.languages) && record.languages.some((l) => String(l).toLowerCase() === 'ita'));
  };

  AS.metaLine = function (record, opts) {
    const includeScore = !opts || opts.includeScore !== false;
    const parts = [];
    const type = AS.typeLabel(record && record.type);
    if (type) parts.push(type);
    const statuses = Array.isArray(record && record.statuses) ? record.statuses : [];
    if (statuses.some((s) => String(s).toLowerCase() === 'ongoing')) parts.push('In corso');
    else if (statuses.some((s) => String(s).toLowerCase() === 'completed')) parts.push('Concluso');
    const year = String((record && record.year) || '').trim();
    if (year) parts.push(year);
    const score = String((record && record.score) || '').trim();
    if (includeScore && score && score !== '0' && score !== '0.0') parts.push('★ ' + score);
    const epCount = Number((record && record.episodeCount) || 0);
    if (epCount > 0) parts.push(epCount + ' ep');
    if (AS.isDubbed(record)) parts.push('DUB');
    return parts.join('  ·  ');
  };

  AS.langLabel = function (lang) {
    const l = String(lang || '').toLowerCase();
    switch (l) {
      case 'ita': return 'ITA';
      case 'jpn': return 'JPN';
      case 'chn': return 'CHN';
      case '': return '';
      default: return l.toUpperCase();
    }
  };

  AS.formatDuration = function (ms) {
    if (!(ms > 0)) return '0:00';
    const total = Math.floor(ms / 1000);
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    const pad = (n) => (n < 10 ? '0' + n : String(n));
    if (h > 0) return h + ':' + pad(m) + ':' + pad(s);
    return m + ':' + pad(s);
  };

  AS.continueTime = function (positionMs, durationMs) {
    const elapsed = AS.formatDuration(Math.max(Number(positionMs) || 0, 0));
    return durationMs > 0 ? elapsed + ' / ' + AS.formatDuration(durationMs) : elapsed;
  };

  AS.remainingLabel = function (positionMs, durationMs) {
    if (!(durationMs > 0)) return '';
    const remMs = durationMs - Math.max(Number(positionMs) || 0, 0);
    if (remMs <= 0) return '';
    const remSec = Math.floor(remMs / 1000);
    if (remSec >= 3600) {
      const h = Math.floor(remSec / 3600);
      const m = Math.floor((remSec % 3600) / 60);
      return h + 'h ' + (m < 10 ? '0' + m : m) + 'm rim.';
    }
    if (remSec >= 60) return Math.floor((remSec + 30) / 60) + 'm rim.';
    return Math.max(remSec, 1) + 's rim.';
  };

  AS.sizeMb = function (sizeKb) {
    const kb = Number(sizeKb) || 0;
    if (kb <= 0) return '';
    if (kb >= 1024) return Math.round(kb / 1024) + ' MB';
    return kb + ' KB';
  };

  // ------------------------------------------------------------------ quality helpers
  AS.preferenceNumber = function (preference) {
    const cleaned = String(preference || '').trim().toLowerCase().replace(/p$/, '');
    if (!cleaned || cleaned === 'auto') return null;
    const n = parseInt(cleaned, 10);
    return Number.isFinite(n) ? n : null;
  };

  AS.pickPreferred = function (renditions, preference) {
    if (!Array.isArray(renditions) || renditions.length === 0) return null;
    const wanted = AS.preferenceNumber(preference);
    if (wanted !== null) {
      const match = renditions.find((r) => Number(r.quality) === wanted);
      if (match) return match;
    }
    return renditions.reduce((best, r) => (best === null || Number(r.quality) > Number(best.quality) ? r : best), null);
  };

  AS.orderForDialog = function (renditions, preference) {
    const sorted = [...(renditions || [])].sort((a, b) => Number(b.quality) - Number(a.quality));
    const wanted = AS.preferenceNumber(preference);
    if (wanted === null) return sorted;
    const preferred = sorted.find((r) => Number(r.quality) === wanted);
    if (!preferred) return sorted;
    return [preferred, ...sorted.filter((r) => Number(r.quality) !== wanted)];
  };

  AS.trackFor = function (episode, edition) {
    const videos = episode && Array.isArray(episode.videos) ? episode.videos : [];
    if (edition !== null && edition !== undefined) {
      return videos.find((v) => v.language === edition) || null;
    }
    for (const wanted of ['ita', 'jpn']) {
      const match = videos.find((v) => v.language === wanted);
      if (match) return match;
    }
    return videos.length > 0 ? videos[0] : null;
  };

  // ------------------------------------------------------------------ toast
  let toastTimer = null;
  AS.toast = function (msg, durationMs) {
    const el = $('#toast');
    if (!el) return;
    el.textContent = String(msg === null || msg === undefined ? '' : msg);
    el.classList.remove('hidden');
    clearTimeout(toastTimer);
    const text = String(msg || '');
    const ms = durationMs || (text.length > 48 ? 3600 : 2500);
    toastTimer = setTimeout(() => el.classList.add('hidden'), ms);
  };

  // ------------------------------------------------------------------ shared state
  AS.records = new Map();
  AS.rememberRecord = function (record) {
    if (record && Number(record.id) > 0) AS.records.set(Number(record.id), record);
    return record;
  };

  AS.state = {
    tab: 'home',
    view: 'home',
    info: { version: '', baseUrl: '' },
    watch: null,
    watchSig: '',
    account: null,
    player: { active: false, watchDirty: false },
    dialog: { open: false, controller: null },
  };

  // ------------------------------------------------------------------ image fallback
  document.addEventListener(
    'error',
    (e) => {
      const t = e.target;
      if (t && t.tagName === 'IMG') {
        t.style.visibility = 'hidden';
      }
    },
    true
  );

  const POSTER_FALLBACK =
    '<span class="poster-fallback" aria-hidden="true">' +
      '<svg class="ui-icon" viewBox="0 0 24 24" width="32" height="32">' +
        '<rect x="3" y="4" width="18" height="16" rx="3" />' +
        '<path d="m10 8.5 5 3.5-5 3.5z" />' +
      '</svg>' +
    '</span>';

  AS.imgHtml = function (url, alt, cls) {
    if (!url) return '';
    return '<img class="' + (cls || '') + '" src="' + esc(url) + '" alt="' + esc(alt || '') + '" draggable="false" />';
  };

  // ------------------------------------------------------------------ focus
  AS.isVisible = function (el) {
    if (!el || !el.isConnected) return false;
    if (el.closest('.hidden')) return false;
    if (el.closest('[inert]')) return false;
    if (el.hidden) return false;
    const rects = el.getClientRects();
    if (!rects || rects.length === 0) return false;
    const style = window.getComputedStyle(el);
    if (style.visibility === 'hidden' || style.display === 'none') return false;
    return true;
  };

  AS.focusElement = function (el) {
    if (!el) return false;
    try {
      el.focus({ preventScroll: true });
    } catch (e) {
      try { el.focus(); } catch (e2) { return false; }
    }
    if (document.activeElement === el) {
      try { el.scrollIntoView({ block: 'nearest', inline: 'nearest' }); } catch (e) { /* ignore */ }
      return true;
    }
    return false;
  };

  AS.focusScope = function () {
    const st = AS.state;
    if (st.dialog.open) return $('#dialogPanel') || document;
    if (st.player.active) return $('#player') || document;
    if (st.view === 'detail') return $('#view-detail') || document;
    return document;
  };

  AS.focusDefaultForView = function (view) {
    const v = view || AS.state.view;
    if (v === 'home') {
      const sc = $('#homeScroll');
      if (sc) sc.scrollTop = 0;
      return AS.focusElement($('#heroWatch'));
    }
    if (v === 'search') return AS.focusElement($('#searchInput'));
    if (v === 'list' && AS.list && AS.list.focusInitial) return AS.list.focusInitial();
    if (v === 'settings' && AS.settings && AS.settings.focusInitial) return AS.settings.focusInitial();
    if (v === 'detail' && AS.detail && AS.detail.focusInitial) return AS.detail.focusInitial();
    return false;
  };

  AS.ensureFocus = function () {
    const scope = AS.focusScope();
    const active = document.activeElement;
    const ok = active && active !== document.body && active !== document.documentElement && AS.isVisible(active) && scope.contains(active);
    if (!ok) AS.focusDefaultForView();
  };

  function rectsOverlap(a1, a2, b1, b2) {
    return Math.min(a2, b2) - Math.max(a1, b1) > 2;
  }

  AS.spatialMove = function (dir) {
    const scope = AS.focusScope();
    const active = document.activeElement;
    if (scope !== document && active && !scope.contains(active)) {
      const first = $$('.focusable', scope).find(AS.isVisible);
      if (first) AS.focusElement(first);
      return true;
    }
    const candidates = $$('.focusable', scope).filter(AS.isVisible);
    if (candidates.length === 0) return false;
    if (!active || !candidates.includes(active)) {
      AS.focusElement(candidates[0]);
      return true;
    }
    const ar = active.getBoundingClientRect();
    const acx = ar.left + ar.width / 2;
    const acy = ar.top + ar.height / 2;
    let best = null;
    let bestScore = Infinity;
    for (const el of candidates) {
      if (el === active) continue;
      // Skip elements inside the currently focused element (e.g. remove button inside card).
      if (active.contains(el)) continue;
      const r = el.getBoundingClientRect();
      const ecx = r.left + r.width / 2;
      const ecy = r.top + r.height / 2;
      const dx = ecx - acx;
      const dy = ecy - acy;
      let primary;
      let secondary;
      let aligned;
      if (dir === 'left') {
        if (dx > -4) continue;
        primary = -dx;
        secondary = Math.abs(dy);
        aligned = rectsOverlap(ar.top, ar.bottom, r.top, r.bottom);
      } else if (dir === 'right') {
        if (dx < 4) continue;
        primary = dx;
        secondary = Math.abs(dy);
        aligned = rectsOverlap(ar.top, ar.bottom, r.top, r.bottom);
      } else if (dir === 'up') {
        if (dy > -4) continue;
        primary = -dy;
        secondary = Math.abs(dx);
        aligned = rectsOverlap(ar.left, ar.right, r.left, r.right);
      } else {
        if (dy < 4) continue;
        primary = dy;
        secondary = Math.abs(dx);
        aligned = rectsOverlap(ar.left, ar.right, r.left, r.right);
      }
      const score = primary + (aligned ? secondary * 0.2 : secondary * 2.5 + 40);
      if (score < bestScore) {
        bestScore = score;
        best = el;
      }
    }
    if (best) {
      AS.focusElement(best);
      return true;
    }
    return false;
  };

  // ------------------------------------------------------------------ watch state
  AS.watchSignature = function (snapshot) {
    if (!snapshot) return '';
    return JSON.stringify({
      c: snapshot.continue || [],
      w: snapshot.watched || [],
      s: snapshot.savedAnime || [],
      q: snapshot.defaultQuality,
      vb: snapshot.volumeBoostEnabled,
      an: snapshot.autoPlayNext,
      ant: snapshot.autoNextTiming,
      sm: snapshot.skipMode,
      ed: snapshot.skipIncludeEd,
      rc: snapshot.skipIncludeRecap,
    });
  };

  AS.applyWatch = function (snapshot, opts) {
    if (!snapshot) return AS.state.watch;
    const sig = AS.watchSignature(snapshot);
    const changed = sig !== AS.state.watchSig;
    AS.state.watch = snapshot;
    AS.state.watchSig = sig;
    if (changed && !(opts && opts.silent)) AS.onWatchChanged();
    return snapshot;
  };

  AS.onWatchChanged = function () {
    if (AS.state.player && AS.state.player.active) {
      AS.state.player.watchDirty = true;
      return;
    }
    if (AS.state.dialog && AS.state.dialog.open) {
      // Wait for the dialog to close? Still update marks behind it is harmless,
      // but avoid re-rendering underneath a quality dialog opened from detail.
    }
    const view = AS.state.view;
    if (view === 'home' && AS.home && AS.home.refreshContinue) AS.home.refreshContinue();
    else if (view === 'list' && AS.list && AS.list.refresh) AS.list.refresh();
    else if (view === 'detail' && AS.detail && AS.detail.refreshWatchMarks) AS.detail.refreshWatchMarks();
    else if (view === 'settings' && AS.settings && AS.settings.refreshWatchState) AS.settings.refreshWatchState();
  };

  AS.refreshWatchFromIpc = async function () {
    try {
      const snap = await api.getWatch();
      return AS.applyWatch(snap);
    } catch (e) {
      return AS.state.watch;
    }
  };

  // ------------------------------------------------------------------ account
  AS.applyAccount = function (account) {
    AS.state.account = account;
    updateAccountChip(account);
    if (AS.settings && AS.settings.updateAccount) AS.settings.updateAccount(account);
    return account;
  };

  function updateAccountChip(account) {
    const chip = $('#accountChip');
    if (!chip) return;
    const loggedIn = !!(account && account.loggedIn);
    const name = loggedIn ? (account.label || 'Profilo') : 'Accedi';
    const nameEl = $('#accountName');
    if (nameEl) nameEl.textContent = name;
    const imgEl = $('#accountAvatarImg');
    const initEl = $('#accountAvatarInitial');
    if (account && account.avatarDataUrl) {
      if (imgEl) {
        imgEl.src = account.avatarDataUrl;
        imgEl.classList.remove('hidden');
      }
      if (initEl) initEl.classList.add('hidden');
    } else {
      if (imgEl) {
        imgEl.classList.add('hidden');
        imgEl.removeAttribute('src');
      }
      if (initEl) initEl.classList.remove('hidden');
    }
  }

  // ------------------------------------------------------------------ dialog
  let dialogResolve = null;

  function closeDialogInternal(restoreFocus, invokeOnClose) {
    const st = AS.state.dialog;
    if (!st.open) return;
    const ctrl = st.controller;
    st.open = false;
    st.controller = null;
    const dialog = $('#dialog');
    if (dialog) dialog.classList.add('hidden');
    const panel = $('#dialogPanel');
    if (panel) panel.innerHTML = '';
    if (restoreFocus) {
      const prev = ctrl && ctrl.previousFocus;
      if (!(prev && prev.isConnected && AS.isVisible(prev) && AS.focusElement(prev))) {
        AS.focusDefaultForView();
      }
    }
    if (invokeOnClose && ctrl && typeof ctrl.opts.onClose === 'function') {
      try { ctrl.opts.onClose(); } catch (e) { /* ignore */ }
    }
  }

  AS.openDialog = function (opts) {
    const options = opts || {};
    if (AS.state.dialog.open) closeDialogInternal(false, false);
    const dialog = $('#dialog');
    const panel = $('#dialogPanel');
    if (!dialog || !panel) return null;

    const previousFocus = document.activeElement && document.activeElement !== document.body ? document.activeElement : null;
    const inputOpts = options.input && typeof options.input === 'object' ? options.input : null;

    const listItems = Array.isArray(options.items) ? options.items.filter(Boolean) : [];
    const actions = Array.isArray(options.actions) ? options.actions.filter(Boolean) : [];

    let html = '';
    html += '<div id="dialogTitle" class="dialog-title">' + esc(options.title || '') + '</div>';
    if (options.sub) html += '<div class="dialog-sub">' + esc(options.sub) + '</div>';
    if (options.message) html += '<div class="dialog-message">' + esc(options.message) + '</div>';
    if (inputOpts) {
      html += '<textarea id="dialogInput" class="dialog-input focusable" rows="' + (inputOpts.multiline ? '4' : '1') + '"' +
        ' placeholder="' + esc(inputOpts.placeholder || '') + '"' +
        ' maxlength="' + (inputOpts.maxLength || 4000) + '"' +
        (inputOpts.type === 'password' ? ' style="-webkit-text-security:disc"' : '') + '>' +
        esc(inputOpts.value || '') + '</textarea>';
    }
    if (listItems.length > 0) {
      html += '<div class="dialog-list">';
      listItems.forEach((item, idx) => {
        const cls = 'dialog-item dialog-list-item focusable' + (item.danger ? ' danger' : '') + (item.primary ? ' primary' : '');
        html += '<button type="button" class="' + cls + '" data-list-index="' + idx + '">' +
          '<span>' + esc(item.label || '') + '</span>' +
          (item.active ? '<span class="dialog-item-check">attiva</span>' : '') +
          '</button>';
      });
      html += '</div>';
    }
    if (actions.length > 0) {
      html += '<div class="dialog-actions">';
      actions.forEach((action, idx) => {
        const cls = 'dialog-item dialog-action focusable' +
          (action.primary ? ' primary' : '') +
          (action.cancel ? ' cancel' : '') +
          (!action.primary && !action.cancel && action.danger ? ' danger' : '');
        html += '<button type="button" class="' + cls + '" data-action-index="' + idx + '">' +
          esc(action.label || '') + '</button>';
      });
      html += '</div>';
    }
    panel.innerHTML = html;

    const inputEl = inputOpts ? $('#dialogInput', panel) : null;
    if (inputEl && !inputOpts.multiline) {
      inputEl.rows = 1;
      inputEl.style.height = '46px';
      inputEl.style.resize = 'none';
    }
    if (inputEl) {
      const pos = inputEl.value.length;
      try { inputEl.setSelectionRange(pos, pos); } catch (e) { /* ignore */ }
    }

    const ctrl = {
      opts: options,
      previousFocus,
      closed: false,
      inputEl,
      value() { return inputEl ? inputEl.value : ''; },
      close() {
        if (ctrl.closed) return;
        ctrl.closed = true;
        closeDialogInternal(false, true);
        if (previousFocus && previousFocus.isConnected && AS.isVisible(previousFocus)) {
          AS.focusElement(previousFocus);
        } else {
          AS.focusDefaultForView();
        }
      },
    };

    AS.state.dialog.open = true;
    AS.state.dialog.controller = ctrl;
    dialog.classList.remove('hidden');

    function activate(optionsItem, isCancel) {
      if (!optionsItem) {
        ctrl.close();
        return;
      }
      const keepOpen = optionsItem.keepOpen === true || optionsItem.autoClose === false;
      const val = ctrl.value();
      if (keepOpen) {
        if (typeof optionsItem.onClick === 'function') {
          try { optionsItem.onClick(val, ctrl); } catch (e) { /* ignore */ }
        }
        return;
      }
      ctrl.closed = true;
      closeDialogInternal(true, true);
      if (!isCancel && typeof optionsItem.onClick === 'function') {
        try { optionsItem.onClick(val, ctrl); } catch (e) { /* ignore */ }
      }
    }
    ctrl.activate = activate;

    $$('.dialog-list-item', panel).forEach((btn) => {
      btn.addEventListener('click', () => {
        const idx = Number(btn.getAttribute('data-list-index'));
        activate(listItems[idx], false);
      });
    });
    $$('.dialog-action', panel).forEach((btn) => {
      btn.addEventListener('click', () => {
        const idx = Number(btn.getAttribute('data-action-index'));
        const action = actions[idx];
        activate(action, !!(action && action.cancel && !action.onClick));
      });
    });

    // Initial focus.
    let initial = null;
    if (inputEl) initial = inputEl;
    if (!initial) {
      const firstList = $('.dialog-list-item', panel);
      const firstPrimary = $('.dialog-action.primary', panel);
      const firstAction = $('.dialog-action', panel);
      initial = firstList || firstPrimary || firstAction || $('.dialog-item', panel);
    }
    if (initial) AS.focusElement(initial);

    AS.state.dialog.activate = activate;
    AS.state.dialog.listItems = listItems;
    AS.state.dialog.actions = actions;
    return ctrl;
  };

  AS.closeDialog = function () {
    if (!AS.state.dialog.open) return;
    const ctrl = AS.state.dialog.controller;
    if (ctrl) ctrl.close();
  };

  AS.handleDialogKey = function (e) {
    const st = AS.state.dialog;
    if (!st.open) return false;
    const key = e.key;
    const target = e.target;
    const isTextarea = target && target.tagName === 'TEXTAREA';
    const isInput = target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA');
    const isButton = target && target.tagName === 'BUTTON';

    if (key === 'Escape') {
      e.preventDefault();
      e.stopPropagation();
      AS.closeDialog();
      return true;
    }
    if (key === 'Backspace' && !isInput) {
      e.preventDefault();
      e.stopPropagation();
      AS.closeDialog();
      return true;
    }
    if (key === 'ArrowUp' || key === 'ArrowDown' || key === 'Tab') {
      if (isTextarea) {
        if (key === 'ArrowDown' && !e.shiftKey) {
          const val = target.value || '';
          if (target.selectionStart === val.length && target.selectionEnd === val.length) {
            e.preventDefault();
            moveDialogFocus(key === 'ArrowDown' || key === 'Tab' ? 1 : -1);
            return true;
          }
          return false;
        }
        if (key === 'ArrowUp' && !e.shiftKey) {
          if (target.selectionStart === 0 && target.selectionEnd === 0) {
            e.preventDefault();
            moveDialogFocus(-1);
            return true;
          }
          return false;
        }
        if (key === 'Tab') {
          e.preventDefault();
          moveDialogFocus(e.shiftKey ? -1 : 1);
          return true;
        }
        return false;
      }
      if (isInput && !e.shiftKey) {
        // Up/Down in a single-line input leaves the field.
        e.preventDefault();
        e.stopPropagation();
        moveDialogFocus(key === 'ArrowUp' ? -1 : 1);
        return true;
      }
      if (key === 'Tab' || (key === 'ArrowDown' && !isButton) || (key === 'ArrowUp' && !isButton)) {
        if (!isButton) {
          e.preventDefault();
          e.stopPropagation();
          moveDialogFocus(key === 'ArrowUp' ? -1 : 1);
          return true;
        }
      }
      if (key === 'Tab') {
        e.preventDefault();
        e.stopPropagation();
        moveDialogFocus(e.shiftKey ? -1 : 1);
        return true;
      }
      return false;
    }
    if (key === 'Enter') {
      if (isTextarea) return false; // Newline in multiline fields.
      if (isButton) return false; // Native button activation.
      if (isInput) {
        e.preventDefault();
        e.stopPropagation();
        const actions = st.actions || [];
        let action = actions.find((a) => a && a.primary) || actions.find((a) => a && !a.cancel);
        if (!action) action = actions[0];
        if (st.activate) st.activate(action, !!(action && action.cancel && !action.onClick));
        return true;
      }
    }
    if (key === ' ' && isInput) {
      e.preventDefault();
      e.stopPropagation();
      return true;
    }
    return false;
  };

  function moveDialogFocus(delta) {
    const panel = $('#dialogPanel');
    if (!panel) return;
    const items = $$('.dialog-item', panel).filter(AS.isVisible);
    if (items.length === 0) return;
    const active = document.activeElement;
    let idx = items.indexOf(active);
    if (idx < 0) idx = delta > 0 ? -1 : 0;
    const next = items[(idx + delta + items.length) % items.length];
    AS.focusElement(next);
  }

  // ------------------------------------------------------------------ wheel
  function isHorizontalWheelTarget(el) {
    if (!el || !el.closest) return null;
    return el.closest('.row, .cont-track, .hscroll, [data-wheel-x]');
  }

  AS.onWheel = function (e) {
    const st = AS.state;
    if (st.dialog.open) return; // Native scrolling inside dialog.
    if (st.player && st.player.active) {
      e.preventDefault();
      if (AS.player && AS.player.onWheel) AS.player.onWheel(e);
      return;
    }
    const dx = Number(e.deltaX) || 0;
    const dy = Number(e.deltaY) || 0;
    if (dx === 0 && dy === 0) return;

    const carousel = isHorizontalWheelTarget(e.target);
    const homeCarousel = st.view === 'home' && carousel && e.target.closest('#view-home');
    if (homeCarousel && (e.shiftKey || Math.abs(dx) > Math.abs(dy))) {
      e.preventDefault();
      return;
    }

    const hTarget = homeCarousel ? null : carousel;
    if (hTarget) {
      const max = hTarget.scrollWidth - hTarget.clientWidth;
      if (max > 1) {
        let delta;
        if (Math.abs(dx) > Math.abs(dy)) delta = dx;
        else delta = dy;
        if (e.shiftKey && Math.abs(dy) > Math.abs(dx)) delta = dy;
        const prev = hTarget.scrollLeft;
        const next = Math.max(0, Math.min(max, prev + delta));
        if (Math.abs(next - prev) > 0.5) {
          hTarget.scrollLeft = next;
          e.preventDefault();
          return;
        }
      }
      // At an edge or not scrollable: let the page scroll / ignore.
    }

    const scroller = e.target && e.target.closest ? e.target.closest('#searchScroll, #detailScroll') : null;
    if (scroller && dy !== 0) {
      clearTimeout(scroller._asWheelTimer);
      scroller._asWheelTimer = setTimeout(() => {
        AS.pageScrolled(scroller, true);
      }, 50);
    }
  };

  AS.pageScrolled = function (scroller, fromWheel) {
    if (!scroller) return;
    const id = scroller.id;
    if (id === 'searchScroll' && AS.search && AS.search.onScroll) AS.search.onScroll(fromWheel);
    else if (id === 'detailScroll' && AS.detail && AS.detail.onScroll) AS.detail.onScroll(fromWheel);
  };

  function nearBottom(scroller, threshold) {
    if (!scroller) return false;
    const remaining = scroller.scrollHeight - scroller.scrollTop - scroller.clientHeight;
    return remaining <= (threshold === undefined ? 320 : threshold);
  }
  AS.nearBottom = nearBottom;

  // ------------------------------------------------------------------ card html
  AS.cardHtml = function (record, opts) {
    const o = opts || {};
    const rec = AS.rememberRecord(record);
    const label = AS.typeLabel(rec.type);
    const dubbed = AS.isDubbed(rec);
    const epCount = Number(rec.episodeCount) || 0;
    let html = '<div class="card focusable" tabindex="0" data-anime-id="' + esc(rec.id) + '">';
    html += '<div class="card-poster">';
    html += POSTER_FALLBACK;
    html += AS.imgHtml(rec.posterUrl, rec.title);
    if (label) html += '<span class="badge badge-type">' + esc(label) + '</span>';
    if (dubbed) html += '<span class="badge badge-dub">DUB</span>';
    if (o.showEpisodes && epCount > 0) html += '<span class="badge badge-ep">' + esc(epCount) + ' EP</span>';
    if (o.listStatus) {
      const statusLabels = { watching: 'In visione', plan: 'Da vedere', completed: 'Concluso' };
      const statusLabel = statusLabels[o.listStatus];
      if (statusLabel) html += '<span class="badge badge-list-status status-' + esc(o.listStatus) + '">' + esc(statusLabel) + '</span>';
    }
    html += '</div>';
    html += '<div class="card-title">' + esc(rec.title) + '</div>';
    html += '</div>';
    return html;
  };

  AS.continueCardHtml = function (entry) {
    const lang = AS.langLabel(entry.language);
    const pct = entry.durationMs > 0 ? Math.max(0, Math.min(100, (entry.positionMs / entry.durationMs) * 100)) : 0;
    const epLabel = String(entry.episodeNumber || '').trim() ? 'EP ' + String(entry.episodeNumber).trim() : 'EP';
    const remaining = AS.remainingLabel(entry.positionMs, entry.durationMs);
    let html = '<div class="cont-card focusable" tabindex="0" data-episode-id="' + esc(entry.episodeId) + '" data-anime-id="' + esc(entry.animeId) + '">';
    html += '<div class="cont-poster">' + POSTER_FALLBACK + AS.imgHtml(entry.posterUrl, entry.title) +
      '<div class="cont-play"><div class="cont-play-inner"><svg viewBox="0 0 24 24" width="14" height="14"><path fill="currentColor" d="M8,5v14l11,-7z"/></svg></div></div></div>';
    html += '<div class="cont-body">';
    html += '<div class="cont-top">';
    html += '<span class="cont-badge ep">' + esc(epLabel) + '</span>';
    if (lang) html += '<span class="cont-badge lang' + (lang === 'ITA' ? ' ita' : '') + '">' + esc(lang) + '</span>';
    if (entry.quality > 0) html += '<span class="cont-quality">' + esc(entry.quality) + 'p</span>';
    html += '<button type="button" class="cont-remove" tabindex="-1" data-remove-episode="' + esc(entry.episodeId) + '" aria-label="Rimuovi dai progressi" title="Rimuovi dai progressi"><svg class="ui-icon" viewBox="0 0 24 24" width="12" height="12" aria-hidden="true"><path d="m6 6 12 12M18 6 6 18" /></svg><span class="cont-remove-text">Rimuovi</span></button>';
    html += '</div>';
    html += '<div class="cont-title" title="' + esc(entry.title) + '">' + esc(entry.title) + '</div>';
    html += '<div class="cont-spacer"></div>';
    html += '<div class="cont-times"><span class="cont-time">' + esc(AS.continueTime(entry.positionMs, entry.durationMs)) + '</span>' +
      (remaining ? '<span class="cont-remaining">' + esc(remaining) + '</span>' : '') + '</div>';
    html += '<div class="cont-progress"><div class="cont-progress-fill" style="width:' + pct.toFixed(1) + '%"></div></div>';
    html += '</div></div>';
    return html;
  };

  // Update remove-mode text on a rendered grid/track without rebuilding.
  AS.updateRemoveButtons = function (root) {
    if (!root) return;
    $$('.cont-card', root).forEach((card) => {
      const inRemove = card.classList.contains('remove-mode');
      const btn = $('.cont-remove', card);
      if (btn) {
        const label = inRemove ? 'Rimuovi episodio' : 'Rimuovi dai progressi';
        btn.setAttribute('aria-label', label);
        btn.title = label;
      }
    });
  };
})();
