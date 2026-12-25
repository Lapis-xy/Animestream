'use strict';

const { app, BrowserWindow, ipcMain, shell, dialog, clipboard } = require('electron');
const fs = require('fs');
const path = require('path');
const api = require('./api');
const store = require('./store');
const { EpisodeCacheStore, createRepository } = require('./episodeCache');
const aniskip = require('./aniskip');
const sync = require('./sync');
const avatar = require('./avatar');

const DEFAULT_GOOGLE_CLIENT_ID = '589682815273-kvkl76sl0a49d8e2ndg7bv0mk4b8homs.apps.googleusercontent.com';

let mainWindow = null;
let userDataDir = '';
let cache = null;
let repository = null;
let auth = null;
let backend = null;
let syncManager = null;

function envOr(name, fallback) {
  const value = process.env[name];
  return typeof value === 'string' && value.trim() !== '' ? value.trim() : fallback;
}

function localGoogleClientSecret() {
  const propertiesFile = path.resolve(__dirname, '..', '..', 'local.properties');
  try {
    const lines = fs.readFileSync(propertiesFile, 'utf8').split(/\r?\n/);
    for (const line of lines) {
      const separator = line.indexOf('=');
      if (separator < 0 || line.trim().startsWith('#')) continue;
      if (line.slice(0, separator).trim() !== 'animestream.googleDriveClientSecret') continue;
      const value = line.slice(separator + 1).trim();
      if (value) return value;
    }
  } catch (error) {
    if (!error || error.code !== 'ENOENT') throw error;
  }
  return '';
}

function bundledGoogleClientSecret() {
  const candidates = [
    // Packaged build: extraResources copies the secret next to app.asar.
    path.join(process.resourcesPath, 'google-drive-client-secret.txt'),
    // Development run (`npm start`): allow the same local inputs used by the build script.
    path.join(__dirname, '..', 'build', 'google-drive-client-secret.txt'),
  ];
  for (const file of candidates) {
    try {
      const value = fs.readFileSync(file, 'utf8').trim();
      if (value) return value;
    } catch (error) {
      if (!error || error.code !== 'ENOENT') throw error;
    }
  }
  return localGoogleClientSecret();
}

function accountState() {
  const session = auth ? auth.session() : null;
  const loggedIn = !!session;
  const label = loggedIn ? auth.label() : '';
  const rawInitial = loggedIn
    ? (Array.from(label).find((c) => /[\p{L}\p{N}]/u.test(c)) || 'U')
    : '+';
  const initial = rawInitial === '+' ? '+' : rawInitial.toUpperCase();
  const configured = !!(backend && backend.clientId && backend.clientSecret);
  return {
    loggedIn,
    label,
    displayName: session ? String(session.displayName || '') : '',
    nickname: session ? String(session.nickname || '') : '',
    configured,
    drive: !!backend,
    dirty: syncManager ? syncManager.isDirty() : false,
    lastSyncAt: syncManager ? syncManager.lastSyncAt() : 0,
    initial,
    avatarDataUrl: avatar.loadDataUrl(userDataDir),
    hasCustomAvatar: avatar.hasCustomAvatar(userDataDir),
  };
}

