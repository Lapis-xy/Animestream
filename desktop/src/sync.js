'use strict';

/**
 * Cloud sync layer for the desktop build. Port of Android's:
 *   app/src/main/java/com/animestream/tv/data/Sync.kt
 *   app/src/main/java/com/animestream/tv/data/SyncManager.kt
 *   app/src/main/java/com/animestream/tv/data/AuthRepository.kt
 *   app/src/main/java/com/animestream/tv/data/GoogleDriveSyncBackend.kt
 *
 * The snapshot is a GZIP-compressed JSON document stored in the user's own Google Drive
 * (`animestream-sync.json.gz`, drive.file scope). All local state stays offline-first.
 */

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const http = require('http');
const https = require('https');
const { URL } = require('url');
const api = require('./api');

const MAX_DECOMPRESSED_BYTES = 4 * 1024 * 1024;
const AUTH_TOKEN_VERSION = 1;
const AUTH_TOKEN_MAX_BYTES = 64 * 1024;

const SyncConstants = {
  MAX_CONTINUE: 40,
  MAX_REMOVED_CONTINUE: 200,
  MAX_WATCHED: 3000,
  MAX_EPISODE_INDEX: 200,
  MAX_SAVED_ANIME: 500,
};

// ---------------------------------------------------------------------------
// Small coercion helpers
// ---------------------------------------------------------------------------

function num(v, fallback = 0) {
  if (v === null || v === undefined || typeof v === 'boolean') return fallback;
  if (typeof v === 'string' && v.trim() === '') return fallback;
  const n = Number(v);
  return Number.isFinite(n) ? Math.trunc(n) : fallback;
}

function intOpt(v, fallback) {
  if (v === null || v === undefined) return fallback;
  const n = Number(v);
  return Number.isFinite(n) ? Math.trunc(n) : fallback;
}

function str(v) {
  return v === null || v === undefined ? '' : String(v);
}

function isBlank(v) {
  return String(v === null || v === undefined ? '' : v).trim() === '';
}

// ---------------------------------------------------------------------------
// Payload data model (mirrors SyncPayload + entry JSON helpers)
// ---------------------------------------------------------------------------

function normalizeContinueEntry(raw) {
  const e = raw && typeof raw === 'object' ? raw : {};
  return {
    animeId: num(e.animeId),
    slug: str(e.slug),
    title: str(e.title),
    posterUrl: str(e.posterUrl),
    episodeId: num(e.episodeId),
    videoId: num(e.videoId),
    episodeNumber: str(e.episodeNumber),
    language: str(e.language),
    quality: num(e.quality),
    positionMs: num(e.positionMs),
    durationMs: num(e.durationMs),
    updatedAt: num(e.updatedAt),
    malId: num(e.malId),
  };
}

function encodeContinueEntry(e) {
  const normalized = normalizeContinueEntry(e);
  const out = {
    animeId: normalized.animeId,
    slug: normalized.slug,
    title: normalized.title,
    posterUrl: normalized.posterUrl,
    episodeId: normalized.episodeId,
    videoId: normalized.videoId,
    episodeNumber: normalized.episodeNumber,
    language: normalized.language,
    quality: normalized.quality,
    positionMs: normalized.positionMs,
    durationMs: normalized.durationMs,
    updatedAt: normalized.updatedAt,
  };
  if (normalized.malId > 0) out.malId = normalized.malId;
  return out;
}

function normalizeRemovedEntry(raw) {
  const e = raw && typeof raw === 'object' ? raw : {};
  return { episodeId: num(e.episodeId), removedAtMs: num(e.removedAtMs) };
}

function normalizeSavedEntry(raw) {
  const e = raw && typeof raw === 'object' ? raw : {};
  return {
    animeId: num(e.animeId),
    recordJson: str(e.recordJson),
    status: str(e.status),
    updatedAtMs: num(e.updatedAtMs),
  };
}

function normalizeIndexEntry(raw) {
  const e = raw && typeof raw === 'object' ? raw : {};
  return {
    animeId: num(e.animeId),
    title: str(e.title),
    posterUrl: str(e.posterUrl),
    totalEpisodes: num(e.totalEpisodes),
    updatedAtMs: num(e.updatedAtMs),
  };
}

function normalizePayload(payload) {
  const p = payload && typeof payload === 'object' ? payload : {};
  return {
    version: intOpt(p.version, 1),
    continueEntries: (Array.isArray(p.continueEntries) ? p.continueEntries : []).map(normalizeContinueEntry),
    watchedIds: (Array.isArray(p.watchedIds) ? p.watchedIds : []).map((v) => num(v)),
    episodeIndex: (Array.isArray(p.episodeIndex) ? p.episodeIndex : []).map(normalizeIndexEntry),
    updatedAtMs: num(p.updatedAtMs),
    nickname: str(p.nickname),
    nicknameUpdatedAtMs: num(p.nicknameUpdatedAtMs),
    avatarData: str(p.avatarData),
    avatarUpdatedAtMs: num(p.avatarUpdatedAtMs),
    savedAnime: (Array.isArray(p.savedAnime) ? p.savedAnime : []).map(normalizeSavedEntry),
    removedContinue: (Array.isArray(p.removedContinue) ? p.removedContinue : []).map(normalizeRemovedEntry),
  };
}

function createPayload(partial = {}) {
  return normalizePayload(partial);
}

function payloadToJsonObject(payload) {
  const p = normalizePayload(payload);
  const out = {
    version: p.version,
    updatedAtMs: p.updatedAtMs,
  };
  if (!isBlank(p.nickname)) out.nickname = p.nickname;
  if (p.nicknameUpdatedAtMs > 0) out.nicknameUpdatedAtMs = p.nicknameUpdatedAtMs;
  if (!isBlank(p.avatarData)) out.avatarData = p.avatarData;
  if (p.avatarUpdatedAtMs > 0) out.avatarUpdatedAtMs = p.avatarUpdatedAtMs;
  out.continueEntries = p.continueEntries.map(encodeContinueEntry);
  if (p.removedContinue.length > 0) {
    out.removedContinue = p.removedContinue.map((e) => ({
      episodeId: e.episodeId,
      removedAtMs: e.removedAtMs,
    }));
  }
  out.watchedIds = p.watchedIds.map((id) => id);
  out.savedAnime = p.savedAnime.map((e) => ({
    animeId: e.animeId,
    recordJson: e.recordJson,
    status: e.status,
    updatedAtMs: e.updatedAtMs,
  }));
  out.episodeIndex = p.episodeIndex.map((e) => ({
    animeId: e.animeId,
    title: e.title,
    posterUrl: e.posterUrl,
    totalEpisodes: e.totalEpisodes,
    updatedAtMs: e.updatedAtMs,
  }));
  return out;
}

