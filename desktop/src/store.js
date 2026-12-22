'use strict';

/**
 * Local watch state for the desktop build: a small JSON file in Electron's userData
 * folder. Mirrors Android's WatchStore (app/src/main/java/com/animestream/tv/data/WatchStore.kt):
 * continue-watching (with sync tombstones), watched episode ids, saved anime lists,
 * default quality and AniSkip preferences. No videos are ever stored.
 */

const fs = require('fs');
const path = require('path');

const MAX_CONTINUE = 40;
const MAX_REMOVED_CONTINUE = 200;
const MAX_WATCHED = 3000;
const MAX_SAVED_ANIME = 500;
const QUALITIES = ['auto', '1080', '720', '480'];
const SKIP_MODES = ['off', 'button', 'auto'];
const LIST_STATUSES = ['plan', 'watching', 'completed', 'removed'];

const ListStatus = {
  PLAN: 'plan',
  WATCHING: 'watching',
  COMPLETED: 'completed',
  REMOVED: 'removed',
  label(status) {
    switch (status) {
      case 'plan': return 'Da vedere';
      case 'watching': return 'In visione';
      case 'completed': return 'Completato';
      default: return '+ Da vedere';
    }
  },
};

let file = null;
let changeHandler = null;
let state = emptyState();

function emptyState() {
  return {
    continue: [],
    removedContinue: [],
    watched: [],
    savedAnime: [],
    defaultQuality: 'auto',
    skipMode: 'button',
    skipIncludeEd: false,
    skipIncludeRecap: true,
    updatedAt: 0,
  };
}

function num(v, fallback = 0) {
  const n = Number(v);
  return Number.isFinite(n) ? n : fallback;
}

function str(v) {
  return v === null || v === undefined ? '' : String(v);
}

function normalizeContinue(raw) {
  if (!raw || typeof raw !== 'object') return null;
  const episodeId = num(raw.episodeId);
  if (episodeId <= 0) return null;
  const entry = {
    animeId: num(raw.animeId),
    slug: str(raw.slug),
    title: str(raw.title),
    posterUrl: str(raw.posterUrl),
    episodeId,
    videoId: num(raw.videoId),
    episodeNumber: str(raw.episodeNumber),
    language: str(raw.language),
    quality: num(raw.quality),
    positionMs: Math.max(num(raw.positionMs), 0),
    durationMs: Math.max(num(raw.durationMs), 0),
    updatedAt: num(raw.updatedAt),
  };
  const malId = num(raw.malId);
  if (malId > 0) entry.malId = malId;
  return entry;
}

function normalizeRemoved(raw) {
  if (!raw || typeof raw !== 'object') return null;
  const episodeId = num(raw.episodeId);
  if (episodeId <= 0) return null;
  return { episodeId, removedAtMs: num(raw.removedAtMs) };
}

function normalizeSaved(raw) {
  if (!raw || typeof raw !== 'object') return null;
  const animeId = num(raw.animeId);
  if (animeId <= 0) return null;
  return {
    animeId,
    recordJson: str(raw.recordJson),
    status: str(raw.status),
    updatedAtMs: num(raw.updatedAtMs),
  };
}

function normalizeRecord(record) {
  const r = record && typeof record === 'object' ? record : {};
  return {
    id: num(r.id),
    slug: str(r.slug),
    title: str(r.title),
    type: str(r.type),
    year: str(r.year),
    score: str(r.score),
    plot: str(r.plot),
    genres: Array.isArray(r.genres) ? r.genres.map(String) : [],
    studios: Array.isArray(r.studios) ? r.studios.map(String) : [],
    posterUrl: str(r.posterUrl),
    bannerUrl: str(r.bannerUrl),
    posterColor: str(r.posterColor),
    languages: Array.isArray(r.languages) ? r.languages.map(String) : [],
    statuses: Array.isArray(r.statuses) ? r.statuses.map(String) : [],
    episodeCount: num(r.episodeCount),
    anilistId: r.anilistId === null || r.anilistId === undefined || num(r.anilistId) <= 0 ? null : num(r.anilistId),
    malId: r.malId === null || r.malId === undefined || num(r.malId) <= 0 ? null : num(r.malId),
  };
}

function init(dir, opts = {}) {
  file = path.join(dir, 'animestream-state.json');
  if (opts && typeof opts.onChange === 'function') changeHandler = opts.onChange;
  try {
    const raw = JSON.parse(fs.readFileSync(file, 'utf8'));
    state = {
      continue: Array.isArray(raw.continue) ? raw.continue.map(normalizeContinue).filter(Boolean) : [],
      removedContinue: Array.isArray(raw.removedContinue)
        ? raw.removedContinue.map(normalizeRemoved).filter(Boolean)
        : [],
      watched: Array.isArray(raw.watched)
        ? raw.watched.map((v) => num(v)).filter((v) => v > 0)
        : [],
      savedAnime: Array.isArray(raw.savedAnime)
        ? raw.savedAnime.map(normalizeSaved).filter(Boolean)
        : [],
      defaultQuality: QUALITIES.includes(raw.defaultQuality) ? raw.defaultQuality : 'auto',
      skipMode: SKIP_MODES.includes(raw.skipMode) ? raw.skipMode : 'button',
      skipIncludeEd: raw.skipIncludeEd === true,
      skipIncludeRecap: raw.skipIncludeRecap !== false,
      updatedAt: num(raw.updatedAt),
    };
  } catch (e) {
    state = emptyState();
  }
}

