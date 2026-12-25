'use strict';

/**
 * Live end-to-end check of the desktop client against the real portal:
 * catalogue -> episodes -> renditions -> signed MP4 URL -> CDN range probe.
 * Skipped automatically when the machine has no network.
 */

const test = require('node:test');
const assert = require('node:assert/strict');
const https = require('https');
const api = require('./api');

function rangeProbe(url) {
  return new Promise((resolve, reject) => {
    const req = https.request(
      url,
      { method: 'GET', headers: { 'User-Agent': api.USER_AGENT, Range: 'bytes=0-2047' } },
      (res) => {
        const status = res.statusCode || 0;
        const type = String(res.headers['content-type'] || '');
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => resolve({ status, type, bytes: Buffer.concat(chunks).length }));
      }
    );
    req.setTimeout(20000, () => req.destroy(new Error('timeout')));
    req.on('error', reject);
    req.end();
  });
}

test('live: archive -> episodes -> renditions -> signed URL -> CDN bytes', async (t) => {
  let page;
  try {
    page = await api.archive({ sortBy: 'members' });
  } catch (e) {
    t.skip('Rete non disponibile: ' + e.message);
    return;
  }
  assert.ok(page.items.length > 0);
  const record = page.items.find((r) => r.episodeCount >= 1 && r.episodeCount <= 24) || page.items[0];
  assert.ok(record.title.length > 0);
  assert.ok(record.anilistId, 'anilist_id atteso per il trailer');

  const episodes = await api.episodes(record.id, record.episodeCount);
  assert.ok(episodes.length > 0, 'nessun episodio per ' + record.title);
  const episode = episodes[0];
  const track = episode.videos.find((v) => v.language === 'ita') || episode.videos.find((v) => v.language === 'jpn') || episode.videos[0];
  assert.ok(track, 'nessuna traccia video');

  const renditions = await api.renditions(episode.id, track.id);
  assert.ok(renditions.length > 0);
  for (let i = 1; i < renditions.length; i++) {
    assert.ok(renditions[i - 1].quality >= renditions[i].quality, 'rendition non ordinate');
  }

  const quality = renditions[0].quality;
  const stream = await api.resolvePlayable(track.id, quality);
  assert.ok(stream.url.startsWith('https://'));
  assert.equal(stream.quality, quality);
  assert.ok(stream.expiresAtSec > Math.floor(Date.now() / 1000));
  assert.ok(stream.filename.toLowerCase().endsWith('.mp4'));

  const probe = await rangeProbe(stream.url);
  assert.ok(probe.status === 206 || probe.status === 200, 'CDN status ' + probe.status);
  assert.ok(probe.type.startsWith('video/'), 'content-type ' + probe.type);
  assert.ok(probe.bytes > 0);

  console.log(`LIVE OK (desktop): ${record.title} · ep ${episode.number} (${track.language}) -> ${quality}p · ${stream.filename} · expires=${stream.expiresAtSec}`);
});
