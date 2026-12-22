'use strict';

/**
 * Persistent per-anime episode cache with lazy pagination and stale-while-revalidate.
 * Port of Android's EpisodeCache.kt / EpisodeRepository.kt:
 *   app/src/main/java/com/animestream/tv/data/EpisodeCache.kt
 *   app/src/main/java/com/animestream/tv/data/EpisodeRepository.kt
 *
 * Only episode metadata (ids, numbers, video tracks) is cached: no video is ever stored.
 */

const fs = require('fs');
const path = require('path');

const PREFIX = 'anime_';
const SUFFIX = '.json';
const DEFAULT_TAB_SIZE = 120;
const DEFAULT_MAX_ENTRIES = 40;

function num(v, fallback = 0) {
  const n = Number(v);
  return Number.isFinite(n) ? Math.trunc(n) : fallback;
}

function str(v) {
  return v === null || v === undefined ? '' : String(v);
}

function normalizeRecord(record) {
  if (!record || typeof record !== 'object') return null;
  const r = record;
  const anilistId = num(r.anilistId);
  const malId = num(r.malId);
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
    anilistId: r.anilistId === null || r.anilistId === undefined || anilistId <= 0 ? null : anilistId,
    malId: r.malId === null || r.malId === undefined || malId <= 0 ? null : malId,
  };
}

function normalizeEpisode(e) {
  if (!e || typeof e !== 'object') return null;
  const id = num(e.id);
  if (id <= 0) return null;
  const videos = [];
  for (const v of Array.isArray(e.videos) ? e.videos : []) {
    if (!v || typeof v !== 'object') continue;
    const vid = num(v.id);
    if (vid <= 0) continue;
    videos.push({ id: vid, language: str(v.language), runtimeSec: num(v.runtimeSec !== undefined ? v.runtimeSec : v.runtime) });
  }
  return { id, number: str(e.number), videos };
}

function normalizeEpisodePage(page) {
  const p = page && typeof page === 'object' ? page : {};
  return {
    episodes: (Array.isArray(p.episodes) ? p.episodes : []).map(normalizeEpisode).filter(Boolean),
    tabSize: num(p.tabSize),
    total: num(p.total),
  };
}

function normalizeEntry(raw, fallbackAnimeId = 0) {
  if (!raw || typeof raw !== 'object') return null;
  const animeId = num(raw.animeId, fallbackAnimeId);
  if (animeId <= 0) return null;
  let record = null;
  if (raw.record && typeof raw.record === 'object') {
    const normalized = normalizeRecord(raw.record);
    if (normalized && normalized.id > 0) record = normalized;
  }
  const blocks = [];
  for (const b of Array.isArray(raw.blocks) ? raw.blocks : []) {
    if (!b || typeof b !== 'object') continue;
    const start = num(b.start);
    if (start <= 0) continue;
    const episodes = (Array.isArray(b.episodes) ? b.episodes : []).map(normalizeEpisode).filter(Boolean);
    blocks.push({ start, episodes });
  }
  blocks.sort((a, b) => a.start - b.start);
  return {
    animeId,
    record,
    total: num(raw.total),
    tabSize: raw.tabSize === undefined || raw.tabSize === null ? DEFAULT_TAB_SIZE : num(raw.tabSize, DEFAULT_TAB_SIZE),
    blocks,
    contentUpdatedAtMs: num(raw.contentUpdatedAtMs),
    lastAccessMs: num(raw.lastAccessMs),
  };
}

function cloneEntry(entry) {
  return {
    animeId: entry.animeId,
    record: entry.record ? normalizeRecord(entry.record) : null,
    total: entry.total,
    tabSize: entry.tabSize,
    blocks: entry.blocks.map((b) => ({
      start: b.start,
      episodes: b.episodes.map((ep) => ({
        id: ep.id,
        number: ep.number,
        videos: ep.videos.map((v) => ({ id: v.id, language: v.language, runtimeSec: v.runtimeSec })),
      })),
    })),
    contentUpdatedAtMs: entry.contentUpdatedAtMs,
    lastAccessMs: entry.lastAccessMs,
  };
}

// ---------------------------------------------------------------------------
// Pure policy rules
// ---------------------------------------------------------------------------

const RevalidatePlan = {
  useFreshFirstPage: () => ({ type: 'useFreshFirstPage' }),
  unchanged: () => ({ type: 'unchanged' }),
  fetchTail: (start) => ({ type: 'fetchTail', start }),
  rebuild: () => ({ type: 'rebuild' }),
};