function setChangeHandler(fn) {
  changeHandler = typeof fn === 'function' ? fn : null;
}

function persist() {
  if (!file) return;
  try {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, JSON.stringify(state));
  } catch (e) {
    // Disk full or read-only profile: playback still works, only resume state is lost.
  }
}

function markChanged() {
  const now = Date.now();
  if (now > state.updatedAt) state.updatedAt = now;
  persist();
  if (changeHandler) {
    try { changeHandler(); } catch (e) { /* sync is best-effort */ }
  }
}

function sortedContinue() {
  return [...state.continue].sort((a, b) => (b.updatedAt || 0) - (a.updatedAt || 0) || (b.episodeId || 0) - (a.episodeId || 0));
}

function sortedRemoved() {
  return [...state.removedContinue].sort((a, b) => (b.removedAtMs || 0) - (a.removedAtMs || 0) || (b.episodeId || 0) - (a.episodeId || 0));
}

function sortedSaved(includeRemoved) {
  return [...state.savedAnime]
    .filter((e) => e.animeId > 0 && (includeRemoved || e.status !== ListStatus.REMOVED))
    .sort((a, b) => (b.updatedAtMs || 0) - (a.updatedAtMs || 0) || (a.animeId || 0) - (b.animeId || 0));
}

function parseRecordJson(recordJson) {
  if (!recordJson) return null;
  try {
    return normalizeRecord(JSON.parse(recordJson));
  } catch (e) {
    return null;
  }
}

function snapshot() {
  const continueEntries = sortedContinue();
  const saved = sortedSaved(false)
    .map((e) => {
      const record = parseRecordJson(e.recordJson);
      return record ? { animeId: e.animeId, record, status: e.status, updatedAtMs: e.updatedAtMs } : null;
    })
    .filter(Boolean);
  return {
    continue: continueEntries,
    watched: [...state.watched],
    defaultQuality: state.defaultQuality,
    skipMode: state.skipMode,
    skipIncludeEd: state.skipIncludeEd,
    skipIncludeRecap: state.skipIncludeRecap,
    savedAnime: saved,
    updatedAt: state.updatedAt,
  };
}

function saveProgress(entry) {
  const clean = normalizeContinue(entry);
  if (!clean) return snapshot();
  if (!(clean.updatedAt > 0)) clean.updatedAt = Date.now();
  state.continue = [clean, ...state.continue.filter((e) => e.episodeId !== clean.episodeId)].slice(0, MAX_CONTINUE);
  const kept = state.removedContinue.filter(
    (r) => r.episodeId !== clean.episodeId || r.removedAtMs > clean.updatedAt
  );
  if (kept.length !== state.removedContinue.length) state.removedContinue = kept;
  markChanged();
  return snapshot();
}

function removeContinue(episodeId, nowMs = Date.now()) {
  const id = num(episodeId);
  if (!state.continue.some((e) => e.episodeId === id)) return snapshot();
  state.continue = state.continue.filter((e) => e.episodeId !== id);
  const removed = state.removedContinue.filter((r) => r.episodeId !== id);
  removed.unshift({ episodeId: id, removedAtMs: num(nowMs, Date.now()) });
  state.removedContinue = removed.slice(0, MAX_REMOVED_CONTINUE);
  markChanged();
  return snapshot();
}

function removeContinueByAnime(animeId, nowMs = Date.now()) {
  const id = num(animeId);
  const toRemove = state.continue.filter((e) => e.animeId === id);
  if (toRemove.length === 0) return 0;
  const ids = new Set(toRemove.map((e) => e.episodeId));
  state.continue = state.continue.filter((e) => !ids.has(e.episodeId));
  const removed = state.removedContinue.filter((r) => !ids.has(r.episodeId));
  for (const epId of ids) removed.unshift({ episodeId: epId, removedAtMs: num(nowMs, Date.now()) });
  state.removedContinue = removed.slice(0, MAX_REMOVED_CONTINUE);
  markChanged();
  return toRemove.length;
}

function markCompleted(episodeId) {
  const id = num(episodeId);
  state.continue = state.continue.filter((e) => e.episodeId !== id);
  state.watched = state.watched.filter((w) => w !== id);
  state.watched.push(id);
  if (state.watched.length > MAX_WATCHED) state.watched = state.watched.slice(state.watched.length - MAX_WATCHED);
  markChanged();
  return snapshot();
}

