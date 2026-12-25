'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const api = require('./api');

// Payloads shaped like the live AnimeUnity API (fields and quirks observed on the portal).
const archiveJson = JSON.stringify({
  current_page: 1,
  last_page: 3,
  total: 61,
  data: [
    {
      id: 12,
      slug: 'one-piece',
      title: 'One Piece',
      title_ja: null,
      title_it: null,
      type: 'tv',
      season: 'fall',
      year: 1999,
      total_episodes: 0,
      episode_runtime: 24,
      default_status: 'ongoing',
      score: '9.18',
      poster_color: '#e49335',
      images: { banner: 'https://img.animeunity.cv/anime/banner.jpg', cover: null, poster: 'https://img.animeunity.cv/anime/poster.jpg', logo: null },
      image_variants: { poster: { 160: 'https://img/p160.webp', 384: 'https://img/p384.webp' }, banner: { 640: 'https://img/b640.webp', 1900: 'https://img/b1900.webp' } },
      next_episode_number: '1181',
      variants: [
        { language: 'ita', status: 'ongoing', airing_day: 'undefined', episodes_count: 954 },
        { language: 'jpn', status: 'ongoing', airing_day: 'undefined', episodes_count: 1180 },
      ],
      genres: [{ id: 1, name: 'Action' }, { id: 2, name: 'Adventure' }],
      studios: [{ id: 3, name: 'Toei Animation' }],
      plot: 'Monkey D. Rufy e un giovane pirata sognatore.',
      anilist_id: 21,
      mal_id: 21,
    },
    {
      id: 830,
      slug: 'hackgu-returner',
      title: '.hack//G.U. Returner',
      title_it: '',
      title_ja: null,
      type: 'ova',
      season: 'fall',
      year: 2007,
      total_episodes: 1,
      score: '6.23',
      poster_color: 'not-a-color',
      images: { banner: null, cover: 'https://img.animeunity.cv/anime/cover.jpg', poster: null },
      image_variants: { poster: {}, banner: {} },
      next_episode_number: null,
      variants: [{ language: 'jpn', status: 'completed', episodes_count: 1 }],
      genres: [],
      studios: [],
      plot: '',
      anilist_id: null,
      mal_id: null,
    },
  ],
});

test('archive page carries pagination', () => {
  const page = api.parseArchive(archiveJson);
  assert.equal(page.items.length, 2);
  assert.equal(page.currentPage, 1);
  assert.equal(page.lastPage, 3);
  assert.equal(page.total, 61);
});

test('AniList season parsing keeps only distinct anime prequels and sequels', () => {
  const seasons = api.parseAnimeSeasons(JSON.stringify({
    data: { Media: { relations: { edges: [
      { relationType: 'PREQUEL', node: { id: 1, idMal: 11, type: 'ANIME', title: { romaji: 'First Season' } } },
      { relationType: 'SEQUEL', node: { id: 2, idMal: 22, type: 'ANIME', title: { english: 'Second Season' }, seasonYear: 2025 } },
      { relationType: 'SIDE_STORY', node: { id: 3, type: 'ANIME', title: { romaji: 'Side Story' } } },
      { relationType: 'SEQUEL', node: { id: 2, type: 'ANIME', title: { romaji: 'Duplicate' } } },
      { relationType: 'SEQUEL', node: { id: 4, type: 'MANGA', title: { romaji: 'Manga' } } },
    ] } } },
  }));
  assert.equal(seasons.length, 2);
  assert.equal(seasons[0].title, 'First Season');
  assert.equal(seasons[1].malId, 22);
  assert.equal(seasons[1].seasonYear, 2025);
});

test('airing series episode count comes from next_episode_number minus one', () => {
  const onePiece = api.parseArchive(archiveJson).items[0];
  assert.equal(onePiece.episodeCount, 1180);
  assert.deepEqual(onePiece.languages, ['ita', 'jpn']);
  assert.deepEqual(onePiece.genres, ['Action', 'Adventure']);
  assert.deepEqual(onePiece.studios, ['Toei Animation']);
  assert.equal(onePiece.anilistId, 21);
  assert.equal(onePiece.posterUrl, 'https://img/p384.webp');
  assert.equal(onePiece.bannerUrl, 'https://img.animeunity.cv/anime/banner.jpg');
  assert.equal(onePiece.posterColor, '#e49335');
});

test('finished series uses total_episodes and falls back to cover for missing banner', () => {
  const ova = api.parseArchive(archiveJson).items[1];
  assert.equal(ova.episodeCount, 1);
  assert.deepEqual(ova.languages, ['jpn']);
  assert.equal(ova.anilistId, null);
  assert.equal(ova.posterUrl, 'https://img.animeunity.cv/anime/cover.jpg');
  assert.equal(ova.bannerUrl, 'https://img.animeunity.cv/anime/cover.jpg');
  assert.equal(ova.posterColor, '');
});

