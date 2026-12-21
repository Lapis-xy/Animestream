'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('anime', {
  archive: (opts) => ipcRenderer.invoke('api:archive', opts),
  episodes: (animeId, knownCount) => ipcRenderer.invoke('api:episodes', animeId, knownCount),
  renditions: (episodeId, videoId) => ipcRenderer.invoke('api:renditions', episodeId, videoId),
  resolve: (videoId, quality) => ipcRenderer.invoke('api:resolve', videoId, quality),
  trailer: (anilistId) => ipcRenderer.invoke('api:trailer', anilistId),

  getWatch: () => ipcRenderer.invoke('watch:get'),
  saveProgress: (entry) => ipcRenderer.invoke('watch:save', entry),
  complete: (episodeId) => ipcRenderer.invoke('watch:complete', episodeId),
  removeContinue: (episodeId) => ipcRenderer.invoke('watch:remove', episodeId),
  clearAll: () => ipcRenderer.invoke('watch:clear'),
  setDefaultQuality: (quality) => ipcRenderer.invoke('settings:setQuality', quality),

  info: () => ipcRenderer.invoke('app:info'),
  openExternal: (url) => ipcRenderer.invoke('open:external', url),
});
