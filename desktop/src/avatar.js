'use strict';

/**
 * Local profile avatar store. Port of Android's AvatarStore.kt:
 * the image is center-cropped square, resized to 256x256 and stored as JPEG (quality 90)
 * in the app's userData folder (`profile_avatar.jpg`). It is included in the Drive snapshot
 * only when Google Drive sync is enabled.
 */

const fs = require('fs');
const path = require('path');
const http = require('http');
const https = require('https');
const { URL } = require('url');
const api = require('./api');

const AVATAR_FILE = 'profile_avatar.jpg';
const MAX_BYTES = 8 * 1024 * 1024;
const TARGET_SIZE = 256;
const JPEG_QUALITY = 90;
const DOWNLOAD_TIMEOUT_MS = 15000;
const MAX_REDIRECTS = 5;

function avatarPath(dir) {
  return path.join(dir, AVATAR_FILE);
}

function lastModifiedAtMs(dir) {
  try {
    const stat = fs.statSync(avatarPath(dir));
    return stat.isFile() && stat.size > 0 ? Math.max(1, Math.trunc(stat.mtimeMs)) : 0;
  } catch (e) {
    return 0;
  }
}

function loadBytes(dir) {
  try {
    const file = avatarPath(dir);
    const stat = fs.statSync(file);
    if (!stat.isFile() || stat.size <= 0) return null;
    return fs.readFileSync(file);
  } catch (e) {
    return null;
  }
}

function applySyncedSnapshot(dir, data, updatedAtMs) {
  try {
    if (!Number.isFinite(updatedAtMs) || updatedAtMs <= 0) return false;
    if (typeof data !== 'string' || data.length > 700000) return false;
    if (data === '') {
      try {
        const file = avatarPath(dir);
        if (fs.existsSync(file)) fs.unlinkSync(file);
      } catch (e) {
        return false;
      }
      return true;
    }
    if (!/^[A-Za-z0-9+/]+={0,2}$/.test(data) || data.length % 4 !== 0) return false;
    const bytes = Buffer.from(data, 'base64');
    if (bytes.length === 0 || bytes.length > 512 * 1024) return false;
    const current = loadBytes(dir);
    if (current && current.equals(bytes)) return true;
    return saveProcessed(dir, bytes);
  } catch (e) {
    return false;
  }
}

function hasCustomAvatar(dir) {
  try {
    const stat = fs.statSync(avatarPath(dir));
    return stat.isFile() && stat.size > 0;
  } catch (e) {
    return false;
  }
}

function loadDataUrl(dir) {
  try {
    const file = avatarPath(dir);
    const stat = fs.statSync(file);
    if (!stat.isFile() || stat.size <= 0) return null;
    const bytes = fs.readFileSync(file);
    return 'data:image/jpeg;base64,' + bytes.toString('base64');
  } catch (e) {
    return null;
  }
}

function removeAvatar(dir) {
  try {
    fs.unlinkSync(avatarPath(dir));
    return true;
  } catch (e) {
    return false;
  }
}

function saveProcessed(dir, inputBuffer) {
  let nativeImage;
  try {
    nativeImage = require('electron').nativeImage;
  } catch (e) {
    throw new Error('Modulo Electron non disponibile');
  }
  if (!inputBuffer || inputBuffer.length === 0) throw new Error('Immagine vuota');
  if (inputBuffer.length > MAX_BYTES) throw new Error('Immagine troppo grande');
  const image = nativeImage.createFromBuffer(inputBuffer);
  if (!image || image.isEmpty()) throw new Error('Immagine non valida');
  const size = image.getSize();
  if (!size || !(size.width > 0) || !(size.height > 0)) throw new Error('Dimensioni immagine non valide');
  const side = Math.min(size.width, size.height);
  const x = Math.floor((size.width - side) / 2);
  const y = Math.floor((size.height - side) / 2);
  const cropped = side === size.width && side === size.height
    ? image
    : image.crop({ x, y, width: side, height: side });
  const resized = cropped.resize({ width: TARGET_SIZE, height: TARGET_SIZE, quality: 'best' });
  const jpeg = resized.toJPEG(JPEG_QUALITY);
  if (!jpeg || jpeg.length === 0) throw new Error('Conversione immagine non riuscita');
  fs.mkdirSync(dir, { recursive: true });
  const file = avatarPath(dir);
  const tmp = file + '.tmp';
  fs.writeFileSync(tmp, jpeg);
  try {
    fs.renameSync(tmp, file);
  } catch (e) {
    fs.copyFileSync(tmp, file);
    try { fs.unlinkSync(tmp); } catch (e2) { /* ignore */ }
  }
  return true;
}

