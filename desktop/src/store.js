'use strict';

/**
 * Local watch state for the desktop build: a small JSON file in Electron's userData
 * folder. Same shape as the Android WatchStore, but no videos are ever stored: only
 * resume positions, watched episode ids and the default quality.
 */

const fs = require('fs');
const path = require('path');

const MAX_CONTINUE = 40;
const MAX_WATCHED = 3000;
const QUALITIES = ['auto', '1080', '720', '480'];

let file = null;
let state = { continue: [], watched: [], defaultQuality: 'auto' };

function init(dir) {
  file = path.join(dir, 'animestream-state.json');
  try {
    const raw = JSON.parse(fs.readFileSync(file, 'utf8'));
    state = {
      continue: Array.isArray(raw.continue) ? raw.continue.filter(validEntry) : [],
      watched: Array.isArray(raw.watched) ? raw.watched.map(Number).filter(Number.isFinite) : [],
      defaultQuality: QUALITIES.includes(raw.defaultQuality) ? raw.defaultQuality : 'auto',
    };
  } catch (e) {
    state = { continue: [], watched: [], defaultQuality: 'auto' };
  }
}

function validEntry(e) {
  return e && typeof e === 'object' && Number.isFinite(Number(e.episodeId)) && Number(e.episodeId) > 0;
}

function persist() {
  try {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, JSON.stringify(state));
  } catch (e) {
    // Disk full or read-only profile: playback still works, only resume state is lost.
  }
}

function snapshot() {
  return {
    continue: [...state.continue].sort((a, b) => (b.updatedAt || 0) - (a.updatedAt || 0)),
    watched: [...state.watched],
    defaultQuality: state.defaultQuality,
  };
}

function saveProgress(entry) {
  if (!validEntry(entry)) return snapshot();
  const clean = {
    animeId: Number(entry.animeId) || 0,
    slug: String(entry.slug || ''),
    title: String(entry.title || ''),
    posterUrl: String(entry.posterUrl || ''),
    episodeId: Number(entry.episodeId),
    videoId: Number(entry.videoId) || 0,
    episodeNumber: String(entry.episodeNumber || ''),
    language: String(entry.language || ''),
    quality: Number(entry.quality) || 0,
    positionMs: Math.max(Number(entry.positionMs) || 0, 0),
    durationMs: Math.max(Number(entry.durationMs) || 0, 0),
    updatedAt: Number(entry.updatedAt) || Date.now(),
  };
  state.continue = [clean, ...state.continue.filter((e) => Number(e.episodeId) !== clean.episodeId)].slice(0, MAX_CONTINUE);
  persist();
  return snapshot();
}

function removeContinue(episodeId) {
  state.continue = state.continue.filter((e) => Number(e.episodeId) !== Number(episodeId));
  persist();
  return snapshot();
}

function markCompleted(episodeId) {
  const id = Number(episodeId);
  state.continue = state.continue.filter((e) => Number(e.episodeId) !== id);
  state.watched = state.watched.filter((w) => Number(w) !== id);
  state.watched.push(id);
  if (state.watched.length > MAX_WATCHED) state.watched = state.watched.slice(state.watched.length - MAX_WATCHED);
  persist();
  return snapshot();
}

function clearAll() {
  state.continue = [];
  state.watched = [];
  persist();
  return snapshot();
}

function setDefaultQuality(quality) {
  if (QUALITIES.includes(quality)) {
    state.defaultQuality = quality;
    persist();
  }
  return snapshot();
}

module.exports = { init, snapshot, saveProgress, removeContinue, markCompleted, clearAll, setDefaultQuality };
