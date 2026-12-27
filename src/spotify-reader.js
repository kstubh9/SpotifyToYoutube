/* spotify-reader.js - read-only reader for playlists + Liked Songs from inside a signed-in open.spotify.com page.
 * Works as a plain <script>/userscript body (window.SpotifyReader) and as a CommonJS module.
 * Nothing here logs in, mints tokens, writes to Spotify, or sends anything to a third party.
 *
 * Evidence marks used below:
 *   [REAL]     response shape seen in a published capture (see fixtures/*.json, field _evidence)
 *   [SOURCE]   read in the source or notes of a maintained project, no raw capture seen
 *   [INFERRED] my own reasoning
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.SpotifyReader = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  const GQL = 'https://api-partner.spotify.com/pathfinder/v2/query';
  const SPCLIENT = 'https://spclient.wg.spotify.com';
  const HEADERS = ['authorization', 'client-token', 'app-platform', 'spotify-app-version'];
  const OPS = ['libraryV3', 'fetchPlaylist', 'fetchPlaylistContents', 'fetchLibraryTracks', 'profileAttributes'];

  // Last resort only; two of these changed between 3 and 21 Dec 2026. Newest first.
  const PINNED = {
    libraryV3: ['83c39c86ce0bd2f045ba068154ef1bf7a75483951fa1c7f1bf28a77b9540f38c',
      '390c78e5b951029bad359785e69b07b536a509c581cbcd0aded5e5067f187455'],
    fetchPlaylist: ['5c94045b048151be305a86df3e5c339309cbe07082e2f7975dbf14b055b06e6b',
      '21ea11a6ac75a5f3e01fd365d29c18e0a4a8b7dc09f89bbb5d73910190c6acaf'],
    fetchLibraryTracks: ['087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240'],
    profileAttributes: ['08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0'],
  };

  class ReaderError extends Error {
    constructor(code, message) { super(message || code); this.name = 'ReaderError'; this.code = code; }
  }

  // ---------- small helpers ----------
  const get = (o, ...path) => path.reduce((v, k) => (v == null ? undefined : v[k]), o);
  const num = (v) => (typeof v === 'number' && Number.isFinite(v) && v > 0 ? v : null);
  const artistIds = (artists) => (get(artists, 'items') || []).map((a) => idOf(get(a, 'uri'), 'artist')).filter(Boolean);
  const names = (artists) => (get(artists, 'items') || []).map((a) => get(a, 'profile', 'name')).filter(Boolean);
  const idOf = (uri, kind) => {
    const m = /^spotify:([a-z]+):([0-9A-Za-z]{22})$/.exec(uri || '');
    return m && m[1] === kind ? m[2] : null; // kind check: a folder uri also ends in an id-like part
  };

  const B62 = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ';
  function idToGid(id) {
    let n = 0n;
    for (const c of id) {
      const v = B62.indexOf(c);
      if (v < 0) throw new ReaderError('bad-id', 'not a base62 id');
      n = n * 62n + BigInt(v);
    }
    return n.toString(16).padStart(32, '0');
  }

  // ---------- parsers (pure) ----------
  /** One track-like object -> flat record. `outerUri` is the wrapper's _uri (Liked Songs keeps the uri there). */
  function parseTrack(data, outerUri) {
    const type = get(data, '__typename');
    const uri = get(data, 'uri') || outerUri || null;
    const base = { kind: 'unavailable', uri, id: idOf(uri, 'track'), title: get(data, 'name') || null, artists: [], artistIds: [], album: null, cover: null,
      durationMs: null, explicit: false, playable: false, reason: type || 'EMPTY' };
    if (type === 'LocalTrack' || /^spotify:local:/.test(uri || '')) { // [REAL]
      return Object.assign(base, { kind: 'local', artists: [get(data, 'artistName')].filter(Boolean), album: get(data, 'albumName') || null,
        durationMs: num(get(data, 'localTrackDuration', 'totalMilliseconds')), reason: 'LOCAL_FILE' });
    }
    if (type === 'Episode' || type === 'Chapter') { // [REAL] Episode, [INFERRED] Chapter
      return Object.assign(base, { kind: 'episode', durationMs: num(get(data, 'episodeDuration', 'totalMilliseconds')), reason: 'NOT_MUSIC' });
    }
    if (type !== 'Track') return base; // [REAL] NotFound, RestrictedContent; null item
    const artists = names(data.artists);
    // Removed tracks keep a uri but lose their name/artists: nothing left to match on. [SOURCE]
    return Object.assign(base, {
      kind: base.title && artists.length ? 'track' : 'unavailable',
      artists, artistIds: artistIds(data.artists), album: get(data, 'albumOfTrack', 'name') || null, cover: picture(get(data, 'albumOfTrack', 'coverArt', 'sources')),
      durationMs: num(get(data, 'trackDuration', 'totalMilliseconds')) || num(get(data, 'duration', 'totalMilliseconds')), // playlist | liked
      explicit: get(data, 'contentRating', 'label') === 'EXPLICIT',
      playable: get(data, 'playability', 'playable') !== false, // false still migrates: greyed out on Spotify, maybe not on YTM
      reason: get(data, 'playability', 'reason') || null,
    });
  }

  /** The smallest picture that is still sharp in a list, or the largest there is. Only Spotify's own picture servers. */
  function picture(sources) {
    const all = (Array.isArray(sources) ? sources : []).filter((s) => s && /^https:\/\/[a-z0-9.-]+\.(scdn\.co|spotifycdn\.com)\//.test(s.url || ''));
    const wide = (s) => s.width || s.maxWidth || 0;
    return (all.filter((s) => wide(s) >= 250).sort((a, b) => wide(a) - wide(b))[0] || all.sort((a, b) => wide(b) - wide(a))[0] || {}).url || null;
  }

  function page(container, rows) {
    return { total: typeof container.totalCount === 'number' ? container.totalCount : null, raw: container.items.length, rows };
  }

  /** fetchPlaylist / fetchPlaylistContents [REAL] */
  function parsePlaylistPage(json) {
    const p = get(json, 'data', 'playlistV2');
    if (p && /^(NotFound|GenericError|RestrictedContent)$/.test(p.__typename)) throw new ReaderError('playlist-unavailable', p.message || p.__typename);
    const c = get(p, 'content');
    if (!Array.isArray(get(c, 'items'))) throw new ReaderError('shape', 'playlistV2.content.items missing');
    const rows = c.items.map((it) => Object.assign(
      parseTrack(get(it, 'itemV2', 'data'), get(it, 'itemV2', '_uri')),
      { addedAt: get(it, 'addedAt', 'isoString') || null, uid: get(it, 'uid') || null }));
    return Object.assign(page(c, rows), { name: p.name || null, description: p.description || '', format: p.format || '', revision: p.revisionId || null });
  }

  /** fetchLibraryTracks [SOURCE: live field list 2026-11-26; fixture itself is not a capture] */
  function parseLikedPage(json) {
    const c = get(json, 'data', 'me', 'library', 'tracks');
    if (!Array.isArray(get(c, 'items'))) throw new ReaderError('shape', 'me.library.tracks.items missing');
    const rows = c.items.map((it) => Object.assign(parseTrack(get(it, 'track', 'data'), get(it, 'track', '_uri')),
      { addedAt: get(it, 'addedAt', 'isoString') || null, uid: null }));
    return page(c, rows);
  }

  /** libraryV3 [REAL] */
  function parseLibraryPage(json) {
    const c = get(json, 'data', 'me', 'libraryV3');
    if (!Array.isArray(get(c, 'items'))) throw new ReaderError('shape', 'me.libraryV3.items missing');
    const rows = c.items.map((it) => {
      const d = get(it, 'item', 'data') || {};
      const uri = d.uri || get(it, 'item', '_uri') || null;
      if (d.__typename === 'PseudoPlaylist') return { type: uri === 'spotify:collection:tracks' ? 'liked' : 'other', uri, name: d.name || '', count: typeof d.count === 'number' ? d.count : null };
      if (d.__typename === 'Folder') return { type: 'folder', uri, name: d.name || '', playlists: d.playlistCount || 0, folders: d.folderCount || 0 };
      if (d.__typename === 'Playlist' && idOf(uri, 'playlist')) {
        const owner = get(d, 'ownerV2', 'data') || {};
        const canEdit = get(d, 'currentUserCapabilities', 'canEditItems');
        return { type: 'playlist', uri, name: d.name || '', description: d.description || '', format: d.format || '', cover: picture(get(d, 'images', 'items', 0, 'sources')),
          owner: owner.username || null, ownerName: owner.name || null, revision: d.revisionId || null,
          editable: typeof canEdit === 'boolean' ? canEdit : null, depth: get(it, 'depth') || 0 };
      }
      return { type: 'other', uri, name: d.name || '', typename: d.__typename || get(it, 'item', '__typename') || null };
    });
    return page(c, rows);
  }

  /** spclient rootlist JSON [REAL]. Folder names live only in the uri; metaItems is parallel to items. */
  function parseRootlist(json) {
    const c = get(json, 'contents');
    if (!Array.isArray(get(c, 'items'))) throw new ReaderError('shape', 'rootlist contents.items missing');
    const stack = [], playlists = [];
    c.items.forEach((it, i) => {
      const uri = it.uri || '';
      const start = /^spotify:start-group:([^:]+)(?::(.*))?$/.exec(uri);
      if (start) {
        let name = (start[2] || '').replace(/\+/g, ' ');
        try { name = decodeURIComponent(name); } catch (_) { /* keep raw */ }
        stack.push({ id: start[1], name });
      } else if (/^spotify:end-group:/.test(uri)) stack.pop();
      else if (idOf(uri, 'playlist')) {
        const m = get(c, 'metaItems', i) || {};
        playlists.push({ uri, name: get(m, 'attributes', 'name') || null, length: typeof m.length === 'number' ? m.length : null,
          owner: m.ownerUsername || null, status: m.statusCode || 200, folders: stack.map((f) => f.name) });
      }
    });
    return { total: json.length, returned: c.items.length, pos: c.pos || 0, truncated: !!c.truncated, playlists };
  }

  /** spclient metadata/4/track [SOURCE] */
  function parseIsrc(json) {
    const hit = (get(json, 'external_id') || []).find((x) => String(x.type).toLowerCase() === 'isrc');
    return hit ? hit.id : null;
  }

  // ---------- persisted-query hashes ----------
  /** Pull {operation: hash} out of player bundle text. First form is byte-exact from a Dec 2026 bundle; second covers object literals. */
  function extractHashes(text, ops) {
    const found = {}, list = (ops || OPS).join('|');
    const forms = [
      new RegExp(`["'](${list})["']\\s*,\\s*["'](?:query|mutation)["']\\s*,\\s*["']([0-9a-f]{64})["']`, 'g'),
      new RegExp(`(?:operationName|name)\\s*:\\s*["'](${list})["'][^{}]{0,160}?(?:sha256Hash|hash)\\s*:\\s*["']([0-9a-f]{64})["']`, 'g'),
    ];
    for (const re of forms) for (let m; (m = re.exec(text));) if (!found[m[1]]) found[m[1]] = m[2];
    return found;
  }

  /** Read the page's own bundles: scripts already loaded, then the chunk list in the service worker file. */
  async function discoverHashes({ fetch, urls = [], serviceWorkerUrl = 'https://open.spotify.com/service-worker.js', ops = OPS, maxChunks = 80 }) {
    const found = {}, tried = new Set();
    const done = () => ops.every((o) => found[o]);
    const text = async (u) => { try { const r = await fetch(u); return r.ok ? await r.text() : ''; } catch (_) { return ''; } };
    const scan = async (list) => {
      for (const u of list) {
        if (done() || tried.size >= maxChunks) return;
        if (tried.has(u) || !/^https:\/\/open\.spotifycdn\.com\/cdn\/build\/[^?]+\.js$/.test(u)) continue;
        tried.add(u);
        const got = extractHashes(await text(u), ops);
        for (const k in got) if (!found[k]) found[k] = got[k];
      }
    };
    const mainFirst = (a, b) => /web-player\.[0-9a-f]+\.js/.test(b) - /web-player\.[0-9a-f]+\.js/.test(a);
    await scan([...urls].sort(mainFirst));
    if (!done() && serviceWorkerUrl) {
      const sw = await text(serviceWorkerUrl);
      await scan([...new Set(sw.match(/https:\/\/open\.spotifycdn\.com\/cdn\/build\/[^"'\s]+?\.js/g) || [])].sort(mainFirst));
    }
    return found;
  }

  const pageScriptUrls = (win) => [...new Set([
    ...[...win.document.scripts].map((s) => s.src),
    ...win.performance.getEntriesByType('resource').map((e) => e.name),
  ].filter((u) => /open\.spotifycdn\.com\/cdn\/build\/.*\.js$/.test(u)))];

  // ---------- observing the page's own requests ----------
  /** Install at document-start in the page's own (MAIN) world. Keeps the credentials in memory only. */
  function installHook(win) {
    const session = { headers: {}, ops: {}, anonymous: null, seenAt: 0, waiters: [] };
    const isSpotify = (u) => { try { return /(^|\.)spotify\.com$/.test(new URL(u, win.location.href).hostname); } catch (_) { return false; } };
    const note = (url, headers, body) => {
      if (!isSpotify(url)) return;
      for (const k of HEADERS) { const v = headers(k); if (v) session.headers[k] = v; }
      if (/\/pathfinder\/v\d+\/query/.test(url)) {
        try {
          const q = new URL(url).searchParams;
          const j = body ? JSON.parse(body) : { operationName: q.get('operationName'), variables: JSON.parse(q.get('variables') || '{}'), extensions: JSON.parse(q.get('extensions') || '{}') };
          for (const one of Array.isArray(j) ? j : [j]) {
            const hash = get(one, 'extensions', 'persistedQuery', 'sha256Hash');
            if (one.operationName && /^[0-9a-f]{64}$/.test(hash || '')) session.ops[one.operationName] = { hash, variables: one.variables || {} };
          }
        } catch (_) { /* not JSON: ignore */ }
      }
      if (session.headers.authorization) { session.seenAt = Date.now(); session.waiters.splice(0).forEach((f) => f(session)); }
    };
    const realFetch = win.fetch;
    win.fetch = function (input, init) {
      try {
        // Read a Request in place. `new Request(input)` would use up the body the page is about to send.
        const req = input instanceof win.Request ? input : null;
        const url = new URL(req ? req.url : String(input), win.location.href).href;
        const h = new win.Headers(get(init, 'headers') || (req ? req.headers : undefined));
        const body = get(init, 'body');
        note(url, (k) => h.get(k), typeof body === 'string' ? body : null);
        if (req && body == null && req.method === 'POST' && /\/pathfinder\//.test(url)) {
          req.clone().text().then((t) => note(url, (k) => h.get(k), t)).catch(() => {});
        }
      } catch (_) { /* never break the page */ }
      const out = realFetch.apply(this, arguments);
      const url = typeof input === 'string' ? input : get(input, 'url') || String(input);
      if (/\/api\/token(\?|$)/.test(url)) {
        out.then((r) => r.clone().json()).then((t) => {
          if (typeof t.isAnonymous === 'boolean') session.anonymous = t.isAnonymous;
          if (t.accessToken) note('https://open.spotify.com/', (k) => (k === 'authorization' ? 'Bearer ' + t.accessToken : null), null);
        }).catch(() => {});
      }
      return out;
    };
    const X = win.XMLHttpRequest.prototype, open = X.open, set = X.setRequestHeader, send = X.send, meta = new WeakMap();
    X.open = function (m, url) { meta.set(this, { url: String(url), h: {} }); return open.apply(this, arguments); };
    X.setRequestHeader = function (k, v) { const x = meta.get(this); if (x) x.h[String(k).toLowerCase()] = v; return set.apply(this, arguments); };
    X.send = function (body) {
      const x = meta.get(this);
      try { if (x) note(new URL(x.url, win.location.href).href, (k) => x.h[k], typeof body === 'string' ? body : null); } catch (_) { /* ignore */ }
      return send.apply(this, arguments);
    };
    session.fetch = realFetch.bind(win); // our own calls bypass the hook
    session.ready = (ms = 30000) => (session.headers.authorization ? Promise.resolve(session) : new Promise((ok, no) => {
      const t = win.setTimeout(() => no(new ReaderError('no-token', 'the player sent no token: not signed in, or the hook was installed too late')), ms);
      session.waiters.push((s) => { win.clearTimeout(t); ok(s); });
    }));
    return session;
  }

  // ---------- requests ----------
  /** @param o.fetch injectable; @param o.session {headers, ops}; @param o.discover async()=>{op:hash}; @param o.refresh async()=>void, renews session.headers */
  function createReader(o) {
    const session = o.session, sleep = o.sleep || ((ms) => new Promise((r) => setTimeout(r, ms)));
    const pinned = o.pinned || PINNED, gap = o.gapMs == null ? 250 : o.gapMs, dead = new Set();
    let discovered = null;

    async function send(url, init, tries = 4) {
      let refreshed = false;
      for (let attempt = 0; ; attempt++) {
        const headers = Object.assign({ accept: 'application/json' }, session.headers, init.headers);
        let r;
        try { r = await o.fetch(url, Object.assign({}, init, { headers })); } catch (e) {
          if (attempt >= tries) throw new ReaderError('network', String(e && e.message));
          await sleep(1000 * 2 ** attempt); continue;
        }
        if (r.status === 401) {
          if (refreshed || !o.refresh) throw new ReaderError('auth', 'token refused');
          refreshed = true; await o.refresh(); continue;
        }
        if (r.status === 429 || r.status >= 500) {
          if (attempt >= tries) throw new ReaderError(r.status === 429 ? 'rate-limited' : 'server', 'HTTP ' + r.status);
          const ra = Number(r.headers && r.headers.get && r.headers.get('retry-after')); // may be hidden by CORS
          if (ra > 120) throw new ReaderError('rate-limited', 'asked to wait ' + ra + ' s');
          await sleep(ra > 0 ? ra * 1000 : 2000 * 2 ** attempt); continue;
        }
        return r;
      }
    }

    async function candidates(op) {
      const aliases = op === 'fetchPlaylist' ? ['fetchPlaylist', 'fetchPlaylistContents', 'fetchPlaylistMetadata'] : [op]; // these share one hash
      const seen = aliases.map((a) => get(session, 'ops', a, 'hash')).filter(Boolean);
      const live = () => [...seen, ...aliases.map((a) => get(discovered, a))].filter((h) => h && !dead.has(op + h));
      if (!live().length && !discovered) discovered = (o.discover ? await o.discover() : {}) || {};
      return [...new Set([...live(), ...(pinned[op] || []).filter((h) => !dead.has(op + h))])];
    }

    async function gql(op, variables) {
      for (;;) {
        const hash = (await candidates(op))[0];
        if (!hash) throw new ReaderError('no-hash', 'no working query hash for ' + op);
        // Unknown variables the player itself sent are kept; ours win. Guards against a newly required variable.
        const vars = Object.assign({}, get(session, 'ops', op, 'variables'), variables);
        const r = await send(GQL, { method: 'POST', headers: { 'content-type': 'application/json;charset=UTF-8' },
          body: JSON.stringify({ variables: vars, operationName: op, extensions: { persistedQuery: { version: 1, sha256Hash: hash } } }) });
        const text = await r.text();
        let json = null; try { json = JSON.parse(text); } catch (_) { /* handled below */ }
        const msg = (get(json, 'errors') || []).map((e) => e.message).join('; ');
        if (r.status === 412 || /PersistedQueryNotFound|Invalid query hash/i.test(msg || text.slice(0, 300))) { dead.add(op + hash); continue; }
        if (!r.ok || !json) throw new ReaderError('http', `${op}: HTTP ${r.status} ${text.slice(0, 160)}`);
        if (/not authorized/i.test(msg)) throw new ReaderError('auth', 'signed out: the token is anonymous');
        if (msg && !json.data) throw new ReaderError('graphql', op + ': ' + msg);
        return json;
      }
    }

    /** Generic offset pager. Advances by RAW rows, never by parsed ones. totalCount is used as a check, not as the only stop. */
    async function readPages(fetchPage, limit, opt) {
      const rows = []; let offset = get(opt, 'offset') || 0, total = null, first = null, lastKey = null, revision;
      for (;;) {
        const p = await fetchPage(offset, limit);
        if (!first) { first = p; revision = p.revision; }
        if (p.revision !== revision) throw new ReaderError('changed', 'edited while being read');
        if (p.total != null) total = Math.max(total || 0, p.total);
        if (!p.raw) break;
        const key = JSON.stringify([p.rows[0].uid, p.rows[0].uri, p.rows[p.raw - 1].uid, p.rows[p.raw - 1].uri, p.raw]);
        // Same page twice = the offset was ignored. Only decidable when rows have a uid or the page is > 1 row.
        if (key === lastKey && p.raw > 1) throw new ReaderError('no-progress', 'offset ignored at ' + offset);
        lastKey = key;
        p.rows.forEach((r, i) => { r.position = offset + i; rows.push(r); });
        offset += p.raw;
        if (get(opt, 'onPage')) await opt.onPage({ offset, total, rows: p.rows });
        if (total != null ? offset >= total && p.raw < limit : p.raw < limit) break;
        if (total != null && offset >= total && !get(opt, 'distrustTotal')) break;
        await sleep(gap);
      }
      return Object.assign({}, first, { rows, raw: offset - (get(opt, 'offset') || 0), total, complete: total == null ? null : offset >= total });
    }

    const libraryVars = (flat) => (offset, limit) => gql('libraryV3', { filters: ['Playlists'], order: null, textFilter: '',
      features: ['LIKED_SONGS', 'YOUR_EPISODES_V2', 'PRERELEASES', 'PRERELEASES_V2', 'CLIPS', 'EVENTS'], limit, offset,
      flatten: flat, expandedFolders: [], folderUri: null, includeFoldersWhenFlattening: false }).then(parseLibraryPage);

    const reader = {
      gql, readPages,
      /** Every playlist, those inside folders included (flatten:true lists them; flatten:false hides them). */
      async library() {
        const r = await readPages(libraryVars(true), 50);
        const seen = new Set();
        const playlists = r.rows.filter((x) => x.type === 'playlist' && !seen.has(x.uri) && seen.add(x.uri));
        return { playlists, liked: r.rows.find((x) => x.type === 'liked') || null, folders: r.rows.filter((x) => x.type === 'folder').length,
          skipped: r.rows.filter((x) => x.type === 'other'), total: r.total, complete: r.complete };
      },
      /** Whole playlist; a revision change part-way restarts it once. */
      async playlist(uri, opt) {
        const run = () => readPages((offset, limit) => gql('fetchPlaylist', { uri, offset, limit, enableWatchFeedEntrypoint: false }).then(parsePlaylistPage), get(opt, 'limit') || 100, opt);
        try { return await run(); } catch (e) { if (e.code !== 'changed') throw e; return run(); }
      },
      liked: (opt) => readPages((offset, limit) => gql('fetchLibraryTracks', { offset, limit }).then(parseLikedPage), get(opt, 'limit') || 50, Object.assign({ distrustTotal: true }, opt)),
      async profile() {
        const me = get(await gql('profileAttributes', {}), 'data', 'me');
        if (me === null) throw new ReaderError('auth', 'signed out: no profile');
        const p = get(me, 'profile') || {};
        return { username: p.username || (/^spotify:user:(.+)$/.exec(p.uri || '') || [])[1] || null, name: p.name || null };
      },
      async username() { return (await reader.profile()).username; },
      /** Second, independent list of playlists; use to double-check library(). */
      async rootlist(username) {
        const r = await send(`${SPCLIENT}/playlist/v2/user/${encodeURIComponent(username)}/rootlist?decorate=revision,length,attributes,timestamp,owner,capabilities,status_code`, { method: 'GET' }, 1); // optional extra: do not insist
        if (!r.ok) throw new ReaderError('http', 'rootlist: HTTP ' + r.status);
        return parseRootlist(await r.json());
      },
      async isrc(trackId) {
        const r = await send(`${SPCLIENT}/metadata/4/track/${idToGid(trackId)}?market=from_token`, { method: 'GET' });
        return r.ok ? parseIsrc(await r.json()) : null;
      },
      /** Resumable: pass the uris already saved in `done`; every finished list is handed to `save` before the next one starts. */
      async readAll({ done = new Set(), save, log = () => {} }) {
        const lib = await reader.library(), failed = [];
        const jobs = [{ uri: 'spotify:collection:tracks', name: 'Liked Songs', liked: true }, ...lib.playlists];
        for (const j of jobs) {
          if (done.has(j.uri)) continue;
          try {
            const r = await (j.liked ? reader.liked() : reader.playlist(j.uri));
            if (j.liked && lib.liked && lib.liked.count != null && r.raw < lib.liked.count) r.complete = false;
            await save({ uri: j.uri, name: j.name, description: j.description || '', owner: j.owner || null, format: j.format || '', complete: r.complete, tracks: r.rows });
            log(`${j.name}: ${r.rows.length}`);
          } catch (e) {
            if (['auth', 'rate-limited', 'no-hash'].includes(e.code)) throw e; // pointless to go on; resume later
            failed.push({ uri: j.uri, name: j.name, code: e.code || 'error', message: e.message });
          }
        }
        return { playlists: lib.playlists.length, libraryComplete: lib.complete, failed };
      },
    };
    return reader;
  }

  // ---------- for the Android app ----------
  /**
   * The app cannot await a promise in the page, so it starts one job, polls it, then takes the rows in chunks.
   * Waits run on the clock the app passes to poll(): hidden pages slow their own timers. Errors carry a code only, never page text.
   */
  function createPageApi(win) {
    const session = installHook(win); let beat = 0, sleepers = [], job = null;
    const fetch = (u, i) => { beat++; return session.fetch(u, i); };
    const reader = createReader({ fetch, session, sleep: (ms) => new Promise((ok) => sleepers.push({ ms, due: null, ok })),
      discover: () => discoverHashes({ fetch, urls: pageScriptUrls(win) }) });
    const optional = (p) => p.catch((e) => { if (e.code === 'auth' || e.code === 'rate-limited') throw e; return null; });
    const work = {
      profile: async () => ({ info: await reader.profile(), rows: [] }),
      async lists() {
        const me = get(await optional(reader.profile()), 'username');
        const lib = await reader.library();
        // Counts are only in the second list. It also covers a playlist the first one left out.
        const root = me ? await reader.rootlist(me).catch(() => null) : null;
        const extra = new Map((root ? root.playlists : []).filter((p) => p.status === 200).map((p) => [p.uri, p]));
        const row = (uri, name, owner, editable, cover) => {
          const x = extra.get(uri) || {}; extra.delete(uri);
          return { ...(cover && { p: cover }), u: uri, n: name || x.name || '', c: x.length == null ? null : x.length, o: me && (owner || x.owner) ? (owner || x.owner) === me : editable !== false };
        };
        const rows = lib.playlists.map((p) => row(p.uri, p.name, p.owner, p.editable, p.cover));
        for (const p of [...extra.values()]) if (p.name) rows.push(row(p.uri, p.name, p.owner, null));
        return { info: { liked: lib.liked ? lib.liked.count : null, complete: lib.complete !== false }, rows };
      },
      async tracks(uri) {
        const mine = job, opt = { onPage: (p) => { mine.read = p.offset; mine.total = p.total; } };
        const r = await (uri === 'spotify:collection:tracks' ? reader.liked(opt) : reader.playlist(uri, opt));
        return { info: { raw: r.raw, total: r.total, complete: r.complete === true },
          rows: r.rows.map((t) => ({ k: t.kind, u: t.uri, t: t.title, a: t.artists, i: t.artistIds, l: t.album, ...(t.cover && { p: t.cover }), d: t.durationMs, e: t.explicit, w: t.addedAt })) };
      },
    };
    return {
      state: () => ({ token: !!session.headers.authorization, anonymous: session.anonymous }),
      start(what, arg) {
        const mine = job = { state: 'run', read: 0, total: null, info: null, code: null, rows: [] };
        work[what](arg).then((r) => Object.assign(mine, r, { state: 'ok' }), (e) => Object.assign(mine, { state: 'error', code: String((e && e.code) || 'error') }));
        return true;
      },
      poll(now) {
        sleepers = sleepers.filter((s) => { if (s.due == null) s.due = now + s.ms; if (now < s.due) return true; s.ok(); return false; });
        return job && { state: job.state, code: job.code, read: job.read, total: job.total, info: job.info, size: job.rows.length, beat, waiting: sleepers.length > 0 };
      },
      take: (from, n) => job.rows.slice(from, from + n),
    };
  }

  // ---------- last resort: visible rows ----------
  /** One visible track row -> record. Selectors as used by a maintained userscript [SOURCE]; not checked against the live page. */
  function parseRowElement(row) {
    const link = row.querySelector('a[data-testid="internal-track-link"], a[href*="/track/"]');
    const id = link && (/\/track\/([0-9A-Za-z]{22})/.exec(link.getAttribute('href') || '') || [])[1];
    if (!id) return null;
    const text = (el) => (el ? el.textContent.trim() : '');
    const time = (text(row).match(/\b(?:\d{1,2}:)?\d{1,2}:\d{2}(?!\d)/g) || []).pop();
    return { kind: 'track', uri: 'spotify:track:' + id, id, title: text(link), album: text(row.querySelector('a[href*="/album/"]')) || null,
      artists: [...new Set([...row.querySelectorAll('a[href*="/artist/"]')].map(text).filter(Boolean))],
      durationMs: time ? time.split(':').reduce((s, x) => s * 60 + Number(x), 0) * 1000 : null,
      position: Number((row.closest('[aria-rowindex]') || row).getAttribute('aria-rowindex')) - 2 };
  }

  /** Scroll a virtual list and collect rows by aria-rowindex. `complete` is false when an index was never seen. */
  async function readVisibleList(doc, scroller, { stepMs = 250, stall = 12 } = {}) {
    const grid = doc.querySelector('[role="grid"][aria-rowcount]');
    const want = grid ? Number(grid.getAttribute('aria-rowcount')) - 1 : null; // header row counted
    const got = new Map(); let idle = 0;
    scroller.scrollTop = 0;
    while (idle < stall && (want == null || got.size < want)) {
      const before = got.size, top = scroller.scrollTop;
      doc.querySelectorAll('[data-testid="tracklist-row"]').forEach((r) => { const t = parseRowElement(r); if (t) got.set(t.position, t); });
      scroller.scrollTop = top + Math.floor(scroller.clientHeight * 0.6);
      await new Promise((r) => setTimeout(r, stepMs));
      idle = got.size === before && scroller.scrollTop === top ? idle + 1 : 0;
    }
    return { total: want, complete: want != null && got.size === want, rows: [...got.values()].sort((a, b) => a.position - b.position) };
  }

  return { installHook, createReader, createPageApi, discoverHashes, extractHashes, pageScriptUrls, parseTrack, parsePlaylistPage, parseLikedPage,
    parseLibraryPage, parseRootlist, parseIsrc, idToGid, parseRowElement, readVisibleList, ReaderError, PINNED, GQL };
});