test('episodes parse tracks with Italian first when no edition is chosen', () => {
  const page = api.parseEpisodes(JSON.stringify({
    episodes: [
      { id: 42171, number: 1, seq_number_start: 1, videos: [{ id: 63456, language: 'ita', runtime: 1435 }, { id: 48279, language: 'jpn', runtime: 1435 }] },
      { id: 42172, number: '2', videos: [{ id: 48280, language: 'jpn', runtime: 1435 }] },
      { id: 42173, number: '3', videos: [{ id: 60001, language: 'chn', runtime: 1435 }] },
    ],
    start: 1,
    tab_size: 120,
    total: 24,
    offset: 0,
  }));
  assert.equal(page.episodes.length, 3);
  assert.equal(page.tabSize, 120);
  assert.equal(page.total, 24);
  assert.equal(page.episodes[0].number, '1');
  assert.deepEqual(page.episodes[0].videos.map((v) => v.id), [63456, 48279]);
  assert.equal(page.episodes[1].number, '2');
  assert.equal(page.episodes[2].videos[0].language, 'chn');
});

test('downloads must contain the requested video id', () => {
  const json = JSON.stringify([
    { id: 48279, language: 'jpn', renditions: [{ quality: 480, size: 102439 }, { quality: 720, size: 154500 }, { quality: 1080, size: 262207 }] },
    { id: 63456, language: 'ita', renditions: [{ quality: 480, size: 98605 }, { quality: 720, size: 148975 }, { quality: 1080, size: 254824 }] },
  ]);
  const renditions = api.parseDownloads(json, 63456);
  assert.deepEqual(renditions.map((r) => r.quality), [1080, 720, 480]);
  assert.equal(renditions[0].sizeKb, 254824);
  assert.throws(() => api.parseDownloads(json, 99999), /non compare/);
});

test('resolved location carries quality, expiry and decoded filename', () => {
  const url = 'https://au-d1-02.vix-content.net/download/2/3/d6/d6b/1080p.mp4?token=abc123&expires=1797933716&filename=JujutsuKaisen_Ep_01_ITA.mp4';
  const stream = api.parseResolvedLocation(url, 720);
  assert.equal(stream.url, url);
  assert.equal(stream.quality, 1080);
  assert.equal(stream.expiresAtSec, 1797933716);
  assert.equal(stream.filename, 'JujutsuKaisen_Ep_01_ITA.mp4');

  const encoded = api.parseResolvedLocation('https://cdn.example/download/480p.mp4?token=t&expires=100&filename=Jujutsu%20Kaisen_Ep_01.mp4', 1080);
  assert.equal(encoded.filename, 'Jujutsu Kaisen_Ep_01.mp4');
  assert.equal(encoded.quality, 480);

  assert.equal(api.parseResolvedLocation('not-a-url', 720), null);
  const noQuality = api.parseResolvedLocation('https://cdn.example/video.mp4?expires=5', 720);
  assert.equal(noQuality.quality, 720);
  assert.equal(noQuality.expiresAtSec, 5);
});

test('query params are decoded', () => {
  const params = api.queryParams('https://x/y.mp4?a=1&filename=Ep%2001.mp4&empty=');
  assert.equal(params.a, '1');
  assert.equal(params.filename, 'Ep 01.mp4');
  assert.equal(params.empty, '');
  assert.deepEqual(api.queryParams('https://x/y'), {});
});

test('quality policy: auto picks the highest, preference wins when available', () => {
  const renditions = [
    { quality: 480, sizeKb: 98605 },
    { quality: 1080, sizeKb: 254824 },
    { quality: 720, sizeKb: 148975 },
  ];
  assert.equal(api.pickPreferred(renditions, 'auto').quality, 1080);
  assert.equal(api.pickPreferred(renditions, '').quality, 1080);
  assert.equal(api.pickPreferred(renditions, '720').quality, 720);
  assert.equal(api.pickPreferred(renditions, '480p').quality, 480);
  assert.equal(api.pickPreferred(renditions, '360').quality, 1080);
  assert.equal(api.pickPreferred([], '720'), null);

  assert.deepEqual(api.orderForDialog(renditions, 'auto').map((r) => r.quality), [1080, 720, 480]);
  assert.deepEqual(api.orderForDialog(renditions, '720').map((r) => r.quality), [720, 1080, 480]);
  assert.deepEqual(api.orderForDialog(renditions, '480p').map((r) => r.quality), [480, 1080, 720]);
  assert.deepEqual(api.orderForDialog(renditions, '360').map((r) => r.quality), [1080, 720, 480]);
});

test('signed URL expiry refreshes only inside the safety margin', () => {
  const expires = 1000000;
  assert.equal(api.needsRefresh(expires, expires - 86400), false);
  assert.equal(api.needsRefresh(expires, expires - api.REFRESH_MARGIN_SEC - 1), false);
  assert.equal(api.needsRefresh(expires, expires - api.REFRESH_MARGIN_SEC), true);
  assert.equal(api.needsRefresh(expires, expires + 10), true);
  assert.equal(api.needsRefresh(0, 5000000000), false);
});

test('stream probe rejects invalid URLs without throwing', async () => {
  const result = await api.probeStream('not-a-url');
  assert.equal(result.ok, false);
  assert.equal(result.status, 0);
});

test('playable stream resolution retries a transient HTTP 503', async () => {
  let attempts = 0;
  const stream = { url: 'https://cdn.example/video.mp4', quality: 1080 };
  const resolved = await api.resolvePlayable(123, 1080, {
    attempts: 2,
    resolveStream: async () => {
      attempts++;
      if (attempts === 1) {
        const error = new Error('service unavailable');
        error.status = 503;
        throw error;
      }
      return stream;
    },
    streamProbe: async () => ({ ok: true, status: 206 }),
  });
  assert.equal(resolved, stream);
  assert.equal(attempts, 2);
});
