'use strict';
const assert = require('node:assert/strict'), fs = require('node:fs'), path = require('node:path'), test = require('node:test');
const R = require('../../src/spotify-reader.js');
const dir = path.join(__dirname, 'fixtures');
const fx = (n) => JSON.parse(fs.readFileSync(path.join(dir, n + '.json'), 'utf8')).body;
const nosleep = async () => {};
const res = (status, body, headers = {}) => ({ ok: status < 400, status, headers: { get: (k) => headers[k.toLowerCase()] ?? null },
  text: async () => (typeof body === 'string' ? body : JSON.stringify(body)), json: async () => (typeof body === 'string' ? JSON.parse(body) : body) });
const H = (c) => c.repeat(64);
const session = (ops = {}) => ({ headers: { authorization: 'Bearer t', 'client-token': 'c', 'app-platform': 'WebPlayer', 'spotify-app-version': '1' }, ops });
const mk = (fetch, extra = {}) => R.createReader(Object.assign({ fetch, session: session({ fetchPlaylist: { hash: H('a'), variables: {} }, libraryV3: { hash: H('b'), variables: {} }, fetchLibraryTracks: { hash: H('c'), variables: {} } }), sleep: nosleep, pinned: {} }, extra));

test('playlist page, GET v1 capture', () => {
  const p = R.parsePlaylistPage(fx('playlist-page1'));
  assert.equal(p.total, 8); assert.equal(p.raw, 5); assert.ok(p.revision);
  for (const t of p.rows) { assert.equal(t.kind, 'track'); assert.ok(t.title && t.artists.length && t.album && t.durationMs > 1000 && t.uid && t.addedAt); assert.match(t.id, /^[0-9A-Za-z]{22}$/); }
});
test('playlist page, POST v2 capture has the same shape', () => {
  const p = R.parsePlaylistPage(fx('playlist-v2-post'));
  assert.equal(p.rows.length, 3); assert.ok(p.rows.every((t) => t.kind === 'track' && t.durationMs && t.album));
});
test('local, blocked, episode, restricted and removed items', () => {
  const r = R.parsePlaylistPage(fx('playlist-odd-items')).rows;
  assert.deepEqual(r.map((t) => t.kind), ['track', 'track', 'local', 'unavailable', 'track', 'episode', 'unavailable', 'track']);
  assert.deepEqual([r[1].playable, r[1].reason], [false, 'COUNTRY_RESTRICTED']);
  assert.deepEqual([r[2].title, r[2].artists, r[2].durationMs, r[2].id], ['No Hook', ['Juice WRLD'], 140000, null]);
  assert.equal(R.parseTrack(null).kind, 'unavailable');
});
test('liked page: uri on the wrapper, field is duration', () => {
  const r = R.parseLikedPage(fx('liked-page')).rows;
  assert.deepEqual(r.map((t) => t.kind), ['track', 'track', 'unavailable', 'track']);
  assert.equal(r[0].uri, 'spotify:track:12qZHAeOyTf93YAWvGDTat'); assert.ok(r[0].durationMs > 1000);
});
test('library page with a folder, a nested playlist and Liked Songs', () => {
  const p = R.parseLibraryPage(fx('library-with-folder'));
  assert.deepEqual(p.rows.map((x) => x.type).sort(), ['folder', 'liked', 'playlist', 'playlist', 'playlist', 'playlist']);
  assert.equal(p.rows.find((x) => x.type === 'liked').count, 166);
  assert.equal(p.rows.find((x) => x.type === 'folder').playlists, 1);
  assert.equal(p.rows.filter((x) => x.depth === 1).length, 1);
});
test('rootlist: names, lengths and folder membership', () => {
  const r = R.parseRootlist(fx('rootlist'));
  assert.equal(r.truncated, false); assert.equal(r.playlists.length, 10);
  assert.deepEqual(r.playlists[3].folders, ['History']); assert.deepEqual(r.playlists[0].folders, []); assert.deepEqual(r.playlists[9].folders, []);
  assert.ok(r.playlists.every((p) => p.name && p.length != null));
});
test('isrc and id conversion', () => {
  assert.equal(R.parseIsrc(fx('track-metadata')), 'USXXX2600001'); assert.equal(R.parseIsrc({}), null);
  assert.equal(R.idToGid('55vPnuXfuzXNW75JpuSczF'), 'a734c1d4e4d84c4093c32d5bce9797a3');
});
test('hashes from real bundle slices', async () => {
  const text = fs.readFileSync(path.join(dir, 'bundle-slices.txt'), 'utf8');
  const h = R.extractHashes(text);
  assert.equal(h.fetchPlaylist, '9d10e82a075b6d371a5a8161fc8b1b802ca55971d52bb79d127a0251a432c57e');
  assert.equal(h.fetchPlaylistContents, h.fetchPlaylist);
  assert.equal(h.fetchLibraryTracks, '087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240');
  const main = 'https://open.spotifycdn.com/cdn/build/web-player/web-player.fd85c204.js';
  const viaSw = await R.discoverHashes({ ops: ['fetchPlaylist', 'libraryV3'], urls: [], fetch: async (u) => (u.endsWith('service-worker.js') ? res(200, `[{url:"${main}"},{url:"https://evil.example/x.js"}]`) : u === main ? res(200, text) : assert.fail(u)) });
  assert.ok(viaSw.fetchPlaylist && viaSw.libraryV3);
});
test('two-page playlist is joined, in order, and reported complete', async () => {
  const asked = [];
  const r = await mk(async (u, i) => { const b = JSON.parse(i.body); asked.push(b.variables.offset); assert.equal(u, R.GQL); assert.equal(i.headers.authorization, 'Bearer t'); const j = fx(b.variables.offset ? 'playlist-page2' : 'playlist-page1'); j.data.playlistV2.revisionId = 'r'; return res(200, j); }).playlist('spotify:playlist:x', { limit: 5 });
  assert.deepEqual(asked, [0, 5]); assert.equal(r.rows.length, 8); assert.equal(r.complete, true);
  assert.deepEqual(r.rows.map((t) => t.position), [0, 1, 2, 3, 4, 5, 6, 7]);
});
const likedServer = (n, { total = n, ignoreOffset = false } = {}) => async (_u, i) => {
  const { offset, limit } = JSON.parse(i.body).variables, from = ignoreOffset ? 0 : offset, T = fx('liked-page').data.me.library.tracks.items[0];
  const items = Array.from({ length: Math.max(0, Math.min(limit, n - from)) }, (_, k) => ({ ...T, track: { ...T.track, _uri: 'spotify:track:' + String(from + k).padStart(22, '0') } }));
  return res(200, { data: { me: { library: { tracks: { totalCount: typeof total === 'function' ? total(offset, items.length) : total, items } } } } });
};
test('liked songs: exact multiple, and a totalCount that only describes the window', async () => {
  assert.equal((await mk(likedServer(1288)).liked()).rows.length, 1288);
  assert.equal((await mk(likedServer(100)).liked()).rows.length, 100);
  assert.equal((await mk(likedServer(230, { total: (o, l) => o + l })).liked()).rows.length, 230);
  assert.equal((await mk(likedServer(0)).liked()).rows.length, 0);
});
test('an ignored offset stops instead of looping, an overcount ends as incomplete', async () => {
  await assert.rejects(mk(likedServer(300, { ignoreOffset: true })).liked(), { code: 'no-progress' });
  assert.equal((await mk(likedServer(60, { total: 64 })).liked()).complete, false);
});
test('stale hash: next candidate is used; hash is found again from the bundle', async () => {
  const used = [];
  const r = mk(async (_u, i) => { const b = JSON.parse(i.body), h = b.extensions.persistedQuery.sha256Hash; used.push(h[0]); return h === H('a') ? res(200, fx('error-persisted-query-not-found')) : h === H('d') ? res(412, 'Invalid query hash') : res(200, fx('playlist-v2-post')); }, { discover: async () => ({ fetchPlaylist: H('d') }), pinned: { fetchPlaylist: [H('e')] } });
  assert.equal((await r.playlist('spotify:playlist:x')).rows.length, 3); assert.deepEqual(used, ['a', 'd', 'e']);
  await assert.rejects(mk(async () => res(200, fx('error-persisted-query-not-found'))).playlist('x'), { code: 'no-hash' });
});
test('401 renews once, 429 waits as told, long waits stop the run', async () => {
  let n = 0; const s = session({ fetchPlaylist: { hash: H('a'), variables: {} } }), waits = [];
  const r = R.createReader({ session: s, pinned: {}, sleep: async (ms) => waits.push(ms), refresh: async () => { s.headers.authorization = 'Bearer new'; },
    fetch: async (_u, i) => (++n === 1 ? res(401, fx('error-unauthorized')) : n === 2 ? res(429, '', { 'retry-after': '7' }) : (assert.equal(i.headers.authorization, 'Bearer new'), res(200, fx('playlist-v2-post')))) });
  assert.equal((await r.playlist('x')).rows.length, 3); assert.deepEqual(waits, [7000]);
  await assert.rejects(mk(async () => res(429, '', { 'retry-after': '3600' })).playlist('x'), { code: 'rate-limited' });
  await assert.rejects(mk(async () => res(401, '{}')).playlist('x'), { code: 'auth' });
  await assert.rejects(mk(async () => res(200, fx('error-library-anonymous'))).library(), { code: 'auth' });
});
test('readAll: resumes, and one dead playlist does not stop the rest', async () => {
  const f = async (u, i) => { const b = JSON.parse(i.body);
    if (b.operationName === 'libraryV3') { assert.equal(b.variables.flatten, true); return res(200, b.variables.offset ? { data: { me: { libraryV3: { totalCount: 6, items: [] } } } } : fx('library-with-folder')); }
    if (b.operationName === 'fetchLibraryTracks') return likedServer(166)(u, i);
    return res(200, b.variables.uri.endsWith('wrWy') ? fx('error-not-found') : fx('playlist-v2-post')); };
  const saved = [], out = await mk(f).readAll({ save: async (p) => saved.push(p) });
  assert.equal(out.playlists, 4); assert.equal(out.failed.length, 1); assert.equal(out.failed[0].code, 'playlist-unavailable');
  assert.deepEqual([saved[0].name, saved[0].tracks.length, saved[0].complete], ['Liked Songs', 166, true]); assert.equal(saved.length, 4);
  const again = []; await mk(f).readAll({ done: new Set(saved.map((s) => s.uri)), save: async (p) => again.push(p) }); assert.equal(again.length, 0);
});
