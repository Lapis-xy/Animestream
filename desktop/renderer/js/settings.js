'use strict';

(function () {
  const AS = window.AS;
  const api = AS.api;
  const $ = AS.$;
  const esc = AS.esc;

  let built = false;

  const QUALITY_CHIPS = [
    ['#chipAuto', 'auto'],
    ['#chip1080', '1080'],
    ['#chip720', '720'],
    ['#chip480', '480'],
  ];
  const SKIP_CHIPS = [
    ['#chipSkipOff', 'off'],
    ['#chipSkipButton', 'button'],
    ['#chipSkipAuto', 'auto'],
  ];

  const DRIVE_SVG =
    '<svg class="drive-logo" viewBox="0 0 87.3 78" aria-hidden="true">' +
    '<path fill="#0066DA" d="M6.6,66.85l3.85,6.65c0.8,1.4 1.95,2.5 3.3,3.3l13.75,-23.8h-27.5c0,1.55 0.4,3.1 1.2,4.5z"/>' +
    '<path fill="#00AC47" d="M43.65,25l-13.75,-23.8c-1.35,0.8 -2.5,1.9 -3.3,3.3l-25.4,44a9.06,9.06 0,0 0,-1.2 4.5h27.5z"/>' +
    '<path fill="#EA4335" d="M73.55,76.8c1.35,-0.8 2.5,-1.9 3.3,-3.3l1.6,-2.75 7.65,-13.25c0.8,-1.4 1.2,-2.95 1.2,-4.5h-27.502l5.852,11.5z"/>' +
    '<path fill="#00832D" d="M43.65,25l13.75,-23.8c-1.35,-0.8 -2.9,-1.2 -4.5,-1.2h-18.5c-1.6,0 -3.15,0.45 -4.5,1.2z"/>' +
    '<path fill="#2684FC" d="M59.8,53h-32.3l-13.75,23.8c1.35,0.8 2.9,1.2 4.5,1.2h50.8c1.6,0 3.15,-0.45 4.5,-1.2z"/>' +
    '<path fill="#FFBA00" d="M73.4,26.5l-12.7,-22c-0.8,-1.4 -1.95,-2.5 -3.3,-3.3l-13.75,23.8 16.15,28h27.45c0,-1.55 -0.4,-3.1 -1.2,-4.5z"/>' +
    '</svg>';

  const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

  function build() {
    const view = $('#view-settings');
    if (!view) return;
    view.innerHTML =
      '<div id="settingsScroll">' +
        '<h1 class="page-title">Impostazioni</h1>' +

        '<div class="settings-card profile-card">' +
          '<div class="profile-row">' +
            '<button id="btnAvatarFrame" class="profile-avatar focusable" type="button" aria-label="Immagine profilo">' +
              '<span class="profile-avatar-inner">' +
                '<img id="profileAvatarImg" class="hidden" alt="" draggable="false" />' +
                '<span id="profileAvatarInitial">+</span>' +
              '</span>' +
            '</button>' +
            '<div class="profile-meta">' +
              '<div class="profile-name-row">' +
                '<div id="profileName" class="profile-name">Modalità offline</div>' +
                '<div id="drivePill" class="sync-pill off">Offline</div>' +
              '</div>' +
              '<div id="accountStatus" class="account-status"></div>' +
            '</div>' +
            DRIVE_SVG +
          '</div>' +
          '<div class="settings-actions">' +
            '<button id="btnPrimaryAccount" class="btn btn-primary focusable" type="button">Collega Google Drive</button>' +
            '<button id="btnEditNickname" class="btn btn-ghost focusable hidden" type="button">Modifica nickname</button>' +
            '<button id="btnEditAvatar" class="btn btn-ghost focusable" type="button">Immagine profilo</button>' +
            '<button id="btnSyncNow" class="btn btn-ghost focusable hidden" type="button">Sincronizza ora</button>' +
            '<button id="btnTokenAction" class="btn btn-ghost focusable" type="button">Importa token</button>' +
            '<button id="btnLogout" class="btn btn-ghost danger focusable hidden" type="button">Disconnetti</button>' +
          '</div>' +
        '</div>' +

        '<div class="settings-card">' +
          '<div class="settings-card-title">Qualità streaming predefinita</div>' +
          '<div class="settings-card-sub">Scegliendo una risoluzione fissa il player parte subito senza chiedere conferma (puoi cambiarla dalla rotella nel player).</div>' +
          '<div class="settings-chips" id="qualityChips">' +
            '<button id="chipAuto" class="chip focusable selected" type="button">Auto (chiedi)</button>' +
            '<button id="chip1080" class="chip focusable" type="button">1080p</button>' +
            '<button id="chip720" class="chip focusable" type="button">720p</button>' +
            '<button id="chip480" class="chip focusable" type="button">480p</button>' +
          '</div>' +
        '</div>' +

        '<div class="settings-card">' +
          '<div class="settings-card-title">Amplificazione audio</div>' +
          '<div class="settings-card-sub">Attiva il volume fino al 150% per le tracce poco udibili. Livelli elevati possono distorcere l’audio.</div>' +
          '<div class="settings-chips">' +
            '<button id="chipVolumeBoost" class="chip focusable" type="button">Boost 150%: Off</button>' +
          '</div>' +
        '</div>' +

        '<div class="settings-card">' +
          '<div class="settings-card-title">Salto intro (AniSkip)</div>' +
          '<div class="settings-card-sub">Usa i timestamp online di AniSkip v2 per saltare sigle (OP), ending (ED) e recap. Se non disponibili, resta attivo il classico +85s manuale.</div>' +
          '<div class="settings-chips" id="skipModeChips">' +
            '<button id="chipSkipOff" class="chip focusable" type="button">Off (solo +85s)</button>' +
            '<button id="chipSkipButton" class="chip focusable selected" type="button">Pulsante «Salta intro»</button>' +
            '<button id="chipSkipAuto" class="chip focusable" type="button">Automatico</button>' +
          '</div>' +
          '<div class="settings-chips skip-extras" id="rowSkipExtras">' +
            '<button id="chipSkipEd" class="chip focusable" type="button">Ending (ED): Off</button>' +
            '<button id="chipSkipRecap" class="chip focusable selected" type="button">Recap: On</button>' +
          '</div>' +
        '</div>' +

        '<div class="settings-card">' +
          '<div class="settings-card-title">Episodio successivo</div>' +
          '<div class="settings-card-sub">Scegli se avviare automaticamente il prossimo episodio con 5 secondi di preavviso oppure attendere la conferma con OK.</div>' +
          '<div class="settings-chips" id="nextEpisodeChips">' +
            '<button id="chipNextManual" class="chip focusable selected" type="button">Richiedi OK</button>' +
            '<button id="chipNextAuto" class="chip focusable" type="button">Automatico · preavviso 5s</button>' +
          '</div>' +
          '<div class="settings-card-sub">In automatico, il conto alla rovescia parte:</div>' +
          '<div class="settings-chips" id="nextEpisodeTimingChips">' +
            '<button id="chipNextAtEndingStart" class="chip focusable" type="button">All’inizio dell’ending</button>' +
            '<button id="chipNextAtEndingEnd" class="chip focusable selected" type="button">Alla fine dell’ending</button>' +
          '</div>' +
        '</div>' +

        '<div class="settings-card">' +
          '<div class="settings-card-title">Dati locali e informazioni</div>' +
          '<div id="infoText"></div>' +
          '<button id="btnClear" class="btn btn-ghost focusable" type="button">Cancella «Continua a guardare» e cronologia</button>' +
        '</div>' +
      '</div>';

    for (const [sel, value] of QUALITY_CHIPS) {
      $(sel).addEventListener('click', () => selectQuality(value));
    }
    for (const [sel, mode] of SKIP_CHIPS) {
      $(sel).addEventListener('click', () => selectSkipMode(mode));
    }
    $('#chipNextManual').addEventListener('click', () => selectAutoPlayNext(false));
    $('#chipNextAuto').addEventListener('click', () => selectAutoPlayNext(true));
    $('#chipNextAtEndingStart').addEventListener('click', () => selectAutoNextTiming('ending-start'));
    $('#chipNextAtEndingEnd').addEventListener('click', () => selectAutoNextTiming('ending-end'));
    $('#chipVolumeBoost').addEventListener('click', () => {
      const current = !!((AS.state.watch || {}).volumeBoostEnabled);
      selectVolumeBoost(!current);
    });
    $('#chipSkipEd').addEventListener('click', async () => {
      const cur = !!((AS.state.watch || {}).skipIncludeEd);
      try {
        const snap = await api.setSkipIncludeEd(!cur);
        AS.applyWatch(snap, { silent: true });
        refreshSkipChips();
      } catch (e) {
        AS.toast('Impostazione non salvata');
      }
    });
    $('#chipSkipRecap').addEventListener('click', async () => {
      const snapBefore = AS.state.watch || {};
      const cur = snapBefore.skipIncludeRecap !== false;
      try {
        const snap = await api.setSkipIncludeRecap(!cur);
        AS.applyWatch(snap, { silent: true });
        refreshSkipChips();
      } catch (e) {
        AS.toast('Impostazione non salvata');
      }
    });

    $('#btnAvatarFrame').addEventListener('click', openAvatarDialog);
    $('#btnEditAvatar').addEventListener('click', openAvatarDialog);

    $('#btnPrimaryAccount').addEventListener('click', () => {
      const acc = AS.state.account;
      if (acc && acc.loggedIn) promptNickname();
      else startDeviceLogin();
    });
    $('#btnEditNickname').addEventListener('click', promptNickname);
    $('#btnSyncNow').addEventListener('click', syncNow);
    $('#btnTokenAction').addEventListener('click', () => {
      const acc = AS.state.account;
      if (acc && acc.loggedIn) showExportToken();
      else promptImportToken();
    });
    $('#btnLogout').addEventListener('click', logout);
    $('#btnClear').addEventListener('click', clearLocal);

    built = true;
    updateInfo(AS.state.info);
    const acc = AS.state.account;
    if (acc) updateAccount(acc);
    refreshChips();
    refreshVolumeBoost();
    refreshNextEpisodeChips();
    refreshSkipChips();
  }

  // ------------------------------------------------------------------ chips
  function refreshChips() {
    if (!built) return;
    const snap = AS.state.watch || {};
    const current = snap.defaultQuality || 'auto';
    for (const [sel, value] of QUALITY_CHIPS) {
      const el = $(sel);
      if (el) el.classList.toggle('selected', value === current);
    }
  }

  function refreshSkipChips() {
    if (!built) return;
    const snap = AS.state.watch || {};
    const current = snap.skipMode || 'button';
    for (const [sel, mode] of SKIP_CHIPS) {
      const el = $(sel);
      if (el) el.classList.toggle('selected', mode === current);
    }
    const extras = $('#rowSkipExtras');
    if (extras) extras.classList.toggle('hidden', current === 'off');
    const includeEd = !!snap.skipIncludeEd;
    const includeRecap = snap.skipIncludeRecap !== false;
    const ed = $('#chipSkipEd');
    if (ed) {
      ed.classList.toggle('selected', includeEd);
      ed.textContent = includeEd ? 'Ending (ED): On' : 'Ending (ED): Off';
    }
    const recap = $('#chipSkipRecap');
    if (recap) {
      recap.classList.toggle('selected', includeRecap);
      recap.textContent = includeRecap ? 'Recap: On' : 'Recap: Off';
    }
  }

  function refreshNextEpisodeChips() {
    if (!built) return;
    const watch = AS.state.watch || {};
    const automatic = !!watch.autoPlayNext;
    const timing = watch.autoNextTiming || 'ending-end';
    $('#chipNextManual').classList.toggle('selected', !automatic);
    $('#chipNextAuto').classList.toggle('selected', automatic);
    $('#chipNextAtEndingStart').classList.toggle('selected', timing === 'ending-start');
    $('#chipNextAtEndingEnd').classList.toggle('selected', timing !== 'ending-start');
  }

  function refreshVolumeBoost() {
    if (!built) return;
    const enabled = !!((AS.state.watch || {}).volumeBoostEnabled);
    $('#chipVolumeBoost').classList.toggle('selected', enabled);
    $('#chipVolumeBoost').textContent = enabled ? 'Boost 150%: On' : 'Boost 150%: Off';
  }

  async function selectQuality(value) {
    try {
      const snap = await api.setDefaultQuality(value);
      AS.applyWatch(snap, { silent: true });
      refreshChips();
    } catch (e) {
      AS.toast('Impostazione non salvata');
    }
  }

  async function selectSkipMode(mode) {
    try {
      const snap = await api.setSkipMode(mode);
      AS.applyWatch(snap, { silent: true });
      refreshSkipChips();
    } catch (e) {
      AS.toast('Impostazione non salvata');
    }
  }

  async function selectAutoPlayNext(enabled) {
    try {
      const snap = await api.setAutoPlayNext(enabled);
      AS.applyWatch(snap, { silent: true });
      refreshNextEpisodeChips();
    } catch (e) {
      AS.toast('Impostazione non salvata');
    }
  }

  async function selectAutoNextTiming(timing) {
    try {
      const snap = await api.setAutoNextTiming(timing);
      AS.applyWatch(snap, { silent: true });
      refreshNextEpisodeChips();
    } catch (e) {
      AS.toast('Impostazione non salvata');
    }
  }

  async function selectVolumeBoost(enabled) {
    try {
      const snap = await api.setVolumeBoostEnabled(enabled);
      AS.applyWatch(snap, { silent: true });
      refreshVolumeBoost();
    } catch (e) {
      AS.toast('Impostazione non salvata');
    }
  }

  // ------------------------------------------------------------------ info
  function updateInfo(info) {
    if (!built) return;
    const el = $('#infoText');
    if (!el) return;
    const inf = info || AS.state.info || {};
    const version = inf.version || '';
    const baseUrl = inf.baseUrl || '';
    el.textContent =
      'AnimeStream · Versione ' + version + '  ·  Sorgente: AnimeUnity (' + baseUrl + ')\n' +
      'Streaming puro senza download: buffer adattivo ExoPlayer in RAM (24 MB / 64 MB) liberato all\'uscita.\n' +
      'Liste «Da vedere», «In visione», «Completati», cronologia e nickname si sincronizzano sul tuo Google Drive.';
  }

  // ------------------------------------------------------------------ account
  function updateAccount(account) {
    if (!built) return;
    const acc = account || { loggedIn: false, configured: false, drive: true, dirty: false, lastSyncAt: 0 };
    const img = $('#profileAvatarImg');
    const initialEl = $('#profileAvatarInitial');
    if (acc.avatarDataUrl) {
      if (img) {
        img.src = acc.avatarDataUrl;
        img.classList.remove('hidden');
      }
      if (initialEl) initialEl.classList.add('hidden');
    } else {
      if (img) {
        img.classList.add('hidden');
        img.removeAttribute('src');
      }
      if (initialEl) initialEl.classList.remove('hidden');
    }

    const nameEl = $('#profileName');
    const pill = $('#drivePill');
    const status = $('#accountStatus');
    const drive = !!acc.drive;
    const initial = acc.initial || '+';

    if (acc.loggedIn) {
      const label = acc.label || '';
      if (initialEl) initialEl.textContent = initial;
      if (nameEl) nameEl.textContent = label;
      if (pill) {
        pill.className = 'sync-pill on';
        pill.textContent = acc.dirty ? 'Sync in attesa' : drive ? 'Google Drive attivo' : 'Connesso';
      }
      if (status) {
        let text = '';
        const googleInfo = acc.displayName && acc.displayName.trim() && acc.displayName !== label ? acc.displayName : null;
        if (googleInfo) text += 'Account Google: ' + googleInfo + '\n';
        if (acc.lastSyncAt > 0) {
          text += 'Ultima sincronizzazione: ' + new Date(acc.lastSyncAt).toLocaleString();
        } else {
          text += 'Pronto per la prima sincronizzazione automatica.';
        }
        status.textContent = text;
      }
      toggle('#btnPrimaryAccount', false);
      toggle('#btnEditNickname', true);
      toggle('#btnSyncNow', true);
      toggle('#btnLogout', true);
      const tokenBtn = $('#btnTokenAction');
      if (tokenBtn) tokenBtn.textContent = 'Esporta token';
    } else {
      if (initialEl) {
        initialEl.textContent = '+';
        initialEl.classList.remove('hidden');
      }
      if (img) {
        img.classList.add('hidden');
        img.removeAttribute('src');
      }
      if (nameEl) nameEl.textContent = 'Modalità offline';
      if (pill) {
        pill.className = 'sync-pill off';
        pill.textContent = 'Offline';
      }
      if (status) {
        if (acc.configured) {
          status.textContent = drive
            ? 'Collega il tuo Google Drive per avere un profilo con nickname e sincronizzare progressi e liste su tutti i dispositivi.'
            : 'Accedi con codice dispositivo o importa un token esportato da un altro dispositivo.';
        } else {
          status.textContent = 'Sincronizzazione cloud non configurata in questa build.';
        }
      }
      toggle('#btnEditNickname', false);
      toggle('#btnSyncNow', false);
      toggle('#btnLogout', false);
      toggle('#btnPrimaryAccount', true);
      const primary = $('#btnPrimaryAccount');
      if (primary) primary.textContent = drive ? 'Collega Google Drive' : 'Accedi con codice';
      const tokenBtn = $('#btnTokenAction');
      if (tokenBtn) tokenBtn.textContent = 'Importa token';
    }
  }

  function toggle(sel, visible) {
    const el = $(sel);
    if (el) el.classList.toggle('hidden', !visible);
  }

  async function refreshAccountFromIpc() {
    try {
      const acc = await api.accountState();
      AS.applyAccount(acc);
      return acc;
    } catch (e) {
      return AS.state.account;
    }
  }

  // ------------------------------------------------------------------ avatar
  function openAvatarDialog() {
    const acc = AS.state.account || {};
    const items = [
      { label: 'Scegli dalla galleria / file', onClick: pickAvatarFile },
      { label: 'Inserisci URL immagine', onClick: promptAvatarUrl },
    ];
    if (acc.hasCustomAvatar) {
      items.push({ label: 'Rimuovi immagine', onClick: removeAvatar });
    }
    AS.openDialog({
      title: 'Immagine profilo',
      items,
      actions: [{ label: 'Annulla', cancel: true }],
    });
  }

  async function pickAvatarFile() {
    let result;
    try {
      result = await api.pickAvatarFile();
    } catch (e) {
      result = false;
    }
    if (result === null || result === undefined) return;
    if (result) {
      await refreshAccountFromIpc();
      AS.toast('Immagine profilo aggiornata');
    } else {
      AS.toast('Impossibile caricare l\'immagine scelta');
    }
  }

  function promptAvatarUrl() {
    AS.openDialog({
      title: 'URL immagine profilo',
      input: { value: '', placeholder: 'https://esempio.com/avatar.jpg' },
      actions: [
        { label: 'Annulla', cancel: true },
        {
          label: 'Salva',
          primary: true,
          onClick: async (value) => {
            const url = String(value || '').trim();
            if (!url) return;
            AS.toast('Scaricamento immagine…');
            let ok = false;
            try {
              ok = await api.saveAvatarFromUrl(url);
            } catch (e) {
              ok = false;
            }
            if (ok) {
              await refreshAccountFromIpc();
              AS.toast('Immagine profilo aggiornata');
            } else {
              AS.toast('Impossibile scaricare l\'immagine (verifica l\'URL)');
            }
          },
        },
      ],
    });
  }

  async function removeAvatar() {
    try {
      await api.removeAvatar();
    } catch (e) {
      // ignore
    }
    await refreshAccountFromIpc();
    AS.toast('Immagine profilo rimossa');
  }

  // ------------------------------------------------------------------ nickname
  function promptNickname() {
    const acc = AS.state.account;
    if (!acc || !acc.loggedIn) return;
    AS.openDialog({
      title: 'Nickname profilo',
      input: {
        value: acc.nickname || acc.displayName || '',
        placeholder: 'Il tuo nickname (es. Marco)',
        maxLength: 24,
      },
      actions: [
        { label: 'Annulla', cancel: true },
        {
          label: 'Salva',
          primary: true,
          onClick: async (value) => {
            const trimmed = String(value || '').trim();
            let ok = false;
            try {
              ok = await api.setNickname(trimmed);
            } catch (e) {
              ok = false;
            }
            if (ok) {
              await refreshAccountFromIpc();
              await AS.refreshWatchFromIpc();
              AS.toast('Nickname aggiornato');
            }
          },
        },
      ],
    });
  }

  // ------------------------------------------------------------------ token
  function promptImportToken() {
    AS.openDialog({
      title: 'Importa token',
      input: { value: '', placeholder: 'Incolla qui il token', multiline: true },
      actions: [
        { label: 'Annulla', cancel: true },
        {
          label: 'Importa',
          primary: true,
          onClick: async (value) => {
            let ok = false;
            try {
              ok = await api.importToken(String(value || ''));
            } catch (e) {
              ok = false;
            }
            if (ok) {
              await refreshAccountFromIpc();
              AS.toast('Account importato');
            } else {
              AS.toast('Token non valido');
            }
          },
        },
      ],
    });
  }

  async function showExportToken() {
    let token = null;
    try {
      token = await api.exportToken();
    } catch (e) {
      token = null;
    }
    if (!token || !String(token).trim()) {
      AS.toast('Nessun account da esportare');
      return;
    }
    AS.openDialog({
      title: 'Token account',
      message: String(token),
      actions: [
        {
          label: 'Copia token',
          primary: true,
          keepOpen: true,
          onClick: (val, ctrl) => {
            const text = ctrl && ctrl.opts && ctrl.opts.message ? ctrl.opts.message : String(token);
            api.copyClipboard(text);
          },
        },
        { label: 'Chiudi', cancel: true },
      ],
    });
  }

  // ------------------------------------------------------------------ login
  async function startDeviceLogin() {
    let challenge = null;
    try {
      challenge = await api.loginBegin();
    } catch (e) {
      AS.toast('Impossibile avviare il login: ' + (AS.cleanError(e) || 'errore di rete'));
      return;
    }
    if (!challenge) return;
    showDeviceCodeDialog(challenge);
  }

  function showDeviceCodeDialog(challenge) {
    const acc = AS.state.account || {};
    const drive = !!acc.drive;
    const userCode = String(challenge.userCode || '');
    const verificationUrl = String(challenge.verificationUrl || '').trim();
    let message = 'Codice: ' + userCode + '\n\n';
    if (verificationUrl) message += 'Apri sul telefono o PC: ' + verificationUrl + '\n';
    message += drive
      ? 'Inserisci il codice e autorizza l\'accesso a Google Drive.\n\n'
      : 'Inserisci il codice e conferma l\'accesso.\n\n';
    message += 'In attesa di conferma…';

    const state = { cancelled: false };
    const actions = [];
    if (verificationUrl) {
      actions.push({
        label: 'Apri nel browser',
        keepOpen: true,
        onClick: () => api.openExternal(verificationUrl),
      });
    }
    actions.push({
      label: 'Copia codice',
      keepOpen: true,
      onClick: () => api.copyClipboard(userCode),
    });
    actions.push({ label: 'Annulla', cancel: true });

    const ctrl = AS.openDialog({
      title: drive ? 'Collega Google Drive' : 'Accedi con il codice',
      message,
      actions,
      onClose: () => {
        state.cancelled = true;
      },
    });
    if (!ctrl) return;

    (async () => {
      let intervalMs = Math.min(15, Math.max(2, Number(challenge.intervalSec) || 5)) * 1000;
      const deadline =
        Date.now() + Math.min(1800, Math.max(30, Number(challenge.expiresInSec) || 600)) * 1000;
      const isOpen = () => !state.cancelled && AS.state.dialog.open && AS.state.dialog.controller === ctrl;
      while (isOpen() && Date.now() < deadline) {
        await sleep(intervalMs);
        if (!isOpen()) return;
        let result = null;
        try {
          result = await api.loginPoll(challenge);
        } catch (e) {
          result = null;
        }
        if (!isOpen()) return;
        if (result && result.type === 'authorized') {
          state.cancelled = true;
          ctrl.close();
          AS.toast(drive ? 'Google Drive collegato' : 'Account collegato');
          api.requestSync();
          await refreshAccountFromIpc();
          await AS.refreshWatchFromIpc();
          AS.focusDefaultForView('settings');
          return;
        }
        if (result && result.type === 'pending' && result.slowDown) {
          intervalMs += 5000;
        }
        if (result && result.type === 'failed') {
          state.cancelled = true;
          ctrl.close();
          AS.toast('Login non riuscito: ' + (result.message || 'errore di rete'));
          return;
        }
      }
      if (isOpen()) {
        state.cancelled = true;
        ctrl.close();
        AS.toast('Codice scaduto, riprova');
      }
    })();
  }

  async function logout() {
    try {
      const acc = await api.logout();
      AS.applyAccount(acc);
    } catch (e) {
      await refreshAccountFromIpc();
    }
    AS.toast('Account scollegato: l\'app resta in modalità offline');
    AS.focusDefaultForView('settings');
  }

  async function syncNow() {
    let outcome;
    try {
      outcome = await api.syncNow();
    } catch (e) {
      outcome = { type: 'failed', message: AS.cleanError(e) || 'errore di rete' };
    }
    const drive = AS.state.account ? !!AS.state.account.drive : true;
    let message;
    if (outcome && outcome.type === 'synced') {
      if (outcome.uploaded) {
        message = drive ? 'Sincronizzato con Google Drive' : 'Sincronizzato con il tuo account';
      } else {
        message = 'Già aggiornato';
      }
    } else if (outcome && outcome.type === 'failed') {
      message = 'Sincronizzazione non riuscita: ' + (outcome.message || 'errore di rete');
    } else if (outcome && outcome.type === 'notLoggedIn') {
      message = 'Accedi prima per sincronizzare';
    } else {
      message = 'Sincronizzazione cloud non configurata in questa build';
    }
    AS.toast(message, 3200);
    await refreshAccountFromIpc();
    await AS.refreshWatchFromIpc();
  }

  async function clearLocal() {
    const synced = !!(AS.state.account && AS.state.account.loggedIn);
    let snap;
    try {
      snap = await api.clearAll();
      AS.applyWatch(snap, { silent: true });
    } catch (e) {
      // ignore
    }
    AS.toast(
      synced
        ? 'Dati locali cancellati (la tua lista salvata resta intatta)'
        : 'Cronologia e «Continua a guardare» cancellati',
      3200
    );
  }

  // ------------------------------------------------------------------ lifecycle
  function refreshWatchState() {
    refreshChips();
    refreshVolumeBoost();
    refreshNextEpisodeChips();
    refreshSkipChips();
  }

  function focusInitial() {
    if (AS.state.account && AS.state.account.loggedIn) return AS.focusElement($('#btnEditNickname'));
    return AS.focusElement($('#btnPrimaryAccount'));
  }

  AS.settings = {
    init() {
      if (!built) build();
      updateInfo(AS.state.info);
      if (AS.state.account) updateAccount(AS.state.account);
      refreshWatchState();
    },
    onShown() {
      if (!built) build();
      updateInfo(AS.state.info);
      refreshChips();
      refreshVolumeBoost();
      refreshNextEpisodeChips();
      refreshSkipChips();
      if (AS.state.account) updateAccount(AS.state.account);
    },
    onHidden() {},
    updateAccount,
    updateInfo,
    refreshWatchState,
    focusInitial,
  };
})();