function payloadFromJsonObject(o) {
  const root = o && typeof o === 'object' ? o : {};
  const contArr = Array.isArray(root.continueEntries) ? root.continueEntries : [];
  const cont = [];
  for (const item of contArr) {
    if (item && typeof item === 'object') cont.push(normalizeContinueEntry(item));
  }
  const watchedArr = Array.isArray(root.watchedIds) ? root.watchedIds : [];
  const watched = [];
  for (const raw of watchedArr) {
    const id = num(raw);
    if (id > 0) watched.push(id);
  }
  const indexArr = Array.isArray(root.episodeIndex) ? root.episodeIndex : [];
  const index = [];
  for (const raw of indexArr) {
    if (!raw || typeof raw !== 'object') continue;
    const animeId = num(raw.animeId);
    if (animeId <= 0) continue;
    index.push({
      animeId,
      title: str(raw.title),
      posterUrl: str(raw.posterUrl),
      totalEpisodes: num(raw.totalEpisodes),
      updatedAtMs: num(raw.updatedAtMs),
    });
  }
  const savedArr = Array.isArray(root.savedAnime) ? root.savedAnime : [];
  const saved = [];
  for (const raw of savedArr) {
    if (!raw || typeof raw !== 'object') continue;
    const e = normalizeSavedEntry(raw);
    if (e.animeId > 0) saved.push(e);
  }
  const removedArr = Array.isArray(root.removedContinue) ? root.removedContinue : [];
  const removed = [];
  for (const raw of removedArr) {
    if (!raw || typeof raw !== 'object') continue;
    const e = normalizeRemovedEntry(raw);
    if (e.episodeId > 0) removed.push(e);
  }
  return normalizePayload({
    version: intOpt(root.version, 1),
    continueEntries: cont,
    watchedIds: watched,
    episodeIndex: index,
    updatedAtMs: num(root.updatedAtMs),
    nickname: str(root.nickname),
    nicknameUpdatedAtMs: num(root.nicknameUpdatedAtMs),
    avatarData: str(root.avatarData),
    avatarUpdatedAtMs: num(root.avatarUpdatedAtMs),
    savedAnime: saved,
    removedContinue: removed,
  });
}

function canonicalize(value) {
  if (Array.isArray(value)) return value.map(canonicalize);
  if (value && typeof value === 'object') {
    const out = {};
    for (const key of Object.keys(value).sort()) out[key] = canonicalize(value[key]);
    return out;
  }
  return value;
}

function payloadEquals(a, b) {
  return JSON.stringify(canonicalize(normalizePayload(a))) === JSON.stringify(canonicalize(normalizePayload(b)));
}

// ---------------------------------------------------------------------------
// SyncPayloadCodec (GZIP)
// ---------------------------------------------------------------------------

const SyncPayloadCodec = {
  CURRENT_VERSION: 1,
  MAX_DECOMPRESSED_BYTES,

  encode(payload) {
    const json = JSON.stringify(payloadToJsonObject(payload));
    return zlib.gzipSync(Buffer.from(json, 'utf8'));
  },

  decode(bytes) {
    try {
      if (!bytes || typeof bytes.length !== 'number') return null;
      const buf = Buffer.isBuffer(bytes) ? bytes : Buffer.from(bytes);
      const raw = zlib.gunzipSync(buf, { maxOutputLength: MAX_DECOMPRESSED_BYTES });
      const parsed = JSON.parse(raw.toString('utf8'));
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null;
      const payload = payloadFromJsonObject(parsed);
      if (payload.version > SyncPayloadCodec.CURRENT_VERSION) return null;
      return payload;
    } catch (e) {
      return null;
    }
  },
};

// ---------------------------------------------------------------------------
// AuthTokenCodec (GZIP + Base64)
// ---------------------------------------------------------------------------

function normalizeSession(raw) {
  if (!raw || typeof raw !== 'object') return null;
  const accountId = str(raw.accountId).trim();
  const token = str(raw.token).trim();
  if (accountId === '' || token === '') return null;
  return {
    accountId,
    displayName: str(raw.displayName),
    token,
    linkedAtMs: num(raw.linkedAtMs),
    refreshToken: str(raw.refreshToken),
    expiresAtMs: num(raw.expiresAtMs),
    nickname: str(raw.nickname),
    nicknameUpdatedAtMs: num(raw.nicknameUpdatedAtMs),
  };
}

function sessionLabel(session) {
  if (!session) return '';
  const nick = str(session.nickname).trim();
  if (nick !== '') return nick;
  const name = str(session.displayName).trim();
  if (name !== '') return name;
  return str(session.accountId);
}

const AuthTokenCodec = {
  VERSION: AUTH_TOKEN_VERSION,
  MAX_BYTES: AUTH_TOKEN_MAX_BYTES,

  encode(session) {
    const s = session || {};
    const json = JSON.stringify({
      version: AUTH_TOKEN_VERSION,
      accountId: str(s.accountId),
      displayName: str(s.displayName),
      token: str(s.token),
      linkedAtMs: num(s.linkedAtMs),
      refreshToken: str(s.refreshToken),
      expiresAtMs: num(s.expiresAtMs),
      nickname: str(s.nickname),
      nicknameUpdatedAtMs: num(s.nicknameUpdatedAtMs),
    });
    return zlib.gzipSync(Buffer.from(json, 'utf8')).toString('base64');
  },

  decode(token) {
    try {
      if (typeof token !== 'string') return null;
      const cleaned = token.replace(/\s+/g, '');
      if (cleaned === '' || cleaned.length % 4 !== 0) return null;
      if (!/^[A-Za-z0-9+/]+={0,2}$/.test(cleaned)) return null;
      const bytes = Buffer.from(cleaned, 'base64');
      const raw = zlib.gunzipSync(bytes, { maxOutputLength: AUTH_TOKEN_MAX_BYTES });
      const o = JSON.parse(raw.toString('utf8'));
      if (!o || typeof o !== 'object') return null;
      if (intOpt(o.version, 0) !== AUTH_TOKEN_VERSION) return null;
      return normalizeSession({
        accountId: o.accountId,
        displayName: o.displayName,
        token: o.token,
        linkedAtMs: o.linkedAtMs,
        refreshToken: o.refreshToken,
        expiresAtMs: o.expiresAtMs,
        nickname: o.nickname,
        nicknameUpdatedAtMs: o.nicknameUpdatedAtMs,
      });
    } catch (e) {
      return null;
    }
  },
};

