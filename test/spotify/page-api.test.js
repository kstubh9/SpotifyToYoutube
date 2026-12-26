'use strict';
const assert = require('node:assert/strict'), test = require('node:test');
const R = require('../../src/spotify-reader.js'), { fakePlayer, fakeReply } = require('./fake-player.js');
const tick = () => new Promise((r) => setImmediate(r));
const LIKED = 'spotify:collection:tracks', P = (n) => 'spotify:playlist:' + ('p' + n).padStart(22, '0');
async function run(o, what, arg) {
  const win = fakePlayer(o), api = R.createPageApi(win); win.boot(); await tick();
  api.start(what, arg); let now = 0, p, waits = 0;
  do { await tick(); p = api.poll(now += 1000); waits += p.waiting ? 1 : 0; } while (p.state === 'run' && now < 1e7);
  return { p, api, win, now, waits, rows: p.state === 'ok' ? api.take(0, 1e6) : [] };
}
test('5,000 liked songs, replaced request codes, collected in chunks', async () => {
  const r = await run({ liked: 5000 }, 'tracks', LIKED);
  assert.deepEqual([r.p.state, r.p.size, r.p.info.complete, r.win.log.bundles], ['ok', 5000, true, 1]);
  assert.equal(new Set(r.rows.map((x) => x.u)).size, 5000); assert.equal(r.api.take(4900, 200).length, 100);
  assert.deepEqual([r.rows[7].a, r.rows[7].i.length, r.rows[7].d], [['Artist 7'], 1, 180007]);
});
test('waits happen only when the outside clock moves', async () => {
  const win = fakePlayer({ liked: 200 }), api = R.createPageApi(win); win.boot(); await tick(); api.start('tracks', LIKED);
  await new Promise((r) => setTimeout(r, 700)); assert.equal(win.log.ops.filter((x) => x === 'fetchLibraryTracks').length, 1);
  for (let i = 0; i < 20; i++) { assert.equal(api.poll(5).state, 'run'); await tick(); }
});
test('lists: counts, ownership, and a playlist only the second list has', async () => {
  const playlists = [{ n: 1, size: 12, name: 'Gym' }, { n: 2, size: 3, name: 'Theirs', owner: 'other' }, { n: 3, size: 4, name: 'In a folder', hidden: true }];
  const r = await run({ liked: 9, playlists }, 'lists');
  assert.deepEqual(r.rows, [{ u: P(1), n: 'Gym', c: 12, o: true }, { u: P(2), n: 'Theirs', c: 3, o: false }, { u: P(3), n: 'In a folder', c: 4, o: true }]); assert.equal(r.p.info.liked, 9);
  assert.deepEqual((await run({ playlists, noRootlist: true }, 'lists')).rows.map((x) => x.c), [null, null]);
});
test('failures come back as codes, without page text', async () => {
  assert.equal((await run({ anonymous: true }, 'profile')).p.code, 'auth');
  assert.equal((await run({}, 'tracks', P(9))).p.code, 'playlist-unavailable');
  assert.equal((await run({ on: () => fakeReply(429, '', { 'retry-after': '3600' }) }, 'lists')).p.code, 'rate-limited');
  assert.equal((await run({ on: () => fakeReply(400, 'secret') }, 'tracks', LIKED)).p.code, 'http');
  const short = await run({ liked: 100, on: (op, v) => (v.offset >= 50 ? fakeReply(200, { data: { me: { library: { tracks: { totalCount: 100, items: [] } } } } }) : undefined) }, 'tracks', LIKED);
  assert.deepEqual([short.p.size, short.p.info.complete], [50, false]);
});
