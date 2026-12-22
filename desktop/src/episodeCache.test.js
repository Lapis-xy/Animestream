const test = require('node:test');
const assert = require('node:assert/strict');
const { EpisodeCachePolicy, EpisodeSequence } = require('./episodeCache');

test('next episode returns the selected playable track with language fallback', () => {
  const current = { id: 10, videos: [{ id: 101, language: 'ita' }] };
  const next = { id: 11, number: '2', videos: [{ id: 102, language: 'jpn' }] };

  assert.deepEqual(EpisodeSequence.nextAfter([current, next], current.id, 'ita'), {
    episode: next,
    track: next.videos[0],
  });
});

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