function broadcastState() {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  try {
    mainWindow.webContents.send('state:changed', accountState());
  } catch (e) {
    // Window may be navigating/closed.
  }
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1280,
    height: 780,
    minWidth: 980,
    minHeight: 620,
    backgroundColor: '#080B10',
    title: 'AnimeStream',
    icon: path.join(__dirname, '..', 'build', 'icon.png'),
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      // No "persist:" prefix -> in-memory session. The HTTP cache of images/media
      // lives only in RAM and disappears when the app closes. No video is stored.
      partition: 'animestream-memory',
      backgroundThrottling: false,
      spellcheck: false,
    },
  });
  mainWindow.setMenuBarVisibility(false);
  // The signed MP4 CDN omits CORS headers, which Web Audio needs for volume boost.
  mainWindow.webContents.session.webRequest.onHeadersReceived(
    { urls: ['https://*/*'] },
    (details, callback) => {
      const requestHeaders = details.requestHeaders || {};
      const origin = requestHeaders.Origin || requestHeaders.origin;
      if (details.resourceType !== 'media' || !origin) {
        callback({});
        return;
      }
      const responseHeaders = { ...(details.responseHeaders || {}) };
      const allowOriginKey = Object.keys(responseHeaders)
        .find((key) => key.toLowerCase() === 'access-control-allow-origin') || 'Access-Control-Allow-Origin';
      const exposeHeadersKey = Object.keys(responseHeaders)
        .find((key) => key.toLowerCase() === 'access-control-expose-headers') || 'Access-Control-Expose-Headers';
      const exposed = String((responseHeaders[exposeHeadersKey] || []).join(', ')).split(',')
        .map((header) => header.trim()).filter(Boolean);
      for (const header of ['Accept-Ranges', 'Content-Length', 'Content-Range']) {
        if (!exposed.some((value) => value.toLowerCase() === header.toLowerCase())) exposed.push(header);
      }
      responseHeaders[allowOriginKey] = [origin];
      responseHeaders[exposeHeadersKey] = [exposed.join(', ')];
      callback({ responseHeaders });
    }
  );
  mainWindow.loadFile(path.join(__dirname, '..', 'renderer', 'index.html'));
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (typeof url === 'string' && (url.startsWith('https://') || url.startsWith('http://'))) {
      shell.openExternal(url);
    }
    return { action: 'deny' };
  });
  mainWindow.on('closed', () => {
    mainWindow = null;
  });
}