// ---------------------------------------------------------------------------
// Deterministic, commutative merge
// ---------------------------------------------------------------------------

function newerSaved(a, b) {
  if (a.updatedAtMs !== b.updatedAtMs) return a.updatedAtMs > b.updatedAtMs ? a : b;
  if (a.status !== b.status) return a.status >= b.status ? a : b;
  return a.recordJson >= b.recordJson ? a : b;
}

function continueKey(e) {
  return [
    e.animeId,
    e.slug,
    e.title,
    e.posterUrl,
    e.videoId,
    e.episodeNumber,
    e.language,
    e.quality,
  ].join('|');
}

function newerContinue(a, b) {
  if (a.updatedAt !== b.updatedAt) return a.updatedAt > b.updatedAt ? a : b;
  if (a.positionMs !== b.positionMs) return a.positionMs > b.positionMs ? a : b;
  if (a.durationMs !== b.durationMs) return a.durationMs > b.durationMs ? a : b;
  return continueKey(a) >= continueKey(b) ? a : b;
}

function indexKey(e) {
  return [e.title, e.posterUrl].join('|');
}

function betterIndex(a, b) {
  if (a.totalEpisodes !== b.totalEpisodes) return a.totalEpisodes > b.totalEpisodes ? a : b;
  if (a.updatedAtMs !== b.updatedAtMs) return a.updatedAtMs > b.updatedAtMs ? a : b;
  return indexKey(a) >= indexKey(b) ? a : b;
}

const SyncMergePolicy = {
  ...SyncConstants,

  merge(localRaw, remoteRaw) {
    const local = normalizePayload(localRaw);
    const remote = normalizePayload(remoteRaw);
    const updatedAt = Math.max(local.updatedAtMs, remote.updatedAtMs);

    const removedById = new Map();
    for (const entry of [...local.removedContinue, ...remote.removedContinue]) {
      if (entry.episodeId <= 0) continue;
      const prev = removedById.get(entry.episodeId);
      if (!prev || entry.removedAtMs > prev.removedAtMs) removedById.set(entry.episodeId, entry);
    }
    const continueById = new Map();
    for (const entry of [...local.continueEntries, ...remote.continueEntries]) {
      const previous = continueById.get(entry.episodeId);
      continueById.set(entry.episodeId, previous === undefined ? entry : newerContinue(previous, entry));
    }
    const candidates = [...continueById.values()]
      .filter((e) => {
        const removed = removedById.get(e.episodeId);
        const removedAt = removed ? removed.removedAtMs : -Infinity;
        return removedAt < e.updatedAt;
      })
      .sort((a, b) => b.updatedAt - a.updatedAt || b.episodeId - a.episodeId)
    const seenAnimeIds = new Set();
    const continueEntries = [];
    const duplicateEntries = [];
    for (const entry of candidates) {
      if (entry.animeId > 0 && seenAnimeIds.has(entry.animeId)) {
        duplicateEntries.push(entry);
        continue;
      }
      if (entry.animeId > 0) seenAnimeIds.add(entry.animeId);
      continueEntries.push(entry);
      if (continueEntries.length >= SyncConstants.MAX_CONTINUE) break;
    }
    const duplicateRemovedAt = duplicateEntries.length > 0
      ? Math.max(updatedAt, ...candidates.map((entry) => entry.updatedAt)) + 1
      : 0;
    for (const entry of duplicateEntries) {
      const previous = removedById.get(entry.episodeId);
      if (!previous || duplicateRemovedAt > previous.removedAtMs) {
        removedById.set(entry.episodeId, { episodeId: entry.episodeId, removedAtMs: duplicateRemovedAt });
      }
    }
    const removedContinue = [...removedById.values()]
      .sort((a, b) => b.removedAtMs - a.removedAtMs || b.episodeId - a.episodeId)
      .slice(0, SyncConstants.MAX_REMOVED_CONTINUE);
    const mergedUpdatedAt = Math.max(updatedAt, duplicateRemovedAt);

    let watched = [...local.watchedIds, ...remote.watchedIds].filter((id) => id > 0);
    watched = [...new Set(watched)].sort((a, b) => a - b);
    if (watched.length > SyncConstants.MAX_WATCHED) {
      watched = watched.slice(watched.length - SyncConstants.MAX_WATCHED);
    }

    const indexById = new Map();
    for (const entry of [...local.episodeIndex, ...remote.episodeIndex]) {
      if (entry.animeId <= 0) continue;
      const previous = indexById.get(entry.animeId);
      indexById.set(entry.animeId, previous === undefined ? entry : betterIndex(previous, entry));
    }
    const episodeIndex = [...indexById.values()]
      .sort(
        (a, b) =>
          b.updatedAtMs - a.updatedAtMs ||
          b.totalEpisodes - a.totalEpisodes ||
          a.animeId - b.animeId
      )
      .slice(0, SyncConstants.MAX_EPISODE_INDEX);

    let nickname;
    let nickAt;
    if (local.nicknameUpdatedAtMs > remote.nicknameUpdatedAtMs) {
      nickname = local.nickname;
      nickAt = local.nicknameUpdatedAtMs;
    } else if (remote.nicknameUpdatedAtMs > local.nicknameUpdatedAtMs) {
      nickname = remote.nickname;
      nickAt = remote.nicknameUpdatedAtMs;
    } else if (local.nickname >= remote.nickname) {
      nickname = local.nickname;
      nickAt = local.nicknameUpdatedAtMs;
    } else {
      nickname = remote.nickname;
      nickAt = remote.nicknameUpdatedAtMs;
    }

    let avatarData;
    let avatarUpdatedAtMs;
    if (local.avatarUpdatedAtMs > remote.avatarUpdatedAtMs) {
      avatarData = local.avatarData;
      avatarUpdatedAtMs = local.avatarUpdatedAtMs;
    } else if (remote.avatarUpdatedAtMs > local.avatarUpdatedAtMs) {
      avatarData = remote.avatarData;
      avatarUpdatedAtMs = remote.avatarUpdatedAtMs;
    } else if (local.avatarData >= remote.avatarData) {
      avatarData = local.avatarData;
      avatarUpdatedAtMs = local.avatarUpdatedAtMs;
    } else {
      avatarData = remote.avatarData;
      avatarUpdatedAtMs = remote.avatarUpdatedAtMs;
    }

    const savedById = new Map();
    for (const entry of [...local.savedAnime, ...remote.savedAnime]) {
      if (entry.animeId <= 0) continue;
      const prev = savedById.get(entry.animeId);
      savedById.set(entry.animeId, prev === undefined ? entry : newerSaved(prev, entry));
    }
    const savedAnime = [...savedById.values()]
      .sort((a, b) => b.updatedAtMs - a.updatedAtMs || a.animeId - b.animeId)
      .slice(0, SyncConstants.MAX_SAVED_ANIME);

    return normalizePayload({
      version: Math.max(local.version, remote.version),
      continueEntries,
      watchedIds: watched,
      episodeIndex,
      updatedAtMs: mergedUpdatedAt,
      nickname,
      nicknameUpdatedAtMs: nickAt,
      avatarData,
      avatarUpdatedAtMs,
      savedAnime,
      removedContinue,
    });
  },
};

