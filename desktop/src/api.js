'use strict';

/**
 * AnimeUnity + AniList client for the desktop build (Node, no dependencies).
 *
 * Same rules as the Android client (app/src/main/java/com/animestream/tv/data/):
 *  - /api/archive for catalogue and search
 *  - /api/anime/{id}/episodes?start=N, advancing by tab_size until start passes total
 *  - /api/episodes/{episodeId}/downloads, requiring the requested video id to be present
 *  - /episode-videos/{videoId}/download?quality=N -> 302 Location (signed MP4, 24h)
 *  - 60 requests/minute per IP: every API call is paced to one every 1.05 s
 *  - on network errors or 5xx the next mirror domain is tried
 */

const https = require('https');
const { URL, URLSearchParams } = require('url');

const USER_AGENT = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:121.0) Gecko/20100101 Firefox/121.0';
const DOMAINS = [
  'https://animeunity.cv',
  'https://www.animeunity.co',
  'https://www.animeunity.to',
  'https://www.animeunity.it',
];
const MIN_INTERVAL_MS = 1050;
const READ_TIMEOUT_MS = 25000;
const MAX_REDIRECTS = 5;
const REFRESH_MARGIN_SEC = 120;

let domainIndex = 0;
let lastRequestAt = 0;
let paceChain = Promise.resolve();

function baseUrl() {
  return DOMAINS[domainIndex];
}

function pace() {
  // Serialize through a promise chain: the limit belongs to the IP, not to the caller.
  paceChain = paceChain.then(async () => {
    const wait = lastRequestAt + MIN_INTERVAL_MS - Date.now();
    if (wait > 0) await new Promise((resolve) => setTimeout(resolve, wait));
    lastRequestAt = Date.now();
  });
  return paceChain;
}

function rawRequest(url, { followRedirects = true, timeoutMs = READ_TIMEOUT_MS } = {}, redirects = 0) {
  return new Promise((resolve, reject) => {
    const u = new URL(url);
    const req = https.request(
      {
        protocol: u.protocol,
        hostname: u.hostname,
        port: u.port || 443,
        path: u.pathname + u.search,
        method: 'GET',
        headers: {
          'User-Agent': USER_AGENT,
          'Accept': 'application/json, text/plain, */*',
          'Accept-Language': 'it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7',
        },
      },
      (res) => {
        const status = res.statusCode || 0;
        const location = res.headers.location || null;
        if (followRedirects && status >= 300 && status < 400 && location && redirects < MAX_REDIRECTS) {
          res.resume();
          rawRequest(new URL(location, u).toString(), { followRedirects: true, timeoutMs }, redirects + 1).then(resolve, reject);
          return;
        }
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () =>
          resolve({ status, headers: res.headers, location, body: Buffer.concat(chunks).toString('utf8') })
        );
        res.on('error', reject);
      }
    );
    req.setTimeout(timeoutMs, () => req.destroy(new Error('timeout')));
    req.on('error', reject);
    req.end();
  });
}

function buildUrl(base, path, params) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params || {})) {
    if (value === null || value === undefined) continue;
    query.append(key, String(value));
  }
  const qs = query.toString();
  return base + path + (qs ? '?' + qs : '');
}

async function request(path, params = {}, { followRedirects = true } = {}) {
  let attemptsLeft = DOMAINS.length;
  let lastError = null;
  while (attemptsLeft > 0) {
    const base = DOMAINS[domainIndex];
    const url = buildUrl(base, path, params);
    await pace();
    let res;
    try {
      res = await rawRequest(url, { followRedirects });
    } catch (e) {
      lastError = e;
      domainIndex = (domainIndex + 1) % DOMAINS.length;
      attemptsLeft--;
      continue;
    }
    if (res.status === 429) {
      const retryAfter = parseInt(res.headers['retry-after'], 10);
      const waitMs = retryAfter >= 1 && retryAfter <= 60 ? retryAfter * 1000 : 5000;
      await new Promise((r) => setTimeout(r, waitMs));
      await pace();
      try {
        res = await rawRequest(url, { followRedirects });
      } catch (e) {
        lastError = e;
        domainIndex = (domainIndex + 1) % DOMAINS.length;
        attemptsLeft--;
        continue;
      }
      if (res.status === 429) throw new Error('Troppe richieste (HTTP 429)');
    }
    if (res.status >= 500) {
      lastError = new Error('HTTP ' + res.status);
      domainIndex = (domainIndex + 1) % DOMAINS.length;
      attemptsLeft--;
      continue;
    }
    return res;
  }
  throw new Error('Impossibile raggiungere AnimeUnity: ' + (lastError ? lastError.message : 'rete non disponibile'));
}