const EpisodeCachePolicy = {
  DEFAULT_TAB_SIZE,
  RevalidatePlan,

  effectiveTotal(page, fallback) {
    const p = normalizeEpisodePage(page);
    return p.total > 0 ? p.total : Math.max(num(fallback), 0);
  },

  effectiveTabSize(page, fallback) {
    const p = normalizeEpisodePage(page);
    return p.tabSize > 0 ? p.tabSize : Math.max(num(fallback), 1);
  },

  tailStart(total, tabSize) {
    if (!(total > 0)) return 1;
    const tab = Math.max(num(tabSize), 1);
    return Math.floor((total - 1) / tab) * tab + 1;
  },

  revalidatePlan(cached, freshFirstPage, record) {
    if (!cached || !cached.blocks || cached.blocks.length === 0) {
      return RevalidatePlan.useFreshFirstPage();
    }
    const page = normalizeEpisodePage(freshFirstPage);
    const freshTab = EpisodeCachePolicy.effectiveTabSize(page, cached.tabSize);
    if (freshTab !== cached.tabSize) return RevalidatePlan.rebuild();
    const fallbackTotal = Math.max(cached.total || 0, record ? num(record.episodeCount) : 0);
    const freshTotal = EpisodeCachePolicy.effectiveTotal(page, fallbackTotal);
    if (freshTotal === cached.total) return RevalidatePlan.unchanged();
    if (freshTotal > cached.total) {
      return RevalidatePlan.fetchTail(EpisodeCachePolicy.tailStart(freshTotal, freshTab));
    }
    return RevalidatePlan.rebuild();
  },

  withFirstPage(animeId, cached, record, page, nowMs) {
    const p = normalizeEpisodePage(page);
    const tab = EpisodeCachePolicy.effectiveTabSize(p, cached ? cached.tabSize : DEFAULT_TAB_SIZE);
    const total = EpisodeCachePolicy.effectiveTotal(
      p,
      cached ? cached.total : record ? num(record.episodeCount) : 0
    );
    const cachedFirst = cached && cached.blocks ? cached.blocks.find((b) => b.start === 1) : null;
    const kept = cached && cached.blocks ? cached.blocks.filter((b) => b.start !== 1) : [];
    const firstEpisodes = p.episodes.length === 0 && cachedFirst ? cachedFirst.episodes : p.episodes;
    const blocks = [...kept, { start: 1, episodes: firstEpisodes }].sort((a, b) => a.start - b.start);
    const rec = record ? normalizeRecord(record) : cached && cached.record ? normalizeRecord(cached.record) : null;
    return {
      animeId: num(animeId),
      record: rec,
      total,
      tabSize: tab,
      blocks,
      contentUpdatedAtMs: nowMs,
      lastAccessMs: nowMs,
    };
  },

  withBlock(entry, page, start, nowMs, totalOverride = null) {
    const p = normalizeEpisodePage(page);
    const tab = EpisodeCachePolicy.effectiveTabSize(p, entry.tabSize);
    const total = totalOverride !== null && totalOverride !== undefined
      ? num(totalOverride)
      : EpisodeCachePolicy.effectiveTotal(p, entry.total);
    const blocks = [...entry.blocks.filter((b) => b.start !== start), { start: num(start), episodes: p.episodes }]
      .sort((a, b) => a.start - b.start);
    return {
      ...entry,
      record: entry.record ? normalizeRecord(entry.record) : null,
      total,
      tabSize: tab,
      blocks,
      contentUpdatedAtMs: nowMs,
      lastAccessMs: nowMs,
    };
  },

  nextBlockStart(entry) {
    if (!entry || entry.total <= 0) return null;
    const tab = Math.max(num(entry.tabSize), 1);
    const loaded = new Set(entry.blocks.map((b) => b.start));
    let start = 1;
    while (start <= entry.total) {
      if (!loaded.has(start)) return start;
      start += tab;
    }
    return null;
  },

  episodes(entry) {
    const seen = new Set();
    const out = [];
    const blocks = [...(entry.blocks || [])].sort((a, b) => a.start - b.start);
    for (const block of blocks) {
      for (const ep of block.episodes || []) {
        if (!seen.has(ep.id)) {
          seen.add(ep.id);
          out.push(ep);
        }
      }
    }
    return out;
  },
};

// ---------------------------------------------------------------------------
// Persistent LRU store
// ---------------------------------------------------------------------------

class EpisodeCacheStore {
  constructor(dir, { maxEntries = DEFAULT_MAX_ENTRIES, nowMs = () => Date.now() } = {}) {
    if (!(maxEntries > 0)) throw new Error('maxEntries must be > 0');
    this.dir = dir;
    this.maxEntries = maxEntries;
    this.nowMs = nowMs;
    if (!fs.existsSync(dir)) fs.mkdirSync(dir, { recursive: true });
  }

