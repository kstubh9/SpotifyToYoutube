'use strict';
/* A pretend open.spotify.com page for tests: a window whose player fetches a token, and a server for the reader's requests.
 * Runs in Node and in bare QuickJS (the app's unit tests load this file too), so it brings its own URL and Headers there. */
(function (root) {
  if (typeof root.URL === 'undefined') {
    root.URL = class { constructor(u, base) {
      const m = /^(https?):\/\/([^/?#]+)([^?#]*)(\?[^#]*)?/.exec(u) || /^(https?):\/\/([^/?#]+)([^?#]*)(\?[^#]*)?/.exec(String(base).replace(/^(https?:\/\/[^/]+).*/, '$1') + u);
      if (!m) throw new TypeError('bad url'); this.hostname = m[2]; this.href = m[0]; const q = m[4] || '';
      this.searchParams = { get: (k) => { const x = new RegExp('[?&]' + k + '=([^&]*)').exec(q); return x ? decodeURIComponent(x[1]) : null; } };
    } };
  }
  const id = (n, c) => (c + String(n)).padStart(22, '0');
  const GOOD = 'f'.repeat(64), OLD = '0'.repeat(64), MAIN = 'https://open.spotifycdn.com/cdn/build/web-player/web-player.abcdef12.js';
  const reply = (status, body, headers = {}) => { const t = typeof body === 'string' ? body : JSON.stringify(body);
    return { ok: status < 400, status, headers: { get: (k) => headers[k.toLowerCase()] || null }, text: async () => t, json: async () => JSON.parse(t), clone() { return this; } }; };
  const track = (n) => ({ __typename: 'Track', name: 'Söng "' + n + '"', uri: 'spotify:track:' + id(n, 't'), albumOfTrack: { name: 'Album ' + (n % 50) }, contentRating: { label: n % 3 ? 'NONE' : 'EXPLICIT' },
    artists: { items: [{ uri: 'spotify:artist:' + id(n % 40, 'a'), profile: { name: 'Artist ' + (n % 40) } }] }, playability: { playable: true } });
  const ODD = [{ __typename: 'LocalTrack', uri: 'spotify:local:a:b:c:9', name: 'My tape', artistName: 'Me' }, { __typename: 'Episode', name: 'A podcast', uri: 'spotify:episode:' + id(1, 'e') }, { __typename: 'NotFound' }];

  /** o: liked, playlists [{n,size,name,owner,odd}], anonymous, noToken, on(op, vars, nth) -> reply or undefined */
  root.fakePlayer = function (o = {}) {
    const lists = o.playlists || [], log = { ops: [], bundles: 0, n: 0 };
    const pick = (size, v, f) => Array.from({ length: Math.max(0, Math.min(v.limit, size - v.offset)) }, (_, i) => f(v.offset + i));
    const server = async (u, init) => {
      if (/\/api\/token/.test(u)) return reply(200, { accessToken: 'fake', isAnonymous: !!o.anonymous });
      if (u === MAIN) { log.bundles++; return reply(200, ['libraryV3', 'fetchPlaylist', 'fetchPlaylistContents', 'fetchLibraryTracks', 'profileAttributes'].map((q) => `new x.l("${q}","query","${GOOD}",null)`).join(';')); }
      if (/\/rootlist\?/.test(u)) { if (o.noRootlist) throw new Error('blocked');
        return reply(200, { length: lists.length, contents: { items: lists.map((p) => ({ uri: 'spotify:playlist:' + id(p.n, 'p') })), metaItems: lists.map((p) => ({ length: p.size, ownerUsername: p.owner || 'me', attributes: { name: p.name } })) } }); }
      if (!/\/pathfinder\/v2\/query$/.test(u)) return reply(404, '');
      const b = JSON.parse(init.body), v = b.variables, op = b.operationName; log.ops.push(op); log.n++;
      const own = o.on && o.on(op, v, log.n); if (own) return own;
      if (b.extensions.persistedQuery.sha256Hash !== GOOD) return reply(200, { errors: [{ message: 'PersistedQueryNotFound' }] });
      if (o.anonymous) return reply(200, { data: { me: null }, errors: [{ message: 'User is not authorized' }] });
      if (op === 'profileAttributes') return reply(200, { data: { me: { profile: { username: 'me', name: 'Test Person' } } } });
      if (op === 'fetchLibraryTracks') return reply(200, { data: { me: { library: { tracks: { totalCount: o.liked || 0,
        items: pick(o.liked || 0, v, (i) => { const t = track(i), uri = t.uri; delete t.uri; t.duration = { totalMilliseconds: 180000 + i }; return { addedAt: { isoString: '2026-01-01T00:00:00Z' }, track: { _uri: uri, data: t } }; }) } } } } });
      if (op === 'libraryV3') { const rows = [{ item: { data: { __typename: 'PseudoPlaylist', uri: 'spotify:collection:tracks', name: 'Liked Songs', count: o.liked || 0 } } },
        ...lists.filter((p) => !p.hidden).map((p) => ({ item: { data: { __typename: 'Playlist', uri: 'spotify:playlist:' + id(p.n, 'p'), name: p.name, ownerV2: { data: { username: p.owner || 'me' } } } } }))];
        return reply(200, { data: { me: { libraryV3: { totalCount: rows.length, items: pick(rows.length, v, (i) => rows[i]) } } } }); }
      if (op === 'fetchPlaylist') { const p = lists.find((x) => v.uri === 'spotify:playlist:' + id(x.n, 'p')); if (!p) return reply(200, { data: { playlistV2: { __typename: 'NotFound' } } });
        const all = (p.odd ? 3 : 0) + p.size;
        return reply(200, { data: { playlistV2: { __typename: 'Playlist', name: p.name, revisionId: 'r', content: { totalCount: all, items: pick(all, v, (i) => { const x = i < p.size ? track(i) : ODD[i - p.size]; if (i < p.size) x.trackDuration = { totalMilliseconds: 200000 }; return { uid: 'u' + i, itemV2: { data: x } }; }) } } } }); }
      return reply(400, '');
    };
    class XHR { open() {} setRequestHeader() {} send() {} }
    const win = { log, fetch: server, XMLHttpRequest: XHR, Request: class {}, Headers: class { constructor(h) { this.h = h || {}; } get(k) { return this.h[k] || null; } }, location: { href: 'https://open.spotify.com/' },
      document: { scripts: [{ src: MAIN }] }, performance: { getEntriesByType: () => [] } };
    // What the player does by itself: asks for a token, and sends a request with a hash that has since been replaced.
    win.boot = () => { if (o.noToken) return; win.fetch('/api/token?reason=init'); win.fetch('https://api-partner.spotify.com/pathfinder/v2/query', { method: 'POST', headers: { authorization: 'Bearer fake' }, body: JSON.stringify({ operationName: 'libraryV3', variables: { extra: 1 }, extensions: { persistedQuery: { version: 1, sha256Hash: OLD } } }) }).catch(() => {}); };
    return win;
  };
  root.fakeReply = reply;
  if (typeof module === 'object' && module.exports) module.exports = { fakePlayer: root.fakePlayer, fakeReply: reply };
})(globalThis);