async function apiGet(path, params) {
  const res = await request(path, params, { followRedirects: true });
  if (res.status < 200 || res.status >= 300) throw new Error('HTTP ' + res.status);
  return res.body;
}

// --------------------------------------------------------------------------
// Parsing (pure functions, unit-testable with sample payloads)
// --------------------------------------------------------------------------

function text(o, key) {
  if (!o || !(key in o) || o[key] === null || o[key] === undefined) return '';
  const value = String(o[key]).trim();
  return value === 'null' ? '' : value;
}

function intLenient(o, key) {
  if (!o || !(key in o) || o[key] === null || o[key] === undefined) return 0;
  const n = parseInt(String(o[key]), 10);
  return Number.isFinite(n) ? n : 0;
}

function longLenient(o, key) {
  if (!o || !(key in o) || o[key] === null || o[key] === undefined) return 0;
  const n = Number(String(o[key]));
  return Number.isFinite(n) ? Math.trunc(n) : 0;
}

function firstNonBlank(...values) {
  for (const v of values) if (v && String(v).trim()) return String(v);
  return '';
}

function namesOf(arr) {
  if (!Array.isArray(arr)) return [];
  return arr.filter((x) => x && typeof x === 'object' && text(x, 'name')).map((x) => text(x, 'name'));
}

const COLOR_RE = /^#[0-9a-fA-F]{6}$/;
const QUALITY_IN_PATH_RE = /\/(\d+)p\.mp4/;

function parseRecord(o) {
  const images = o.images && typeof o.images === 'object' ? o.images : {};
  const variantsObj = o.image_variants && typeof o.image_variants === 'object' ? o.image_variants : {};
  const posterVariants = variantsObj.poster && typeof variantsObj.poster === 'object' ? variantsObj.poster : {};
  const bannerVariants = variantsObj.banner && typeof variantsObj.banner === 'object' ? variantsObj.banner : {};

  // Smallest poster variant first; original banner preferred for the hero.
  const poster = firstNonBlank(
    text(posterVariants, '384'),
    text(posterVariants, '460'),
    text(images, 'poster'),
    text(posterVariants, '240'),
    text(images, 'cover')
  );
  const banner = firstNonBlank(
    text(images, 'banner'),
    text(bannerVariants, '1900'),
    text(bannerVariants, '640'),
    text(images, 'cover'),
    poster
  );

  const languages = [];
  const statuses = [];
  let maxVariantEpisodes = 0;
  const variants = Array.isArray(o.variants) ? o.variants : [];
  for (const v of variants) {
    if (!v || typeof v !== 'object') continue;
    const lang = text(v, 'language').toLowerCase();
    if (lang && !languages.includes(lang)) languages.push(lang);
    const st = text(v, 'status').toLowerCase();
    if (st && st !== 'undefined' && !statuses.includes(st)) statuses.push(st);
    const count = Math.max(Number(v.episodes_count) || 0, 0);
    if (count > maxVariantEpisodes) maxVariantEpisodes = count;
  }

  const total = Number(o.total_episodes) || 0;
  const next = intLenient(o, 'next_episode_number');
  let episodeCount;
  if (total > 0) episodeCount = total;
  else if (next > 0) episodeCount = Math.max(next - 1, maxVariantEpisodes);
  else episodeCount = maxVariantEpisodes;

  const title = firstNonBlank(text(o, 'title'), text(o, 'title_it'), text(o, 'title_ja'), text(o, 'slug'), 'Sconosciuto');
  const color = text(o, 'poster_color');
  const anilistId = longLenient(o, 'anilist_id');
  const malId = longLenient(o, 'mal_id');

  return {
    id: Number(o.id) || 0,
    slug: text(o, 'slug'),
    title,
    type: text(o, 'type').toLowerCase(),
    year: text(o, 'year'),
    score: text(o, 'score'),
    plot: text(o, 'plot'),
    genres: namesOf(o.genres),
    studios: namesOf(o.studios),
    posterUrl: poster,
    bannerUrl: banner,
    posterColor: COLOR_RE.test(color) ? color : '',
    languages,
    statuses,
    episodeCount,
    anilistId: anilistId > 0 ? anilistId : null,
    malId: malId > 0 ? malId : null,
  };
}