function clearAll() {
  state.continue = [];
  state.removedContinue = [];
  state.watched = [];
  // Android's clearAll leaves KEY_UPDATED_AT and the saved anime list untouched and
  // deliberately does not mark the store dirty.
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

function setSkipMode(mode) {
  state.skipMode = SKIP_MODES.includes(mode) ? mode : 'button';
  persist();
  return snapshot();
}

function setSkipIncludeEd(enabled) {
  state.skipIncludeEd = !!enabled;
  persist();
  return snapshot();
}

function setSkipIncludeRecap(enabled) {
  state.skipIncludeRecap = !!enabled;
  persist();
  return snapshot();
}

function savedAnimeEntries(includeRemoved = false) {
  return sortedSaved(includeRemoved).map((e) => ({ ...e }));
}

function savedAnimeByStatus(status) {
  return sortedSaved(false)
    .filter((e) => e.status === status)
    .map((e) => parseRecordJson(e.recordJson))
    .filter(Boolean);
}

function savedStatusOf(animeId) {
  const id = num(animeId);
  const entry = sortedSaved(false).find((e) => e.animeId === id);
  return entry ? entry.status : null;
}

function setAnimeStatus(record, status, nowMs = Date.now()) {
  const normalized = normalizeRecord(record);
  if (normalized.id <= 0) return snapshot();
  const finalStatus = LIST_STATUSES.includes(status) ? status : ListStatus.REMOVED;
  const recordJson = finalStatus === ListStatus.REMOVED ? '' : JSON.stringify(normalized);
  const current = state.savedAnime.filter((e) => e.animeId !== normalized.id);
  current.unshift({ animeId: normalized.id, recordJson, status: finalStatus, updatedAtMs: num(nowMs, Date.now()) });
  state.savedAnime = current.slice(0, MAX_SAVED_ANIME);
  markChanged();
  return snapshot();
}

function updatedAt() {
  return state.updatedAt || 0;
}

function applyMerged(payload) {
  const p = payload && typeof payload === 'object' ? payload : {};
  const removedList = (Array.isArray(p.removedContinue) ? p.removedContinue : [])
    .map(normalizeRemoved)
    .filter(Boolean);
  const removedMap = new Map();
  for (const r of removedList) removedMap.set(r.episodeId, r.removedAtMs);

  const seenContinue = new Set();
  const filteredContinue = [];
  for (const raw of Array.isArray(p.continueEntries) ? p.continueEntries : []) {
    const e = normalizeContinue(raw);
    if (!e || seenContinue.has(e.episodeId)) continue;
    seenContinue.add(e.episodeId);
    const removedAt = removedMap.has(e.episodeId) ? removedMap.get(e.episodeId) : -Infinity;
    if (removedAt < e.updatedAt) filteredContinue.push(e);
    if (filteredContinue.length >= MAX_CONTINUE) break;
  }

  const seenRemoved = new Set();
  const removedContinue = [];
  for (const r of removedList) {
    if (seenRemoved.has(r.episodeId)) continue;
    seenRemoved.add(r.episodeId);
    removedContinue.push(r);
    if (removedContinue.length >= MAX_REMOVED_CONTINUE) break;
  }

  const watchedSet = new Set();
  for (const raw of Array.isArray(p.watchedIds) ? p.watchedIds : []) {
    const id = num(raw);
    if (id > 0) watchedSet.add(id);
  }
  const watched = [...watchedSet].sort((a, b) => a - b).slice(-MAX_WATCHED);

  const seenSaved = new Set();
  const savedAnime = [];
  for (const raw of Array.isArray(p.savedAnime) ? p.savedAnime : []) {
    const e = normalizeSaved(raw);
    if (!e || seenSaved.has(e.animeId)) continue;
    seenSaved.add(e.animeId);
    savedAnime.push(e);
    if (savedAnime.length >= MAX_SAVED_ANIME) break;
  }

  state.continue = filteredContinue;
  state.removedContinue = removedContinue;
  state.watched = watched;
  if (savedAnime.length > 0) state.savedAnime = savedAnime;
  state.updatedAt = Math.max(state.updatedAt || 0, num(p.updatedAtMs));
  persist();
  return snapshot();
}

module.exports = {
  init,
  setChangeHandler,
  snapshot,
  saveProgress,
  removeContinue,
  removeContinueByAnime,
  markCompleted,
  clearAll,
  setDefaultQuality,
  setSkipMode,
  setSkipIncludeEd,
  setSkipIncludeRecap,
  savedAnimeEntries,
  savedAnimeByStatus,
  savedStatusOf,
  setAnimeStatus,
  updatedAt,
  applyMerged,
  continueEntries: () => sortedContinue(),
  removedContinueEntries: () => sortedRemoved(),
  watchedIds: () => [...state.watched],
  normalizeRecord,
  normalizeContinue,
  ListStatus,
  MAX_CONTINUE,
  MAX_REMOVED_CONTINUE,
  MAX_WATCHED,
  MAX_SAVED_ANIME,
  QUALITIES,
  SKIP_MODES,
};