  fileFor(animeId) {
    return path.join(this.dir, `${PREFIX}${animeId}${SUFFIX}`);
  }

  cacheFiles() {
    let names = [];
    try {
      names = fs.readdirSync(this.dir);
    } catch (e) {
      return [];
    }
    return names
      .filter((name) => name.startsWith(PREFIX) && name.endsWith(SUFFIX))
      .map((name) => path.join(this.dir, name));
  }

  animeIdFromName(name) {
    const base = path.basename(name);
    if (!base.startsWith(PREFIX) || !base.endsWith(SUFFIX)) return null;
    const middle = base.slice(PREFIX.length, base.length - SUFFIX.length);
    if (!/^\d+$/.test(middle)) return null;
    const id = Number(middle);
    return Number.isFinite(id) && id > 0 ? id : null;
  }

  load(animeId) {
    const file = this.fileFor(animeId);
    if (!fs.existsSync(file) || !fs.statSync(file).isFile()) return null;
    let decoded = null;
    try {
      const raw = JSON.parse(fs.readFileSync(file, 'utf8'));
      decoded = normalizeEntry(raw, num(animeId));
    } catch (e) {
      decoded = null;
    }
    if (!decoded) {
      try { fs.unlinkSync(file); } catch (e) { /* ignore */ }
      return null;
    }
    const touched = { ...decoded, lastAccessMs: Math.max(this.nowMs(), decoded.lastAccessMs) };
    if (touched.lastAccessMs !== decoded.lastAccessMs) {
      try { this.write(touched); } catch (e) { /* best-effort touch */ }
    }
    return touched;
  }

  save(entry) {
    this.write(entry);
    this.evictIfNeeded();
  }

  all() {
    const out = [];
    for (const file of this.cacheFiles()) {
      try {
        const id = this.animeIdFromName(file);
        if (id === null) continue;
        const decoded = normalizeEntry(JSON.parse(fs.readFileSync(file, 'utf8')), id);
        if (decoded) out.push(decoded);
      } catch (e) {
        // A corrupt file only loses that cache entry.
      }
    }
    return out;
  }

  indexEntries(limit = 200) {
    return this.all()
      .filter((e) => e.total > 0 && e.animeId > 0)
      .map((e) => ({
        animeId: e.animeId,
        title: e.record ? e.record.title : '',
        posterUrl: e.record ? e.record.posterUrl : '',
        totalEpisodes: e.total,
        updatedAtMs: e.contentUpdatedAtMs,
      }))
      .sort(
        (a, b) =>
          b.updatedAtMs - a.updatedAtMs ||
          b.totalEpisodes - a.totalEpisodes ||
          a.animeId - b.animeId
      )
      .slice(0, Math.max(num(limit, 1), 1));
  }

  mergeIndex(entries) {
    if (!Array.isArray(entries) || entries.length === 0) return;
    const existing = new Map();
    for (const e of this.all()) existing.set(e.animeId, e);
    let freeSlots = Math.max(this.maxEntries - existing.size, 0);
    let changed = false;
    const ordered = [...entries].sort(
      (a, b) =>
        num(b.updatedAtMs) - num(a.updatedAtMs) ||
        num(b.totalEpisodes) - num(a.totalEpisodes)
    );
    for (const remote of ordered) {
      if (!remote || typeof remote !== 'object') continue;
      const animeId = num(remote.animeId);
      const totalEpisodes = num(remote.totalEpisodes);
      if (animeId <= 0 || totalEpisodes <= 0) continue;
      const local = existing.get(animeId);
      if (local) {
        const nextRecord = local.record === null ? placeholderRecord(remote) : local.record;
        const nextTotal = Math.max(local.total, totalEpisodes);
        const nextUpdated = Math.max(local.contentUpdatedAtMs, num(remote.updatedAtMs));
        const merged = { ...local, record: nextRecord, total: nextTotal, contentUpdatedAtMs: nextUpdated };
        if (!entriesEqual(merged, local)) {
          existing.set(animeId, merged);
          this.write(merged);
          changed = true;
        }
      } else if (freeSlots > 0) {
        const placeholder = {
          animeId,
          record: placeholderRecord(remote),
          total: totalEpisodes,
          tabSize: DEFAULT_TAB_SIZE,
          blocks: [],
          contentUpdatedAtMs: num(remote.updatedAtMs),
          lastAccessMs: 0,
        };
        existing.set(animeId, placeholder);
        this.write(placeholder);
        freeSlots--;
        changed = true;
      }
    }
    if (changed) this.evictIfNeeded();
  }