function parseArchive(json) {
  const root = JSON.parse(json);
  const data = Array.isArray(root.data) ? root.data : [];
  return {
    items: data.filter((x) => x && typeof x === 'object').map(parseRecord),
    currentPage: Number(root.current_page) || 1,
    lastPage: Number(root.last_page) || 1,
    total: Number(root.total) || data.length,
  };
}

function parseAnimeSeasons(json) {
  const root = JSON.parse(json);
  const edges = root && root.data && root.data.Media &&
    root.data.Media.relations && Array.isArray(root.data.Media.relations.edges)
    ? root.data.Media.relations.edges
    : [];
  const seasons = [];
  const seen = new Set();
  for (const edge of edges) {
    const node = edge && edge.node;
    const relationType = String(edge && edge.relationType || '').toUpperCase();
    if (!node || String(node.type || '').toUpperCase() !== 'ANIME') continue;
    if (relationType !== 'PREQUEL' && relationType !== 'SEQUEL') continue;
    const id = Number(node.id) || 0;
    if (id <= 0 || seen.has(id)) continue;
    const titles = node.title && typeof node.title === 'object' ? node.title : {};
    const title = firstNonBlank(titles.english, titles.romaji, titles.native);
    if (!title) continue;
    seen.add(id);
    seasons.push({
      id,
      malId: Number(node.idMal) > 0 ? Number(node.idMal) : null,
      title,
      relationType,
      seasonYear: Number(node.seasonYear) || 0,
      format: String(node.format || ''),
    });
  }
  return seasons;
}

function parseEpisodes(json) {
  const root = JSON.parse(json);
  const arr = Array.isArray(root.episodes) ? root.episodes : [];
  const episodes = [];
  for (const e of arr) {
    if (!e || typeof e !== 'object') continue;
    const id = Number(e.id) || 0;
    if (id <= 0) continue;
    const videos = [];
    for (const v of Array.isArray(e.videos) ? e.videos : []) {
      if (!v || typeof v !== 'object') continue;
      const vid = Number(v.id) || 0;
      if (vid <= 0) continue;
      videos.push({ id: vid, language: text(v, 'language').toLowerCase(), runtimeSec: Number(v.runtime) || 0 });
    }
    episodes.push({ id, number: text(e, 'number'), videos });
  }
  return { episodes, tabSize: Number(root.tab_size) || 0, total: intLenient(root, 'total') };
}

function parseDownloads(json, videoId) {
  const arr = JSON.parse(json);
  if (!Array.isArray(arr)) throw new Error('Risposta downloads non valida');
  for (const entry of arr) {
    if (!entry || Number(entry.id) !== Number(videoId)) continue;
    const byQuality = new Map();
    for (const r of Array.isArray(entry.renditions) ? entry.renditions : []) {
      if (!r || typeof r !== 'object') continue;
      const q = Number(r.quality) || 0;
      if (q <= 0) continue;
      const size = longLenient(r, 'size');
      if (!byQuality.has(q) || byQuality.get(q) < size) byQuality.set(q, size);
    }
    return [...byQuality.entries()]
      .map(([quality, sizeKb]) => ({ quality, sizeKb }))
      .sort((a, b) => b.quality - a.quality);
  }
  throw new Error(`Il video ${videoId} non compare fra quelli dell'episodio.`);
}

