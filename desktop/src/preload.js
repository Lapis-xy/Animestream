'use strict';

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('anime', {
  archive: (opts) => ipcRenderer.invoke('api:archive', opts),
  animeSeasons: (anilistId) => ipcRenderer.invoke('api:animeSeasons', anilistId),
  episodePage: (animeId, start) => ipcRenderer.invoke('api:episodePage', animeId, start),
  episodes: (animeId, knownCount) => ipcRenderer.invoke('api:episodes', animeId, knownCount),
  renditions: (episodeId, videoId) => ipcRenderer.invoke('api:renditions', episodeId, videoId),
  resolve: (videoId, quality) => ipcRenderer.invoke('api:resolve', videoId, quality),
  trailer: (anilistId) => ipcRenderer.invoke('api:trailer', anilistId),

  getWatch: () => ipcRenderer.invoke('watch:get'),
  saveProgress: (entry) => ipcRenderer.invoke('watch:save', entry),
  complete: (episodeId) => ipcRenderer.invoke('watch:complete', episodeId),
  removeContinue: (episodeId) => ipcRenderer.invoke('watch:remove', episodeId),
  removeContinueByAnime: (animeId) => ipcRenderer.invoke('watch:removeAnime', animeId),
  setAnimeStatus: (record, status) => ipcRenderer.invoke('watch:setStatus', record, status),
  clearAll: () => ipcRenderer.invoke('watch:clear'),
  setDefaultQuality: (quality) => ipcRenderer.invoke('settings:setQuality', quality),
  setVolumeBoostEnabled: (enabled) => ipcRenderer.invoke('settings:setVolumeBoostEnabled', enabled),
  setAutoPlayNext: (enabled) => ipcRenderer.invoke('settings:setAutoPlayNext', enabled),
  setAutoNextTiming: (timing) => ipcRenderer.invoke('settings:setAutoNextTiming', timing),
  setSkipMode: (mode) => ipcRenderer.invoke('settings:setSkipMode', mode),
  setSkipIncludeEd: (enabled) => ipcRenderer.invoke('settings:setSkipIncludeEd', enabled),
  setSkipIncludeRecap: (enabled) => ipcRenderer.invoke('settings:setSkipIncludeRecap', enabled),

  detailCached: (animeId) => ipcRenderer.invoke('detail:cached', animeId),
  detailRevalidate: (record) => ipcRenderer.invoke('detail:revalidate', record),
  detailLoadBlock: (animeId, start) => ipcRenderer.invoke('detail:loadBlock', animeId, start),
  playerNextEpisode: (animeId, currentEpisodeId, language) =>
    ipcRenderer.invoke('player:nextEpisode', animeId, currentEpisodeId, language),
  fetchSkipTimes: (malId, episodeNumber, lengthSec) =>
    ipcRenderer.invoke('aniskip:fetch', malId, episodeNumber, lengthSec),

  accountState: () => ipcRenderer.invoke('account:state'),
  loginBegin: () => ipcRenderer.invoke('account:loginBegin'),
  loginPoll: (challenge) => ipcRenderer.invoke('account:loginPoll', challenge),
  logout: () => ipcRenderer.invoke('account:logout'),
  setNickname: (nickname) => ipcRenderer.invoke('account:setNickname', nickname),
  exportToken: () => ipcRenderer.invoke('account:exportToken'),
  importToken: (token) => ipcRenderer.invoke('account:importToken', token),
  syncNow: () => ipcRenderer.invoke('sync:now'),
  requestSync: () => ipcRenderer.invoke('sync:request'),

  pickAvatarFile: () => ipcRenderer.invoke('avatar:pickFile'),
  saveAvatarFromUrl: (url) => ipcRenderer.invoke('avatar:saveFromUrl', url),
  removeAvatar: () => ipcRenderer.invoke('avatar:remove'),

  copyClipboard: (text) => ipcRenderer.invoke('clipboard:copy', text),
  info: () => ipcRenderer.invoke('app:info'),
  openExternal: (url) => ipcRenderer.invoke('open:external', url),
  onStateChanged: (cb) => {
    if (typeof cb !== 'function') return () => {};
    const listener = (_event, state) => {
      try { cb(state); } catch (e) { /* renderer callback error */ }
    };
    ipcRenderer.on('state:changed', listener);
    return () => ipcRenderer.removeListener('state:changed', listener);
  },
});
