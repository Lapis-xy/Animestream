const test = require('node:test');
const assert = require('node:assert/strict');
const { SyncMergePolicy, normalizePayload } = require('./sync');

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

test('sync merge keeps watched episode ids and removed continue tombstones', () => {
  const local = normalizePayload({ watchedIds: [10], removedContinue: [{ episodeId: 11, removedAtMs: 300 }] });
  const cloud = normalizePayload({ watchedIds: [12], removedContinue: [{ episodeId: 11, removedAtMs: 200 }] });
  const merged = SyncMergePolicy.merge(local, cloud);
  assert.deepEqual(new Set(merged.watchedIds), new Set([10, 12]));
  assert.equal(merged.removedContinue[0].removedAtMs, 300);
});