function queryParams(url) {
  const idx = String(url).indexOf('?');
  if (idx < 0) return {};
  const out = {};
  for (const [k, v] of new URLSearchParams(String(url).slice(idx + 1))) out[k] = v;
  return out;
}

function parseResolvedLocation(location, fallbackQuality) {
  if (typeof location !== 'string') return null;
  if (!location.startsWith('http://') && !location.startsWith('https://')) return null;
  const params = queryParams(location);
  const expires = parseInt(params.expires, 10);
  const filename = params.filename || '';
  const path = location.split('?')[0];
  const m = QUALITY_IN_PATH_RE.exec(path);
  const quality = m ? parseInt(m[1], 10) : fallbackQuality;
  return { url: location, quality, expiresAtSec: Number.isFinite(expires) ? expires : 0, filename };
}

// --------------------------------------------------------------------------
// Quality policy + expiry
// --------------------------------------------------------------------------

function preferenceNumber(preference) {
  const cleaned = String(preference || '').trim().toLowerCase().replace(/p$/, '');
  if (!cleaned || cleaned === 'auto') return null;
  const n = parseInt(cleaned, 10);
  return Number.isFinite(n) ? n : null;
}

function pickPreferred(renditions, preference) {
  if (!renditions || renditions.length === 0) return null;
  const wanted = preferenceNumber(preference);
  if (wanted !== null) {
    const match = renditions.find((r) => r.quality === wanted);
    if (match) return match;
  }
  return renditions.reduce((best, r) => (best === null || r.quality > best.quality ? r : best), null);
}

function orderForDialog(renditions, preference) {
  const sorted = [...(renditions || [])].sort((a, b) => b.quality - a.quality);
  const wanted = preferenceNumber(preference);
  if (wanted === null) return sorted;
  const preferred = sorted.find((r) => r.quality === wanted);
  if (!preferred) return sorted;
  return [preferred, ...sorted.filter((r) => r.quality !== wanted)];
}

function needsRefresh(expiresAtSec, nowSec) {
  if (!(expiresAtSec > 0)) return false;
  return nowSec >= expiresAtSec - REFRESH_MARGIN_SEC;
}

// --------------------------------------------------------------------------
// Public API
// --------------------------------------------------------------------------

async function archive({ query = null, sortBy = null, language = null, status = null, page = 1 } = {}) {
  const params = { page: String(Math.max(Number(page) || 1, 1)) };
  if (query && String(query).trim()) params.query = String(query).trim();
  if (sortBy) params.sort_by = sortBy;
  if (language) params.language = language;
  if (status) params.status = status;
  return parseArchive(await apiGet('/api/archive', params));
}

const animeSeasonsCache = new Map();
const animeRelationsCache = new Map();

function cachedAnimeRelations(id) {
  if (animeRelationsCache.has(id)) return animeRelationsCache.get(id);
  const lookup = fetchAnimeRelations(id);
  animeRelationsCache.set(id, lookup);
  lookup.catch(() => animeRelationsCache.delete(id));
  return lookup;
}

