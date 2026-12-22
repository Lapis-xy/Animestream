'use strict';

/**
 * Lightweight, offline-safe client for AniSkip v2 (free, no API key).
 * Port of app/src/main/java/com/animestream/tv/data/AniSkipApi.kt.
 * Always returns an empty list on 404, missing data, timeouts, or network errors so
 * playback is never delayed or interrupted.
 */

const http = require('http');
const https = require('https');
const { URL } = require('url');
const api = require('./api');

const BASE_URL = 'https://api.aniskip.com/v2/skip-times';
const REQUEST_TIMEOUT_MS = 8000;
const MAX_REDIRECTS = 5;

const SkipMode = {
  OFF: 'off',
  BUTTON: 'button',
  AUTO: 'auto',
  normalize(raw) {
    return raw === 'off' || raw === 'button' || raw === 'auto' ? raw : 'button';
  },
};

const SkipIntervalType = {
  OP: { apiValue: 'op', buttonLabel: 'Salta intro', skippedPulse: '⏭  Intro saltata' },
  ED: { apiValue: 'ed', buttonLabel: 'Salta ending', skippedPulse: '⏭  Ending saltato' },
  RECAP: { apiValue: 'recap', buttonLabel: 'Salta recap', skippedPulse: '⏭  Recap saltato' },
  fromApiValue(raw) {
    const cleaned = String(raw === null || raw === undefined ? '' : raw).trim().toLowerCase();
    if (cleaned === 'op') return SkipIntervalType.OP;
    if (cleaned === 'ed') return SkipIntervalType.ED;
    if (cleaned === 'recap') return SkipIntervalType.RECAP;
    return null;
  },
};

function entryForType(type) {
  if (type === 'op' || type === 'OP') return SkipIntervalType.OP;
  if (type === 'ed' || type === 'ED') return SkipIntervalType.ED;
  if (type === 'recap' || type === 'RECAP') return SkipIntervalType.RECAP;
  return null;
}

function intervalLabel(type) {
  const entry = entryForType(type);
  return entry ? entry.buttonLabel : SkipIntervalType.OP.buttonLabel;
}

function skippedPulse(type) {
  const entry = entryForType(type);
  return entry ? entry.skippedPulse : SkipIntervalType.OP.skippedPulse;
}

function apiValueOf(type) {
  const entry = entryForType(type);
  return entry ? entry.apiValue : 'op';
}

function parseEpisodeNumber(raw) {
  const cleaned = String(raw === null || raw === undefined ? '' : raw).trim();
  if (cleaned === '') return null;
  const match = cleaned.match(/(?:^|[^0-9])([+-]?\d+(?:[.,]\d+)?)(?:$|[^0-9])/);
  if (!match) return null;
  const asDouble = Number(match[1].replace(',', '.'));
  if (!Number.isFinite(asDouble) || asDouble <= 0) return null;
  return asDouble;
}

function optDouble(value) {
  if (value === null || value === undefined || typeof value === 'boolean' || typeof value === 'object') {
    return NaN;
  }
  if (typeof value === 'string' && value.trim() === '') return NaN;
  const n = Number(value);
  return Number.isFinite(n) ? n : NaN;
}

function parseIntervalBody(body) {
  return parse(body);
}

function parse(body) {
  if (typeof body !== 'string' || body.trim() === '') return [];
  try {
    const root = JSON.parse(body);
    if (!root || !root.found) return [];
    const results = root.results;
    if (!Array.isArray(results)) return [];
    const out = [];
    for (const item of results) {
      if (!item || typeof item !== 'object') continue;
      const type = SkipIntervalType.fromApiValue(item.skipType);
      if (!type) continue;
      const interval = item.interval;
      if (!interval || typeof interval !== 'object') continue;
      const startSec = optDouble(interval.startTime);
      const endSec = optDouble(interval.endTime);
      if (!Number.isFinite(startSec) || !Number.isFinite(endSec)) continue;
      const startMs = Math.max(Math.trunc(startSec * 1000), 0);
      const endMs = Math.trunc(endSec * 1000);
      if (endMs <= startMs + 1000) continue;
      out.push({ type: type.apiValue, startMs, endMs });
    }
    out.sort((a, b) => a.startMs - b.startMs);
    return out;
  } catch (e) {
    return [];
  }
}

function findActiveInterval(intervals, positionMs, includeEd, includeRecap) {
  if (!Array.isArray(intervals)) return null;
  for (const interval of intervals) {
    if (!interval) continue;
    const type = apiValueOf(interval.type);
    if (type === 'ed' && !includeEd) continue;
    if (type === 'recap' && !includeRecap) continue;
    if (positionMs >= interval.startMs && positionMs < interval.endMs) return interval;
  }
  return null;
}

function formatEpisodeLength(episodeLengthSec) {
  if (episodeLengthSec > 0 && Number.isFinite(episodeLengthSec)) {
    return '&episodeLength=' + episodeLengthSec.toFixed(2);
  }
  return '';
}

function buildUrl(malId, episodeNumber, episodeLengthSec, baseUrlOverride = null) {
  const base = baseUrlOverride === null || baseUrlOverride === undefined
    ? BASE_URL
    : String(baseUrlOverride).replace(/\/+$/, '');
  return (
    base +
    '/' +
    malId +
    '/' +
    episodeNumber +
    '?types=op&types=ed&types=recap' +
    formatEpisodeLength(episodeLengthSec)
  );
}

function requestUrl(urlStr, { timeoutMs = REQUEST_TIMEOUT_MS, redirects = 0, headers = {} } = {}) {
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
    let settled = false;
    const finish = (fn, value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      fn(value);
    };
    const req = mod.request(
      {
        protocol: u.protocol,
        hostname: u.hostname,
        port: u.port || (u.protocol === 'https:' ? 443 : 80),
        path: u.pathname + u.search,
        method: 'GET',
        headers,
      },
      (res) => {
        const status = res.statusCode || 0;
        const location = res.headers.location;
        if (status >= 300 && status < 400 && location && redirects < MAX_REDIRECTS) {
          res.resume();
          const next = new URL(location, u).toString();
          requestUrl(next, { timeoutMs, redirects: redirects + 1, headers }).then(
            (v) => finish(resolve, v),
            (e) => finish(reject, e)
          );
          return;
        }
        if (status < 200 || status >= 300) {
          res.resume();
          finish(resolve, '');
          return;
        }
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => finish(resolve, Buffer.concat(chunks).toString('utf8')));
        res.on('error', (e) => finish(reject, e));
      }
    );
    const timer = setTimeout(() => {
      req.destroy(new Error('timeout'));
    }, timeoutMs);
    req.on('error', (e) => finish(reject, e));
    req.end();
  });
}

async function fetchSkipTimes(malId, episodeNumber, episodeLengthSec, opts = {}) {
  if (!(malId > 0) || !(episodeNumber > 0)) return [];
  const url = buildUrl(malId, episodeNumber, episodeLengthSec, opts.baseUrlOverride || null);
  try {
    const body = await requestUrl(url, {
      timeoutMs: opts.timeoutMs || REQUEST_TIMEOUT_MS,
      headers: {
        Accept: 'application/json',
        'User-Agent': api.USER_AGENT,
      },
    });
    return parse(body);
  } catch (e) {
    return [];
  }
}

module.exports = {
  BASE_URL,
  REQUEST_TIMEOUT_MS,
  SkipMode,
  SkipIntervalType,
  parseEpisodeNumber,
  parse,
  parseIntervalBody,
  findActiveInterval,
  buildUrl,
  fetchSkipTimes,
  intervalLabel,
  skippedPulse,
  apiValueOf,
};