// ---------------------------------------------------------------------------
// SyncEngine
// ---------------------------------------------------------------------------

const SyncEngine = {
  async syncOnce(local, token, backend) {
    try {
      const remoteBytes = await backend.downloadSnapshot(token);
      const remote = remoteBytes !== null && remoteBytes !== undefined
        ? SyncPayloadCodec.decode(remoteBytes)
        : null;
      if (remoteBytes !== null && remoteBytes !== undefined && remote === null) {
        return { type: 'failed', message: 'Snapshot remoto non valido' };
      }
      const merged = remote !== null ? SyncMergePolicy.merge(local, remote) : normalizePayload(local);
      const needsUpload = remote === null || !payloadEquals(merged, remote);
      if (needsUpload) {
        const ok = await backend.uploadSnapshot(token, SyncPayloadCodec.encode(merged));
        if (!ok) return { type: 'failed', message: 'Caricamento dello snapshot non riuscito' };
        return { type: 'synced', merged, uploaded: true };
      }
      return { type: 'synced', merged, uploaded: false };
    } catch (e) {
      return {
        type: 'failed',
        message: e && e.message !== undefined && e.message !== null ? String(e.message) : 'Errore di sincronizzazione',
      };
    }
  },
};

// ---------------------------------------------------------------------------
// AuthRepository (file-backed session)
// ---------------------------------------------------------------------------

const REFRESH_SKEW_MS = 120000;

class AuthRepository {
  constructor(dir, { nowMs = () => Date.now() } = {}) {
    this.dir = dir;
    this.nowMs = nowMs;
    this.file = path.join(dir, 'animestream-auth.json');
  }

  session() {
    try {
      const raw = fs.readFileSync(this.file, 'utf8');
      return normalizeSession(JSON.parse(raw));
    } catch (e) {
      return null;
    }
  }

  saveSession(session) {
    const s = session || {};
    const json = JSON.stringify({
      accountId: str(s.accountId),
      displayName: str(s.displayName),
      token: str(s.token),
      linkedAtMs: num(s.linkedAtMs),
      refreshToken: str(s.refreshToken),
      expiresAtMs: num(s.expiresAtMs),
      nickname: str(s.nickname),
      nicknameUpdatedAtMs: num(s.nicknameUpdatedAtMs),
    });
    try {
      fs.mkdirSync(this.dir, { recursive: true });
      const tmp = this.file + '.tmp';
      fs.writeFileSync(tmp, json, 'utf8');
      try {
        fs.renameSync(tmp, this.file);
      } catch (e) {
        fs.copyFileSync(tmp, this.file);
        try { fs.unlinkSync(tmp); } catch (e2) { /* ignore */ }
      }
    } catch (e) {
      // Profile not writable: session stays memory-only for this run.
    }
  }

  logout() {
    try { fs.unlinkSync(this.file); } catch (e) { /* ignore */ }
  }

  updateNickname(nickname, nowMs = this.nowMs()) {
    const current = this.session();
    if (!current) return false;
    const cleaned = String(nickname === null || nickname === undefined ? '' : nickname).trim().slice(0, 24);
    this.saveSession({ ...current, nickname: cleaned, nicknameUpdatedAtMs: nowMs });
    return true;
  }

  label() {
    return sessionLabel(this.session());
  }

  exportToken() {
    const session = this.session();
    return session ? AuthTokenCodec.encode(session) : null;
  }

  importToken(token) {
    const decoded = AuthTokenCodec.decode(token);
    if (!decoded) return false;
    this.saveSession(decoded);
    return true;
  }

  async beginDeviceLogin(backend) {
    return backend.requestDeviceCode();
  }

  async pollDeviceLogin(backend, challenge) {
    const result = await backend.pollDeviceToken(challenge.deviceCode);
    if (result && result.type === 'authorized' && result.session) {
      this.saveSession(result.session);
    }
    return result;
  }

  async ensureFreshSession(backend, nowMs = this.nowMs()) {
    const current = this.session();
    if (!current) return null;
    if (isBlank(current.refreshToken)) return current;
    if (current.expiresAtMs > 0 && current.expiresAtMs - nowMs > REFRESH_SKEW_MS) return current;
    let refreshed = null;
    try {
      refreshed = await backend.refreshSession(current);
    } catch (e) {
      refreshed = null;
    }
    if (refreshed) {
      this.saveSession(refreshed);
      return refreshed;
    }
    return current;
  }
}

