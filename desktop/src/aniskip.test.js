const test = require('node:test');
const assert = require('node:assert/strict');
const aniskip = require('./aniskip');

test('AniSkip parses supported interval types', () => {
  const intervals = aniskip.parse(JSON.stringify({
    statusCode: 200,
    found: true,
    results: [
      { interval: { startTime: 1, endTime: 85 }, skipType: 'op' },
      { interval: { startTime: 1200, endTime: 1250 }, skipType: 'ed' },
    ],
  }));
  assert.equal(intervals.length, 2);
  assert.equal(intervals[0].type, 'op');
  assert.equal(intervals[0].startMs, 1000);
  assert.equal(intervals[0].endMs, 85000);
  assert.equal(aniskip.findActiveInterval(intervals, 2000), intervals[0]);
});

test('AniSkip episode number parser accepts decimals and text', () => {
  assert.equal(aniskip.parseEpisodeNumber('12'), 12);
  assert.equal(aniskip.parseEpisodeNumber('12.5'), 12.5);
  assert.equal(aniskip.parseEpisodeNumber('EP 4'), 4);
});