  clear() {
    for (const file of this.cacheFiles()) {
      try { fs.unlinkSync(file); } catch (e) { /* ignore */ }
    }
  }

  write(entry) {
    if (!fs.existsSync(this.dir)) fs.mkdirSync(this.dir, { recursive: true });
    const file = this.fileFor(entry.animeId);
    const tmp = path.join(this.dir, path.basename(file) + '.tmp');
    const data = JSON.stringify(encodeEntry(entry));
    fs.writeFileSync(tmp, data, 'utf8');
    try {
      fs.renameSync(tmp, file);
    } catch (e) {
      try {
        fs.copyFileSync(tmp, file);
        try { fs.unlinkSync(tmp); } catch (e2) { /* ignore */ }
      } catch (e3) {
        try { fs.unlinkSync(tmp); } catch (e4) { /* ignore */ }
        throw e3;
      }
    }
  }

  evictIfNeeded() {
    const files = this.cacheFiles();
    if (files.length <= this.maxEntries) return;
    const ranked = files.map((file) => {
      let accessed = 0;
      try {
        const raw = JSON.parse(fs.readFileSync(file, 'utf8'));
        accessed = num(raw.lastAccessMs, 0);
      } catch (e) {
        accessed = 0;
      }
      return { file, accessed };
    });
    ranked.sort((a, b) => {
      if (a.accessed !== b.accessed) return a.accessed - b.accessed;
      const an = path.basename(a.file);
      const bn = path.basename(b.file);
      return an < bn ? -1 : an > bn ? 1 : 0;
    });
    const toDelete = files.length - this.maxEntries;
    for (let i = 0; i < toDelete; i++) {
      try { fs.unlinkSync(ranked[i].file); } catch (e) { /* ignore */ }
    }
  }
}

function placeholderRecord(remote) {
  return {
    id: num(remote.animeId),
    slug: '',
    title: str(remote.title),
    type: '',
    year: '',
    score: '',
    plot: '',
    genres: [],
    studios: [],
    posterUrl: str(remote.posterUrl),
    bannerUrl: '',
    posterColor: '',
    languages: [],
    statuses: [],
    episodeCount: num(remote.totalEpisodes),
    anilistId: null,
    malId: null,
  };
}

function entriesEqual(a, b) {
  return (
    a.animeId === b.animeId &&
    a.total === b.total &&
    a.tabSize === b.tabSize &&
    a.contentUpdatedAtMs === b.contentUpdatedAtMs &&
    a.lastAccessMs === b.lastAccessMs &&
    JSON.stringify(a.record) === JSON.stringify(b.record) &&
    JSON.stringify(a.blocks) === JSON.stringify(b.blocks)
  );
}

function encodeEntry(entry) {
  return {
    version: 1,
    animeId: entry.animeId,
    record: entry.record ? normalizeRecord(entry.record) : null,
    total: entry.total,
    tabSize: entry.tabSize,
    contentUpdatedAtMs: entry.contentUpdatedAtMs,
    lastAccessMs: entry.lastAccessMs,
    blocks: entry.blocks.map((b) => ({
      start: b.start,
      episodes: b.episodes.map((ep) => ({
        id: ep.id,
        number: ep.number,
        videos: ep.videos.map((v) => ({
          id: v.id,
          language: v.language,
          runtime: v.runtimeSec,
        })),
      })),
    })),
  };
}

// ---------------------------------------------------------------------------
// Episode ordering + repository (cache + network coordination)
// ---------------------------------------------------------------------------

function trackFor(episode, edition) {
  const videos = Array.isArray(episode && episode.videos) ? episode.videos : [];
  if (edition !== null && edition !== undefined) {
    const exact = videos.find((v) => v.language === edition);
    if (exact) return exact;
  }
  for (const wanted of ['ita', 'jpn']) {
    const match = videos.find((v) => v.language === wanted);
    if (match) return match;
  }
  return videos.length > 0 ? videos[0] : null;
}

const EpisodeSequence = {
  nextAfter(episodes, currentEpisodeId, language) {
    const list = Array.isArray(episodes) ? episodes : [];
    const currentId = num(currentEpisodeId);
    const index = list.findIndex((e) => e.id === currentId);
    if (index < 0 || index >= list.length - 1) return null;
    const next = list[index + 1];
    const track = trackFor(next, language === undefined ? null : language);
    if (!track) return null;
    return { episode: next, track };
  },
  trackFor,
};