function registerIpc() {
  // ---------------------------------------------------------------- catalogue
  ipcMain.handle('api:archive', (_e, opts) => api.archive(opts || {}));
  ipcMain.handle('api:animeSeasons', (_e, anilistId) => api.animeSeasons(Number(anilistId)));
  ipcMain.handle('api:episodePage', (_e, animeId, start) => api.episodePage(Number(animeId), Number(start) || 1));
  ipcMain.handle('api:episodes', (_e, animeId, knownCount) => api.episodes(Number(animeId), Number(knownCount) || 0));
  ipcMain.handle('api:renditions', (_e, episodeId, videoId) => api.renditions(Number(episodeId), Number(videoId)));
  ipcMain.handle('api:resolve', (_e, videoId, quality) => api.resolvePlayable(Number(videoId), Number(quality)));
  ipcMain.handle('api:trailer', (_e, anilistId) => api.trailer(Number(anilistId)));

  // ---------------------------------------------------------------- watch state
  ipcMain.handle('watch:get', () => store.snapshot());
  ipcMain.handle('watch:save', (_e, entry) => store.saveProgress(entry));
  ipcMain.handle('watch:complete', (_e, episodeId) => store.markCompleted(Number(episodeId)));
  ipcMain.handle('watch:remove', (_e, episodeId) => store.removeContinue(Number(episodeId)));
  ipcMain.handle('watch:removeAnime', (_e, animeId) => {
    const removed = store.removeContinueByAnime(Number(animeId));
    return { removed, state: store.snapshot() };
  });
  ipcMain.handle('watch:setStatus', (_e, record, status) => store.setAnimeStatus(record, status));
  ipcMain.handle('watch:clear', () => store.clearAll());
  ipcMain.handle('settings:setQuality', (_e, quality) => store.setDefaultQuality(String(quality)));
  ipcMain.handle('settings:setVolumeBoostEnabled', (_e, enabled) => store.setVolumeBoostEnabled(!!enabled));
  ipcMain.handle('settings:setAutoPlayNext', (_e, enabled) => store.setAutoPlayNext(!!enabled));
  ipcMain.handle('settings:setAutoNextTiming', (_e, timing) => store.setAutoNextTiming(String(timing)));
  ipcMain.handle('settings:setSkipMode', (_e, mode) => store.setSkipMode(String(mode)));
  ipcMain.handle('settings:setSkipIncludeEd', (_e, enabled) => store.setSkipIncludeEd(!!enabled));
  ipcMain.handle('settings:setSkipIncludeRecap', (_e, enabled) => store.setSkipIncludeRecap(!!enabled));

  // ---------------------------------------------------------------- detail / episodes
  ipcMain.handle('detail:cached', (_e, animeId) => {
    try { return cache.load(Number(animeId)); } catch (e) { return null; }
  });
  ipcMain.handle('detail:revalidate', (_e, record) => repository.revalidate(record, cache.load(Number(record && record.id))));
  ipcMain.handle('detail:loadBlock', (_e, animeId, start) => repository.loadBlock(Number(animeId), Number(start)));
  ipcMain.handle('player:nextEpisode', (_e, animeId, currentEpisodeId, language) =>
    repository.nextEpisode(Number(animeId), Number(currentEpisodeId), language === undefined ? null : language)
  );

  // ---------------------------------------------------------------- AniSkip
  ipcMain.handle('aniskip:fetch', (_e, malId, episodeNumber, lengthSec) =>
    aniskip.fetchSkipTimes(Number(malId), Number(episodeNumber), Number(lengthSec) || 0)
  );

  // ---------------------------------------------------------------- account & sync
  ipcMain.handle('account:state', () => accountState());
  ipcMain.handle('account:loginBegin', async () => {
    if (!backend) throw new Error('Sincronizzazione cloud non configurata in questa build.');
    if (!backend.clientId || !backend.clientSecret) {
      throw new Error(
        'Google Drive non configurato: imposta ANIMESTREAM_GOOGLE_DRIVE_CLIENT_SECRET oppure ' +
        'animestream.googleDriveClientSecret in local.properties e riavvia l’app.'
      );
    }
    return auth.beginDeviceLogin(backend);
  });
  ipcMain.handle('account:loginPoll', async (_e, challenge) => {
    if (!backend) return { type: 'failed', message: 'Sincronizzazione cloud non configurata in questa build.' };
    const result = await auth.pollDeviceLogin(backend, challenge || {});
    if (result && result.type === 'authorized') {
      broadcastState();
      syncManager.requestSync();
    }
    return result;
  });
  ipcMain.handle('account:logout', () => {
    if (backend) backend.clearCache();
    auth.logout();
    broadcastState();
    return accountState();
  });
  ipcMain.handle('account:setNickname', (_e, nickname) => {
    const ok = auth.updateNickname(String(nickname === null || nickname === undefined ? '' : nickname));
    if (ok) {
      syncManager.markDirty();
      syncManager.requestSync();
      broadcastState();
    }
    return ok;
  });
  ipcMain.handle('account:exportToken', () => auth.exportToken());
  ipcMain.handle('account:importToken', (_e, token) => {
    const ok = auth.importToken(String(token === null || token === undefined ? '' : token));
    if (ok) {
      broadcastState();
      syncManager.requestSync();
    }
    return ok;
  });
  ipcMain.handle('sync:now', async () => {
    const outcome = await syncManager.syncNow();
    broadcastState();
    return outcome;
  });
  ipcMain.handle('sync:request', () => {
    syncManager.requestSync().catch(() => {});
    return true;
  });

  // ---------------------------------------------------------------- avatar
  ipcMain.handle('avatar:pickFile', async () => {
    let result;
    try {
      result = await dialog.showOpenDialog(mainWindow || undefined, {
        title: 'Scegli immagine profilo',
        properties: ['openFile'],
        filters: [{ name: 'Immagini', extensions: ['jpg', 'jpeg', 'png', 'webp', 'gif', 'bmp'] }],
      });
    } catch (e) {
      return false;
    }
    if (!result || result.canceled || !Array.isArray(result.filePaths) || result.filePaths.length === 0) {
      return null;
    }
    const ok = avatar.saveFromFile(userDataDir, result.filePaths[0]);
    if (ok) {
      syncManager.markAvatarChanged();
      syncManager.requestSync().catch(() => {});
      broadcastState();
    }
    return ok;
  });
  ipcMain.handle('avatar:saveFromUrl', async (_e, url) => {
    const ok = await avatar.saveFromUrl(userDataDir, String(url === null || url === undefined ? '' : url));
    if (ok) {
      syncManager.markAvatarChanged();
      syncManager.requestSync().catch(() => {});
      broadcastState();
    }
    return ok;
  });
  ipcMain.handle('avatar:remove', () => {
    if (avatar.removeAvatar(userDataDir)) {
      syncManager.markAvatarChanged();
      syncManager.requestSync().catch(() => {});
    }
    broadcastState();
    return true;
  });

  // ---------------------------------------------------------------- misc
  ipcMain.handle('clipboard:copy', (_e, text) => {
    clipboard.writeText(String(text === null || text === undefined ? '' : text));
    return true;
  });
  ipcMain.handle('app:info', () => ({
    version: app.getVersion(),
    baseUrl: api.baseUrl(),
    platform: process.platform,
    versions: { electron: process.versions.electron, chrome: process.versions.chrome },
  }));
  ipcMain.handle('open:external', (_e, url) => {
    if (typeof url === 'string' && (url.startsWith('https://') || url.startsWith('http://'))) {
      shell.openExternal(url);
    }
    return true;
  });
}

