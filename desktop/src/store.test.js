'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const store = require('./store');

test('watch store: save, update, complete, remove, quality, clear and persistence', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'animestream-test-'));
  try {
    store.init(dir);
    assert.deepEqual(store.snapshot().continue, []);

    const base = {
      animeId: 1, slug: 'x', title: 'X', posterUrl: '', episodeId: 10, videoId: 20,
      episodeNumber: '1', language: 'ita', quality: 720, positionMs: 60000, durationMs: 120000, updatedAt: 1000,
    };
    let snap = store.saveProgress(base);
    assert.equal(snap.continue.length, 1);
    assert.equal(snap.continue[0].positionMs, 60000);

    // Same episode again: replaced, never duplicated.
    snap = store.saveProgress({ ...base, positionMs: 90000, updatedAt: 2000 });
    assert.equal(snap.continue.length, 1);
    assert.equal(snap.continue[0].positionMs, 90000);

    // Completing removes the resume entry and marks the episode watched.
    snap = store.markCompleted(10);
    assert.equal(snap.continue.length, 0);
    assert.deepEqual(snap.watched, [10]);

    // Remove + clear + quality preference.
    snap = store.saveProgress({ ...base, episodeId: 11, updatedAt: 3000 });
    assert.equal(snap.continue.length, 1);
    snap = store.removeContinue(11);
    assert.equal(snap.continue.length, 0);
    assert.equal(store.setDefaultQuality('720').defaultQuality, '720');
    assert.equal(store.setDefaultQuality('bogus').defaultQuality, '720');

    // Persistence: re-reading from disk returns the same state.
    store.saveProgress({ ...base, episodeId: 12, updatedAt: 4000 });
    store.init(dir);
    assert.equal(store.snapshot().continue[0].episodeId, 12);
    assert.equal(store.snapshot().defaultQuality, '720');

    // Clear brings everything back to the initial state.
    snap = store.clearAll();
    assert.deepEqual(snap.continue, []);
    assert.deepEqual(snap.watched, []);
    store.init(dir);
    assert.deepEqual(store.snapshot().continue, []);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