function recordsEqual(a, b) {
  if (!a || !b) return a === b;
  return JSON.stringify(normalizeRecord(a)) === JSON.stringify(normalizeRecord(b));
}

/**
 * Creates the repository coordinating the cache with the network. `api` needs
 * `episodePage(animeId, start)`. `onSave(entry)` is invoked after every persistent
 * cache write (Android's EpisodeCache.save marks the sync state dirty).
 */
function createRepository(api, cache, onSave) {
  let chain = Promise.resolve();

  function withLock(fn) {
    const run = chain.then(fn, fn);
    chain = run.then(() => {}, () => {});
    return run;
  }

  function saveEntry(entry) {
    cache.save(entry);
    if (typeof onSave === 'function') {
      try { onSave(entry); } catch (e) { /* best-effort */ }
    }
  }

  async function revalidate(record, cached) {
    return withLock(async () => {
      const page = normalizeEpisodePage(await api.episodePage(record.id, 1));
      const now = Date.now();
      const plan = EpisodeCachePolicy.revalidatePlan(cached, page, record);
      if (plan.type === 'unchanged' && cached && recordsEqual(cached.record, record)) {
        return { entry: cached, plan, tailFailed: false };
      }
      if (plan.type === 'fetchTail' && cached) {
        let tail = null;
        try {
          tail = normalizeEpisodePage(await api.episodePage(record.id, plan.start));
        } catch (e) {
          tail = null;
        }
        if (tail === null || tail.episodes.length === 0) {
          return { entry: cached, plan, tailFailed: true };
        }
        let entry = EpisodeCachePolicy.withFirstPage(record.id, cached, record, page, now);
        const total = EpisodeCachePolicy.effectiveTotal(page, entry.total);
        entry = EpisodeCachePolicy.withBlock(entry, tail, plan.start, now, total);
        saveEntry(entry);
        return { entry, plan, tailFailed: false };
      }
      const entry = plan.type === 'rebuild'
        ? EpisodeCachePolicy.withFirstPage(record.id, null, record, page, now)
        : EpisodeCachePolicy.withFirstPage(record.id, cached, record, page, now);
      saveEntry(entry);
      return { entry, plan, tailFailed: false };
    });
  }

  async function loadBlock(animeId, start) {
    return withLock(async () => {
      const entry = cache.load(animeId);
      if (!entry) throw new Error('Cache episodi assente');
      const page = normalizeEpisodePage(await api.episodePage(animeId, start));
      if (page.episodes.length === 0) throw new Error('Blocco episodi vuoto');
      const updated = EpisodeCachePolicy.withBlock(entry, page, start, Date.now());
      saveEntry(updated);
      return updated;
    });
  }

  async function nextEpisode(animeId, currentEpisodeId, language) {
    return withLock(async () => {
      const cached = cache.load(animeId);
      let entry;
      if (cached) {
        entry = cached;
      } else {
        let page = null;
        try {
          page = normalizeEpisodePage(await api.episodePage(animeId, 1));
        } catch (e) {
          return null;
        }
        const created = EpisodeCachePolicy.withFirstPage(animeId, null, null, page, Date.now());
        saveEntry(created);
        entry = created;
      }
      let guard = 0;
      while (guard++ < 200) {
        const episodes = EpisodeCachePolicy.episodes(entry);
        const index = episodes.findIndex((e) => e.id === num(currentEpisodeId));
        if (index >= 0) {
          const next = EpisodeSequence.nextAfter(episodes, currentEpisodeId, language);
          if (next) return next;
          if (index < episodes.length - 1) return null;
        }
        const nextStart = EpisodeCachePolicy.nextBlockStart(entry);
        if (nextStart === null) return null;
        let page = null;
        try {
          page = normalizeEpisodePage(await api.episodePage(animeId, nextStart));
        } catch (e) {
          page = null;
        }
        if (!page || page.episodes.length === 0) return null;
        entry = EpisodeCachePolicy.withBlock(entry, page, nextStart, Date.now());
        saveEntry(entry);
      }
      return null;
    });
  }

  return { revalidate, loadBlock, nextEpisode };
}

module.exports = {
  DEFAULT_TAB_SIZE,
  DEFAULT_MAX_ENTRIES,
  EpisodeCachePolicy,
  EpisodeCacheStore,
  EpisodeSequence,
  RevalidatePlan,
  createRepository,
  encodeEntry,
  decodeEntry: normalizeEntry,
  normalizeRecord,
  normalizeEpisode,
  normalizeEpisodePage,
  cloneEntry,
};