const gotSingleInstanceLock = app.requestSingleInstanceLock();
if (!gotSingleInstanceLock) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.focus();
    }
  });

  app.whenReady().then(() => {
    userDataDir = app.getPath('userData');
    const clientId = envOr('ANIMESTREAM_GOOGLE_DRIVE_CLIENT_ID', DEFAULT_GOOGLE_CLIENT_ID);
    const clientSecret = envOr(
      'ANIMESTREAM_GOOGLE_DRIVE_CLIENT_SECRET',
      bundledGoogleClientSecret()
    );

    auth = new sync.AuthRepository(userDataDir);
    backend = new sync.GoogleDriveSyncBackend({
      clientId,
      clientSecret,
      deviceCodeUrl: envOr('ANIMESTREAM_GOOGLE_DEVICE_CODE_URL', sync.GOOGLE_CONSTANTS.DEFAULT_DEVICE_CODE_URL),
      tokenUrl: envOr('ANIMESTREAM_GOOGLE_TOKEN_URL', sync.GOOGLE_CONSTANTS.DEFAULT_TOKEN_URL),
      driveApi: envOr('ANIMESTREAM_GOOGLE_DRIVE_API', sync.GOOGLE_CONSTANTS.DEFAULT_DRIVE_API),
      uploadApi: envOr('ANIMESTREAM_GOOGLE_UPLOAD_API', sync.GOOGLE_CONSTANTS.DEFAULT_UPLOAD_API),
    });

    store.init(userDataDir, {
      onChange: () => {
        if (syncManager) syncManager.markDirty();
        broadcastState();
      },
    });
    cache = new EpisodeCacheStore(path.join(userDataDir, 'episode-cache'));
    repository = createRepository(api, cache, () => {
      if (syncManager) syncManager.markDirty();
    });
    syncManager = new sync.SyncManager({
      dir: userDataDir,
      store,
      cache,
      auth,
      backend,
      avatar,
      onStateChange: () => broadcastState(),
    });

    registerIpc();
    createWindow();

    // Same as Android: try an automatic sync at startup when an account is linked.
    setTimeout(() => {
      if (auth.session()) syncManager.requestSync().catch(() => {});
    }, 600);

    app.on('activate', () => {
      if (BrowserWindow.getAllWindows().length === 0) createWindow();
    });
  });

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') app.quit();
  });
}