function saveFromBuffer(dir, buffer) {
  try {
    return saveProcessed(dir, buffer);
  } catch (e) {
    return false;
  }
}

function saveFromFile(dir, filePath) {
  try {
    if (typeof filePath !== 'string' || filePath === '') return false;
    const stat = fs.statSync(filePath);
    if (!stat.isFile() || stat.size <= 0 || stat.size > MAX_BYTES) return false;
    const bytes = fs.readFileSync(filePath);
    if (bytes.length === 0 || bytes.length > MAX_BYTES) return false;
    return saveProcessed(dir, bytes);
  } catch (e) {
    return false;
  }
}

function downloadImage(urlStr, { redirects = 0, timeoutMs = DOWNLOAD_TIMEOUT_MS } = {}) {
  return new Promise((resolve) => {
    let u;
    try {
      u = new URL(urlStr);
    } catch (e) {
      resolve(null);
      return;
    }
    if (u.protocol !== 'http:' && u.protocol !== 'https:') {
      resolve(null);
      return;
    }
    const mod = u.protocol === 'https:' ? https : http;
    let done = false;
    const finish = (value) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      resolve(value);
    };
    const req = mod.request(
      {
        protocol: u.protocol,
        hostname: u.hostname,
        port: u.port || (u.protocol === 'https:' ? 443 : 80),
        path: u.pathname + u.search,
        method: 'GET',
        headers: {
          'User-Agent': api.USER_AGENT,
          Accept: 'image/*,*/*;q=0.8',
        },
      },
      (res) => {
        const status = res.statusCode || 0;
        const location = res.headers.location;
        if (status >= 300 && status < 400 && location && redirects < MAX_REDIRECTS) {
          res.resume();
          let next;
          try {
            next = new URL(location, u).toString();
          } catch (e) {
            finish(null);
            return;
          }
          downloadImage(next, { redirects: redirects + 1, timeoutMs }).then(finish);
          return;
        }
        if (status < 200 || status >= 300) {
          res.resume();
          finish(null);
          return;
        }
        const contentLength = parseInt(res.headers['content-length'], 10);
        if (Number.isFinite(contentLength) && contentLength > MAX_BYTES) {
          res.resume();
          req.destroy();
          finish(null);
          return;
        }
        const chunks = [];
        let total = 0;
        res.on('data', (chunk) => {
          total += chunk.length;
          if (total > MAX_BYTES) {
            req.destroy();
            finish(null);
            return;
          }
          chunks.push(chunk);
        });
        res.on('end', () => {
          if (total <= 0 || total > MAX_BYTES) {
            finish(null);
            return;
          }
          finish(Buffer.concat(chunks));
        });
        res.on('error', () => finish(null));
      }
    );
    const timer = setTimeout(() => {
      req.destroy();
      finish(null);
    }, timeoutMs);
    req.on('error', () => finish(null));
    req.end();
  });
}

async function saveFromUrl(dir, url, opts = {}) {
  try {
    if (typeof url !== 'string') return false;
    const trimmed = url.trim();
    if (trimmed === '') return false;
    let u;
    try {
      u = new URL(trimmed);
    } catch (e) {
      return false;
    }
    if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
    const bytes = await downloadImage(trimmed, opts);
    if (!bytes || bytes.length === 0 || bytes.length > MAX_BYTES) return false;
    return saveProcessed(dir, bytes);
  } catch (e) {
    return false;
  }
}

module.exports = {
  AVATAR_FILE,
  MAX_BYTES,
  TARGET_SIZE,
  JPEG_QUALITY,
  avatarPath,
  lastModifiedAtMs,
  loadBytes,
  applySyncedSnapshot,
  hasCustomAvatar,
  loadDataUrl,
  removeAvatar,
  saveFromBuffer,
  saveFromFile,
  saveFromUrl,
  downloadImage,
};