// ---------------------------------------------------------------------------
// HTTP helpers
// ---------------------------------------------------------------------------

function httpRequest(urlStr, { method = 'GET', headers = {}, body = null, timeoutMs = 30000, redirects = 0 } = {}) {
  return new Promise((resolve, reject) => {
    let u;
    try {
      u = new URL(urlStr);
    } catch (e) {
      reject(e);
      return;
    }
    if (u.protocol !== 'https:' && u.protocol !== 'http:') {
      reject(new Error('Protocollo non supportato'));
      return;
    }
    const mod = u.protocol === 'https:' ? https : http;
    const reqHeaders = { ...headers };
    let payload = null;
    if (body !== null && body !== undefined) {
      payload = Buffer.isBuffer(body) ? body : Buffer.from(String(body), 'utf8');
      if (!Object.keys(reqHeaders).some((k) => k.toLowerCase() === 'content-length')) {
        reqHeaders['Content-Length'] = String(payload.length);
      }
    }
    const req = mod.request(
      {
        protocol: u.protocol,
        hostname: u.hostname,
        port: u.port || (u.protocol === 'https:' ? 443 : 80),
        path: u.pathname + u.search,
        method,
        headers: reqHeaders,
      },
      (res) => {
        const status = res.statusCode || 0;
        const location = res.headers.location;
        if (
          method === 'GET' &&
          status >= 300 &&
          status < 400 &&
          location &&
          redirects < 5
        ) {
          res.resume();
          const next = new URL(location, u).toString();
          httpRequest(next, { method: 'GET', headers, body: null, timeoutMs, redirects: redirects + 1 }).then(resolve, reject);
          return;
        }
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => resolve({ status, headers: res.headers, body: Buffer.concat(chunks) }));
        res.on('error', reject);
      }
    );
    req.setTimeout(timeoutMs, () => req.destroy(new Error('timeout')));
    req.on('error', reject);
    if (payload) req.write(payload);
    req.end();
  });
}

function headerValue(headers, name) {
  if (!headers) return null;
  const lower = name.toLowerCase();
  for (const key of Object.keys(headers)) {
    if (key.toLowerCase() === lower) {
      const value = headers[key];
      return Array.isArray(value) ? value[0] : value;
    }
  }
  return null;
}

function parseJsonSafe(text) {
  try {
    return JSON.parse(text);
  } catch (e) {
    return null;
  }
}

function formBody(fields) {
  const params = new URLSearchParams();
  for (const [key, value] of fields) params.append(key, value);
  return params.toString();
}

// ---------------------------------------------------------------------------
// GoogleDriveSyncBackend
// ---------------------------------------------------------------------------

const GOOGLE_CONSTANTS = {
  FILE_NAME: 'animestream-sync.json.gz',
  SCOPE: 'https://www.googleapis.com/auth/drive.file',
  DEFAULT_DEVICE_CODE_URL: 'https://oauth2.googleapis.com/device/code',
  DEFAULT_TOKEN_URL: 'https://oauth2.googleapis.com/token',
  DEFAULT_DRIVE_API: 'https://www.googleapis.com/drive/v3',
  DEFAULT_UPLOAD_API: 'https://www.googleapis.com/upload/drive/v3',
  DEFAULT_VERIFICATION_URL: 'https://www.google.com/device',
  GRANT_DEVICE_CODE: 'urn:ietf:params:oauth:grant-type:device_code',
  AUTH_EXPIRED_MESSAGE: "Sessione Google scaduta: ricollega l'account",
};

function oauthErrorCode(bodyText) {
  const o = parseJsonSafe(bodyText);
  if (!o || typeof o !== 'object') return '';
  return str(o.error);
}

function oauthError(code, bodyText, known = oauthErrorCode(bodyText)) {
  const o = parseJsonSafe(bodyText);
  const description = o && typeof o === 'object' ? str(o.error_description) : '';
  if (!isBlank(description)) return description;
  if (!isBlank(known)) return known;
  return `HTTP ${code}`;
}

class GoogleDriveSyncBackend {
  constructor({
    clientId,
    clientSecret,
    deviceCodeUrl = GOOGLE_CONSTANTS.DEFAULT_DEVICE_CODE_URL,
    tokenUrl = GOOGLE_CONSTANTS.DEFAULT_TOKEN_URL,
    driveApi = GOOGLE_CONSTANTS.DEFAULT_DRIVE_API,
    uploadApi = GOOGLE_CONSTANTS.DEFAULT_UPLOAD_API,
    userAgent = api.USER_AGENT,
    clock = () => Date.now(),
  } = {}) {
    this.clientId = clientId || '';
    this.clientSecret = clientSecret || '';
    this.deviceCodeUrl = deviceCodeUrl;
    this.tokenUrl = tokenUrl;
    this.driveApi = driveApi;
    this.uploadApi = uploadApi;
    this.userAgent = userAgent;
    this.clock = clock;
    this.cachedFileId = null;
    this.cachedEtag = null;
  }

  clearCache() {
    this.cachedFileId = null;
    this.cachedEtag = null;
  }

  async requestDeviceCode() {
    const body = formBody([
      ['client_id', this.clientId],
      ['scope', GOOGLE_CONSTANTS.SCOPE],
    ]);
    const res = await httpRequest(this.deviceCodeUrl, {
      method: 'POST',
      headers: {
        Accept: 'application/json',
        'Content-Type': 'application/x-www-form-urlencoded',
        'User-Agent': this.userAgent,
      },
      body,
    });
    const text = res.body.toString('utf8');
    if (res.status < 200 || res.status >= 300) {
      throw new Error(`Avvio login Google non riuscito: ${oauthError(res.status, text)}`);
    }
    const o = JSON.parse(text);
    const deviceCode = str(o.device_code);
    if (isBlank(deviceCode)) throw new Error('device_code mancante');
    let verificationUrl = str(o.verification_uri_complete);
    if (isBlank(verificationUrl)) verificationUrl = str(o.verification_url);
    if (isBlank(verificationUrl)) verificationUrl = str(o.verification_uri);
    if (isBlank(verificationUrl)) verificationUrl = GOOGLE_CONSTANTS.DEFAULT_VERIFICATION_URL;
    return {
      deviceCode,
      userCode: str(o.user_code),
      verificationUrl,
      expiresInSec: intOpt(o.expires_in, 1800),
      intervalSec: intOpt(o.interval, 5),
    };
  }