function fetchAnimeRelations(id) {
  return new Promise((resolvePromise, reject) => {
    const payload = JSON.stringify({
      query: 'query($id:Int){Media(id:$id,type:ANIME){relations{edges{relationType node{id idMal type format seasonYear title{english romaji native}}}}}}',
      variables: { id },
    });
    const req = https.request(
      {
        hostname: 'graphql.anilist.co',
        path: '/',
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Accept: 'application/json',
          'Content-Length': Buffer.byteLength(payload),
          'User-Agent': USER_AGENT,
        },
      },
      (res) => {
        const chunks = [];
        res.on('data', (chunk) => chunks.push(chunk));
        res.on('end', () => {
          const status = res.statusCode || 0;
          if (status < 200 || status >= 300) {
            reject(new Error('AniList non disponibile (HTTP ' + status + ')'));
            return;
          }
          try {
            resolvePromise(parseAnimeSeasons(Buffer.concat(chunks).toString('utf8')));
          } catch (error) {
            reject(new Error('Risposta AniList non valida'));
          }
        });
        res.on('error', reject);
      }
    );
    req.setTimeout(10000, () => req.destroy(new Error('timeout')));
    req.on('error', reject);
    req.end(payload);
  });
}

function animeSeasons(anilistId) {
  const id = Number(anilistId);
  if (!Number.isFinite(id) || id <= 0) return Promise.resolve([]);
  if (animeSeasonsCache.has(id)) return animeSeasonsCache.get(id);
  const lookup = (async () => {
    const queue = [{ id, depth: 0 }];
    const visited = new Set([id]);
    const seasons = new Map();
    while (queue.length > 0 && visited.size < 20) {
      const current = queue.shift();
      const related = await cachedAnimeRelations(current.id);
      for (const season of related) {
        if (visited.has(season.id)) continue;
        visited.add(season.id);
        seasons.set(season.id, { ...season, depth: current.depth + 1 });
        queue.push({ id: season.id, depth: current.depth + 1 });
        if (visited.size >= 20) break;
      }
    }
    return [...seasons.values()];
  })();
  animeSeasonsCache.set(id, lookup);
  lookup.catch(() => animeSeasonsCache.delete(id));
  return lookup;
}

async function episodePage(animeId, start = 1) {
  const id = Number(animeId) || 0;
  const from = Math.max(Number(start) || 1, 1);
  return parseEpisodes(await apiGet(`/api/anime/${id}/episodes`, { start: String(from) }));
}

async function episodes(animeId, knownCount = 0) {
  const all = new Map();
  let start = 1;
  let tabSize = 120;
  let total = null;
  for (let i = 0; i < 200; i++) {
    const page = await episodePage(animeId, start);
    if (page.tabSize > 0) tabSize = page.tabSize;
    if (total === null) total = page.total > 0 ? page.total : knownCount;
    for (const ep of page.episodes) if (!all.has(ep.id)) all.set(ep.id, ep);
    start += tabSize;
    if (!total || start > total) break;
  }
  return [...all.values()];
}

async function renditions(episodeId, videoId) {
  return parseDownloads(await apiGet(`/api/episodes/${episodeId}/downloads`), videoId);
}

async function resolve(videoId, quality) {
  const res = await request(`/episode-videos/${videoId}/download`, { quality: String(quality) }, { followRedirects: false });
  if (res.status >= 300 && res.status < 400 && res.location) {
    const absolute = new URL(res.location, baseUrl()).toString();
    const parsed = parseResolvedLocation(absolute, Number(quality));
    if (parsed) return parsed;
    throw new Error('Risposta di redirect non valida');
  }
  const error = new Error(`Risoluzione non riuscita (HTTP ${res.status})`);
  error.status = res.status;
  throw error;
}

function sleep(ms) {
  return new Promise((resolvePromise) => setTimeout(resolvePromise, ms));
}

