const test = require('node:test');
const assert = require('node:assert/strict');
const { EpisodeCachePolicy } = require('./episodeCache');

test('episode cache computes the next unloaded block', () => {
  const entry = {
    animeId: 1,
    total: 300,
    tabSize: 120,
    blocks: [
      { start: 1, episodes: [] },
      { start: 121, episodes: [] },
    ],
  };
  assert.equal(EpisodeCachePolicy.nextBlockStart(entry), 241);
});

test('episode cache deduplicates episodes across overlapping blocks', () => {
  const entry = {
    animeId: 1,
    total: 4,
    tabSize: 2,
    blocks: [
      { start: 1, episodes: [{ id: 10 }, { id: 11 }] },
      { start: 3, episodes: [{ id: 11 }, { id: 12 }] },
    ],
  };
  assert.deepEqual(EpisodeCachePolicy.episodes(entry).map((ep) => ep.id), [10, 11, 12]);
});
