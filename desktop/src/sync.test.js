const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const { GoogleDriveSyncBackend, SyncMergePolicy, SyncPayloadCodec, normalizePayload } = require('./sync');

test('sync merge prefers the newer continue entry', () => {
  const local = normalizePayload({
    continueEntries: [{ episodeId: 10, animeId: 1, episodeNumber: '1', quality: 720, positionMs: 100, durationMs: 1000, updatedAt: 100 }],
  });
  const cloud = normalizePayload({
    continueEntries: [{ episodeId: 10, animeId: 1, episodeNumber: '1', quality: 1080, positionMs: 500, durationMs: 1000, updatedAt: 200 }],
  });
  const merged = SyncMergePolicy.merge(local, cloud);
  assert.equal(merged.continueEntries[0].positionMs, 500);
  assert.equal(merged.continueEntries[0].quality, 1080);
});

test('sync merge keeps only the newest episode for each anime and tombstones older ones', () => {
  const first = normalizePayload({
    continueEntries: [{ episodeId: 101, animeId: 4, episodeNumber: '1', updatedAt: 100 }],
  });
  const second = normalizePayload({
    continueEntries: [{ episodeId: 102, animeId: 4, episodeNumber: '2', updatedAt: 200 }],
  });
  const merged = SyncMergePolicy.merge(first, second);
  const reversed = SyncMergePolicy.merge(second, first);
  assert.deepEqual(merged.continueEntries.map((entry) => entry.episodeId), [102]);
  assert.ok(merged.removedContinue.some((entry) => entry.episodeId === 101 && entry.removedAtMs > 100));
  assert.deepEqual(merged, reversed);
});

test('sync merge keeps watched episode ids and removed continue tombstones', () => {
  const local = normalizePayload({ watchedIds: [10], removedContinue: [{ episodeId: 11, removedAtMs: 300 }] });
  const cloud = normalizePayload({ watchedIds: [12], removedContinue: [{ episodeId: 11, removedAtMs: 200 }] });
  const merged = SyncMergePolicy.merge(local, cloud);
  assert.deepEqual(new Set(merged.watchedIds), new Set([10, 12]));
  assert.equal(merged.removedContinue[0].removedAtMs, 300);
});

test('completed episode tombstone prevents stale cloud progress from reappearing', () => {
  const local = normalizePayload({
    watchedIds: [10],
    removedContinue: [{ episodeId: 10, removedAtMs: 300 }],
    updatedAtMs: 300,
  });
  const cloud = normalizePayload({
    continueEntries: [{ animeId: 1, episodeId: 10, positionMs: 70000, updatedAt: 200 }],
    updatedAtMs: 200,
  });
  const merged = SyncMergePolicy.merge(local, cloud);
  assert.deepEqual(merged.continueEntries, []);
  assert.deepEqual(merged.watchedIds, [10]);
});

test('avatar data round-trips and merges by revision, including removal tombstones', () => {
  const image = normalizePayload({ avatarData: 'bG9jYWw=', avatarUpdatedAtMs: 100 });
  const newerImage = normalizePayload({ avatarData: 'cmVtb3Rl', avatarUpdatedAtMs: 200 });
  const removal = normalizePayload({ avatarUpdatedAtMs: 300 });

  assert.deepEqual(SyncPayloadCodec.decode(SyncPayloadCodec.encode(image)), image);
  assert.equal(SyncMergePolicy.merge(image, newerImage).avatarData, 'cmVtb3Rl');
  assert.equal(SyncMergePolicy.merge(newerImage, removal).avatarData, '');
  assert.equal(SyncMergePolicy.merge(newerImage, removal).avatarUpdatedAtMs, 300);
});

test('Google device login uses the complete verification URL and reports slow_down', async () => {
  const server = http.createServer((req, res) => {
    res.setHeader('Content-Type', 'application/json');
    if (req.url === '/device') {
      res.end(JSON.stringify({
        device_code: 'device-code',
        user_code: 'ABCD-EFGH',
        verification_uri_complete: 'https://www.google.com/device?user_code=ABCD-EFGH',
        verification_url: 'https://www.google.com/device',
      }));
      return;
    }
    res.writeHead(400);
    res.end('{"error":"slow_down"}');
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  try {
    const address = server.address();
    const backend = new GoogleDriveSyncBackend({
      clientId: 'client',
      deviceCodeUrl: `http://127.0.0.1:${address.port}/device`,
      tokenUrl: `http://127.0.0.1:${address.port}/token`,
    });
    const challenge = await backend.requestDeviceCode();
    assert.equal(challenge.verificationUrl, 'https://www.google.com/device?user_code=ABCD-EFGH');
    assert.deepEqual(await backend.pollDeviceToken('device-code'), { type: 'pending', slowDown: true });
  } finally {
    await new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
  }
});