  async pollDeviceToken(deviceCode) {
    const body = formBody([
      ['client_id', this.clientId],
      ['client_secret', this.clientSecret],
      ['device_code', deviceCode],
      ['grant_type', GOOGLE_CONSTANTS.GRANT_DEVICE_CODE],
    ]);
    const res = await httpRequest(this.tokenUrl, {
      method: 'POST',
      headers: {
        Accept: 'application/json',
        'Content-Type': 'application/x-www-form-urlencoded',
        'User-Agent': this.userAgent,
      },
      body,
    });
    const text = res.body.toString('utf8');
    if (res.status >= 200 && res.status < 300) {
      const o = JSON.parse(text);
      const access = str(o.access_token);
      if (isBlank(access)) return { type: 'failed', message: 'Risposta di login non valida' };
      const refresh = str(o.refresh_token);
      const expiresIn = intOpt(o.expires_in, 3600);
      const now = this.clock();
      const user = await this.fetchUserInfo(access);
      this.clearCache();
      const accountId = isBlank(user.accountId) ? 'google-drive' : user.accountId;
      const displayName = isBlank(user.displayName) ? 'Google Drive' : user.displayName;
      return {
        type: 'authorized',
        session: normalizeSession({
          accountId,
          displayName,
          token: access,
          linkedAtMs: now,
          refreshToken: refresh,
          expiresAtMs: expiresIn > 0 ? now + expiresIn * 1000 : 0,
          nickname: '',
          nicknameUpdatedAtMs: 0,
        }),
      };
    }
    const error = oauthErrorCode(text);
    if (error === 'authorization_pending') return { type: 'pending' };
    if (error === 'slow_down') return { type: 'pending', slowDown: true };
    if (error === 'access_denied') return { type: 'failed', message: 'Accesso negato' };
    if (error === 'expired_token') return { type: 'failed', message: 'Codice scaduto, riprova' };
    return {
      type: 'failed',
      message: `Login Google non riuscito: ${oauthError(res.status, text, error)}`,
    };
  }

  async refreshSession(session) {
    if (!session || isBlank(session.refreshToken)) return null;
    const body = formBody([
      ['client_id', this.clientId],
      ['client_secret', this.clientSecret],
      ['refresh_token', session.refreshToken],
      ['grant_type', 'refresh_token'],
    ]);
    try {
      const res = await httpRequest(this.tokenUrl, {
        method: 'POST',
        headers: {
          Accept: 'application/json',
          'Content-Type': 'application/x-www-form-urlencoded',
          'User-Agent': this.userAgent,
        },
        body,
      });
      const text = res.body.toString('utf8');
      if (res.status < 200 || res.status >= 300) return null;
      const o = JSON.parse(text);
      const access = str(o.access_token);
      if (isBlank(access)) return null;
      const expiresIn = intOpt(o.expires_in, 3600);
      const rotated = str(o.refresh_token);
      return normalizeSession({
        ...session,
        token: access,
        refreshToken: isBlank(rotated) ? session.refreshToken : rotated,
        expiresAtMs: expiresIn > 0 ? this.clock() + expiresIn * 1000 : 0,
      });
    } catch (e) {
      return null;
    }
  }

  async downloadSnapshot(token) {
    const fileId = await this.findFileId(token);
    if (fileId === null) {
      this.cachedFileId = null;
      this.cachedEtag = null;
      return null;
    }
    const url = `${this.driveApi}/files/${encodeURIComponent(fileId)}?alt=media`;
    const res = await httpRequest(url, {
      method: 'GET',
      headers: {
        Authorization: `Bearer ${token}`,
        Accept: 'application/gzip, */*',
        'User-Agent': this.userAgent,
      },
    });
    if (res.status >= 200 && res.status < 300) {
      this.cachedFileId = fileId;
      this.cachedEtag = headerValue(res.headers, 'ETag');
      return res.body;
    }
    if (res.status === 404 || res.status === 410) {
      this.cachedFileId = null;
      this.cachedEtag = null;
      return null;
    }
    if (res.status === 401) {
      throw new Error(GOOGLE_CONSTANTS.AUTH_EXPIRED_MESSAGE);
    }
    throw new Error(`Download Drive HTTP ${res.status}`);
  }

  async uploadSnapshot(token, gzipPayload) {
    const fileId = this.cachedFileId || (await this.findFileId(token));
    if (fileId !== null && fileId !== undefined) {
      const url = `${this.uploadApi}/files/${encodeURIComponent(fileId)}?uploadType=media&fields=id`;
      const headers = {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/gzip',
        'User-Agent': this.userAgent,
      };
      if (this.cachedEtag !== null && this.cachedEtag !== undefined) {
        headers['If-Match'] = this.cachedEtag;
      }
      const res = await httpRequest(url, {
        method: 'PATCH',
        headers,
        body: gzipPayload,
      });
      if (res.status >= 200 && res.status < 300) {
        this.cachedFileId = fileId;
        const etag = headerValue(res.headers, 'ETag');
        if (etag !== null) this.cachedEtag = etag;
        return true;
      }
      if (res.status === 412) return false;
      if (res.status === 404) {
        this.cachedFileId = null;
        this.cachedEtag = null;
      } else if (res.status === 401) {
        throw new Error(GOOGLE_CONSTANTS.AUTH_EXPIRED_MESSAGE);
      } else {
        return false;
      }
    }
    return this.createFile(token, gzipPayload);
  }

