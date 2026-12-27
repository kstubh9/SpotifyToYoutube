/* node --test swaps.test.js      Which songs get a better version offered. All songs and artists are made up. */
'use strict';
const test = require('node:test'), assert = require('node:assert/strict'), { flaw, official } = require('../src/swaps.js');
const track = (title, o) => ({ uri: 'spotify:track:x', title, artists: ['Velvet Harbor'], album: 'Night Ferry', durationMs: 200000, explicit: false, ...o });
const row = (title, type, o) => ({ videoId: 'v' + title + type, title, artists: [{ name: 'Velvet Harbor' }], album: type === 'ATV' ? { name: 'Night Ferry' } : null, seconds: 200, type: 'MUSIC_VIDEO_TYPE_' + type, explicit: false, available: true, ...o });
const T = track('Paper Lanterns');

test('the track itself is left alone', () => {
  for (const r of [row('Paper Lanterns', 'ATV'), row('Paper Lanterns (2011 Remaster)', 'ATV'), row('Paper Lanterns', 'ATV', { type: null }), row('Paper Lanterns', 'ATV', { explicit: true })]) assert.equal(flaw(T, r), null, r.title);
  assert.equal(flaw(track('Paper Lanterns - Live at the Pier'), row('Paper Lanterns (Live at the Pier)', 'ATV')), null);
});
test('uploads, lyric videos and other versions are found', () => {
  assert.match(flaw(T, row('Paper Lanterns', 'UGC')), /upload/); assert.match(flaw(T, row('Velvet Harbor - Paper Lanterns (Lyrics)', 'UGC')), /lyric video/); assert.match(flaw(T, row('Paper Lanterns (Official Video)', 'OMV')), /music video/);
  assert.match(flaw(T, row('Paper Lanterns (Live at the Pier)', 'ATV')), /live take/); assert.match(flaw(T, row('Paper Lanterns (Night Remix)', 'ATV')), /remix/); assert.match(flaw(track('Paper Lanterns - Live'), row('Paper Lanterns', 'ATV')), /not the live version/);
  assert.match(flaw(track('Paper Lanterns', { explicit: true }), row('Paper Lanterns', 'ATV')), /clean/); assert.equal(flaw(track('Lyrics of the Sea'), row('Lyrics of the Sea', 'ATV')), null);
});
test('only the same recording is offered', () => {
  const good = row('Paper Lanterns', 'ATV');
  assert.equal(official(T, [row('Paper Lanterns', 'UGC'), row('Paper Lanterns (Live)', 'ATV'), good]).videoId, good.videoId);
  for (const [why, r] of Object.entries({ live: row('Paper Lanterns (Live)', 'ATV'), remix: row('Paper Lanterns (Night Remix)', 'ATV'), acoustic: row('Paper Lanterns - Acoustic', 'ATV'), video: row('Paper Lanterns', 'OMV'), upload: row('Paper Lanterns', 'UGC'), unknown: row('Paper Lanterns', 'ATV', { type: null }), karaoke: row('Paper Lanterns (Karaoke Version)', 'ATV'),
    spedup: row('Paper Lanterns (Sped Up)', 'ATV'), explicit: row('Paper Lanterns', 'ATV', { explicit: true }), length: row('Paper Lanterns', 'ATV', { seconds: 240 }), artist: row('Paper Lanterns', 'ATV', { artists: [{ name: 'Some Tribute Choir' }] }), language: row('Paper Lanterns (Spanish Version)', 'ATV'), gone: row('Paper Lanterns', 'ATV', { available: false }) }))
    assert.equal(official(T, [r]), null, why);
  assert.equal(official(track('Paper Lanterns', { explicit: true }), [good]), null, 'clean instead of explicit');
  assert.ok(official(track('Paper Lanterns', { explicit: true }), [row('Paper Lanterns', 'ATV', { explicit: true })]));
  const live = track('Paper Lanterns - Live at the Pier'); assert.equal(official(live, [good]), null); assert.ok(official(live, [good, row('Paper Lanterns (Live at the Pier)', 'ATV')]));
});
