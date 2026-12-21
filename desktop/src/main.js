'use strict';

const { app, BrowserWindow, ipcMain, shell } = require('electron');
const path = require('path');
const api = require('./api');
const store = require('./store');

let mainWindow = null;

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1280,
    height: 780,
    minWidth: 980,
    minHeight: 620,
    backgroundColor: '#0B0F14',
    title: 'AnimeStream',
    icon: path.join(__dirname, '..', 'build', 'icon.png'),
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      // No "persist:" prefix -> in-memory session. The HTTP cache of images/media
      // lives only in RAM and disappears when the app closes.
      partition: 'animestream-memory',
      backgroundThrottling: false,
      spellcheck: false,
    },
  });
  mainWindow.setMenuBarVisibility(false);
  mainWindow.loadFile(path.join(__dirname, '..', 'renderer', 'index.html'));
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (typeof url === 'string' && url.startsWith('https://')) shell.openExternal(url);
    return { action: 'deny' };
  });
  mainWindow.on('closed', () => {
    mainWindow = null;
  });
}

function registerIpc() {
  ipcMain.handle('api:archive', (_e, opts) => api.archive(opts || {}));
  ipcMain.handle('api:episodes', (_e, animeId, knownCount) => api.episodes(Number(animeId), Number(knownCount) || 0));
  ipcMain.handle('api:renditions', (_e, episodeId, videoId) => api.renditions(Number(episodeId), Number(videoId)));
  ipcMain.handle('api:resolve', (_e, videoId, quality) => api.resolve(Number(videoId), Number(quality)));
  ipcMain.handle('api:trailer', (_e, anilistId) => api.trailer(Number(anilistId)));

  ipcMain.handle('watch:get', () => store.snapshot());
  ipcMain.handle('watch:save', (_e, entry) => store.saveProgress(entry));
  ipcMain.handle('watch:complete', (_e, episodeId) => store.markCompleted(Number(episodeId)));
  ipcMain.handle('watch:remove', (_e, episodeId) => store.removeContinue(Number(episodeId)));
  ipcMain.handle('watch:clear', () => store.clearAll());
  ipcMain.handle('settings:setQuality', (_e, quality) => store.setDefaultQuality(String(quality)));

  ipcMain.handle('app:info', () => ({
    version: app.getVersion(),
    baseUrl: api.baseUrl(),
    platform: process.platform,
    versions: { electron: process.versions.electron, chrome: process.versions.chrome },
  }));
  ipcMain.handle('open:external', (_e, url) => {
    if (typeof url === 'string' && url.startsWith('https://')) shell.openExternal(url);
  });
}

app.whenReady().then(() => {
  store.init(app.getPath('userData'));
  registerIpc();
  createWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