  async findFileId(token) {
    const q = `name = '${GOOGLE_CONSTANTS.FILE_NAME}' and trashed = false`;
    const url =
      `${this.driveApi}/files?q=${encodeURIComponent(q)}` +
      `&spaces=drive&orderBy=${encodeURIComponent('modifiedTime desc')}` +
      `&fields=${encodeURIComponent('files(id,modifiedTime)')}&pageSize=10`;
    const res = await httpRequest(url, {
      method: 'GET',
      headers: {
        Authorization: `Bearer ${token}`,
        Accept: 'application/json',
        'User-Agent': this.userAgent,
      },
    });
    if (res.status === 401) throw new Error(GOOGLE_CONSTANTS.AUTH_EXPIRED_MESSAGE);
    if (res.status < 200 || res.status >= 300) {
      throw new Error(`Ricerca snapshot Drive HTTP ${res.status}`);
    }
    const o = JSON.parse(res.body.toString('utf8'));
    const files = o && Array.isArray(o.files) ? o.files : null;
    if (!files) return null;
    for (const f of files) {
      const id = f && typeof f === 'object' ? str(f.id) : '';
      if (!isBlank(id)) return id;
    }
    return null;
  }

  async createFile(token, gzipPayload) {
    const metadata = JSON.stringify({
      name: GOOGLE_CONSTANTS.FILE_NAME,
      description: 'AnimeStream: avanzamento visione e cronologia (sincronizzazione tra dispositivi)',
      mimeType: 'application/gzip',
    });
    const boundary = 'animestream_boundary_' + Math.random().toString(36).slice(2) + Date.now().toString(36);
    const metaBuf = Buffer.from(metadata, 'utf8');
    const payloadBuf = Buffer.isBuffer(gzipPayload) ? gzipPayload : Buffer.from(gzipPayload);
    const body = Buffer.concat([
      Buffer.from(`--${boundary}\r\nContent-Type: application/json; charset=utf-8\r\n\r\n`, 'utf8'),
      metaBuf,
      Buffer.from(`\r\n--${boundary}\r\nContent-Type: application/gzip\r\n\r\n`, 'utf8'),
      payloadBuf,
      Buffer.from(`\r\n--${boundary}--\r\n`, 'utf8'),
    ]);
    const url = `${this.uploadApi}/files?uploadType=multipart&fields=id`;
    const res = await httpRequest(url, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': `multipart/related; boundary=${boundary}`,
        'User-Agent': this.userAgent,
      },
      body,
    });
    if (res.status === 401) throw new Error(GOOGLE_CONSTANTS.AUTH_EXPIRED_MESSAGE);
    if (res.status < 200 || res.status >= 300) return false;
    const o = JSON.parse(res.body.toString('utf8'));
    const id = str(o && o.id);
    if (isBlank(id)) return false;
    this.cachedFileId = id;
    this.cachedEtag = headerValue(res.headers, 'ETag');
    return true;
  }

  async fetchUserInfo(accessToken) {
    try {
      const url =
        `${this.driveApi}/about?fields=` +
        encodeURIComponent('user(displayName,emailAddress,permissionId)');
      const res = await httpRequest(url, {
        method: 'GET',
        headers: {
          Authorization: `Bearer ${accessToken}`,
          Accept: 'application/json',
          'User-Agent': this.userAgent,
        },
      });
      if (res.status < 200 || res.status >= 300) return { accountId: '', displayName: '' };
      const o = JSON.parse(res.body.toString('utf8'));
      const user = o && typeof o === 'object' && o.user && typeof o.user === 'object' ? o.user : null;
      if (!user) return { accountId: '', displayName: '' };
      const permissionId = str(user.permissionId);
      const email = str(user.emailAddress);
      const display = str(user.displayName);
      return {
        accountId: isBlank(permissionId) ? email : permissionId,
        displayName: isBlank(display) ? email : display,
      };
    } catch (e) {
      return { accountId: '', displayName: '' };
    }
  }
}

// ---------------------------------------------------------------------------
// SyncManager (dirty flag persistence, orchestration, two-pass merge)
// ---------------------------------------------------------------------------

class SyncManager {
  constructor({ dir, store, cache, auth, backend = null, avatar = null, clock = () => Date.now(), onStateChange = null } = {}) {
    this.dir = dir;
    this.store = store;
    this.cache = cache;
    this.auth = auth;
    this.backend = backend;
    this.avatar = avatar;
    this.clock = clock;
    this.onStateChange = onStateChange;
    this.file = path.join(dir, 'animestream-sync.json');
    this.dirty = false;
    this.lastSync = 0;
    this.dirtyGeneration = 0;
    this.avatarUpdatedAtMs = 0;
    this.requestInFlight = false;
    this._lock = Promise.resolve();
    this._load();
  }

  _load() {
    try {
      const raw = JSON.parse(fs.readFileSync(this.file, 'utf8'));
      this.dirty = raw.dirty === true;
      this.lastSync = num(raw.lastSync);
      this.avatarUpdatedAtMs = num(raw.avatarUpdatedAtMs);
    } catch (e) {
      this.dirty = false;
      this.lastSync = 0;
    }
    if (this.avatarUpdatedAtMs <= 0 && this.avatar && typeof this.avatar.lastModifiedAtMs === 'function') {
      this.avatarUpdatedAtMs = this.avatar.lastModifiedAtMs(this.dir);
    }
  }

  _persist() {
    try {
      fs.mkdirSync(this.dir, { recursive: true });
      const tmp = this.file + '.tmp';
      fs.writeFileSync(tmp, JSON.stringify({
        dirty: this.dirty,
        lastSync: this.lastSync,
        avatarUpdatedAtMs: this.avatarUpdatedAtMs,
      }), 'utf8');
      try {
        fs.renameSync(tmp, this.file);
      } catch (e) {
        fs.copyFileSync(tmp, this.file);
        try { fs.unlinkSync(tmp); } catch (e2) { /* ignore */ }
      }
    } catch (e) {
      // Non-writable profile: keep in-memory state for this run.
    }
  }

  _notify() {
    if (typeof this.onStateChange === 'function') {
      try { this.onStateChange(); } catch (e) { /* UI notification is best-effort */ }
    }
  }

  setBackend(backend) {
    this.backend = backend || null;
  }

  isConfigured() {
    return this.backend !== null && this.backend !== undefined;
  }

  markDirty() {
    this.dirtyGeneration++;
    this.dirty = true;
    this._persist();
    this._notify();
  }