// The signed MP4 CDN occasionally answers 503 on one edge even though the URL is valid.
// A small range GET both validates the edge and exposes whether a fresh resolve is needed.
function probeStream(url, { timeoutMs = 8000 } = {}) {
  return new Promise((resolvePromise) => {
    let settled = false;
    const finish = (result) => {
      if (settled) return;
      settled = true;
      resolvePromise(result);
    };
    let parsed;
    try {
      parsed = new URL(url);
    } catch (e) {
      finish({ ok: false, status: 0, error: 'URL non valido' });
      return;
    }
    const req = https.request(
      {
        protocol: parsed.protocol,
        hostname: parsed.hostname,
        port: parsed.port || 443,
        path: parsed.pathname + parsed.search,
        method: 'GET',
        headers: {
          'User-Agent': USER_AGENT,
          'Accept': '*/*',
          'Range': 'bytes=0-1023',
          'Referer': baseUrl() + '/',
        },
      },
      (res) => {
        const status = res.statusCode || 0;
        const type = String(res.headers['content-type'] || '').toLowerCase();
        const result = () => {
          const validStatus = status === 200 || status === 206;
          const validType = !type || type.startsWith('video/') || type.includes('octet-stream');
          return { ok: validStatus && validType, status, contentType: type };
        };
        res.on('end', () => finish(result()));
        res.on('aborted', () => finish({ ok: false, status, error: 'connessione interrotta' }));
        res.on('error', (error) => finish({ ok: false, status, error: error.message }));
        res.resume();
      }
    );
    req.setTimeout(timeoutMs, () => req.destroy(new Error('timeout')));
    req.on('error', (error) => finish({ ok: false, status: 0, error: error.message }));
    req.end();
  });
}

function retryableStreamFailure(error) {
  const status = Number(error && error.status) || 0;
  return status === 0 || status === 408 || status === 425 || status === 429 || status >= 500;
}

async function resolvePlayable(videoId, quality, {
  attempts = 4,
  resolveStream = resolve,
  streamProbe = probeStream,
} = {}) {
  const maxAttempts = Math.max(Number(attempts) || 1, 1);
  let lastError = null;
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    try {
      const stream = await resolveStream(videoId, quality);
      const probe = await streamProbe(stream.url);
      if (probe.ok) return stream;
      lastError = new Error(probe.status
        ? `Stream non disponibile (HTTP ${probe.status})`
        : probe.error || 'errore di rete');
      lastError.status = probe.status;
    } catch (error) {
      lastError = error;
    }
    if (attempt >= maxAttempts || !retryableStreamFailure(lastError)) break;
    await sleep(500 * attempt);
  }
  const status = Number(lastError && lastError.status) || 0;
  const detail = status
    ? 'HTTP ' + status
    : (lastError && lastError.message) || 'errore di rete';
  throw new Error(`Stream non disponibile al momento (${detail}). Riprova tra qualche secondo.`);
}

function trailer(anilistId) {
  return new Promise((resolvePromise) => {
    const id = Number(anilistId);
    if (!Number.isFinite(id) || id <= 0) return resolvePromise(null);
    const payload = JSON.stringify({
      query: 'query($id:Int){Media(id:$id,type:ANIME){trailer{id site}}}',
      variables: { id },
    });
    const req = https.request(
      {
        hostname: 'graphql.anilist.co',
        path: '/',
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Accept: 'application/json',
          'Content-Length': Buffer.byteLength(payload),
          'User-Agent': USER_AGENT,
        },
      },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          try {
            const json = JSON.parse(Buffer.concat(chunks).toString('utf8'));
            const t = json && json.data && json.data.Media && json.data.Media.trailer;
            const ok = t && String(t.site || '').toLowerCase() === 'youtube' && t.id;
            resolvePromise(ok ? String(t.id) : null);
          } catch (e) {
            resolvePromise(null);
          }
        });
      }
    );
    req.setTimeout(10000, () => req.destroy());
    req.on('error', () => resolvePromise(null));
    req.end(payload);
  });
}

module.exports = {
  USER_AGENT,
  REFRESH_MARGIN_SEC,
  baseUrl,
  archive,
  animeSeasons,
  episodePage,
  episodes,
  renditions,
  resolve,
  probeStream,
  resolvePlayable,
  trailer,
  parseRecord,
  parseArchive,
  parseAnimeSeasons,
  parseEpisodes,
  parseDownloads,
  parseResolvedLocation,
  queryParams,
  pickPreferred,
  orderForDialog,
  needsRefresh,
};
