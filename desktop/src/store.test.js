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
    assert.equal(store.snapshot().autoNextTiming, 'ending-end');

    const base = {
      animeId: 1, slug: 'x', title: 'X', posterUrl: '', episodeId: 10, videoId: 20,
      episodeNumber: '1', language: 'ita', quality: 720, positionMs: 60000, durationMs: 120000, updatedAt: 1000,
      record: { id: 1, title: 'X', episodeCount: 12, statuses: ['completed'] },
    };
    let snap = store.saveProgress(base);
    assert.equal(snap.continue.length, 1);
    assert.equal(snap.continue[0].positionMs, 60000);
    assert.equal(snap.savedAnime[0].status, 'watching');
    assert.equal(snap.savedAnime[0].record.episodeCount, 12);

    // Same episode again: replaced, never duplicated.
    snap = store.saveProgress({ ...base, positionMs: 90000, updatedAt: 2000 });
    assert.equal(snap.continue.length, 1);
    assert.equal(snap.continue[0].positionMs, 90000);

    // Completing removes the resume entry and marks the episode watched.
    snap = store.markCompleted(10);
    assert.equal(snap.continue.length, 0);
    assert.deepEqual(snap.watched, [10]);
    const completedAt = store.removedContinueEntries()
      .find((entry) => entry.episodeId === 10).removedAtMs;
    assert.ok(completedAt > 2000);
    snap = store.saveProgress({ ...base, updatedAt: completedAt });
    assert.equal(snap.continue.length, 0);
    assert.deepEqual(snap.watched, [10]);
    snap = store.saveProgress({ ...base, updatedAt: completedAt + 1 });
    assert.equal(snap.continue.length, 1);
    assert.equal(store.removedContinueEntries().some((entry) => entry.episodeId === 10), false);

    // Remove + clear + quality preference.
    snap = store.saveProgress({ ...base, episodeId: 11, updatedAt: 3000 });
    assert.equal(snap.continue.length, 1);
    snap = store.removeContinue(11);
    assert.equal(snap.continue.length, 0);
    store.saveProgress({ ...base, episodeId: 13, episodeNumber: '1', updatedAt: 5000 });
    snap = store.saveProgress({ ...base, episodeId: 14, episodeNumber: '2', updatedAt: 6000 });
    assert.deepEqual(snap.continue.map((entry) => entry.episodeId), [14]);
    assert.ok(store.removedContinueEntries().some((entry) => entry.episodeId === 13));
    store.removeContinue(14);
    assert.equal(store.setDefaultQuality('720').defaultQuality, '720');
    assert.equal(store.setDefaultQuality('bogus').defaultQuality, '720');
    assert.equal(store.setVolumeBoostEnabled(true).volumeBoostEnabled, true);
    assert.equal(store.setAutoPlayNext(true).autoPlayNext, true);
    assert.equal(store.setAutoNextTiming('ending-start').autoNextTiming, 'ending-start');
    assert.equal(store.setAutoNextTiming('invalid').autoNextTiming, 'ending-start');

    // Persistence: re-reading from disk returns the same state.
    store.saveProgress({ ...base, episodeId: 12, updatedAt: 7000 });
    store.init(dir);
    assert.equal(store.snapshot().continue[0].episodeId, 12);
    assert.equal(store.snapshot().defaultQuality, '720');
    assert.equal(store.snapshot().volumeBoostEnabled, true);
    assert.equal(store.snapshot().autoPlayNext, true);
    assert.equal(store.snapshot().autoNextTiming, 'ending-start');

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

test('watch store keeps the latest episode per anime after loading and sync merge', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'animestream-test-'));
  try {
    const statePath = path.join(dir, 'animestream-state.json');
    fs.writeFileSync(statePath, JSON.stringify({
      continue: [
        { animeId: 7, episodeId: 71, episodeNumber: '1', updatedAt: 100 },
        { animeId: 7, episodeId: 72, episodeNumber: '2', updatedAt: 200 },
      ],
      removedContinue: [],
      watched: [],
      savedAnime: [],
      defaultQuality: 'auto',
      skipMode: 'button',
      skipIncludeEd: false,
      skipIncludeRecap: true,
      updatedAt: 200,
    }));
    store.init(dir);
    assert.deepEqual(store.snapshot().continue.map((entry) => entry.episodeId), [72]);
    assert.equal(store.snapshot().volumeBoostEnabled, false);
    assert.equal(store.snapshot().autoPlayNext, false);
    assert.equal(store.snapshot().autoNextTiming, 'ending-end');
    assert.ok(store.removedContinueEntries().some((entry) => entry.episodeId === 71));

    const snapshot = store.applyMerged({
      continueEntries: [
        { animeId: 7, episodeId: 73, episodeNumber: '3', updatedAt: 300 },
        { animeId: 7, episodeId: 74, episodeNumber: '4', updatedAt: 400 },
      ],
      removedContinue: [],
      watchedIds: [],
      savedAnime: [],
      updatedAtMs: 400,
    });
    assert.deepEqual(snapshot.continue.map((entry) => entry.episodeId), [74]);
    assert.ok(store.removedContinueEntries().some((entry) => entry.episodeId === 73));
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