  markAvatarChanged() {
    this.avatarUpdatedAtMs = Math.max(this.clock(), this.avatarUpdatedAtMs + 1);
    this.markDirty();
  }

  isDirty() {
    return this.dirty === true;
  }

  setDirty(dirty) {
    this.dirty = !!dirty;
    this._persist();
    this._notify();
  }

  clearDirty() {
    this.dirty = false;
    this._persist();
    this._notify();
  }

  lastSyncAt() {
    return this.lastSync || 0;
  }

  requestSync() {
    if (this.requestInFlight) return Promise.resolve();
    if (!this.auth.session() || !this.backend) return Promise.resolve();
    this.requestInFlight = true;
    return (async () => {
      let retry = false;
      try {
        const outcome = await this.syncNow();
        retry = outcome.type === 'synced' && this.isDirty();
      } catch (e) {
        retry = false;
      } finally {
        this.requestInFlight = false;
        if (retry) {
          this.requestSync().catch(() => {});
        }
      }
    })();
  }

  syncNow() {
    const run = this._lock.then(
      () => this._syncNowImpl(),
      () => this._syncNowImpl()
    );
    this._lock = run.then(() => {}, () => {});
    return run;
  }

  async _syncNowImpl() {
    const stored = this.auth.session();
    if (!stored) return { type: 'notLoggedIn' };
    const cloud = this.backend;
    if (!cloud) return { type: 'notConfigured' };

    let session = (await this.auth.ensureFreshSession(cloud)) || stored;
    let retriedAfter401 = false;
    let lastOutcome = { type: 'failed', message: 'Sincronizzazione non riuscita' };
    const MAX_PASSES = 2;

    for (let pass = 1; pass <= MAX_PASSES; pass++) {
      const local = this.buildLocalPayload();
      const generation = this.dirtyGeneration;
      let outcome = await SyncEngine.syncOnce(local, session.token, cloud);

      if (
        outcome.type === 'failed' &&
        outcome.message === GOOGLE_CONSTANTS.AUTH_EXPIRED_MESSAGE &&
        !retriedAfter401 &&
        !isBlank(session.refreshToken)
      ) {
        retriedAfter401 = true;
        let refreshed = null;
        try {
          refreshed = await cloud.refreshSession(session);
        } catch (e) {
          refreshed = null;
        }
        if (refreshed) {
          this.auth.saveSession(refreshed);
          session = refreshed;
          outcome = await SyncEngine.syncOnce(local, session.token, cloud);
        }
      }

      if (outcome.type !== 'synced') {
        this._notify();
        return outcome;
      }

      const latest = this.buildLocalPayload();
      const merged = payloadEquals(latest, local)
        ? outcome.merged
        : SyncMergePolicy.merge(latest, outcome.merged);
      if (this.avatar && merged.avatarUpdatedAtMs > 0) {
        const applied = this.avatar.applySyncedSnapshot(
          this.dir,
          merged.avatarData,
          merged.avatarUpdatedAtMs
        );
        if (!applied) throw new Error('Immagine profilo sincronizzata non valida');
      }
      this.avatarUpdatedAtMs = merged.avatarUpdatedAtMs;
      this.store.applyMerged(merged);
      if (this.cache && typeof this.cache.mergeIndex === 'function') {
        this.cache.mergeIndex(merged.episodeIndex);
      }
      if (!isBlank(merged.nickname) && merged.nicknameUpdatedAtMs > session.nicknameUpdatedAtMs) {
        const updatedSession = {
          ...session,
          nickname: merged.nickname,
          nicknameUpdatedAtMs: merged.nicknameUpdatedAtMs,
        };
        this.auth.saveSession(updatedSession);
        session = updatedSession;
      }
      this.lastSync = this.clock();
      this._persist();

      const clean = this.dirtyGeneration === generation && payloadEquals(latest, local);
      if (clean) {
        this.dirty = false;
        this._persist();
        this._notify();
        return outcome;
      }
      this.dirty = true;
      this._persist();
      lastOutcome = { ...outcome, merged };
      this._notify();
    }
    return lastOutcome;
  }

  buildLocalPayload() {
    const entries = this.store.continueEntries();
    const removed = this.store.removedContinueEntries();
    const watched = [...this.store.watchedIds()].sort((a, b) => a - b);
    const index = this.cache ? this.cache.indexEntries(SyncConstants.MAX_EPISODE_INDEX) : [];
    const saved = this.store.savedAnimeEntries(true);
    const session = this.auth.session();
    const updatedAt = Math.max(
      this.store.updatedAt() || 0,
      ...entries.map((e) => num(e.updatedAt)),
      ...removed.map((r) => num(r.removedAtMs)),
      ...index.map((i) => num(i.updatedAtMs)),
      ...saved.map((s) => num(s.updatedAtMs)),
      session ? num(session.nicknameUpdatedAtMs) : 0,
      this.avatarUpdatedAtMs
    );
    return normalizePayload({
      version: SyncPayloadCodec.CURRENT_VERSION,
      continueEntries: entries,
      watchedIds: watched,
      episodeIndex: index,
      updatedAtMs: updatedAt,
      nickname: session ? session.nickname : '',
      nicknameUpdatedAtMs: session ? num(session.nicknameUpdatedAtMs) : 0,
      avatarData: this.avatar && typeof this.avatar.loadBytes === 'function'
        ? (this.avatar.loadBytes(this.dir) || Buffer.alloc(0)).toString('base64')
        : '',
      avatarUpdatedAtMs: this.avatarUpdatedAtMs,
      savedAnime: saved,
      removedContinue: removed,
    });
  }
}

module.exports = {
  SyncConstants,
  SyncPayloadCodec,
  SyncMergePolicy,
  SyncEngine,
  AuthTokenCodec,
  AuthRepository,
  REFRESH_SKEW_MS,
  GoogleDriveSyncBackend,
  GOOGLE_CONSTANTS,
  SyncManager,
  normalizePayload,
  normalizeContinueEntry,
  encodeContinueEntry,
  payloadEquals,
  payloadToJsonObject,
  payloadFromJsonObject,
  sessionLabel,
  // HTTP helpers exported for tests/advanced wiring.
  httpRequest,
};
