// ==UserScript==
// @name         Cratehop
// @namespace    cratehop
// @version      1.1.0
// @description  Brings your Spotify playlists into YouTube Music. Only adds songs, never removes yours.
// @match        https://music.youtube.com/*
// @run-at       document-idle
// @inject-into  auto
// @noframes
// @grant        none
// ==/UserScript==
(function () {
const defs = {}, cache = {};
function load(n) { if (!cache[n]) { const m = cache[n] = { exports: {} }; defs[n](m, m.exports, load); } return cache[n].exports; }
defs["./parse-export.js"] = function (module, exports, require) {
'use strict';
/*
 * Reads Spotify's "Account data" package (spotify.com/account/privacy) after unzipping.
 * No dependencies; runs in node >= 16 and in any current browser.
 *
 * parseExport(input) -> {
 *   playlists: [{ name, description, tracks: [{ title, artists[], album, durationMs|null, uri|null }] }],
 *   liked:     [{ title, artists[], album, durationMs|null, uri|null }],
 *   skipped:   [{ list, reason, title, uri }],   // rows that are not songs, or songs we cannot name
 *   warnings:  [string]                          // files or playlists that were unreadable
 * }
 *
 * input may be: one parsed JSON object; an array of them; { "Playlist1.json": <json>, ... };
 * [{ name, data }]; and wherever a JSON value is expected, JSON text or UTF-8 bytes also work.
 *
 * Files are recognised by their keys, not their names, so renamed files ("Playlist1 (1).json") are fine.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.SpotifyExport = api;
})(typeof self !== 'undefined' ? self : this, function () {
  const isObj = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);

  /** A trimmed string with control characters removed, or ''. Numbers are accepted: a song can be called 1999. */
  function text(v) {
    if (typeof v === 'number' && Number.isFinite(v)) v = String(v);
    if (typeof v !== 'string') return '';
    return v.replace(/[\u0000-\u001f\u007f\u200b\ufeff]+/g, ' ').replace(/ {2,}/g, ' ').trim();
  }

  function first(obj, keys) {
    for (const k of keys) {
      const t = text(obj[k]);
      if (t) return t;
    }
    return '';
  }

  const ENTITIES = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ' };
  /** Playlist descriptions (only those, in every sample seen) come HTML-escaped: "R&amp;B", "it&#x27;s". */
  function unescapeHtml(s) {
    return s.replace(/&(#x[0-9a-f]{1,6}|#[0-9]{1,7}|[a-z]{2,6});/gi, (whole, e) => {
      if (e[0] !== '#') return ENTITIES[e.toLowerCase()] || whole;
      const n = /^#x/i.test(e) ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
      return n > 0 && n <= 0x10ffff && !(n >= 0xd800 && n <= 0xdfff) ? String.fromCodePoint(n) : whole;
    });
  }

  /** Canonical "spotify:<kind>:<id>" from a URI or an open.spotify.com link, or null. */
  function spotifyUri(v) {
    const s = text(v);
    const m =
      /^spotify:(track|episode|show|chapter|audiobook):([A-Za-z0-9]{22})$/.exec(s) ||
      /^https?:\/\/open\.spotify\.com\/(?:intl-[a-z-]+\/)?(track|episode|show|chapter|audiobook)\/([A-Za-z0-9]{22})(?:[/?#]|$)/.exec(s);
    return m ? `spotify:${m[1]}:${m[2]}` : null;
  }

  /** spotify:local:<artist>:<album>:<title>:<seconds>, form-encoded ("+" is a space). Album or artist may be empty. */
  function parseLocalUri(v) {
    const uri = text(v);
    if (!uri.startsWith('spotify:local:')) return null;
    const parts = uri.slice('spotify:local:'.length).split(':').map((p) => {
      const spaced = p.replace(/\+/g, ' ');
      try { return text(decodeURIComponent(spaced)); } catch { return text(spaced); }
    });
    if (parts.length !== 4) return null;
    const [artist, album, title, secs] = parts;
    const s = /^\d+$/.test(secs) ? Number(secs) : 0;
    return { title, artists: artist ? [artist] : [], album, durationMs: s > 0 ? s * 1000 : null, uri };
  }

  /**
   * One song. artistName is ONE artist (the main one) and may itself contain commas or "&"
   * ("Tyler, The Creator", "Earth, Wind & Fire"), so it is never split.
   */
  function toTrack(t) {
    const rawUri = first(t, ['trackUri', 'uri', 'track_uri', 'url']);
    if (rawUri.startsWith('spotify:local:')) {
      const local = parseLocalUri(rawUri);
      if (local) return local;
    }
    const listed = Array.isArray(t.artists)
      ? t.artists.map((a) => (isObj(a) ? text(a.name) : text(a))).filter(Boolean)
      : [];
    const artist = first(t, ['artistName', 'artist']);
    const ms = Number(t.durationMs ?? t.duration_ms); // never present in Spotify's own file; other tools add it
    return {
      title: first(t, ['trackName', 'track', 'name', 'title']),
      artists: listed.length ? listed : artist ? [artist] : [],
      album: first(t, ['albumName', 'album']),
      durationMs: Number.isFinite(ms) && ms > 0 ? Math.round(ms) : null,
      uri: spotifyUri(rawUri) || (rawUri.startsWith('spotify:local:') ? rawUri : null),
    };
  }

  /** Playlist row -> { track } or { skip: {reason,title,uri} }. Null keys and absent keys both occur in real files. */
  function readRow(row) {
    if (!isObj(row)) return { skip: { reason: 'malformed', title: '', uri: null } };

    if (isObj(row.episode)) {
      const e = row.episode;
      return { skip: { reason: 'podcast', title: [first(e, ['showName', 'show']), first(e, ['episodeName', 'name'])].filter(Boolean).join(' - '), uri: spotifyUri(e.episodeUri ?? e.uri) } };
    }
    if (isObj(row.audiobook)) {
      const b = row.audiobook;
      return { skip: { reason: 'audiobook', title: first(b, ['audiobookName', 'chapterName', 'name']), uri: spotifyUri(b.audiobookUri ?? b.uri) } };
    }

    let t = null;
    if (isObj(row.track)) t = toTrack(row.track);
    else if (isObj(row.localTrack)) t = toTrack(row.localTrack);
    else if (typeof row.localTrack === 'string') t = toTrack({ uri: row.localTrack });
    else if ('trackName' in row || 'trackUri' in row || 'artist' in row || typeof row.track === 'string') t = toTrack(row); // flat rows

    if (!t) return { skip: { reason: 'blank', title: '', uri: null } };
    if (t.uri && !/^spotify:(track|local):/.test(t.uri)) {
      return { skip: { reason: 'podcast', title: t.title, uri: t.uri } };
    }
    // A song without a title cannot be searched for. It is reported with its link rather than dropped.
    if (!t.title) return { skip: { reason: t.uri ? 'untitled' : 'blank', title: '', uri: t.uri } };
    return { track: t };
  }

  function readRows(rows, listName, out) {
    const tracks = [];
    for (const row of rows) {
      const r = readRow(row);
      if (r.track) tracks.push(r.track);
      else out.skipped.push({ list: listName, ...r.skip });
    }
    return tracks;
  }

  function readPlaylists(list, file, out) {
    list.forEach((p, i) => {
      if (!isObj(p)) {
        out.warnings.push(`${file}: playlist entry ${i + 1} is not readable`);
        return;
      }
      const name = first(p, ['name', 'playlistName', 'title']) || 'Untitled playlist';
      const rows = [p.items, p.tracks].find(Array.isArray);
      if (!rows && (p.items ?? p.tracks) != null) out.warnings.push(`${file}: songs of "${name}" are not readable`);
      out.playlists.push({
        name,
        description: text(unescapeHtml(text(p.description))),
        tracks: readRows(rows || [], name, out),
      });
    });
  }

  function decode(v) {
    if (typeof v === 'string') return JSON.parse(v.replace(/^\uFEFF/, ''));
    if (v instanceof ArrayBuffer || ArrayBuffer.isView(v)) return JSON.parse(new TextDecoder('utf-8').decode(v).replace(/^\uFEFF/, ''));
    return v;
  }

  // YourLibrary rows are {artist, album, track, uri}. Streaming history rows use trackName/artistName and must not match.
  const looksLikeSongs = (a) => a.some((r) => isObj(r) && 'track' in r && 'artist' in r);
  const isPlaylistFile = (v) => isObj(v) && 'playlists' in v;
  const isLibraryFile = (v) => isObj(v) && !('playlists' in v) && ['tracks', 'albums', 'artists', 'shows', 'bannedTracks'].some((k) => Array.isArray(v[k]));

  /** Any accepted input -> [{ name, data }] in reading order. */
  function toFiles(input) {
    const wrap = (data, i) => ({ name: `file ${i + 1}`, data });
    const known = (v) => isPlaylistFile(v) || isLibraryFile(v) || typeof v === 'string' || v instanceof ArrayBuffer || ArrayBuffer.isView(v);
    let files;
    if (input == null) files = [];
    else if (known(input)) files = [wrap(input, 0)];
    else if (Array.isArray(input)) {
      if (looksLikeSongs(input)) files = [wrap(input, 0)];
      else files = input.map((f, i) => (isObj(f) && !known(f) && 'data' in f ? { name: text(f.name) || `file ${i + 1}`, data: f.data } : wrap(f, i)));
    } else if (isObj(input)) files = Object.keys(input).map((name) => ({ name, data: input[name] }));
    else files = [wrap(input, 0)];

    // Playlist2 before Playlist10. Files without a number keep the order given.
    const num = (n) => { const m = /playlist\D{0,2}(\d+)[^/]*\.json$/i.exec(n); return m ? Number(m[1]) : 0; };
    return files.map((f, i) => ({ ...f, i })).sort((a, b) => num(a.name) - num(b.name) || a.i - b.i);
  }

  function parseExport(input) {
    const out = { playlists: [], liked: [], skipped: [], warnings: [] };
    for (const { name, data } of toFiles(input)) {
      let json;
      try { json = decode(data); } catch { out.warnings.push(`${name}: not valid JSON (cut off or damaged?)`); continue; }

      if (isPlaylistFile(json)) {
        if (Array.isArray(json.playlists)) readPlaylists(json.playlists, name, out);
        else if (json.playlists != null) out.warnings.push(`${name}: "playlists" is not a list`);
      } else if (isLibraryFile(json)) {
        if (Array.isArray(json.tracks)) out.liked.push(...readRows(json.tracks, 'Liked Songs', out));
      } else if (Array.isArray(json) && looksLikeSongs(json)) {
        out.liked.push(...readRows(json, 'Liked Songs', out)); // YourLibrary.json saved as a bare list of songs
      } else if (/playlist|yourlibrary/i.test(name) || /^file \d+$/.test(name)) {
        out.warnings.push(`${name}: not a Spotify playlist or library file`);
      } // other files of the package (Userdata.json, StreamingHistory...) are ignored on purpose
    }
    return out;
  }

  return { parseExport, parseLocalUri, spotifyUri, unescapeHtml };
});

};
defs["./source.js"] = function (module, exports, require) {
'use strict';
/* Reads the file the person picks: an Exportify ZIP or CSV, or Spotify's own account-data ZIP/JSON. */
const SpotifyExport = require('./parse-export.js');

async function unzip(bytes) {
  const v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength), files = [];
  let e = bytes.length - 22;
  while (e >= 0 && v.getUint32(e, true) !== 0x06054b50) e--;
  if (e < 0) throw new Error('This ZIP file is damaged or incomplete. Please export it again.');
  let p = v.getUint32(e + 16, true);
  for (let n = v.getUint16(e + 10, true); n > 0; n--) {
    if (v.getUint32(p, true) !== 0x02014b50) throw new Error('This ZIP file is damaged. Please export it again.');
    const method = v.getUint16(p + 10, true), size = v.getUint32(p + 20, true), nameLen = v.getUint16(p + 28, true);
    const name = new TextDecoder().decode(bytes.subarray(p + 46, p + 46 + nameLen)), at = v.getUint32(p + 42, true);
    p += 46 + nameLen + v.getUint16(p + 30, true) + v.getUint16(p + 32, true);
    if (!/\.(csv|json)$/i.test(name) || /(^|\/)(\._|__MACOSX)/.test(name)) continue;
    const start = at + 30 + v.getUint16(at + 26, true) + v.getUint16(at + 28, true), raw = bytes.subarray(start, start + size);
    let data = raw;
    if (method === 8) data = new Uint8Array(await new Response(new Blob([raw]).stream().pipeThrough(new DecompressionStream('deflate-raw'))).arrayBuffer());
    else if (method !== 0) throw new Error('This ZIP uses a compression type I cannot read.');
    files.push({ name: name.split('/').pop(), text: new TextDecoder().decode(data) });
  }
  return files;
}

function csvRows(text) {
  const rows = []; let row = [], cell = '', q = false;
  text = text.replace(/^\ufeff/, '');
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (q) { if (c !== '"') cell += c; else if (text[i + 1] === '"') { cell += '"'; i++; } else q = false; }
    else if (c === '"') q = true;
    else if (c === ',') { row.push(cell); cell = ''; }
    else if (c === '\n') { row.push(cell.replace(/\r$/, '')); rows.push(row); row = []; cell = ''; }
    else cell += c;
  }
  if (cell || row.length) { row.push(cell); rows.push(row); }
  return rows.filter(r => r.length > 1 || r[0]);
}

function hash(s) { let a = 0x811c9dc5, b = 5381; for (const c of s) { const x = c.codePointAt(0); a = Math.imul(a ^ x, 0x01000193) >>> 0; b = (Math.imul(b, 33) + x) >>> 0; } return a.toString(36) + 'z' + b.toString(36); }

/** One Exportify CSV = one playlist. The file name is the only place its name is stored. */
function parseCsv(file) {
  const rows = csvRows(file.text), head = rows.shift() || [];
  const col = re => head.findIndex(h => re.test(h.trim()));
  let c = { uri: col(/^(track|spotify) ?(uri|id)$/i), title: col(/^(track name|title)$/i), artists: col(/^artist name/i), album: col(/^album name$/i), ms: col(/duration/i), isrc: col(/^isrc$/i), explicit: col(/^explicit$/i) };
  const wide = head.length === 19 || col(/^artist uri/i) >= 0;            // exportify.app: headers may be translated, order is fixed
  if (c.title < 0 && wide) c = { uri: 0, title: 1, artists: 3, album: 5, ms: 12, explicit: 14, isrc: 16 };
  if (c.title < 0 || c.artists < 0) return null;
  const tracks = [], skipped = [];
  for (const r of rows) {
    const at = i => (i >= 0 ? (r[i] || '').trim() : ''), uri = at(c.uri), title = at(c.title), a = at(c.artists);
    if (/^spotify:album:/.test(uri)) return null;                          // list of saved albums, not a playlist
    if (!title || title === 'undefined' || /^spotify:episode:/.test(uri)) { skipped.push(title || '(removed song)'); continue; }
    const artists = (wide ? a.split(/(?<!\\), /).map(x => x.replace(/\\,/g, ',')) : a.split(';')).map(x => x.trim()).filter(Boolean);
    const ms = Number(at(c.ms));
    tracks.push({ uri: uri || null, title, artists, album: at(c.album), durationMs: ms > 0 ? ms : null, isrc: at(c.isrc) || null, explicit: /^true$/i.test(at(c.explicit)) });
  }
  const base = file.name.replace(/\.csv$/i, ''), liked = /^liked([_ ]songs)?$/i.test(base);
  return { id: hash('csv:' + base), name: liked ? 'Liked Songs' : base.replace(/_/g, ' ').replace(/\s+/g, ' ').trim(), kind: liked ? 'liked' : undefined, savedAlbums: /^saved[_ ]albums$/i.test(base), tracks, skipped };
}

/** files: [{name, bytes}] -> playlists, in the shape pairing.js expects */
async function readFiles(files) {
  const all = [];
  for (const f of files) {
    const zip = f.bytes[0] === 0x50 && f.bytes[1] === 0x4b;
    if (zip) all.push(...await unzip(f.bytes)); else all.push({ name: f.name, text: new TextDecoder().decode(f.bytes) });
  }
  const lists = all.filter(f => /\.csv$/i.test(f.name)).map(parseCsv).filter(Boolean);
  const json = all.filter(f => /\.json$/i.test(f.name));
  if (json.length) {
    const r = SpotifyExport.parseExport(json.map(f => ({ name: f.name, data: f.text }))), seen = new Map();
    r.playlists.forEach(p => { const n = seen.get(p.name) || 0; seen.set(p.name, n + 1); lists.push({ id: hash('json:' + p.name + ':' + n), name: p.name, tracks: p.tracks, skipped: [] }); });
    if (r.liked.length) lists.push({ id: hash('csv:Liked_Songs'), name: 'Liked Songs', kind: 'liked', tracks: r.liked, skipped: [] });
  }
  if (!lists.length) throw new Error('I found no playlists in that file. Pick the ZIP that Exportify saved (usually spotify_playlists.zip).');
  return lists;
}
module.exports = { readFiles, unzip, csvRows, parseCsv };

};
defs["./ytm.js"] = function (module, exports, require) {
/*
 * ytm.js - small YouTube Music (WEB_REMIX) InnerTube client meant to run INSIDE the user's own signed-in
 * music.youtube.com page (WebView evaluateJavascript, userscript or extension main world). No dependencies.
 * The cookie value is only hashed in the page; it is never returned, logged or stored by this file.
 *
 * Evidence tags used in the comments (none of this could be run against the live site from the build container):
 *  [CAPTURE]  a real response with this shape was read (ytmusicapi tests/data, omarchy-solfa Nov 2026 captures,
 *             Metrolist captured rows, limusic / ytm-rs "trimmed captures")
 *  [SOURCE]   shape or behaviour read in the source of a maintained client, no capture seen
 *  [REPORTED] issue / PR text only
 *  [GUESS]    our own defensive choice
 */
(function (root, factory) {
  if (typeof module === "object" && module.exports) module.exports = factory()
  else root.YTM = factory()
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict"

  // ---------- tiny helpers ----------
  const dig = (o, ...path) => path.reduce((v, k) => (v == null ? undefined : v[k]), o)
  const arr = (v) => (Array.isArray(v) ? v : [])
  const text = (t) => (!t ? "" : typeof t.simpleText === "string" ? t.simpleText : arr(t.runs).map((r) => r.text || "").join(""))
  const stripVL = (id) => String(id || "").replace(/^VL/, "")
  const uniq = (a) => [...new Set(a)]
  function collect(node, key, out = []) {
    if (Array.isArray(node)) for (const v of node) collect(v, key, out)
    else if (node && typeof node === "object")
      for (const k in node) { if (k === key) out.push(node[k]); collect(node[k], key, out) }
    return out
  }
  function seconds(s) {
    return /^\d+(:\d{2}){1,2}$/.test(s || "") ? s.split(":").reduce((a, n) => a * 60 + Number(n), 0) : null
  }
  const firstNumber = (s) => { const m = /\d[\d.,\s\u00a0\u202f']*/.exec(s || ""); return m ? Number(m[0].replace(/\D/g, "")) : null }

  class YtmError extends Error {
    /** kind: signed-out | wrong-account | rate-limited | gated | needs-channel | not-settled | not-found | refused | uncertain | http | bad-shape */
    constructor(kind, message, extra = {}) { super(message); this.name = "YtmError"; this.kind = kind; Object.assign(this, extra) }
  }

  // ---------- (a) page config + auth ----------
  // Keys read from ytcfg. [SOURCE] omarchy-solfa agent.js (in-page), yt-dlp, YouTube.js.
  function configFrom(get) {
    const delegated = get("DELEGATED_SESSION_ID") || splitDatasync(get("DATASYNC_ID")).pageId || null
    return {
      context: get("INNERTUBE_CONTEXT") || null,
      apiKey: get("INNERTUBE_API_KEY") || null, // optional: requests work without it in current clients [SOURCE]
      clientName: String(get("INNERTUBE_CONTEXT_CLIENT_NAME") || 67),
      clientVersion: get("INNERTUBE_CLIENT_VERSION") || dig(get("INNERTUBE_CONTEXT"), "client", "clientVersion") || null,
      visitorData: get("VISITOR_DATA") || dig(get("INNERTUBE_CONTEXT"), "client", "visitorData") || null,
      loggedIn: get("LOGGED_IN") === true,
      sessionIndex: String(get("SESSION_INDEX") == null || get("SESSION_INDEX") === "" ? 0 : get("SESSION_INDEX")),
      pageId: delegated,
      datasyncId: get("DATASYNC_ID") || null,
    }
  }
  // DATASYNC_ID is "<delegated>||<user>" on a brand account and "<user>||" on the main one. [SOURCE: yt-dlp]
  function splitDatasync(id) {
    const [a, b] = String(id || "").split("||")
    return b ? { pageId: a, userId: b } : { pageId: null, userId: a || null }
  }
  function readPageConfig(win) {
    const y = win && win.ytcfg
    if (!y) throw new YtmError("bad-shape", "ytcfg is not visible: not on music.youtube.com, still loading, or not in the page's main world")
    return configFrom((k) => (typeof y.get === "function" ? y.get(k) : dig(y, "data_", k)))
  }
  // For an isolated world: read the ytcfg.set({...}) calls out of the page HTML. Regex as in ytmusicapi. [SOURCE]
  function configFromHtml(html) {
    const all = {}
    for (const m of String(html).matchAll(/ytcfg\.set\s*\(\s*({.+?})\s*\)\s*;/g)) { try { Object.assign(all, JSON.parse(m[1])) } catch (e) { /* not JSON */ } }
    return configFrom((k) => all[k])
  }
  function sapisidFrom(cookieString) {
    const c = {}
    for (const part of String(cookieString || "").split(/;\s*/)) { const i = part.indexOf("="); if (i > 0) c[part.slice(0, i)] = part.slice(i + 1) }
    return c.SAPISID || c["__Secure-3PAPISID"] || c["__Secure-1PAPISID"] || null
  }
  async function sha1Hex(s) {
    const d = await globalThis.crypto.subtle.digest("SHA-1", new TextEncoder().encode(s))
    return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("")
  }
  // "SAPISIDHASH <sec>_<sha1("<sec> <sapisid> <origin>")>". [SOURCE: ytmusicapi, agent.js, innertubex, yt-dlp]
  async function authorization(sapisid, origin, nowMs) {
    const t = Math.floor(nowMs / 1000)
    return `SAPISIDHASH ${t}_${await sha1Hex(`${t} ${sapisid} ${origin}`)}`
  }

  // ---------- continuations ----------
  // New shape: last row is a continuationItemRenderer. [CAPTURE: Metrolist header fixture; SOURCE: ytmusicapi]
  function tokenFromItem(item) {
    const ep = dig(item, "continuationItemRenderer", "continuationEndpoint")
    const direct = dig(ep, "continuationCommand", "token")
    if (direct) return direct
    for (const c of arr(dig(ep, "commandExecutorCommand", "commands")))
      if (dig(c, "continuationCommand", "request") === "CONTINUATION_REQUEST_TYPE_BROWSE") return c.continuationCommand.token
    return null
  }
  // Old shape: sibling continuations[]. [CAPTURE]
  function tokenFromHolder(h) {
    for (const c of arr(dig(h, "continuations"))) { const t = dig(c, "nextContinuationData", "continuation"); if (t) return t }
    return null
  }
  const nextToken = (holder, items) => tokenFromHolder(holder) || arr(items).map(tokenFromItem).filter(Boolean).pop() || null

  function appendedItems(data) {
    for (const k of ["onResponseReceivedActions", "onResponseReceivedCommands", "onResponseReceivedEndpoints"])
      for (const a of arr(data[k])) { const i = dig(a, "appendContinuationItemsAction", "continuationItems"); if (i) return i }
    return null
  }

  // ---------- (b) library ----------
  const NOT_USER_PLAYLIST = /^(LM$|SE$|LM:|MPRE|OLAK|RD|FE|MPSP|LP)/ // [SOURCE: Metrolist]
  function parseLibraryItem(item) {
    const card = item.musicTwoRowItemRenderer, row = item.musicResponsiveListItemRenderer // both [CAPTURE]
    const r = card || row
    const browseId = dig(r, "navigationEndpoint", "browseEndpoint", "browseId") || dig(r, "title", "runs", 0, "navigationEndpoint", "browseEndpoint", "browseId")
    if (!browseId || !browseId.startsWith("VL")) return null // "New playlist" tile and anything else
    const id = stripVL(browseId)
    const col = (i) => dig(row, "flexColumns", i, "musicResponsiveListItemFlexColumnRenderer", "text")
    const sub = arr(dig(card ? card.subtitle : col(1), "runs"))
    // Proof of ownership in the tile itself: an "Edit playlist" menu entry. [SOURCE: ytmusicapi Aug 2026 + its fixture]
    const editable = collect(r.menu, "playlistEditorEndpoint").some((e) => stripVL(e.playlistId) === id)
    const counted = sub.map((s) => s.text).filter((t) => /\d/.test(t || "") && t.trim() !== "•").pop()
    return {
      id, title: text(card ? card.title : col(0)), count: firstNumber(counted),
      owned: NOT_USER_PLAYLIST.test(id) ? false : editable ? true : null, // null = open the playlist to find out
    }
  }
  function parseLibrary(data) {
    const cont = dig(data, "continuationContents", "gridContinuation") || dig(data, "continuationContents", "sectionListContinuation")
    const grid = cont || collect(data, "gridRenderer")[0] || { items: appendedItems(data) }
    if (!grid.items && !grid.contents) {
      if (collect(data, "messageRenderer").length) return { playlists: [], next: null } // empty library [GUESS]
      throw new YtmError("bad-shape", "library page has no grid")
    }
    const items = arr(grid.items || grid.contents)
    return { playlists: items.map(parseLibraryItem).filter(Boolean), next: nextToken(grid, items) }
  }

  // ---------- (c) playlist ----------
  function pageTypeOf(run) {
    return dig(run, "navigationEndpoint", "browseEndpoint", "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType") || ""
  }
  const ARTIST = /_(ARTIST|USER_CHANNEL|UNKNOWN)$/, ALBUM = /_(ALBUM|AUDIOBOOK)$/
  const flexText = (r, i) => dig(r, "flexColumns", i, "musicResponsiveListItemFlexColumnRenderer", "text")

  function parseRow(item) {
    const r = item && item.musicResponsiveListItemRenderer
    if (!r) return null
    const play = dig(r, "overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint")
    const titleRun = dig(flexText(r, 0), "runs", 0)
    const watch = dig(titleRun, "navigationEndpoint", "watchEndpoint") || play
    // playlistItemData is on every row of every capture, greyed rows included. [CAPTURE]
    let videoId = dig(r, "playlistItemData", "videoId") || dig(watch, "videoId") || null
    let setVideoId = dig(r, "playlistItemData", "playlistSetVideoId") || null
    if (!videoId || !setVideoId)
      for (const e of collect(r.menu, "playlistEditEndpoint")) { // owner-only "Remove from playlist" [CAPTURE]
        const a = dig(e, "actions", 0)
        if (a && a.setVideoId) { setVideoId = setVideoId || a.setVideoId; videoId = videoId || a.removedVideoId || null }
      }
    const artists = []
    let album = null, duration = null, views = null
    arr(r.flexColumns).slice(1).forEach((_, k) => {
      const runs = arr(dig(flexText(r, k + 1), "runs"))
      runs.forEach((run) => {
        const t = (run.text || "").trim(), type = pageTypeOf(run)
        const id = dig(run, "navigationEndpoint", "browseEndpoint", "browseId") || null
        if (ARTIST.test(type)) artists.push({ name: t, id })
        else if (ALBUM.test(type)) album = { name: t, id }
        else if (seconds(t) != null) duration = t // collaborative playlists and search put it here [CAPTURE]
        else if (/\d.*\b(plays|views)$/i.test(t)) views = t
      })
    })
    if (!artists.length) { // unlinked artist: plain text in column 1, possibly "Type • Artist • ..." [CAPTURE for greyed rows]
      const parts = text(flexText(r, 1)).split(" • ").map((s) => s.trim()).filter((s) => s && s !== duration && s !== views && s !== dig(album, "name") && !/^(Song|Video|Episode)$/i.test(s))
      if (parts[0]) artists.push({ name: parts[0], id: null })
    }
    const available = r.musicItemRendererDisplayPolicy !== "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" // [CAPTURE]
    if (!album && !available) { // greyed rows lose their links, so the album is plain text in column 2 [CAPTURE]
      const t = text(flexText(r, 2)).trim()
      if (t && t !== views && seconds(t) == null) album = { name: t, id: null }
    }
    const fixed = text(dig(r, "fixedColumns", 0, "musicResponsiveListItemFixedColumnRenderer", "text"))
    if (seconds(fixed) != null) duration = fixed
    return {
      videoId, setVideoId, title: text(flexText(r, 0)), artists, album, duration, seconds: seconds(duration),
      type: dig(watch, "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType") || null, // ..._ATV = song
      explicit: arr(r.badges).some((b) => dig(b, "musicInlineBadgeRenderer", "icon", "iconType") === "MUSIC_EXPLICIT_BADGE"),
      available,
      addedAt: Number(dig(r, "playlistItemData", "voteSortValue")) || null,
    }
  }

  /** Which renderers an unexpected answer consists of. Structure names only, so it is safe to show in a screenshot. */
  function outline(data) {
    const names = new Set()
    const walk = (n, depth) => { if (!n || typeof n !== "object" || depth > 14) return; for (const k in n) { if (!Array.isArray(n) && /Renderer$|Continuation$/.test(k)) names.add(k); walk(n[k], depth + 1) } }
    walk(dig(data, "header"), 0); walk(dig(data, "contents"), 0)
    return [...Object.keys(data || {}), ">", ...[...names].slice(0, 8)].join(" ")
  }
  function parsePlaylist(data) {
    const two = dig(data, "contents", "twoColumnBrowseResultsRenderer")
    // Phones get another arrangement of the same parts than the two-column desktop page, so look for the parts by name.
    const editable = collect(data, "musicEditablePlaylistDetailHeaderRenderer")[0] // only on playlists this account can edit [CAPTURE]
    const find = (n) => collect(n, "musicResponsiveHeaderRenderer")[0] || collect(n, "musicDetailHeaderRenderer")[0]
    const header = find(dig(editable, "header")) || find(dig(data, "header")) || find(dig(data, "contents"))
    const shelf = collect(dig(two, "secondaryContents", "sectionListRenderer", "contents") || dig(data, "contents"), "musicPlaylistShelfRenderer")[0]
    if (!header && !shelf) throw new YtmError("bad-shape", "not a playlist page {" + outline(data) + "}") // names of parts only, never content
    const runs = arr(dig(header, "secondSubtitle", "runs"))
    const items = arr(dig(shelf, "contents"))
    return {
      id: dig(editable, "playlistId") || dig(shelf, "playlistId") || null,
      title: text(dig(header, "title")),
      owned: !!editable,
      description: text(dig(header, "description", "musicDescriptionShelfRenderer", "description") || dig(header, "description")),
      privacy: dig(editable, "editHeader", "musicPlaylistEditHeaderRenderer", "privacy") || null,
      count: runs.length ? firstNumber(dig(runs[runs.length > 3 ? 2 : 0], "text")) : null, // index rule from ytmusicapi
      tracks: items.map(parseRow).filter(Boolean),
      // Only the shelf's own token: secondaryContents.sectionListRenderer.continuations are suggestions. [CAPTURE]
      next: nextToken(shelf, items),
    }
  }
  function parsePlaylistPage(data) {
    const shelf = dig(data, "continuationContents", "musicPlaylistShelfContinuation")
    const items = shelf ? arr(shelf.contents) : appendedItems(data)
    if (!items) throw new YtmError("bad-shape", "unknown playlist continuation shape", { keys: Object.keys(data || {}) })
    return { tracks: items.map(parseRow).filter(Boolean), next: nextToken(shelf, items) }
  }

  // ---------- (g) search ----------
  const SEARCH_PARAMS = { songs: "EgWKAQIIAWoMEA4QChADEAQQCRAF", videos: "EgWKAQIQAWoMEA4QChADEAQQCRAF" } // [SOURCE: ytmusicapi]
  // The "Top result" box. Shape as read by ytmusicapi's parse_top_result. [SOURCE]
  function parseCard(c) {
    const watch = dig(c, "onTap", "watchEndpoint") || dig(c, "title", "runs", 0, "navigationEndpoint", "watchEndpoint")
    if (!watch || !watch.videoId) return null                                     // an artist, album or playlist
    const artists = []; let album = null, duration = null
    for (const run of arr(dig(c, "subtitle", "runs"))) {
      const t = (run.text || "").trim(), type = pageTypeOf(run)
      if (ARTIST.test(type)) artists.push({ name: t, id: null }); else if (ALBUM.test(type)) album = { name: t, id: null }; else if (seconds(t) != null) duration = t
    }
    return { videoId: watch.videoId, setVideoId: null, title: text(c.title), artists, album, duration, seconds: seconds(duration),
      type: dig(watch, "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType") || null, explicit: JSON.stringify(c.subtitleBadges || "").includes("EXPLICIT"), available: true, addedAt: null }
  }
  function parseSearch(data) {
    if (!data || !data.contents) throw new YtmError("bad-shape", "search answer has no contents")
    const rows = collect(data.contents, "musicShelfRenderer").flatMap((s) => arr(s.contents))
      .concat(collect(data.contents, "itemSectionRenderer").flatMap((s) => arr(s.contents)))
    const cards = collect(data.contents, "musicCardShelfRenderer")
    for (const c of cards) rows.push(...arr(c.contents))
    const seen = new Set()
    return cards.map(parseCard).concat(rows.map(parseRow)).filter((t) => t && t.videoId && t.title && !seen.has(t.videoId) && seen.add(t.videoId))
  }

  // ---------- (d)(e) writes ----------
  const gated = (d) => collect(dig(d, "actions"), "showEngagementPanelEndpoint").some((e) => dig(e, "identifier", "tag") === "PAfeature_enablement") // [REPORTED: ytmusicapi PR 963]
  function parseCreate(d) {
    if (d && d.playlistId) return { id: d.playlistId } // [CAPTURE: limusic]
    if (gated(d)) throw new YtmError("gated", "YouTube answered with its 'enable this feature' dialog: too many playlists created recently. Pause for hours, then resume.")
    if (collect(d, "channelCreationFormEndpoint").length) throw new YtmError("needs-channel", "this account has no channel; create the playlist as PRIVATE") // [SOURCE: Metrolist]
    throw new YtmError("refused", "playlist was not created", { status: dig(d, "status") })
  }
  function parseEdit(d) {
    const added = arr(dig(d, "playlistEditResults")).map((r) => r.playlistEditVideoAddedResultData).filter(Boolean)
      .map((r) => ({ videoId: r.videoId, setVideoId: r.setVideoId }))
    if (dig(d, "status") === "STATUS_SUCCEEDED") return { outcome: "ok", added } // [CAPTURE]
    if (gated(d)) return { outcome: "gated", added: [] }
    // The refusal offers "Add anyway", i.e. the same add with DEDUPE_OPTION_SKIP. Locale independent. [CAPTURE]
    if (collect(dig(d, "actions"), "dedupeOption").includes("DEDUPE_OPTION_SKIP")) return { outcome: "duplicate", added: [] }
    return { outcome: "refused", added: [] }
  }
  // Never DEDUPE_OPTION_SKIP: it skips the CHECK and stores a second copy. [SOURCE: solfa live check 889 -> 890 tracks]
  const addAction = (id) => ({ action: "ACTION_ADD_VIDEO", addedVideoId: id, dedupeOption: "DEDUPE_OPTION_DROP_DUPLICATE" })

  // ---------- (i) account ----------
  function parseAccount(data) {
    const h = collect(data, "activeAccountHeaderRenderer")[0] // [CAPTURE; simpleText or runs]
    if (!h) throw new YtmError("signed-out", "no active account in the account menu")
    return { name: text(h.accountName), email: text(h.email) || null, handle: text(h.channelHandle) || null }
  }
  // Every browse/search answer carries this flag; "0" means YouTube treated us as signed out. [CAPTURE]
  function answeredLoggedIn(data) {
    for (const s of arr(dig(data, "responseContext", "serviceTrackingParams")))
      for (const p of arr(s.params)) if (p.key === "logged_in") return p.value === "1"
    return null
  }

  // ---------- search gate: at most N at once, everyone pauses after a refusal ----------
  // Numbers from Metrolist SearchLimits.kt (Dec 2026): 4 at once; 30 s, 1..5 min; then one at a time for 15 min. [SOURCE]
  function createGate({ limit = 4, pauses = [30, 60, 120, 180, 240, 300], calmMs = 900000, sleep, now, onPause = () => {} }) {
    let active = 0, until = 0, step = 0, lastRefusal = -Infinity
    const waiting = []
    const max = () => (now() - lastRefusal < calmMs ? 1 : limit)
    const release = () => { active--; const next = waiting.shift(); if (next) next() }
    return async function run(job) {
      while (active >= max()) await new Promise((r) => waiting.push(r))
      active++
      try {
        for (;;) {
          while (now() < until) await sleep(until - now())
          const started = now()
          try { const v = await job(); if (started >= until) step = 0; return v } catch (e) {
            if (e.kind !== "rate-limited") throw e
            if (started >= until || until === 0) { // the first job of a burst to be refused sets the pause for all
              if (step >= pauses.length) throw e
              const ms = pauses[step++] * 1000
              until = now() + ms; lastRefusal = now(); onPause(ms)
            }
          }
        }
      } finally { release() }
    }
  }

  // ---------- client ----------
  function createClient(options) {
    const o = Object.assign({
      origin: "https://music.youtube.com",
      hl: "en", // English labels make "Song", "views" etc. predictable; ytmusicapi does the same by default
      batch: 100, editGapMs: 1000, // Metrolist: <=100 per request, >=500 ms apart
      settleMs: 5000, settleTries: 8, // a fresh playlist refuses edits (409/400) for up to ~20 s [REPORTED: ytmusicapi]
      sleep: (ms) => new Promise((r) => setTimeout(r, ms)), now: () => Date.now(), log: () => {},
    }, options)
    if (!o.fetch || !o.getConfig || !o.getCookie) throw new Error("fetch, getConfig and getCookie are required")
    const boundTo = accountKey(o.getConfig())
    let lastEdit = -Infinity, visitor = null

    function accountKey(c) { return c.datasyncId || `${c.pageId || ""}#${c.sessionIndex}` }

    async function call(endpoint, body, { signed = true } = {}) {
      const cfg = o.getConfig()
      if (!cfg.context) throw new YtmError("bad-shape", "INNERTUBE_CONTEXT missing")
      if (accountKey(cfg) !== boundTo) throw new YtmError("wrong-account", "the page switched to another account")
      const sid = sapisidFrom(o.getCookie())
      if (signed && (!cfg.loggedIn || !sid)) throw new YtmError("signed-out", "music.youtube.com is not signed in")
      const context = JSON.parse(JSON.stringify(cfg.context))
      if (o.hl && context.client) context.client.hl = o.hl
      visitor = visitor || cfg.visitorData
      const headers = {
        "Content-Type": "application/json", "X-Origin": o.origin,
        "X-Youtube-Client-Name": cfg.clientName, "X-Youtube-Client-Version": cfg.clientVersion || dig(context, "client", "clientVersion") || "",
      }
      if (visitor) headers["X-Goog-Visitor-Id"] = visitor
      if (sid && cfg.loggedIn) {
        headers.Authorization = await authorization(sid, o.origin, o.now())
        headers["X-Goog-AuthUser"] = cfg.sessionIndex
        if (cfg.pageId) { // brand account: header (innertubex, yt-dlp) and body (ytmusicapi); YouTube.js sends both
          headers["X-Goog-PageId"] = cfg.pageId
          context.user = Object.assign({}, context.user, { onBehalfOfUser: cfg.pageId })
        }
      }
      let res, raw
      try {
        res = await o.fetch(`/youtubei/v1/${endpoint}?prettyPrint=false`, { method: "POST", credentials: "include", headers, body: JSON.stringify(Object.assign({ context }, body)) })
        raw = await res.text()
      } catch (e) { throw new YtmError("uncertain", `no answer from ${endpoint}: ${e.message}`) }
      let data = null
      try { data = JSON.parse(raw) } catch (e) { /* an HTML block page */ }
      if (!res.ok) throw httpError(res.status, data, endpoint)
      if (!data) throw new YtmError("uncertain", `${endpoint} answered something that is not JSON`)
      if (signed && answeredLoggedIn(data) === false) throw new YtmError("signed-out", "YouTube answered as if signed out")
      return data
    }
    function httpError(status, data, endpoint) {
      const err = dig(data, "error") || {}
      const msg = `HTTP ${status} on ${endpoint}: ${err.message || "no JSON error body"}`
      const extra = { status, reason: err.status || null }
      if (/too many playlists/i.test(err.message || "")) return new YtmError("gated", msg, extra) // 2020-2024 wording [REPORTED]
      if (status === 429 || err.status === "RESOURCE_EXHAUSTED" || (status === 403 && !data)) return new YtmError("rate-limited", msg, extra)
      if (status === 401 || status === 403) return new YtmError("signed-out", msg, extra)
      if (status === 404) return new YtmError("not-found", msg, extra)
      if (status === 409 || /precondition/i.test(err.message || "") || err.status === "FAILED_PRECONDITION") return new YtmError("not-settled", msg, extra)
      if (status >= 500 || status === 408) return new YtmError("uncertain", msg, extra)
      return new YtmError("http", msg, extra)
    }
    // Reads can be repeated freely.
    async function read(endpoint, body, opts) {
      for (let i = 0; ; i++) {
        try { return await call(endpoint, body, opts) } catch (e) {
          if (i >= 3 || !["uncertain", "rate-limited"].includes(e.kind) || (endpoint === "search" && e.kind === "rate-limited")) throw e
          await o.sleep(e.kind === "rate-limited" ? 30000 * (i + 1) : 1000 * 2 ** i)
        }
      }
    }
    async function pages(first, body, onPage) {
      const seen = new Set()
      let token = first
      while (token) {
        if (seen.has(token)) throw new YtmError("bad-shape", "continuation token repeated")
        seen.add(token)
        token = onPage(await read("browse", { continuation: token })) // body form [SOURCE: agent.js, live Nov 2026]
      }
    }

    const api = {
      call, account: async () => parseAccount(await read("account/account_menu", {})),

      async library() {
        const byId = new Map()
        const take = (p) => { for (const x of p.playlists) if (!byId.has(x.id)) byId.set(x.id, x); return p.next }
        await pages(take(parseLibrary(await read("browse", { browseId: "FEmusic_liked_playlists" }))), null, (d) => take(parseLibrary(d)))
        return [...byId.values()]
      },

      /** Whole playlist. `complete` is false when fewer rows came back than the header announced. */
      async playlist(id) {
        const pl = parsePlaylist(await read("browse", { browseId: "VL" + stripVL(id) }))
        pl.id = stripVL(id)
        await pages(pl.next, null, (d) => { const p = parsePlaylistPage(d); pl.tracks.push(...p.tracks); return p.next })
        delete pl.next
        pl.complete = pl.count == null || pl.tracks.length >= pl.count
        return pl
      },

      async search(query, kind = "songs") { return parseSearch(await read("search", { query, params: SEARCH_PARAMS[kind] })) },

      /**
       * Creates a PRIVATE playlist, seeded with the first batch (avoids most "not settled" refusals).
       * Never repeated automatically: on kind "uncertain" call findCreated() before trying again.
       */
      async create(title, description = "", videoIds = []) {
        const clean = title.replace(/[<>]/g, "").trim() || "Untitled" // < and > make it fail [SOURCE: ytmusicapi, ytm-rs]
        const seed = uniq(videoIds).slice(0, o.batch)
        const body = { title: clean, description: description.replace(/[<>]/g, ""), privacyStatus: "PRIVATE" }
        if (seed.length) body.videoIds = seed
        return Object.assign(parseCreate(await call("playlist/create", body)), { title: clean, seeded: seed })
      },
      async findCreated(title, idsBefore) {
        const before = new Set(idsBefore), clean = title.replace(/[<>]/g, "").trim()
        return (await api.library()).find((p) => p.title === clean && !before.has(p.id)) || null
      },

      /**
       * Adds only what is missing. Safe to call again after a crash: the server is told to drop what is already
       * there, ids are unique within a request, and nothing is ever removed or moved.
       * Returns { added, unconfirmed, failed }. "unconfirmed" = accepted but not named in the reply: re-read to be sure.
       */
      async add(playlistId, videoIds, { present = [], onBatch = () => {} } = {}) {
        const id = stripVL(playlistId), have = new Set(present)
        const todo = uniq(videoIds).filter((v) => v && !have.has(v))
        const out = { added: [], unconfirmed: [], failed: [] }
        const queue = []
        for (let i = 0; i < todo.length; i += o.batch) queue.push(todo.slice(i, i + o.batch))
        let reread = 0, singlesRefusedInARow = 0
        while (queue.length) {
          const ids = queue.shift()
          let r
          try { r = await edit(id, ids) } catch (e) { if (e.kind !== "http" || e.status !== 400) throw Object.assign(e, { progress: out }); r = { outcome: "refused", added: [] } }
          if (r.outcome === "ok") {
            singlesRefusedInARow = 0
            const ok = new Set(r.added.map((a) => a.videoId))
            for (const v of ids) (ok.has(v) ? out.added : out.unconfirmed).push(v)
            await onBatch(ids)
          } else if (r.outcome === "gated") throw new YtmError("gated", "YouTube asks to enable the feature first", { progress: out })
          else if (r.outcome === "duplicate" && reread < 3) { // server ignored DROP_DUPLICATE: work it out ourselves
            reread++
            const now = new Set((await api.playlist(id)).tracks.map((t) => t.videoId))
            const left = ids.filter((v) => !now.has(v))
            if (left.length === ids.length && ids.length > 1) queue.unshift(ids.slice(0, ids.length >> 1), ids.slice(ids.length >> 1))
            else if (left.length) queue.unshift(left)
          } else if (ids.length > 1) queue.unshift(ids.slice(0, ids.length >> 1), ids.slice(ids.length >> 1)) // isolate a bad id [GUESS]
          else {
            out.failed.push(ids[0])
            if (++singlesRefusedInARow >= 3) throw new YtmError("refused", "YouTube refuses every song: playlist full or not editable", { progress: out })
          }
        }
        return out
      },

      /** One request per song, no batch form exists. Also changes what plain YouTube recommends. */
      like: (videoId) => call("like/like", { target: { videoId } }),
      unlike: (videoId) => call("like/removelike", { target: { videoId } }),
    }

    async function edit(playlistId, ids) {
      for (let i = 0; ; i++) {
        const wait = lastEdit + o.editGapMs - o.now()
        if (wait > 0) await o.sleep(wait)
        try {
          const d = await call("browse/edit_playlist", { playlistId, actions: ids.map(addAction) })
          lastEdit = o.now()
          return parseEdit(d)
        } catch (e) {
          lastEdit = o.now()
          // Repeating is safe: with DROP_DUPLICATE (or CHECK) a request that did land cannot land twice.
          const ms = e.kind === "not-settled" ? o.settleMs : e.kind === "rate-limited" ? 60000 * (i + 1) : e.kind === "uncertain" ? 5000 * (i + 1) : 0
          if (!ms || i + 1 >= (e.kind === "not-settled" ? o.settleTries : 5)) throw e
          o.log(`${e.message}; trying again in ${ms / 1000} s`)
          await o.sleep(ms)
        }
      }
    }
    return api
  }

  /** Convenience for the page itself. */
  function fromPage(win, options) {
    return createClient(Object.assign({
      fetch: win.fetch.bind(win), getConfig: () => readPageConfig(win), getCookie: () => win.document.cookie, origin: win.location.origin,
    }, options))
  }

  return {
    createClient, fromPage, createGate, readPageConfig, configFromHtml, splitDatasync, sapisidFrom, authorization, YtmError, SEARCH_PARAMS,
    parseLibrary, parsePlaylist, parsePlaylistPage, parseRow, parseSearch, parseCreate, parseEdit, parseAccount, answeredLoggedIn,
  }
})

};
defs["./matcher.js"] = function (module, exports, require) {
/*
 * matcher.js - decide which YouTube Music search result is the same recording as a Spotify track.
 * No dependencies. Works as a <script>/userscript (window.SongMatcher) and in node (require).
 *
 * Track     : { title, artists: [string | {name}], album: string | {name}, durationMs, explicit?, isrc? }
 * Candidate : { videoId, resultType: 'song' | 'video', videoType?, title, artists, album, durationSec, explicit?,
 *               isAvailable?, fromIsrc? }
 *
 * Idea: a candidate has to pass separate checks (title, version, artist, length, film/language). A weighted average
 * alone lets a perfect length hide a wrong version. Each check can lower the verdict ok -> maybe -> no;
 * the numeric score only ranks candidates that reached the same verdict.
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.SongMatcher = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  const LIMITS = {
    titleOk: 0.9, titleMaybe: 0.72,
    durOk: 5,          // seconds; normal limit for an automatic match
    durOkAlbum: 8,     // the limit when title, artist and album all agree
    durTight: 2,       // needed when another signal is weak
    durMaybe: 60,      // beyond this it is not even suggested
    matchScore: 70, unsureScore: 45,
  };

  // ---------------------------------------------------------------- text
  const SPECIAL = { 'ß': 'ss', 'ø': 'o', 'æ': 'ae', 'œ': 'oe', 'đ': 'd', 'ł': 'l', 'ð': 'd', 'þ': 'th', 'ı': 'i' };

  /** Lower case, no Latin accents, no punctuation, single spaces. Keeps vowel signs of Indic scripts. */
  function fold(text) {
    const raw = String(text == null ? '' : text).replace(/[™®©]/g, '').normalize('NFKC').toLowerCase();
    const s = raw.normalize('NFD')
      .replace(/[\u0300-\u036f\u093c\u09bc\u0a3c\u0abc\u0b3c\u0cbc]/g, '') // accents and Indic nukta
      .normalize('NFC')
      .replace(/[ßøæœđłðþı]/g, (c) => SPECIAL[c])
      .replace(/(\p{L})\$|\$(?=\p{L})/gu, (m, a) => (a || '') + 's')       // A$AP, Ke$ha
      .replace(/(\p{L})!(?=\p{L})/gu, '$1i')                                // P!nk
      .replace(/['’‘ʼ`´]/g, '')
      .replace(/[&+]/g, ' and ')
      .replace(/[^\p{L}\p{M}\p{N}]+/gu, ' ')
      .trim();
    return s || raw.replace(/\s+/g, '');                                    // titles such as "???" or "÷"
  }
  const compact = (s) => s.replace(/ /g, '');
  const nameOf = (x) => (typeof x === 'string' ? x : (x && x.name) || '');

  function editRatio(a, b) {
    if (a === b) return 1;
    const n = a.length, m = b.length;
    if (!n || !m) return 0;
    let prev = Array.from({ length: m + 1 }, (_, i) => i);
    for (let i = 1; i <= n; i++) {
      const row = [i];
      for (let j = 1; j <= m; j++) {
        row[j] = Math.min(prev[j] + 1, row[j - 1] + 1, prev[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
      }
      prev = row;
    }
    return 1 - prev[m] / Math.max(n, m);
  }

  // ---------------------------------------------------------------- scripts
  function scriptOf(s) {
    if (/[\u0900-\u0d7f]/.test(s)) return /[\u0b80-\u0bff]/.test(s) ? 'tamil' : 'indic';
    if (/[\u3400-\u9fff]/.test(s)) return 'han';
    if (/[\u3040-\u30ff]/.test(s)) return 'kana';
    if (/[\uac00-\ud7af]/.test(s)) return 'hangul';
    if (/[\u0400-\u04ff]/.test(s)) return 'cyrillic';
    if (/\p{L}/u.test(s.replace(/[\p{Script=Latin}]/gu, ''))) return 'other';
    return 'latin';
  }

  // All Indian blocks from Devanagari to Malayalam share one layout, so one table indexed by (code & 0x7f) is enough.
  const IND_V = { 5: 'a', 6: 'a', 7: 'i', 8: 'i', 9: 'u', 10: 'u', 11: 'ri', 13: 'e', 14: 'e', 15: 'e', 16: 'ai', 17: 'o', 18: 'o', 19: 'o', 20: 'au' };
  const IND_C = 'k kh g gh n ch chh j jh n t th d dh n t th d dh n n p ph b bh m y r r l l l v sh sh s h'.split(' ');
  const IND_S = { 62: 'a', 63: 'i', 64: 'i', 65: 'u', 66: 'u', 67: 'ri', 69: 'e', 70: 'e', 71: 'e', 72: 'ai', 73: 'o', 74: 'o', 75: 'o', 76: 'au' };
  function romanIndic(s) {
    let out = '', pending = false;
    for (const ch of s) {
      const cp = ch.codePointAt(0);
      if (cp < 0x900 || cp > 0xd7f) { pending = false; out += ch; continue; } // a final inherent "a" is not spoken
      const o = cp & 0x7f;
      if (o >= 0x15 && o <= 0x39) { if (pending) out += 'a'; out += IND_C[o - 0x15]; pending = true; }
      else if (IND_S[o]) { out += IND_S[o]; pending = false; }
      else if (o === 0x4d) pending = false;
      else if (o === 0x5c) { if (pending) out += 'a'; out += 'd'; pending = true; }       // Gurmukhi rra
      else if (o === 1 || o === 2 || o === 0x70) { if (pending) out += 'a'; out += 'n'; pending = false; }
      else if (IND_V[o]) { if (pending) out += 'a'; out += IND_V[o]; pending = false; }
    }
    return out.replace(/n(?=[pbm])/g, 'm');
  }

  const CYR = { а: 'a', б: 'b', в: 'v', г: 'g', д: 'd', е: 'e', ж: 'zh', з: 'z', и: 'i', к: 'k', л: 'l', м: 'm', н: 'n', о: 'o', п: 'p', р: 'r', с: 's', т: 't', у: 'u', ф: 'f', х: 'kh', ц: 'ts', ч: 'ch', ш: 'sh', щ: 'shch', ъ: '', ы: 'y', ь: '', э: 'e', ю: 'yu', я: 'ya', і: 'i', є: 'e', ґ: 'g' };
  const HI = 'g kk n d tt r m b pp s ss _ j jj ch k t p h'.split(' ');
  const HM = 'a ae ya yae eo e yeo ye o wa wae oe yo u wo we wi yu eu ui i'.split(' ');
  const HF = '_ k k k n n n t l k m l l l p l m p p t t ng t t k t p h'.split(' ');
  function romanHangul(s) {
    return s.replace(/[\uac00-\ud7a3]/g, (c) => {
      const n = c.charCodeAt(0) - 0xac00;
      return (HI[Math.floor(n / 588)] + HM[Math.floor((n % 588) / 28)] + HF[n % 28]).replace(/_/g, '');
    });
  }
  const KANA = {};
  ('あa いi うu えe おo かka きki くku けke こko がga ぎgi ぐgu げge ごgo さsa しshi すsu せse そso ざza じji ずzu ぜze ぞzo ' +
    'たta ちchi つtsu てte とto だda ぢji づzu でde どdo なna にni ぬnu ねne のno はha ひhi ふfu へhe ほho ばba びbi ぶbu べbe ぼbo ' +
    'ぱpa ぴpi ぷpu ぺpe ぽpo まma みmi むmu めme もmo やya ゆyu よyo らra りri るru れre ろro わwa をo んn ゔvu')
    .split(' ').forEach((p) => { KANA[p[0]] = p.slice(1); });
  function romanKana(s) {
    const h = s.replace(/[\u30a1-\u30f6]/g, (c) => String.fromCharCode(c.charCodeAt(0) - 0x60));
    let out = '';
    for (let i = 0; i < h.length; i++) {
      const y = { 'ゃ': 'a', 'ゅ': 'u', 'ょ': 'o' }[h[i]];
      const v = { 'ぁ': 'a', 'ぃ': 'i', 'ぅ': 'u', 'ぇ': 'e', 'ぉ': 'o' }[h[i]];
      if (y) out = out.replace(/i$/, '') + (/(sh|ch|j)i$/.test(out) ? '' : 'y') + y;
      else if (v) out = out.replace(/[aiueo]$/, '') + v;
      else if (h[i] === 'っ' || h[i] === 'ー') continue;
      else out += KANA[h[i]] || h[i];
    }
    return out;
  }
  /** Latin spelling, or null when the script needs a dictionary (kanji, Arabic, Thai ...). */
  function romanize(s) {
    switch (scriptOf(s)) {
      case 'latin': return s;
      case 'indic': case 'tamil': return romanIndic(s);
      case 'cyrillic': return s.replace(/[\u0400-\u04ff]/g, (c) => (c in CYR ? CYR[c] : c));
      case 'hangul': return romanHangul(s);
      case 'kana': return romanKana(s);
      default: return null;
    }
  }
  /** Collapses the usual spelling variants of romanized names: Kabeera/Kabira, Zaalima/Zalima, Sooraj/Suraj. */
  function soundKey(s) {
    return compact(s).replace(/zh/g, 'j').replace(/ph/g, 'f').replace(/chh?/g, 'c').replace(/([kgtdbjs])h/g, '$1')
      .replace(/ee|ey/g, 'i').replace(/oo|ou/g, 'u').replace(/ck|q/g, 'k').replace(/w/g, 'v').replace(/z/g, 'j')
      .replace(/x/g, 'ks').replace(/y/g, 'i').replace(/(.)\1+/g, '$1');
  }
  const consonants = (s) => soundKey(s).replace(/[aeiouh]/g, '');
  const devoice = (s) => s.replace(/g/g, 'k').replace(/d/g, 't').replace(/b/g, 'p').replace(/[js]/g, 'c');

  /** Compares two folded strings in different scripts: 0.9-0.97 when they sound the same, null when undecidable. */
  function crossScript(a, b) {
    const ra = romanize(a), rb = romanize(b);
    if (ra === null || rb === null) return null;
    if (soundKey(ra) === soundKey(rb)) return 0.97;
    let ca = consonants(ra), cb = consonants(rb);
    if (scriptOf(a) === 'tamil' || scriptOf(b) === 'tamil') { ca = devoice(ca); cb = devoice(cb); }
    if (ca.length >= 3 && ca === cb) return 0.92;
    return editRatio(soundKey(ra), soundKey(rb)) >= 0.85 ? 0.9 : null;
  }

  const NUMBER_WORDS = { zero: '0', one: '1', two: '2', three: '3', four: '4', five: '5', six: '6', seven: '7', eight: '8', nine: '9', ten: '10' };
  const tokens = (s) => s.split(' ').filter(Boolean)
    .map((t, i, all) => (t === 'n' && i > 0 && i < all.length - 1 ? 'and' : NUMBER_WORDS[t] || t));

  /** Similarity of two folded titles, 0..1; null when the scripts cannot be compared. */
  function similarity(a, b) {
    if (a === b) return 1;
    if (!a || !b) return 0;
    const sa = scriptOf(a), sb = scriptOf(b);
    if (sa !== sb && !(/han|kana/.test(sa) && /han|kana/.test(sb))) return crossScript(a, b);
    const ta = tokens(a), tb = tokens(b);
    const ca = ta.join(''), cb = tb.join('');
    if (ca === cb) return 0.99;
    const nums = (t) => (t.join(' ').match(/\p{N}+/gu) || []).sort().join();
    if (nums(ta) !== nums(tb)) return Math.min(0.5, editRatio(ca, cb));     // "Symphony No. 5" is not "No. 7"
    if (sa === 'latin' && ca.length >= 4 && soundKey(ca) === soundKey(cb)) return 0.95;
    const r = editRatio(ca, cb);
    const inA = tb.every((t) => ta.includes(t)), inB = ta.every((t) => tb.includes(t));
    if (inA || inB) return Math.min(0.8, Math.max(r, 0.75));                // "Love Me" is not "Love Me Not"
    return Math.min(r, 0.89);                                               // one letter can be another recording: "Chaahunga" / "Chaahungi"
  }

  // ---------------------------------------------------------------- title labels
  const LANGS = 'hindi tamil telugu kannada malayalam bengali bangla punjabi marathi gujarati bhojpuri urdu english spanish french german italian portuguese korean japanese chinese mandarin cantonese arabic russian'.split(' ');
  const LANG_RE = new RegExp('\\b(' + LANGS.join('|') + ')\\b');
  const NOISE = new Set(('official original music video audio lyric lyrics lyrical full song hd hq uhd 4k visualizer visualiser mv m v clip officiel oficial ' +
    'videoclip explicit bonus track title album single version ost soundtrack motion picture film movie score ep lp deluxe edition expanded super special ' +
    'anniversary complete collection the from vault and with new release ncs out now prod main standard studio art promo premiere remastered').split(' '));
  // Labels that make it a different recording.
  const TAGS = [
    ['karaoke', /\bkaraoke\b|\bbacking track\b|\bminus one\b|\bsing ?along\b/],
    ['instrumental', /\binstrumentals?\b|\binst\b|\boff vocal\b/],
    ['cover', /\bcovers?\b|\btribute\b|\bmade famous\b|\bin the style of\b|\boriginally performed\b|\bas performed by\b/],
    ['spedup', /\b(sped|speed|speeded) up\b|\bnightcore\b/],
    ['slowed', /\bslowed\b|\bslow(ed)? (and )?reverb\b|\breverb\b/],
    ['8d', /\b8d\b/], ['bassboost', /\bbass ?boost(ed)?\b/], ['lofi', /\blo ?fi\b/], ['mashup', /\bmash ?up\b/],
    ['demo', /\bdemo\b/], ['acapella', /\ba ?cap+el+a\b/], ['reprise', /\breprise\b/],
    ['acoustic', /\bacoustic\b|\bunplugged\b|\bstripped\b|\bacustic[ao]\b/],
    ['orchestral', /\borchestral?\b|\bsymphonic\b/], ['piano', /\bpiano\b/],
    ['rerecorded', /\bre ?recorded\b|\btaylors version\b/], ['extended', /\bextended\b|\b12 inch\b/],
    ['take', /\b(alternat(e|ive)|alt|early|rough) (take|version|mix)\b|\bout ?takes?\b|\btake \d+\b|\brehearsals?\b|\bcommentary\b|\bencore\b|\bdub\b|\bvoice memo\b/],
    ['female', /\bfemale\b/], ['male', /\bmale\b/], ['duet', /\bduet\b/], ['loop', /\b(\d+|one) hours?\b|\bnon ?stop\b|\bjukebox\b|\bringtone\b/],
  ];
  const LIVE_RE = /\blive\b|\bin concert\b|\ben vivo\b|\bao vivo\b|\bdal vivo\b|\bmtv unplugged\b/;
  const NOT_LIVE = /\b(long live|live forever|live and let|(we|i|to|you) live|live (your|my|for|a|like|without))\b/;
  const SOFT_MIX = /\b(radio|single|album|original|mono|stereo|lp|video|main|full|7 inch) (edit|mix|version)\b|\bradio\b|^(edit|mono|stereo|original)$/;
  const VERSION_WORD = /\b(remix(es|ed)?|rmx|mix|edit|bootleg|rework|version|ver|live|acoustic|unplugged|cover|karaoke|instrumental|take|demo|flip|vip)\b/;
  const YEAR_MIX = /\b(19|20)\d\d (stereo |mono )?mix\b/;
  const STOP = /\b(live|at|in|on|from|the|a|and|version|ver|recorded|session|sessions|performance|concert|remix(ed)?|rmx|mix|edit|by|\d{4})\b/g;
  const PART_RE = /\b(?:part|pt|chapter|vol|volume|side) (\d+|[ivx]+|one|two|three|four|five)\b/;
  const ROMAN = { i: 1, ii: 2, iii: 3, iv: 4, v: 5, vi: 6, vii: 7, viii: 8, ix: 9, x: 10 };
  const partNumber = (p) => String(ROMAN[p] || NUMBER_WORDS[p] || p);

  function labelsIn(f) {
    const tags = {};
    for (const [tag, re] of TAGS) if (re.test(f)) tags[tag] = '';
    if (LIVE_RE.test(f) && !NOT_LIVE.test(f)) tags.live = f.replace(STOP, ' ').replace(/\b(acoustic|unplugged|remaster(ed)?)\b/g, ' ').replace(/\s+/g, ' ').trim();
    return tags;
  }

  /** Files one bracket or " - " part of a title under the right heading of p. */
  function classify(p, seg) {
    const f = fold(seg);
    if (!f) return;
    const feat = /^\s*(?:feat\.?|ft\.?|featuring|with|mit|con|avec)\s+(.+)/i.exec(seg);
    if (feat && !/^with (lyrics|english|subtitles)/.test(f)) { p.feats.push(...splitNames(feat[1])); return; }
    if (/^(prod|produced)\b/.test(f)) return;
    if (/^from the vault$/.test(f)) return;
    const film = /^\s*(?:theme |music |taken )?from\s+(.+)/i.exec(seg);
    if (film) {
      const quoted = /["“”«»]([^"“”«»]+)["“”«»]?/.exec(film[1]);
      p.film = albumCore(quoted ? quoted[1] : film[1].replace(/^(the )?(original )?(motion picture|film|movie|netflix (series|film))\s+/i, ''));
      return;
    }
    const lang = LANG_RE.exec(f);
    if (lang && f.replace(LANG_RE, '').replace(/\b(version|ver|song|full|video|from|film)\b/g, '').trim() === '') { p.langs.add(lang[1]); return; }
    if (/\b(clean|censored)\b/.test(f)) p.clean = true;
    if (/\bremaster/.test(f)) p.soft.add('remaster');
    const tags = labelsIn(f);
    const part = PART_RE.exec(f);
    if (part) p.part = partNumber(part[1]);
    Object.assign(p.tags, tags);
    if (/\b(remix(es|ed)?|rmx|mix|edit|bootleg|rework|refix|vip)\b/.test(f) && !SOFT_MIX.test(f)) {
      if (!Object.keys(tags).length || /\bremix\b/.test(f)) p.tags.remix = f.replace(STOP, ' ').replace(/\s+/g, ' ').trim();
      return;
    }
    if (Object.keys(tags).length || part || p.clean) return;
    if (YEAR_MIX.test(f)) { p.tags.yearmix = ''; return; }
    if (SOFT_MIX.test(f)) { p.soft.add('edit'); return; }
    const other = /^(film|movie|new|special|short|long|\d{4}) (?:version|ver)$/.exec(f);
    if (other) { p.tags['version:' + other[1]] = ''; return; }
    if (/\bremaster/.test(f) || f.split(' ').every((t) => NOISE.has(t) || /^(19|20)\d\d$/.test(t))) return;
    const ver = /^(.+) (?:version|ver)$/.exec(f);
    if (ver) { p.tags['version:' + compact(ver[1])] = ''; return; }        // "Movie Version", "10 Minute Version"
    p.extras.push(f);
  }

  function splitNames(s) {
    return String(s).split(/\s*[,;&/+·•]\s*|\s+(?:x|and|und|vs\.?|feat\.?|ft\.?|featuring|with|mit)\s+/i).map((x) => x.trim()).filter(Boolean);
  }

  /**
   * Splits a title into its name and its labels.
   * known: folded artist names; "Artist - Title" is unwrapped when the first part is one of them.
   */
  function parseTitle(raw, known, target) {
    const p = { raw: String(raw || ''), core: '', full: '', forms: [], tags: {}, soft: new Set(), feats: [], extras: [], langs: new Set(), film: '', part: '', clean: false, named: [] };
    let s = p.raw.replace(/[™®©]/g, '').normalize('NFKC').replace(/[【〔《〈]/g, ' (').replace(/[】〕》〉]/g, ') ');
    const brackets = [];
    for (let i = 0; i < 6; i++) {
      const m = /\(([^()]*)\)|\[([^[\]]*)\]/.exec(s);
      if (!m) break;
      const rest = (s.slice(0, m.index) + ' ' + s.slice(m.index + m[0].length)).trim();
      if (!/[\p{L}\p{N}]/u.test(rest)) { s = s.replace(m[0], ' ' + (m[1] || m[2] || '') + ' '); continue; } // whole title in brackets
      brackets.push(m[1] !== undefined ? m[1] : m[2]);
      s = s.slice(0, m.index) + ' ' + s.slice(m.index + m[0].length);
    }
    const inline = /\s(?:feat\.?|ft\.?|featuring)\s+(.+?)(?=\s+[-–—|]\s|$)/i.exec(s);
    if (inline) { p.feats.push(...splitNames(inline[1])); s = s.replace(inline[0], ' '); }
    const segs = s.split(/\s+[-–—~]\s+|\s*[|｜]+\s*|\s+\/\/\s+/).map((x) => x.trim()).filter((x) => /\S/.test(x));
    let at = 0;
    if (segs.length > 1) {
      if (target) {                                    // video titles: the part closest to the wanted title is the title
        let best = -1;
        segs.forEach((x, i) => { const v = similarity(fold(x), target) || 0; if (v > best) { best = v; at = i; } });
      } else if (known && known.some((k) => compact(k) === compact(fold(segs[0])))) at = 1;
    }
    let core = segs[at] || s.trim();
    segs.forEach((x, i) => {
      if (i === at) return;
      if (!VERSION_WORD.test(fold(x)) && known && known.some((k) => k.length > 2 && (' ' + fold(x) + ' ').includes(' ' + k + ' '))) { p.named.push(...splitNames(x)); return; }
      for (const y of x.split(/\s*;\s*|\s+\/\s+/)) classify(p, y);
    });
    brackets.forEach((b) => b.split(/\s*;\s*|\s+\/\s+|\s+-\s+/).forEach((y) => classify(p, y)));

    p.core = fold(core);
    // Labels written without brackets: "Ignition Remix", "Someone Like You Karaoke".
    const tail = /^(.+?) (remix|acoustic|unplugged|instrumental|karaoke|reprise|title track|lofi|lo fi|remastered|remaster|nightcore|sped up|slowed)$/.exec(p.core);
    if (tail) { p.core = tail[1]; classify(p, tail[2]); }
    const loose = labelsIn(p.core);
    for (const t of ['karaoke', 'instrumental', 'spedup', '8d', 'bassboost', 'lofi', 'mashup', 'loop']) if (t in loose && !(t in p.tags)) p.tags[t] = '';
    if (/\bcover( by|$)|\btribute to\b|\bmade famous\b|\bin the style of\b|\boriginally performed\b/.test(p.core) && p.core !== 'cover') p.tags.cover = '';
    if (target && LIVE_RE.test(p.core) && !LIVE_RE.test(target)) p.tags.live = '';
    const part = PART_RE.exec(p.core);
    if (part && p.core !== part[0]) { p.part = partNumber(part[1]); p.core = p.core.replace(part[0], '').replace(/\s+/g, ' ').trim(); }
    p.full = fold(brackets.length && p.extras.length ? p.raw.replace(/[()[\]]/g, ' ') : core);
    p.forms = [p.core].concat(core.includes(' / ') ? core.split(' / ').map(fold) : []);
    const quoted = /[「『]([^」』]+)[」』]/.exec(core);
    if (quoted) p.forms.push(fold(quoted[1]));
    // "ブルーミング (Blueming)": a bracket in the other script is a second name, not an extra label.
    p.extras = p.extras.filter((x) => {
      if (scriptOf(x) === scriptOf(p.core)) return true;
      p.forms.push(x);
      return false;
    });
    return p;
  }

  function compareTitles(a, b) {
    if (a.full && a.full === b.full) return 1;
    let best = 0, unknown = false;
    a.forms.forEach((x) => b.forms.forEach((y) => {
      const v = similarity(x, y);
      if (v === null) unknown = true; else best = Math.max(best, v);
    }));
    if (best < 0.98 && (a.raw.includes('*') || b.raw.includes('*')) && censoredEqual(a.raw, b.raw)) return 0.98;
    return unknown && best < LIMITS.titleMaybe ? null : best;
  }
  function censoredEqual(a, b) {
    const strip = (s) => Array.from(s.toLowerCase().replace(/[([].*$|\s-\s.*$/, '').replace(/[^\p{L}\p{N}*]/gu, ''));
    const x = strip(a), y = strip(b);
    return x.length === y.length && x.every((c, i) => c === y[i] || c === '*' || y[i] === '*');
  }

  // ---------------------------------------------------------------- artists
  function creditsOf(list, extra) {
    const out = [], listed = (list || []).length;
    for (const [i, item] of (list || []).map(nameOf).concat(extra || []).entries()) {
      const n = item.replace(/\s+-\s+topic$/i, '').replace(/vevo$/i, '').trim();
      if (!n || /^[\d.,\s\u00a0]+[a-z]*\.?[\s\u00a0]*(views|plays|aufrufe|wiedergaben?)$/i.test(n)) continue;
      if (/^(various artists?|unknown( artist)?)$/i.test(n)) continue;
      const alias = /^(.*?)\s*[(（[]([^)）\]]+)[)）\]]\s*(.*)$/.exec(n);      // "IU (아이유)"
      const names = alias ? [alias[1] + ' ' + alias[3], alias[2]] : [n];
      out.push({ names: names.map(artistKey).filter(Boolean), parts: splitNames(n), listed: i < listed });
    }
    return out;
  }
  const artistKey = (n) => { const f = fold(n); return f.replace(/^the (?=.)/, ''); };

  function sameName(a, b) {
    if (a === b || compact(a) === compact(b)) return 1;
    if (scriptOf(a) !== scriptOf(b)) return crossScript(a, b);
    const ta = a.split(' '), tb = b.split(' ');
    if (ta.length > 1 && ta.slice().sort().join() === tb.slice().sort().join()) return 0.97;
    const ca = compact(a), cb = compact(b);
    if (Math.min(ca.length, cb.length) >= 6 && (editRatio(ca, cb) >= 0.88 || editRatio(soundKey(ca), soundKey(cb)) >= 0.88)) return 0.92;
    const [s, l] = ta.length <= tb.length ? [ta, tb] : [tb, ta];
    return s.every((t) => l.includes(t)) && s.join('').length >= 5 ? 0.6 : 0;   // "Pritam" / "Pritam Chakraborty", but also "Drake" / "Drake Bell"
  }

  function compareArtists(src, cand) {
    let S = src.slice(), C = cand.slice();
    let best = 0, unknown = false, shared = 0;
    const pass = () => {
      for (const s of S.slice()) {
        let hit = null, val = 0;
        for (const c of C) for (const x of s.names) for (const y of c.names) {
          const v = sameName(x, y);
          if (v === null) unknown = true; else if (v > val) { val = v; hit = c; }
        }
        if (val > best) best = val;
        if (val >= 0.9) { if (hit.listed) shared++; S.splice(S.indexOf(s), 1); C.splice(C.indexOf(hit), 1); }
      }
    };
    pass();
    const explode = (list) => list.reduce((r, c) => r.concat(c.parts.length > 1 ? c.parts.map((n) => ({ names: [artistKey(n)], parts: [n], listed: c.listed })) : [c]), []);
    if (S.length && C.length) { S = explode(S); C = explode(C); pass(); }
    // The same person can be listed twice (artist list and "feat."), so drop leftovers already seen on the other side.
    const seen = (c, side) => side.some((o) => o.names.concat(o.parts.map(artistKey)).some((y) => c.names.some((x) => sameName(x, y) >= 0.6)));
    S = S.filter((c) => !seen(c, cand)); C = C.filter((c) => !seen(c, src));
    let score = null;
    if (best >= 0.9) score = !S.length && !C.length ? 1 : S.length && C.length ? 0.8 : 0.95;
    else if (best >= 0.6) score = 0.6;
    else if (!unknown) score = 0;
    return { score, missing: S, extra: C, shared };
  }

  // ---------------------------------------------------------------- albums
  const OST_RE = /motion picture|sound ?track|\bost\b|original score|film score/i;
  function albumCore(name) {
    const s = String(name || '').normalize('NFKC').replace(/\([^()]*\)|\[[^[\]]*\]/g, ' ')
      .replace(/\s+[-–—]\s+(single|ep|original.*|music from.*|deluxe.*|hindi|tamil|telugu|kannada|malayalam|punjabi)\s*$/i, ' ')
      .replace(/\b(original )?(motion picture )?sound ?track\b/i, ' ');
    return fold(s) || fold(name);
  }
  const GENERIC_ALBUM = /\b(greatest hits|best of|hits|essentials?|collection|playlist|top \d+|party|workout|ultimate|romantic|songs|vol(ume)? \d+)\b/;

  function compareAlbums(track, sp, cand, cp) {
    const sName = nameOf(track.album), cName = nameOf(cand.album);
    const S = [sName && albumCore(sName), sp.film].filter(Boolean), C = [cName && albumCore(cName), cp.film].filter(Boolean);
    const out = { rel: 'unknown', independent: false, filmConflict: false };
    if (!S.length || !C.length) return out;
    out.rel = 'diff';
    for (const a of S) for (const b of C) {
      const v = similarity(a, b);
      const [x, y] = a.length <= b.length ? [a, b] : [b, a];
      let rel = v !== null && v >= 0.93 ? 'same' : (y + ' ').startsWith(x + ' ') && x.length >= 4 ? 'partial' : null;
      if (!rel) continue;
      if (rel === 'same' || out.rel === 'diff') out.rel = rel;
      if (compact(x) !== compact(sp.core) && !GENERIC_ALBUM.test(x)) out.independent = true;
    }
    if (out.rel === 'diff') {
      const sf = sp.film || (OST_RE.test(sName) && S[0]), cf = cp.film || (OST_RE.test(cName) && C[0]);
      out.filmConflict = !!(sf && cf && similarity(sf, cf) !== null);
    }
    return out;
  }

  /** Version labels that only the album name carries ("Live at ...", "Karaoke Hits"). */
  function albumLabels(name) {
    const f = fold(name), t = labelsIn(f), out = {};
    for (const k of ['karaoke', 'cover', 'instrumental', 'rerecorded', 'spedup', 'slowed', 'lofi', 'acoustic', 'orchestral']) if (k in t) out[k] = '';
    if (/\blive (at|from|in|on|session|sessions|version|album|\d{4})\b|\bin concert\b|\bunplugged\b|^live\b|\blive$/.test(f) && !NOT_LIVE.test(f)) out.live = t.live || '';
    return out;
  }
  function albumLang(name) {
    const m = LANG_RE.exec(fold((/[([][^)\]]*[)\]]|\s[-–]\s\w+\s*$/g.exec(String(name || '')) || [''])[0]));
    return m ? m[1] : '';
  }

  // ---------------------------------------------------------------- versions
  function wordsOverlap(a, b) {
    const x = a.split(' ').filter(Boolean), y = b.split(' ').filter(Boolean);
    return x.some((w) => y.some((v) => v === w || (w.length > 4 && editRatio(v, w) >= 0.8)));
  }
  /** Returns [level, reason]; level 'ok' | 'maybe' | 'no'. */
  function compareVersions(track, sp, cand, cp, candNames, srcNames) {
    const sa = albumLabels(nameOf(track.album)), ca = albumLabels(nameOf(cand.album));
    const S = sp.tags, C = cp.tags;
    const both = 'live' in S && 'live' in C;
    const has = (set, alb, k) => k in set || k in alb;
    for (const k of Object.keys(C)) if (!has(S, sa, k) && !(both && k === 'acoustic')) return [k === 'yearmix' ? 'maybe' : 'no', 'result is a different version: ' + k];
    for (const k of Object.keys(S)) if (!has(C, ca, k) && !(both && k === 'acoustic')) return [k === 'live' || k === 'remix' ? 'no' : 'maybe', 'result is not labelled ' + k];
    for (const k of Object.keys(ca)) if (!has(S, sa, k)) return [k === 'live' || k === 'acoustic' ? 'maybe' : 'no', 'result is on a ' + k + ' album'];
    for (const k of Object.keys(sa)) if (!has(C, ca, k)) return ['maybe', 'the Spotify album looks ' + k];
    if ('remix' in S && 'remix' in C && S.remix !== C.remix) {
      if (S.remix && C.remix) { if (!wordsOverlap(S.remix, C.remix)) return ['no', 'different remix']; }
      else if (![...candNames, ...srcNames].some((n) => wordsOverlap(n, S.remix || C.remix))) return ['maybe', 'remixer named on one side only'];
    }
    if (both && S.live !== C.live) {
      if (S.live && C.live && !wordsOverlap(S.live, C.live)) return ['maybe', 'different concert'];
    }
    if (sp.part !== cp.part) return [sp.part && cp.part ? 'no' : 'maybe', 'part number differs'];
    return ['ok', ''];
  }

  // ---------------------------------------------------------------- one candidate
  function secondsOf(c) {
    if (c.durationSec != null) return +c.durationSec || null;
    if (c.duration_seconds != null) return +c.duration_seconds || null;
    if (typeof c.duration === 'string') return c.duration.split(':').reduce((t, x) => t * 60 + +x, 0) || null;
    return null;
  }
  const GENERIC_TITLE = /^(intro|outro|interlude|skit|prelude|theme|title track|untitled|overture|finale|bonus|epilogue|prologue|main theme|end credits|opening|ending)$/;
  const RANK = { no: 0, maybe: 1, ok: 2 };

  /**
   * Judges one search result.
   * options.lenient: for "is this song already in my playlist?" - videos and small length differences are fine.
   */
  function scoreCandidate(track, cand, options) {
    const lenient = !!(options && options.lenient);
    const reasons = [], flags = [];
    let tier = 'ok';
    const limit = (level, why) => { if (RANK[level] < RANK[tier]) tier = level; reasons.push((level === 'no' ? 'rejected: ' : level === 'maybe' ? 'doubt: ' : '') + why); };
    const video = cand.resultType === 'video' || /OMV|UGC|OFFICIAL_SOURCE/.test(cand.videoType || '');

    const srcList = (track.artists || []).map(nameOf);
    const known = srcList.concat((cand.artists || []).map(nameOf)).reduce((r, n) => r.concat(n, splitNames(n)), []).map(artistKey).filter(Boolean);
    const sp = parseTitle(track.title || track.name, srcList.map(artistKey));
    const cp = parseTitle(cand.title, known, video ? sp.core : null);
    const src = creditsOf(srcList, sp.feats), can = creditsOf(cand.artists, cp.feats.concat(cp.named));

    if (cand.isAvailable === false || !cand.videoId) limit('no', 'not playable');

    // title
    const T = compareTitles(sp, cp);
    const album = compareAlbums(track, sp, cand, cp);
    const srcSec = track.durationMs ? track.durationMs / 1000 : null, canSec = secondsOf(cand);
    const diff = srcSec && canSec ? Math.abs(srcSec - canSec) : null;
    const tight = diff !== null && diff <= LIMITS.durTight + 0.5;            // YTM shows whole seconds
    if (T === null) {
      if (!(cand.fromIsrc && tight)) limit('maybe', 'titles are in different scripts');
    } else if (T < LIMITS.titleMaybe) limit('no', 'different title');
    else if (T < LIMITS.titleOk) limit('maybe', 'title only similar');
    else if (T < 0.95 && !tight) limit('maybe', 'title spelled differently and length not exact');
    // A leftover bracket on one side only, e.g. "Escape (The Pina Colada Song)". Ignore it if it names the film or an artist.
    const explained = (x) => [albumCore(nameOf(track.album)), albumCore(nameOf(cand.album)), sp.film, cp.film].concat(known).some((k) => k && k.length > 2 && (similarity(k, x) >= 0.9 || (' ' + x + ' ').includes(' ' + k + ' ')));
    if (T !== 1) {
      const mine = sp.extras.filter((x) => !cp.extras.some((y) => similarity(x, y) >= 0.85) && !explained(x));
      const theirs = cp.extras.filter((x) => !sp.extras.some((y) => similarity(x, y) >= 0.85) && !explained(x));
      const odd = mine.concat(theirs);
      if (odd.length && !(tight && (!theirs.length || album.rel === 'same'))) limit('maybe', 'unexplained title part: ' + odd[0]);
      else if (odd.length) reasons.push('extra title part: ' + odd[0]);
    }
    if (GENERIC_TITLE.test(sp.core) && album.rel !== 'same') limit('maybe', 'generic title without album match');

    // version
    const [vLevel, vWhy] = compareVersions(track, sp, cand, cp, can.reduce((r, c) => r.concat(c.names), []), src.reduce((r, c) => r.concat(c.names), []));
    if (vLevel !== 'ok') limit(vLevel, vWhy);
    const soft = ['remaster', 'edit'].filter((k) => sp.soft.has(k) !== cp.soft.has(k));
    if (cp.clean && track.explicit) limit('maybe', 'clean edit of an explicit song');

    // artists
    const A = compareArtists(src, can);
    const albumProof = album.independent && T !== null && T >= 0.95 && diff !== null && diff <= LIMITS.durTight + 1;
    const team = A.shared >= 2 && tight;
    const filmish = !!(sp.film || cp.film || OST_RE.test(nameOf(track.album)) || OST_RE.test(nameOf(cand.album)));
    if (!src.length) limit('maybe', 'no artist on the Spotify side');
    else if (A.score === null || A.score < 0.6) {
      // Never automatic: a new cast, a children's cover or another dub can share title, film and length.
      limit(T !== null && T >= 0.95 && (tight || album.independent || A.score === null) ? 'maybe' : 'no', A.score === null ? 'artist names are in different scripts' : 'different artist');
    } else if (A.score < 0.8) { if (!albumProof) limit('maybe', 'artist name only similar'); }
    else if (A.score === 0.8 && !team) limit('maybe', 'other singers credited');
    if (A.score !== null && A.score >= 0.8) {
      const titled = (list, feats) => feats.length > 0 && list.some((c) => feats.some((f) => c.names.some((n) => sameName(n, artistKey(f)) >= 0.9)));
      if (titled(A.extra, cp.feats)) limit('maybe', 'result has a guest that Spotify does not list');
      else if (A.extra.length && !A.missing.length && !video && !team && !(album.independent && tight && (filmish || album.rel === 'same'))) limit('maybe', 'result credits an extra artist');
      if (titled(A.missing, sp.feats)) limit('maybe', 'guest artist missing in result');
    }

    // film and language: Indian films release one tune in several languages with the same composer and length
    if (album.filmConflict) limit('maybe', 'different film');
    const sl = new Set(sp.langs), cl = new Set(cp.langs);
    const sal = albumLang(nameOf(track.album)), cal = albumLang(nameOf(cand.album));
    if (sal && !sl.size) sl.add(sal);                                        // the title's own label wins over the album's
    if (cal && !cl.size) cl.add(cal);
    if (sl.size && cl.size && ![...sl].some((l) => cl.has(l))) limit('no', 'different language version');
    else if (!sl.size !== !cl.size && (A.score !== 1 || sp.langs.size !== cp.langs.size)) limit('maybe', 'language named on one side only');

    // length
    if (diff === null) {
      if (!(T >= 0.99 && A.score >= 0.95 && album.independent)) limit('maybe', 'length unknown');
    } else {
      const roomy = T >= 0.99 && A.score >= 0.95 && (album.rel === 'same' || lenient);
      const max = lenient ? (video ? 45 : 12) : roomy ? LIMITS.durOkAlbum : LIMITS.durOk;
      if (diff > LIMITS.durMaybe) limit('no', 'length differs by ' + Math.round(diff) + ' s');
      else if (diff > max + 0.5) limit('maybe', 'length differs by ' + Math.round(diff) + ' s');
      else if (soft.length && diff > 3.5) limit('maybe', soft[0] + ' label on one side and length differs');
    }

    // video results
    if (video && !lenient) {
      const official = /OMV|OFFICIAL_SOURCE/.test(cand.videoType || '');
      if (!(official && T >= 0.95 && A.score >= 0.95 && diff !== null && diff <= 3.5)) limit('maybe', official ? 'music video' : 'user upload');
      flags.push('video');
    }
    if (track.explicit != null && cand.explicit != null && !!track.explicit !== !!cand.explicit) flags.push('explicit_mismatch');
    soft.forEach((k) => flags.push(k + '_label_differs'));

    const D = diff === null ? 0.5 : diff <= 2.5 ? 1 - diff * 0.02 : diff <= 5.5 ? 0.85 : diff <= 10 ? 0.6 : diff <= 20 ? 0.3 : 0;
    const AL = { same: 1, partial: 0.85, unknown: 0.5, diff: 0.3 }[album.rel];
    let score = 40 * (T === null ? 0.6 : T) + 25 * (A.score === null ? 0.5 : A.score) + 20 * D + 10 * AL + 5;
    if (flags.includes('explicit_mismatch')) score -= 5;
    if (video) score -= 6;
    score -= soft.length * 1.5;
    if (tier === 'no') score = Math.min(score, LIMITS.unsureScore - 1);
    score = Math.max(0, Math.round(score * 10) / 10);
    if (tier === 'ok') reasons.unshift('title, version, artist and length agree');
    return { tier, score, reasons, flags, parts: { title: T, artist: A.score, durationDiff: diff === null ? null : Math.round(diff * 10) / 10, album: album.rel }, _credits: can, _independent: album.independent };
  }

  // ---------------------------------------------------------------- pick
  /** -> { status: 'match' | 'unsure' | 'none', candidate, score, reasons, flags, alternatives } */
  function pickBest(track, candidates, options) {
    const seen = new Set();
    const judged = (candidates || []).filter((c) => c && c.videoId && !seen.has(c.videoId) && seen.add(c.videoId))
      .map((c, i) => ({ candidate: c, i, r: scoreCandidate(track, c, options) }))
      .sort((a, b) => RANK[b.r.tier] - RANK[a.r.tier] || b.r.score - a.r.score || a.i - b.i);
    const pack = (status, x, extra) => ({
      status, candidate: x ? x.candidate : null, score: x ? x.r.score : 0,
      reasons: (extra || []).concat(x ? x.r.reasons : []), flags: x ? x.r.flags : [],
      alternatives: judged.filter((y) => y !== x && y.r.tier !== 'no').slice(0, 3).map((y) => ({ candidate: y.candidate, score: y.r.score, reasons: y.r.reasons })),
    });
    const top = judged[0];
    if (!top) return pack('none', null, ['no search results']);
    if (top.r.tier === 'no' || top.r.score < LIMITS.unsureScore) return { ...pack('none', null, ['nothing close enough']), rejected: judged.slice(0, 3).map((y) => ({ candidate: y.candidate, reasons: y.r.reasons })) };
    if (top.r.tier === 'maybe' || top.r.score < LIMITS.matchScore) return pack('unsure', top);
    // Two acceptable results that credit different singers cannot both be right.
    const rival = judged.slice(1).find((y) => y.r.tier === 'ok' && top.r.score - y.r.score < 8 && !(top.r._independent && !y.r._independent) && (() => {
      const c = compareArtists(top.r._credits, y.r._credits);
      return c.score !== null && c.missing.length > 0 && c.extra.length > 0;
    })());
    if (rival) return pack('unsure', top, ['doubt: another result with different singers fits equally well']);
    return pack('match', top);
  }

  /** Is this track already among the items of a YouTube Music playlist? Returns the item or null. */
  function findExisting(track, items) {
    const r = pickBest(track, items, { lenient: true });
    return r.status === 'match' ? r.candidate : null;
  }

  // ---------------------------------------------------------------- names, keys, queries
  /** Title without guests, film, remaster and "official video" notes. Real version labels stay: "layla [acoustic]". */
  function normalizeTitle(title) {
    const p = parseTitle(title);
    const t = Object.keys(p.tags).sort().map((k) => (p.tags[k] ? k + ' ' + p.tags[k] : k)).concat(p.part ? 'part ' + p.part : [], [...p.langs]);
    return p.core + (t.length ? ' [' + t.join(', ') + ']' : '');
  }
  /** Key for caching and for spotting repeats inside Spotify. Artist lists differ between services: use findExisting() across them. */
  function trackKey(track) {
    const first = nameOf((track.artists || [])[0]);
    return compact(normalizeTitle(track.title || track.name)) + '|' + compact(artistKey(first));
  }

  /** Searches in the order to try them. Stop at the first one after which pickBest() says 'match'. */
  function buildQueries(track) {
    const raw = String(track.title || track.name || '');
    const names = (track.artists || []).map(nameOf).filter(Boolean);
    const drop = (seg) => { const p = { tags: {}, soft: new Set(), feats: [], extras: [], langs: new Set(), film: '', part: '' }; classify(p, seg); return !Object.keys(p.tags).length && !p.extras.length && !p.langs.size && !p.part; };
    const title = raw.replace(/\s*[([]([^()[\]]*)[)\]]/g, (m, x) => (drop(x) ? '' : ' ' + x)).split(/\s+[-–—]\s+/)
      .filter((x, i) => i === 0 || !drop(x)).join(' ').replace(/\s(?:feat\.?|ft\.?|featuring)\s.+$/i, '').replace(/\s+/g, ' ').trim() || raw;
    const sp = parseTitle(raw), album = nameOf(track.album);
    const place = sp.film || (album && compact(albumCore(album)) !== compact(sp.core) ? albumCore(album) : '');
    const out = [], add = (q, filter, why) => { q = q.replace(/\s+/g, ' ').trim(); if (q && !out.some((o) => o.query.toLowerCase() === q.toLowerCase() && o.filter === filter)) out.push({ query: q, filter, why }); };
    add(title + ' ' + names.slice(0, 2).join(' '), 'songs', 'title + first two artists');
    if (place) add(title + ' ' + place, 'songs', 'title + album or film');
    else if (names.length > 1) add(title + ' ' + names[0], 'songs', 'title + first artist');
    add(title + ' ' + (names[0] || ''), 'videos', 'official video as a last resort');
    if (track.isrc) {
      add(track.isrc, 'songs', 'recording code; mark results fromIsrc, never trust them unchecked');
      if (romanize(sp.core) === null) out.splice(1, 0, out.pop());          // kanji, Arabic, Thai: the name cannot be checked by spelling
    }
    return out;
  }

  /** Runs the searches for one track. search(query, filter) -> Promise<Candidate[]> */
  async function matchTrack(track, search, options) {
    const max = (options && options.maxSearches) || 3;
    const all = [];
    let result = pickBest(track, all), n = 0;
    for (const q of buildQueries(track).slice(0, max)) {
      const found = await search(q.query, q.filter);
      n++;
      for (const c of found || []) all.push(q.query === track.isrc ? { ...c, fromIsrc: true } : c);
      result = pickBest(track, all);
      if (result.status === 'match' && !result.flags.includes('explicit_mismatch')) break;
    }
    return { ...result, searches: n };
  }

  return { normalizeTitle, trackKey, scoreCandidate, pickBest, buildQueries, matchTrack, findExisting, parseTitle, fold, romanize, LIMITS };
});

};
defs["./pairing.js"] = function (module, exports, require) {
/*
 * pairing.js - playlist pairing and song de-duplication. No dependencies; browser global `PlaylistPairing` or require().
 *
 * Pure functions: nothing here talks to a network and nothing here can remove, move or rename anything.
 * The only "write" this module can ever ask for is "append these videoIds to this playlist".
 *
 *   pairPlaylists(spotifyLists, ytmLists, opts)  -> { auto, review, create, skipped }
 *   applyDecisions(pairing, decisions)           -> [pair, ...]           one pair per YTM playlist to write to
 *   planAdditions(pair, opts)                    -> { toAdd, alreadyThere, duplicatesInSource, ... }   no searching
 *   createSession(pair, opts).offer(track, hit)  -> { action: 'add' | 'skip', ... }                    after each search
 *   ledger helpers (newLedger/freeze/link/remember/begin/commit/recover/verify)     crash-safe batches
 *
 * Shapes accepted (extra fields are ignored and passed through untouched):
 *   Spotify playlist { id, name, tracks:[t], trackCount?, complete?, kind?:'liked' }
 *   Spotify track    { id|uri, title|name, artists:['x'] | [{name}], album?, durationMs|duration_ms, isrc?, type?, isLocal? }
 *   YTM playlist     { id|playlistId, name|title, editable|owned, tracks:[t], trackCount?, complete?, description? }
 *   YTM track        { videoId, title, artists, album?, durationMs|duration_seconds, videoType?, isAvailable? }   (ytmusicapi shape works)
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.PlaylistPairing = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  // ------------------------------------------------------------------ text folding

  const SPECIAL = { 'ß': 'ss', 'ø': 'o', 'đ': 'd', 'ð': 'd', 'ł': 'l', 'æ': 'ae', 'œ': 'oe', 'ı': 'i', 'þ': 'th' };

  /** Case, width, Latin/Cyrillic accents. Leaves Japanese voicing marks and Indic vowel signs alone. */
  function fold(s) {
    return String(s == null ? '' : s)
      .normalize('NFKC').toLowerCase()
      .replace(/[ßøđðłæœıþ]/g, (c) => SPECIAL[c])
      .normalize('NFD').replace(/[\u0300-\u036f]/g, '').normalize('NFC')
      .replace(/[\u200b-\u200f\u2060\ufeff\ufe0e\ufe0f\u20e3\u0640]/g, '')
      .replace(/['’‘`´ʼ]/g, '')
      .replace(/(\p{L})\$(?=\p{L})/gu, '$1s').replace(/(\p{L})!(?=\p{L})/gu, '$1i');
  }
  const words = (s) => s.match(/[\p{L}\p{M}\p{N}]+/gu) || [];

  function levenshteinRatio(a, b) {
    if (a === b) return 1;
    const x = Array.from(a), y = Array.from(b), n = Math.max(x.length, y.length);
    if (!n || Math.abs(x.length - y.length) / n > 0.4) return 0;
    let prev = y.map((_, i) => i + 1); prev.unshift(0);
    for (let i = 0; i < x.length; i++) {
      const cur = [i + 1];
      for (let j = 0; j < y.length; j++) cur.push(Math.min(prev[j + 1] + 1, cur[j] + 1, prev[j] + (x[i] === y[j] ? 0 : 1)));
      prev = cur;
    }
    return 1 - prev[y.length] / n;
  }

  // ------------------------------------------------------------------ song identity (injectable, see makeIdentity)

  const RE_FEAT = /^(?:feat|ft|featuring|with|w\/|prod|prod by|produced by)\b\.?\s*/;
  // Same recording, different label. Dropped.
  const RE_NEUTRAL = new RegExp('^(?:' + [
    '(?:\\d{4} )?(?:digital(?:ly)? )?re-?master(?:ed)?(?: version)?(?: \\d{4})?', '\\d{4} (?:mix|version|remix|stereo mix)',
    '(?:mono|stereo)(?: (?:mix|version))?', '(?:album|single|original|main|standard|explicit|clean|uncensored)(?: (?:mix|version|edit))?',
    '(?:\\d+ )?(?:radio|single) (?:edit|mix|version)', 'bonus(?: track)?', 'deluxe(?: edition| version)?', '\\d{4}',
    'official(?: [\\p{L}\\d]+){0,4}', '(?:with )?lyrics?(?: video)?', '(?:music |full )?(?:video|audio)(?: (?:hd|hq|4k))?(?: official)?', 'visuali[sz]er',
    'hd|hq|4k|m\\/?v|clip officiel|video ?clip|videoclip oficial|video oficial|audio oficial|full song',
    'from (?:the )?.+', '(?:original )?(?:motion picture )?soundtrack.*', '.+ (?:original )?soundtrack',
  ].join('|') + ')$', 'u');
  // A different recording. [kind, test]
  const VERSION_KINDS = [
    ['karaoke', /\bkaraoke\b|\bbacking track\b/], ['instrumental', /\binstrumental\b/], ['live', /\blive\b|\ben vivo\b|\bao vivo\b|\ben directo\b|\bdal vivo\b|\bunplugged\b|\bin concert\b|ライブ/],
    ['acoustic', /\bacoustic\b|\bacustic[oa]\b|\bacoustique\b|\bstripped\b|\bunplugged\b/], ['sped', /\bsped[ -]?up\b|\bspeed[ -]?up\b|\bnightcore\b/], ['slowed', /\bslowed\b|\breverb\b|\bchopped\b/],
    ['demo', /\bdemo\b/], ['cover', /\bcover(?:ed)?\b|\btribute\b/], ['orchestral', /\borchestral?\b|\bsymphonic\b/], ['piano', /\bpiano\b/], ['acapella', /\ba ?cappella\b|\bacapella\b/],
    ['extended', /\bextended\b|\b12 ?(?:"|inch)\b|\bclub mix\b|\blong version\b/], ['rerecorded', /\bre-?record(?:ed|ing)\b|s version\b|\bnew version\b/],
    ['reprise', /\breprise\b/], ['8d', /\b8d\b/], ['loop', /\bloop(?:ed)?\b|\b\d+ ?hours?\b/], ['session', /\bsessions?\b/], ['lofi', /\blo-?fi\b/],
    ['remix', /\bremix(?:ed)?\b|\brework\b|\bbootleg\b|\bflip\b|\bvip\b|\bmash-?up\b|\bdub\b|\bre-?edit\b|(?:^|\s)\S.* mix$|\bmix\b|\S.* edit$/],
  ];
  const TAG_WORDS = new Set('live at in from the on a an version remix remixed mix edit rework bootleg flip vip mashup up sped slowed reverb acoustic demo cover by extended session sessions recorded original en vivo ao with for of'.split(' '));
  const GENERIC_TITLES = new Set('intro outro interlude skit prelude untitled introduction epilogue prologue finale'.split(' '));
  const ROMAN = { ii: '2', iii: '3', iv: '4', vi: '6', vii: '7', viii: '8', ix: '9' };

  const titleKey = (s) => {
    const w = words(s);
    const out = [];
    for (let i = 0; i < w.length; i++) {
      let t = w[i];
      if (t === 'and' && w.length > 1) continue;
      if (t === 'pt') t = 'part';
      if (ROMAN[t] && i > 0) t = ROMAN[t];
      if (t === 'i' && out[out.length - 1] === 'part') t = '1';
      out.push(t);
    }
    return out.join('') || s.replace(/\s+/g, '');              // titles made only of symbols keep the symbols
  };
  const artistKey = (s) => words(fold(s).replace(/\s+-\s+topic$/, '').replace(/^the\s+/, '')).join('').replace(/(.{2,})vevo$/, '$1')
    || fold(s).replace(/\s+/g, '');
  const splitArtists = (s) => String(s).split(/\s*(?:,|&|\/|;|、|\s(?:and|x|vs\.?|feat\.?|ft\.?|featuring|with|y|e|et|und)\s)\s*/i).filter(Boolean);

  function artistNames(track) {
    const a = track.artists == null ? (track.artist ? [track.artist] : []) : [].concat(track.artists);
    return a.map((x) => (x && typeof x === 'object' ? x.name : x)).filter((x) => typeof x === 'string' && x.trim());
  }
  function durationOf(t) {
    const ms = t.durationMs != null ? t.durationMs : t.duration_ms != null ? t.duration_ms : t.duration_seconds != null ? t.duration_seconds * 1000 : null;
    return Number.isFinite(ms) && ms > 0 ? ms : null;
  }

  /** Splits a raw title into the main title, extra artists, neutral labels (dropped) and version labels (kept). */
  function parseTitle(raw) {
    let s = fold(raw).replace(/[【［「『]/g, '[').replace(/[】］」』]/g, ']').replace(/[–—]/g, '-').replace(/\s+/g, ' ').trim();
    const feats = [], versions = [], subtitles = [];
    const classify = (seg, bracket) => {
      const t = seg.trim();
      if (!t) return true;
      if (RE_FEAT.test(t) && (bracket || !/^with\b/.test(t))) { feats.push(t.replace(RE_FEAT, '')); return true; }
      if (RE_NEUTRAL.test(t) && !/^from .*\b(?:live|remix)\b/.test(t)) return true;
      const kinds = VERSION_KINDS.filter(([, re]) => re.test(t)).map(([k]) => k);
      if (kinds.length) { versions.push({ kinds, detail: words(t).filter((w) => !TAG_WORDS.has(w)) }); return true; }
      return false;
    };
    for (let guard = 0; guard < 8; guard++) {
      const m = /[([{]([^()[\]{}]*)[)\]}]/.exec(s);
      if (!m) break;
      const before = s.slice(0, m.index), after = s.slice(m.index + m[0].length);
      const handled = classify(m[1], true);
      // "(Something) Title" keeps its words; "Title (Something)" remembers them as an optional subtitle.
      if (!handled && before.trim()) subtitles.push(m[1]);
      s = handled || before.trim() ? before + ' ' + after : m[1] + ' ' + after;
      s = s.replace(/\s+/g, ' ').trim();
    }
    let parts = s.split(/\s+-\s+|\s+\|\s+|\s+\/\/\s+/).map((x) => x.trim()).filter(Boolean);
    while (parts.length > 1 && classify(parts[parts.length - 1], false)) parts.pop();
    parts = parts.map((p) => {
      const m = /^(.+?)\s(?:feat|ft|featuring)\b\.?\s+(.+)$/.exec(p);
      if (m) { feats.push(m[2]); return m[1]; }
      return p;
    });
    return { parts: parts.length ? parts : [fold(raw)], feats, versions, subtitles };
  }

  /**
   * describe(track) -> plain record used by compare(). A YTM video titled "Artist - Song (Official Video)" yields two readings:
   * the literal one and the "left side is the artist" one.
   */
  function describe(track) {
    const p = parseTitle(track.title != null ? track.title : track.name);
    const names = artistNames(track);
    const artists = new Set();
    for (const n of names.concat(p.feats)) { artists.add(artistKey(n)); for (const x of splitArtists(n)) artists.add(artistKey(x)); }
    artists.delete('');
    const kinds = new Set(), detail = new Set();
    for (const v of p.versions) { v.kinds.forEach((k) => kinds.add(k)); v.detail.forEach((d) => detail.add(d)); }
    const isVideo = /OMV|UGC|OFFICIAL_SOURCE/.test(track.videoType || '');
    const subs = p.subtitles.length ? ' ' + p.subtitles.join(' ') : '';
    const reading = (parts, who) => ({ title: titleKey(parts.join(' ')), full: titleKey(parts.join(' ') + subs), artists: who });
    const readings = [reading(p.parts, artists)];
    if (p.parts.length > 1) {
      const left = [artistKey(p.parts[0])].concat(splitArtists(p.parts[0]).map(artistKey));
      if (left.some((k) => artists.has(k)) || isVideo) {
        readings.push(reading(p.parts.slice(1), new Set([...artists, ...left])));
      }
    }
    return {
      readings, kinds, detail, durationMs: durationOf(track), isVideo, album: titleKey(fold(albumName(track))), isrc: track.isrc ? String(track.isrc).toUpperCase() : null,
      primaryArtist: names.length ? artistKey(splitArtists(names[0])[0] || names[0]) : '',
    };
  }
  const albumName = (t) => (t.album && typeof t.album === 'object' ? t.album.name : t.album) || '';

  const overlaps = (a, b) => { for (const x of a) if (b.has(x)) return true; return false; };
  const sameSet = (a, b) => a.size === b.size && [...a].every((x) => b.has(x));
  const digits = (s) => (s.match(/\d+/g) || []).join(',');

  /** 'same' | 'maybe' | 'different'. 'maybe' = same title, artist and version label but the recording could differ. */
  function compare(a, b) {
    if (a.isrc && a.isrc === b.isrc) return 'same';
    if (!sameSet(a.kinds, b.kinds)) return 'different';
    const dt = a.durationMs && b.durationMs ? Math.abs(a.durationMs - b.durationMs) : null;
    const close = dt != null && dt <= 3000;
    let level = null;                                              // 'exact' | 'near' | 'loose' (one side has an extra subtitle)
    for (const ra of a.readings) for (const rb of b.readings) {
      if (!overlaps(ra.artists, rb.artists)) continue;
      if (ra.full === rb.full) { level = 'exact'; continue; }
      if (level === 'exact' || digits(ra.full) !== digits(rb.full)) continue;      // "Part 1" is never "Part 2"
      if (ra.title === rb.title) { if (ra.title === ra.full || rb.title === rb.full || close) level = 'loose'; }
      else if (!level && close && Math.min(ra.full.length, rb.full.length) >= 7 && levenshteinRatio(ra.full, rb.full) >= 0.85) level = 'near';
    }
    if (!level) return 'different';
    // Labelled versions: "X remix" vs "Y remix", "live at P" vs "live at Q".
    if (a.kinds.size) {
      if (a.detail.size && b.detail.size) { if (!overlaps(a.detail, b.detail)) return 'different'; }
      else if (a.detail.size !== b.detail.size && !(dt != null && dt <= 5000)) return 'maybe';
    }
    const generic = a.readings.some((r) => GENERIC_TITLES.has(r.title));
    if (generic) return (dt != null && dt <= 3000) || (a.album && a.album === b.album) ? 'same' : 'different';
    if (level === 'loose' && !(dt != null && dt <= 10000)) return 'maybe';
    if (dt == null || level === 'near') return 'same';
    const longest = Math.max(a.durationMs, b.durationMs), shortest = Math.min(a.durationMs, b.durationMs);
    if (a.isVideo || b.isVideo) return longest <= shortest * 2.5 ? 'same' : 'maybe';   // videos carry intros and skits
    return dt <= Math.max(20000, longest * 0.12) ? 'same' : 'maybe';
  }

  /**
   * Swap in another matcher with makeIdentity({ describe?, compare?, keys? }).
   *   describe(track) -> any record; compare(recA, recB) -> 'same'|'maybe'|'different'
   *   keys(rec) -> string[]: two records that compare() could call same/maybe MUST share at least one key (used as an index).
   *   artist(rec) -> string: main artist, used for "similar kinds of songs".
   */
  function makeIdentity(over) {
    over = over || {};
    return {
      describe: over.describe || describe, compare: over.compare || compare,
      keys: over.keys || (over.describe ? () => ['*'] : (r) => {
        const k = r.readings.flatMap((x) => ['t:' + x.title, 't:' + x.full]);
        for (const x of r.readings) for (const a of x.artists) k.push('a:' + a);
        if (r.isrc) k.push('i:' + r.isrc);
        return k;
      }),
      artist: over.artist || ((r) => r.primaryArtist || ''),
    };
  }
  const DEFAULT_IDENTITY = makeIdentity();

  /**
   * Identity built on work/11-matching/matcher.js: identityFromMatcher(SongMatcher). Its lenient verdicts map ok -> same, maybe -> maybe.
   * Candidates are still looked up by title/artist key from this file, plus the matcher's own title core.
   */
  function identityFromMatcher(M) {
    const asSong = (t) => ({ videoId: t.videoId || 'x', title: t.title != null ? t.title : t.name, artists: artistNames(t), album: albumName(t), durationMs: durationOf(t),
      durationSec: durationOf(t) ? durationOf(t) / 1000 : null, videoType: t.videoType });
    const base = makeIdentity();
    return makeIdentity({
      describe: (t) => { const r = describe(t); r.song = asSong(t); return r; },
      compare: (a, b) => (a.isrc && a.isrc === b.isrc ? 'same' : { ok: 'same', maybe: 'maybe', no: 'different' }[M.scoreCandidate(a.song, b.song, { lenient: true }).tier]),
      keys: (r) => base.keys(r).concat('t:' + titleKey(M.parseTitle(r.song.title).core)),
    });
  }

  /** Set of songs with "do I already have this?" lookup. */
  function songIndex(identity) {
    const byKey = new Map(), byVideo = new Map();
    let size = 0;
    return {
      add(track, rec) {
        rec = rec || identity.describe(track);
        const e = { track, rec, n: size++ };
        for (const k of new Set(identity.keys(rec))) { if (!byKey.has(k)) byKey.set(k, []); byKey.get(k).push(e); }
        if (track.videoId && !byVideo.has(track.videoId)) byVideo.set(track.videoId, e);
        return e;
      },
      byVideoId: (id) => (id ? byVideo.get(id) || null : null),
      /** best hit: { level:'same'|'maybe', entry } or null */
      find(rec) {
        let maybe = null;
        const seen = new Set();
        const keys = identity.keys(rec).filter((k, i, all) => all.indexOf(k) === i).sort((a, b) => (byKey.get(a) || []).length - (byKey.get(b) || []).length);
        for (const k of keys) for (const e of byKey.get(k) || []) {
          if (seen.has(e)) continue;
          seen.add(e);
          const c = identity.compare(rec, e.rec);
          if (c === 'same') return { level: 'same', entry: e };
          if (c === 'maybe' && !maybe) maybe = { level: 'maybe', entry: e };
        }
        return maybe;
      },
      get size() { return size; },
    };
  }

  // ------------------------------------------------------------------ playlist names

  const STOP = new Set('the a an my of for and to in on n de la el los las le les der die das meine mi mis mes minhas minha o os as'.split(' '));
  const FILLER = new Set(('song music playlist mix track tune jam hit list best top favorite vibe collection stuff spotify youtube ytm yt all time ever good great new '
    + 'musica cancion musique chanson musik lied lieblingslieder lista '
    + 'музыка песни плейлист музон गाने संगीत गीत أغاني اغاني موسيقى 노래 음악 플레이리스트 플리').split(' '));
  const CJK_FILLER = /(?:播放列表|播放清單|歌單|歌单|音樂|音乐|歌曲|プレイリスト|の曲|の歌|音楽|曲集|ソング|노래모음|플레이리스트|노래|음악)+$/;
  const CJK_START_FILLER = /^(?:我的|我喜歡的|私の)/;
  const CANON = { fav: 'favorite', fave: 'favorite', favourite: 'favorite', favorit: 'favorite', xmas: 'christmas', workout: 'gym', fitness: 'gym', training: 'gym', gymming: 'gym',
    tunez: 'tune', jamz: 'jam', trax: 'track', running: 'run', driving: 'drive', roadtrip: 'roadtrip', chilled: 'chill', chilling: 'chill', chillin: 'chill', partying: 'party', oldie: 'oldie', hiphop: 'hiphop' };
  const UNSPACED = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Thai}\p{Script=Lao}\p{Script=Khmer}\p{Script=Myanmar}]/u;
  const canon = (t) => {
    if (CANON[t]) return CANON[t];
    if (/^[a-z]{4,}s$/.test(t) && !/(?:ss|us|is)$/.test(t)) t = t.slice(0, -1);
    return CANON[t] || t;
  };

  function describeName(raw) {
    const emoji = new Set((String(raw || '').match(/\p{Extended_Pictographic}|[\u{1F1E6}-\u{1F1FF}]{2}/gu) || []));
    const text = String(raw || '').normalize('NFKC').replace(/['’](\d\d)(?!\d|s)/g, (_, y) => ' ' + (+y <= 40 ? '20' : '19') + y);
    let s = fold(text).replace(/hip[\s-]?hop/g, 'hiphop').replace(/work[\s-]?out/g, 'workout').replace(/r\s?(?:&|n|and)\s?b\b/g, 'rnb').replace(/lo-fi/g, 'lofi').replace(/k-pop/g, 'kpop');
    s = s.replace(/(\p{L}{3,})(\d+)(?!\p{L})/gu, '$1 $2').replace(/(\p{Script=Latin})(?=[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}])|([\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}])(?=\p{Script=Latin})/gu, '$& ');
    const raws = words(s);
    const years = new Set(), decades = new Set(), numbers = new Set(), toks = [];
    raws.forEach((t, i) => {
      let m;
      if ((m = /^(?:19|20)?(\d0)s$/.exec(t))) { decades.add(m[1]); toks.push(m[1] + 's'); return; }
      if (/^(?:19[5-9]\d|20[0-4]\d)$/.test(t)) { years.add(t); return; }
      if (/^\d+$/.test(t)) { numbers.add(String(+t)); return; }
      if (ROMAN[t] && i === raws.length - 1 && i > 0) { numbers.add(ROMAN[t]); return; }
      if (/^(?:vol|volume|part|pt|no|nr|number|teil|parte)$/.test(t) && /^(?:\d+|[ivx]+)$/.test(raws[i + 1] || '')) return;
      if (UNSPACED.test(t) || /\p{Script=Hangul}/u.test(t)) { const c = t.replace(CJK_START_FILLER, '').replace(CJK_FILLER, ''); toks.push(c || t); return; }
      toks.push(canon(t));
    });
    numbers.delete('1');                                          // "Chill 1" is the first "Chill"
    const content = toks.filter((t) => !STOP.has(t));
    let core = content.filter((t) => !FILLER.has(t));
    const when = [...years].map((y) => '#' + y);
    const generic = !core.length && !when.length && raws.length > 0;   // "My Playlist", "Songs", "Favourites"
    if (!core.length) core = when.length ? when : content.length ? content : raws.length ? toks : [...emoji];
    const all = when.length && !content.some((t) => !FILLER.has(t)) ? when : content.length ? content : core;
    return { raw: String(raw || ''), folded: fold(raw).replace(/\s+/g, ' ').trim(), all, core, emoji, years, decades, numbers, generic };
  }

  const bigrams = (t) => { const c = Array.from(t); if (c.length < 2) return c; return c.slice(1).map((x, i) => c[i] + x); };
  function tokenSim(a, b) {
    if (a === b) return 1;
    if (UNSPACED.test(a) && UNSPACED.test(b)) {
      const A = bigrams(a), B = bigrams(b).slice(); let hit = 0;
      for (const g of A) { const i = B.indexOf(g); if (i >= 0) { hit++; B.splice(i, 1); } }
      const d = (2 * hit) / (A.length + bigrams(b).length);
      return d >= 0.4 ? d : 0;
    }
    if (Math.min(a.length, b.length) < 5) return 0;
    const r = levenshteinRatio(a, b);
    return r >= 0.8 ? r : 0;
  }
  const conflict = (a, b) => a.size > 0 && b.size > 0 && !sameSet(a, b);

  /** level: 'same' | 'close' | 'related' | 'different'; clash: numbers say these are different volumes/years. */
  function compareNames(A, B) {
    const weight = (t) => (FILLER.has(t) && !A.generic && !B.generic ? 0.15 : 1);
    const used = new Set(); let hit = 0;
    const cand = [];
    A.all.forEach((x, i) => B.all.forEach((y, j) => { const v = tokenSim(x, y); if (v) cand.push([v, i, j]); }));
    cand.sort((p, q) => q[0] - p[0]);
    const usedA = new Set();
    for (const [v, i, j] of cand) if (!usedA.has(i) && !used.has(j)) { usedA.add(i); used.add(j); hit += v * Math.min(weight(A.all[i]), weight(B.all[j])); }
    const total = A.all.reduce((s, t) => s + weight(t), 0) + B.all.reduce((s, t) => s + weight(t), 0);
    let score = total ? (2 * hit) / total : 0;
    const key = (d) => d.core.slice().sort().join(' ');
    const coreEqual = !!A.core.length && (key(A) === key(B) || A.core.join('') === B.core.join('')) && A.generic === B.generic;
    if (coreEqual) score = Math.max(score, 0.9);
    const clash = conflict(A.years, B.years) || conflict(A.decades, B.decades) || !sameSet(A.numbers, B.numbers);
    const oneYear = A.years.size !== B.years.size;
    const reasons = [];
    if (clash) { score *= 0.5; reasons.push('different number or year'); }
    else if (oneYear) { score *= 0.8; reasons.push('only one has a year'); }
    const identical = A.folded === B.folded && A.folded !== '';
    if (identical) score = 1;
    let level = score >= 0.45 || clash && coreEqual ? 'related' : 'different';
    if (!clash && !oneYear) { if (identical || coreEqual) level = 'same'; else if (score >= 0.75) level = 'close'; }
    return { score, level, clash, identical, generic: A.generic || B.generic, reasons };
  }

  // ------------------------------------------------------------------ playlist contents

  function profile(tracks, identity) {
    if (!Array.isArray(tracks)) return null;
    const index = songIndex(identity), artists = new Map(), recs = [];
    for (const t of tracks) {
      if (!isSong(t)) continue;
      const rec = identity.describe(t);
      const hit = index.find(rec);
      if (hit && hit.level === 'same') continue;
      index.add(t, rec); recs.push(rec);
      const a = identity.artist(rec);
      if (a) artists.set(a, (artists.get(a) || 0) + 1);
    }
    return { index, recs, artists, size: recs.length };
  }
  const isSong = (t) => !!t && t.type !== 'episode' && t.type !== 'podcast' && String(t.title != null ? t.title : t.name || '').trim() !== '';

  /** Artist profile similarity. Artists who are all over this person's library say little, rare ones say a lot. */
  function artistCosine(P, Q, idf) {
    let dot = 0, p = 0, q = 0, shared = 0;
    for (const [a, n] of P.artists) { const w = Math.sqrt(n) * idf(a); p += w * w; const m = Q.artists.get(a); if (m) { shared++; dot += w * Math.sqrt(m) * idf(a); } }
    for (const [a, n] of Q.artists) { const w = Math.sqrt(n) * idf(a); q += w * w; }
    return { cos: p && q ? dot / Math.sqrt(p * q) : 0, shared };
  }

  function compareContents(P, Q, idf) {
    if (!P || !Q || !P.size || !Q.size) return { level: 'unknown', score: 0, common: 0, containment: 0, jaccard: 0, artistSimilarity: 0, sharedArtists: 0 };
    const [small, big] = P.size <= Q.size ? [P, Q] : [Q, P];
    let common = 0;
    for (const r of small.recs) if (big.index.find(r)) common++;
    const containment = common / small.size, jaccard = common / (P.size + Q.size - common);
    const { cos, shared } = artistCosine(P, Q, idf);
    const strong = (common >= 3 && containment >= 0.5) || (common >= 15 && containment >= 0.3);
    const some = strong || (common >= 2 && containment >= 0.1) || (common >= 1 && small.size <= 4) || common >= 10 || (cos >= 0.25 && shared >= 2) || cos >= 0.6;
    return { level: strong ? 'strong' : some ? 'some' : 'none', score: Math.max(common / (small.size + 2), 0.8 * cos), common, containment, jaccard, artistSimilarity: cos, sharedArtists: shared };
  }

  // ------------------------------------------------------------------ pairing

  const ytmId = (p) => String(p.id != null ? p.id : p.playlistId).replace(/^VL/, '');
  const nameOf = (p) => (p.name != null ? p.name : p.title) || '';
  /** Only playlists the person owns or can edit. LM (Liked Music), SE, WL, albums, radios and other people's lists never qualify. */
  const SYSTEM_LIST = /^(?:LM$|SE$|WL$|HL$|OLAK5uy|RD)/;
  function isEditable(p) {
    if (SYSTEM_LIST.test(ytmId(p))) return false;
    return p.editable != null ? p.editable === true : p.owned === true;
  }

  const MARKER = /\bspotify:(?:playlist|collection):([A-Za-z0-9]+)/g;
  /** Put this in the description of every playlist we create: a lost ledger can then be rebuilt from YTM itself. */
  const markerFor = (sp) => 'Imported from spotify:playlist:' + sp.id;
  const markersIn = (p) => [...String(p.description || '').matchAll(MARKER)].map((m) => m[1]);

  /** The decision table. Returns 'auto' | 'merge?' (ask, default merge) | 'create?' (ask, default create) | null (not a candidate). */
  function decide(n, c) {
    const L = n.level, C = c.level;
    if (n.clash) return c.common >= 3 && c.jaccard >= 0.5 ? 'merge?' : null;            // "Chill" vs "Chill 2", "Summer 2023" vs "2024"
    if (L === 'same') {
      if (n.generic) return C === 'strong' ? 'auto' : C === 'some' ? 'merge?' : n.identical ? 'create?' : null;
      if (C === 'strong' || C === 'some' || C === 'unknown') return 'auto';
      return 'merge?';                                                                    // same name, nothing in common
    }
    if (L === 'close') return C === 'strong' || C === 'some' ? 'auto' : 'create?';
    if (L === 'related') return C === 'strong' ? (c.jaccard >= 0.3 ? 'auto' : 'merge?') : C === 'some' ? (c.containment >= 0.2 || c.artistSimilarity >= 0.6 ? 'merge?' : 'create?') : null;
    return c.common >= 5 && c.jaccard >= 0.5 ? 'merge?' : null;                           // renamed playlist
  }
  const RANK = { auto: 3, 'merge?': 2, 'create?': 1 };

  /**
   * opts.links: { spotifyId: ytmId | 'create' | 'skip' } from the ledger. opts.identity: see makeIdentity. opts.likedTitle.
   * Every Spotify playlist lands in exactly one of auto / review / create / skipped (skipped only when a link says so).
   */
  function pairPlaylists(spotifyLists, ytmLists, opts) {
    opts = opts || {};
    const identity = opts.identity || DEFAULT_IDENTITY, links = opts.links || {};
    const S = spotifyLists.map((p) => ({ p, name: describeName(titleForCreate(p, opts)), prof: profile(p.tracks, identity) }));
    const Y = ytmLists.map((p) => ({ p, id: ytmId(p), name: describeName(nameOf(p)), prof: profile(p.tracks, identity), ok: isEditable(p) }));

    const df = new Map(); let N = 0;
    for (const x of S.concat(Y)) if (x.prof && x.prof.size) { N++; for (const a of x.prof.artists.keys()) df.set(a, (df.get(a) || 0) + 1); }
    const idf = (a) => Math.log(1 + N / (df.get(a) || 1));

    const auto = [], review = [], create = [], skipped = [];
    const taken = new Map();                                     // ytm id -> spotify entry
    const settled = new Set();
    const pack = (s, e, why) => ({ spotify: s.p, ytm: e.y.p, score: round(e.total), confidence: { name: e.n, content: e.c }, why });

    // 1. Links from an earlier run win over any guess.
    for (const s of S) {
      if (links[s.p.id] === 'skip') { skipped.push(s.p); settled.add(s); s.skip = true; continue; }
      const want = links[s.p.id] != null ? String(links[s.p.id]).replace(/^VL/, '') : null;
      let y = want ? Y.find((v) => v.id === want && v.ok) : null, how = 'linked by an earlier run';
      if (!y) { y = Y.find((v) => v.ok && markersIn(v.p).includes(String(s.p.id))); how = 'created by an earlier run'; }
      if (y) { const e = edge(s, y); taken.set(y.id, s); settled.add(s); auto.push(Object.assign(pack(s, e, how), { linked: true })); }
      else if (want === 'create') s.forceCreate = true;
      else if (want) s.lostLink = true;
    }

    // 2. Score every remaining combination, take the best ones first.
    function edge(s, y) {
      const n = compareNames(s.name, y.name), c = compareContents(s.prof, y.prof, idf);
      return { s, y, n, c, total: 0.55 * n.score + 0.45 * c.score, verdict: decide(n, c) };
    }
    const edges = [], readOnly = new Map();
    const known = new Set(S.map((s) => String(s.p.id)));
    const ours = new Set(Y.filter((y) => markersIn(y.p).some((id) => known.has(id))));   // made by us for one Spotify list: never a guess for another
    for (const s of S) if (!settled.has(s) && !s.forceCreate) for (const y of Y) {
      if (ours.has(y)) continue;
      const e = edge(s, y);
      if (!e.verdict) continue;
      if (!y.ok) { if (e.verdict !== 'create?' && !SYSTEM_LIST.test(y.id) && !readOnly.has(s)) readOnly.set(s, y.p); continue; }
      edges.push(e);
    }
    const order = (a, b) => RANK[b.verdict] - RANK[a.verdict] || b.total + (b.n.identical ? 0.08 : 0) - a.total - (a.n.identical ? 0.08 : 0)
      || cmp(String(a.s.p.id), String(b.s.p.id)) || cmp(a.y.id, b.y.id);
    edges.sort(order);
    const bySource = new Map();
    for (const e of edges) { if (!bySource.has(e.s)) bySource.set(e.s, []); bySource.get(e.s).push(e); }

    for (const e of edges) {
      if (e.verdict !== 'auto' || settled.has(e.s) || taken.has(e.y.id)) continue;
      const rival = bySource.get(e.s).find((x) => x !== e && x.verdict === 'auto' && !taken.has(x.y.id) && e.total - x.total < 0.08 && x.n.identical === e.n.identical);
      settled.add(e.s); taken.set(e.y.id, e.s);
      if (rival) review.push(question(e.s, 'merge', 'Two of your YouTube Music playlists fit equally well'));
      else auto.push(pack(e.s, e, explain(e)));
    }
    // 3. Everything that is not certain: ask once, with a sensible default already chosen.
    for (const e of edges) {
      if (settled.has(e.s)) continue;
      const free = bySource.get(e.s).filter((x) => !taken.has(x.y.id));
      const best = free[0], shared = bySource.get(e.s).find((x) => taken.has(x.y.id) && x.verdict === 'auto');
      if (best && best !== e) continue;                           // its turn comes when we reach its best free edge
      if (!best && !shared) { continue; }
      settled.add(e.s);
      if (best && (best.verdict === 'merge?' || !shared)) {
        const merge = best.verdict === 'merge?';
        if (merge) taken.set(best.y.id, e.s);
        review.push(question(e.s, merge ? 'merge' : 'create', explain(best)));
      } else {
        review.push(question(e.s, 'merge', 'Another of your Spotify playlists is already going into "' + nameOf(shared.y.p) + '"', shared));
      }
    }
    function question(s, suggested, why, first) {
      const list = bySource.get(s).slice().sort((a, b) => (b === first) - (a === first) || (taken.get(b.y.id) === s) - (taken.get(a.y.id) === s) || order(a, b));
      return { spotify: s.p, suggested, why, candidates: list.slice(0, 4).map((e) => Object.assign(pack(s, e, explain(e)), { alsoUsedBy: taken.get(e.y.id) && taken.get(e.y.id) !== s ? taken.get(e.y.id).p.id : null })) };
    }
    // 4. The rest are new playlists.
    for (const s of S) if (!settled.has(s)) {
      const item = { spotify: s.p, title: titleForCreate(s.p, opts), description: markerFor(s.p) };
      if (readOnly.has(s)) item.note = 'You have "' + nameOf(readOnly.get(s)) + '" saved on YouTube Music, but it belongs to someone else, so it cannot be added to';
      if (s.lostLink) item.note = 'An earlier run used a YouTube Music playlist that is no longer there';
      create.push(item);
    }
    const twins = new Map();
    for (const c of create) { const k = describeName(c.title).folded; if (twins.has(k)) c.sameNameAs = twins.get(k); else twins.set(k, c.spotify.id); }
    return { auto, review, create, skipped };
  }
  const cmp = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
  const round = (x) => Math.round(x * 1000) / 1000;

  function explain(e) {
    const { n, c } = e, bits = [];
    bits.push(n.identical ? 'same name' : n.level === 'same' ? 'same name apart from decoration' : n.clash ? 'different number or year in the name' : n.level === 'different' ? 'different name' : 'similar name');
    if (c.level === 'unknown') bits.push('nothing to compare yet');
    else if (c.common) bits.push(c.common + (c.common === 1 ? ' song' : ' songs') + ' in common');
    else if (c.level === 'some') bits.push(c.sharedArtists + ' artists in common');
    else bits.push('no songs in common');
    return bits.join(', ');
  }

  /** YTM rejects < and > in titles; 150 characters is the reported playlist-title limit. */
  function titleForCreate(sp, opts) {
    if (sp.kind === 'liked') return (opts && opts.likedTitle) || 'Liked Songs (Spotify)';
    const t = nameOf(sp).replace(/</g, '‹').replace(/>/g, '›').replace(/[\r\n\t]+/g, ' ').trim();
    return Array.from(t).slice(0, 150).join('') || 'Untitled (Spotify)';
  }

  /**
   * Turns pairing + the person's taps into the work list. decisions: { spotifyId: ytmId | 'create' | 'skip' }.
   * A missing decision means the suggested one. Several Spotify playlists going to one YTM playlist become one pair.
   * Pass ytmLists as well if the person may pick a playlist that was not among the candidates.
   */
  function applyDecisions(pairing, decisions, ytmLists) {
    decisions = decisions || {};
    const byTarget = new Map(), out = [], ytms = new Map();
    const into = (sp, y) => {
      const id = ytmId(y);
      if (!byTarget.has(id)) { const p = { ytm: y, sources: [] }; byTarget.set(id, p); out.push(p); }
      byTarget.get(id).sources.push(sp);
    };
    const fresh = (sp, item) => out.push({ ytm: null, sources: [sp], title: (item && item.title) || titleForCreate(sp), description: markerFor(sp) });
    for (const y of ytmLists || []) ytms.set(ytmId(y), y);
    for (const a of pairing.auto) ytms.set(ytmId(a.ytm), a.ytm);
    for (const r of pairing.review) for (const c of r.candidates) ytms.set(ytmId(c.ytm), c.ytm);
    const route = (sp, dflt, item) => {
      const d = decisions[sp.id];
      if (d === 'skip') return;
      if (d === 'create') return fresh(sp, item);
      if (d != null) { const y = ytms.get(String(d).replace(/^VL/, '')); if (!y) throw new Error('Unknown YouTube Music playlist ' + d); return into(sp, y); }
      return dflt ? into(sp, dflt) : fresh(sp, item);
    };
    for (const a of pairing.auto) route(a.spotify, a.ytm);
    for (const r of pairing.review) route(r.spotify, r.suggested === 'merge' ? r.candidates[0].ytm : null);
    for (const c of pairing.create) route(c.spotify, null, c);
    return out;
  }

  // ------------------------------------------------------------------ what to add

  const MAX_PLAYLIST = 5000;
  const trackKey = (t) => String(t.uri || t.id || t.isrc || '') || 'meta:' + fold(t.title != null ? t.title : t.name) + '|' + artistNames(t).map(fold).join(',') + '|' + (durationOf(t) || '');
  const sourcesOf = (pair) => pair.sources || (pair.spotify ? [pair.spotify] : []);

  /** A read that stopped early would make songs look missing. Refuse rather than add duplicates. */
  function readProblem(ytm) {
    if (!ytm) return null;
    if (!Array.isArray(ytm.tracks)) return 'target-not-read';
    if (ytm.complete === false) return 'target-incomplete';
    if (ytm.complete !== true && ytm.trackCount != null && ytm.trackCount - ytm.tracks.length > Math.max(3, ytm.trackCount * 0.03)) return 'target-incomplete';
    return null;
  }

  /**
   * Compares by title + artist + version, not by videoId, so nothing already present costs a search.
   * Every source item ends up in exactly one of the lists. Order is the Spotify order.
   * opts: { ledger, identity, maxSize }. Without a ledger use { resolved: {trackKey: hit}, verified: [videoId] }.
   * A toAdd item with `hit` was already looked up in an earlier run or for another playlist: offer() that hit, do not search again.
   */
  function planAdditions(pair, opts) {
    opts = opts || {};
    const led = opts.ledger, slotNow = led && pair.ytm ? led.playlists[ytmId(pair.ytm)] || null : null, matched = (slotNow && slotNow.matched) || {};
    const identity = opts.identity || DEFAULT_IDENTITY, resolved = opts.resolved || (led && led.resolved) || {}, verified = new Set(opts.verified || (slotNow && slotNow.verified) || []);
    const plan = { toAdd: [], alreadyThere: [], duplicatesInSource: [], cannotAdd: [], removedByUser: [], overflow: [], duplicatesInTarget: [], blocked: null };
    const ytm = pair.ytm || null;
    plan.blocked = readProblem(ytm);
    if (plan.blocked) return plan;
    if (ytm && !isEditable(ytm)) { plan.blocked = 'target-not-editable'; return plan; }

    const there = songIndex(identity), present = new Set(), dead = new Set();
    let count = 0;
    for (const t of (ytm && ytm.tracks) || []) {
      count++;
      if (t.isAvailable === false) { if (t.videoId) dead.add(t.videoId); continue; }   // greyed out: it cannot be played, so it does not count
      if (t.videoId) present.add(t.videoId);
      if (!isSong(t)) continue;
      const rec = identity.describe(t), hit = there.find(rec);
      if (hit && hit.level === 'same') plan.duplicatesInTarget.push({ track: t, duplicateOf: hit.entry.track });
      there.add(t, rec);
    }
    const kept = songIndex(identity), byKey = new Map();
    let position = 0;
    for (const sp of sourcesOf(pair)) for (const t of sp.tracks || []) {
      const at = { track: t, position: position++, from: sp.id };
      if (!t || !isSong(t)) { plan.cannotAdd.push(Object.assign(at, { reason: t && (t.type === 'episode' || t.type === 'podcast') ? 'podcast' : 'no-details' })); continue; }
      const key = trackKey(t), rec = identity.describe(t), cached = resolved[key] || null, vid = matched[key] || (cached && cached.videoId);
      if (byKey.has(key)) { plan.duplicatesInSource.push(Object.assign(at, { duplicateOf: byKey.get(key) })); continue; }
      const dup = kept.find(rec);
      if (dup && dup.level === 'same') { plan.duplicatesInSource.push(Object.assign(at, { duplicateOf: dup.entry.track })); continue; }
      kept.add(t, rec); byKey.set(key, t);
      if (vid && present.has(vid)) { plan.alreadyThere.push(Object.assign(at, { existing: (there.byVideoId(vid) || {}).track || { videoId: vid }, how: 'known-video' })); continue; }
      let hit = there.find(rec);
      if (!(hit && hit.level === 'same') && cached && isSong(cached)) { const h = there.find(identity.describe(cached)); if (h && h.level === 'same') hit = h; }
      if (hit && hit.level === 'same') { plan.alreadyThere.push(Object.assign(at, { existing: hit.entry.track, how: 'title-artist' })); continue; }
      if (vid && verified.has(vid)) { plan.removedByUser.push(Object.assign(at, { videoId: vid })); continue; }
      const item = Object.assign(at, { key, hit: cached && !dead.has(cached.videoId) ? cached : null });
      if (hit) item.maybeExisting = hit.entry.track;               // same name, very different length: search decides
      (count + plan.toAdd.length < (opts.maxSize || MAX_PLAYLIST) ? plan.toAdd : plan.overflow).push(item);
    }
    return plan;
  }

  /**
   * Second check, after a search has turned a Spotify track into a videoId. Call offer() for each toAdd item in order.
   * Catches: same videoId already there, another upload of a song already there under its YTM name, two Spotify tracks -> one video.
   */
  function createSession(pair, opts) {
    const identity = (opts && opts.identity) || DEFAULT_IDENTITY;
    const problem = readProblem(pair.ytm) || (pair.ytm && !isEditable(pair.ytm) ? 'target-not-editable' : null);
    if (problem) throw new Error('Cannot add to this playlist: ' + problem);
    const there = songIndex(identity), blockedIds = new Map();
    for (const t of (pair.ytm && pair.ytm.tracks) || []) {
      if (t.isAvailable === false) { if (t.videoId) blockedIds.set(t.videoId, t); continue; }
      there.add(t);
    }
    return {
      offer(track, hit) {
        if (!hit || !hit.videoId) return { action: 'skip', reason: 'no-match' };
        const exact = there.byVideoId(hit.videoId);
        if (exact) return { action: 'skip', reason: 'already-there', existing: exact.track };
        if (blockedIds.has(hit.videoId)) return { action: 'skip', reason: 'unavailable-in-playlist', existing: blockedIds.get(hit.videoId) };
        const rec = identity.describe(hit), found = isSong(hit) ? there.find(rec) : null;
        if (found && found.level === 'same') return { action: 'skip', reason: 'already-there', existing: found.entry.track };
        there.add(hit, rec);
        return found ? { action: 'add', videoId: hit.videoId, similarTo: found.entry.track } : { action: 'add', videoId: hit.videoId };
      },
    };
  }

  // ------------------------------------------------------------------ ledger: plain JSON, save it after every call

  const newLedger = () => ({ v: 1, links: {}, resolved: {}, playlists: {} });
  const slot = (L, id) => { id = String(id).replace(/^VL/, ''); return (L.playlists[id] = L.playlists[id] || { pending: [], added: [], verified: [], matched: {} }); };
  /** Once, when the person presses Start and before the first write: a restart must follow the same choices, not guess again. */
  function freeze(L, pairing, decisions) {
    decisions = decisions || {};
    const set = (sp, dflt) => { L.links[sp.id] = decisions[sp.id] != null ? String(decisions[sp.id]).replace(/^VL/, '') : dflt; };
    for (const a of pairing.auto) set(a.spotify, ytmId(a.ytm));
    for (const r of pairing.review) set(r.spotify, r.suggested === 'merge' ? ytmId(r.candidates[0].ytm) : 'create');
    for (const c of pairing.create) set(c.spotify, 'create');
  }
  /** Right after a playlist was created. */
  const link = (L, spotifyId, id) => { L.links[spotifyId] = String(id).replace(/^VL/, ''); };
  /** After every offer(): what the Spotify track resolved to, and which song in this playlist stands for it. */
  function remember(L, id, track, hit, answer) {
    if (!hit || !hit.videoId) return;
    const key = trackKey(track);
    L.resolved[key] = { videoId: hit.videoId, title: hit.title, artists: artistNames(hit), album: albumName(hit) || undefined, durationMs: durationOf(hit), videoType: hit.videoType };
    const stands = answer && answer.existing ? answer.existing.videoId : hit.videoId;
    if (stands) slot(L, id).matched[key] = stands;
  }
  /** Before sending a batch. */
  function begin(L, id, videoIds) { const s = slot(L, id); if (s.pending.length) throw new Error('Recover the unfinished batch first'); s.pending = [...new Set(videoIds)]; return s.pending.slice(); }
  /** After YTM answered STATUS_SUCCEEDED. */
  function commit(L, id) { const s = slot(L, id); s.added = [...new Set(s.added.concat(s.pending))]; s.pending = []; }
  /** After a crash, a timeout or an unclear answer: re-read the playlist, then send only what this returns. */
  function recover(L, id, idsNow) {
    const s = slot(L, id), now = new Set(idsNow), missing = s.pending.filter((v) => !now.has(v));
    s.added = [...new Set(s.added.concat(s.pending.filter((v) => now.has(v))))]; s.pending = [];
    return missing;
  }
  /** Final pass once a playlist is finished. Returns ids YTM accepted but does not show. Only verified ids can later count as "removed by user". */
  function verify(L, id, idsNow) {
    const s = slot(L, id), now = new Set(idsNow), lost = s.added.filter((v) => !now.has(v) && !s.verified.includes(v));
    s.verified = [...new Set(s.verified.concat(s.added.filter((v) => now.has(v))))]; s.added = s.added.filter((v) => !lost.includes(v));
    return lost;
  }

  return { pairPlaylists, applyDecisions, planAdditions, createSession, newLedger, freeze, link, remember, begin, commit, recover, verify, makeIdentity, identityFromMatcher, trackKey, markerFor, titleForCreate, isEditable, MAX_PLAYLIST,
    _internals: { fold, parseTitle, describe, compare, describeName, compareNames, compareContents, profile, levenshteinRatio } };
});

};
defs["./runner.js"] = function (module, exports, require) {
/*
 * runner.js - resumable, append-only playlist job runner. No dependencies, no network code of its own.
 * Works in node (require) and in a page / userscript / WebView (window.PlaylistRunner).
 *
 * You inject:
 *   transport  the YouTube Music calls (see "Transport" below)
 *   storage    { append(record): Promise, readAll(): Promise<record[]> }  - append must be atomic + durable
 *   clock      { now(): ms, sleep(ms): Promise }
 *   rng        () => [0,1)
 *
 * The rules that make it safe:
 *   1. No journal, no write: the intent is stored before every write. If storing fails, the write is not sent.
 *   2. The server is the truth: songs to add = wanted - what a fresh read of the playlist shows.
 *   3. After any unclear outcome (timeout, dropped connection, 5xx, crash) it re-reads before it writes again.
 *   4. run() can only create playlists and append songs. Removal exists only in undo()/repairDuplicates(), and only
 *      for setVideoIds this job added and that are not in the backup.
 *
 * Transport (every method async; throw TransportError, use classify() to build it):
 *   listPlaylists()                      -> [{id, title}]
 *   readPlaylist(id)                     -> {title, description, count, items:[{videoId, altVideoId?, setVideoId, title?}]}  ALL pages
 *   readCount(id)                        -> number | null          (header count, one request)
 *   search(track)                        -> videoId | null         (search + matching)
 *   createPlaylist({title, description}) -> playlistId             (always PRIVATE)
 *   addItems(id, videoIds)               -> [{videoId, setVideoId}]  do NOT send dedupeOption: YTM then refuses duplicates
 *   removeItems(id, [{videoId, setVideoId}]), deletePlaylist(id)   (undo only)
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.PlaylistRunner = factory();
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  const SEC = 1000, MIN = 60 * SEC, HOUR = 60 * MIN, DAY = 24 * HOUR;

  const DEFAULTS = {
    batchSize: 50,
    // gap before each request of a class = base + rng * jitter
    pace: {
      search: { base: 1200, jitter: 800 },
      read: { base: 700, jitter: 600 },
      write: { base: 15 * SEC, jitter: 15 * SEC },
      create: { base: 90 * SEC, jitter: 60 * SEC },
    },
    perDay: { write: 200, create: 20 },            // rolling 24 h, counted from the journal
    breather: { every: 400, ms: 2 * MIN },         // long pause after every N searches
    throttle: { base: MIN, factor: 4, cap: HOUR, maxStreak: 4, stopFor: 12 * HOUR },
    createGate: DAY,                               // no new playlists for this long after YTM's "dialog" answer
    transient: { base: 2 * SEC, factor: 2, cap: MIN, max: 6 },
    settle: [10 * SEC, 30 * SEC, 60 * SEC],        // re-reads after an unclear write
    findCreated: [10 * SEC, 30 * SEC, 2 * MIN, 5 * MIN],
    freshPlaylist: 2 * MIN,                        // a just-created playlist refuses edits for ~20 s
    maxTries: 3,                                   // per song, when YTM accepts but it does not appear
    maxRejects: 15,                                // refusals in a row before giving up on one playlist
    maxUnclear: 6,                                 // unclear writes in a row before pausing
    sameSong: null,                                // optional (track, item) => bool, fuzzy "already there" test
    marker: 'ref',
  };

  // ---------------------------------------------------------------- errors
  // kind: unclear | throttled | gated | auth | blocked | rejected
  class TransportError extends Error {
    constructor(kind, message, extra) { super(message || kind); this.name = 'TransportError'; this.kind = kind; Object.assign(this, extra); }
  }
  class Stop extends Error {
    constructor(reason, resumeAt) { super(reason); this.name = 'Stop'; this.reason = reason; this.resumeAt = resumeAt || null; }
  }

  /** Turn an HTTP answer into null (fine) or a TransportError. `body` is parsed JSON, or the raw text if it did not parse. */
  function classify(status, body, headers) {
    const h = headers || {};
    const ra = Number(h['retry-after']);
    const extra = { status, retryAfterMs: Number.isFinite(ra) && ra > 0 ? ra * SEC : 0 };
    const text = typeof body === 'string' ? body : JSON.stringify(body || {});
    if (/creating too many playlists/i.test(text)) return new TransportError('gated', 'too many playlists created', extra);
    if (status === 429 || /automated queries|unusual traffic|recaptcha/i.test(text)) return new TransportError('throttled', 'rate limited', extra);
    if (/account (has been |is )?(suspended|terminated)/i.test(text)) return new TransportError('blocked', 'account problem', extra);
    if (status === 401) return new TransportError('auth', 'signed out', extra);
    if (status === 403) return new TransportError('blocked', 'forbidden', extra);
    if (status === 0 || status === 408 || status >= 500) return new TransportError('unclear', 'no clear answer (' + status + ')', extra);
    if (status >= 400) return new TransportError('rejected', 'refused (' + status + ')', extra);
    if (typeof body === 'string') return new TransportError('unclear', 'unreadable answer', extra);
    const act = body && body.actions && body.actions[0];
    if (act && act.showEngagementPanelEndpoint) return new TransportError('gated', 'YTM asked for a dialog instead of doing it', extra);
    if (body && body.status && !/SUCCEEDED/.test(body.status)) return new TransportError('rejected', body.status, extra);
    return null;
  }

  function backoff(cfg, n, rng, floorMs) {
    const d = Math.min(cfg.cap, cfg.base * Math.pow(cfg.factor, n));
    return Math.max(floorMs || 0, d / 2 + rng() * d / 2);
  }

  // ---------------------------------------------------------------- journal -> state
  function emptyState() {
    return { plan: null, library: null, backups: new Map(), matches: new Map(), pl: new Map(),
      sent: { write: [], create: [] }, last: {}, hold: {}, streak: 0, shrink: new Set(), undo: false, n: 0 };
  }
  function plState(s, key) {
    let p = s.pl.get(key);
    if (!p) s.pl.set(key, p = { createOpen: false, id: null, createdAt: 0, made: false, open: null, own: new Map(), ownSets: new Set(),
      foreign: new Set(), tries: new Map(), failed: new Map(), unclear: new Set(), refused: new Set(), lostCreates: 0, done: false, deleted: false });
    return p;
  }
  function apply(s, r) {
    s.n++;
    const p = r.key !== undefined ? plState(s, r.key) : null;
    switch (r.type) {
      case 'plan': s.plan = r.plan; break;
      case 'library': s.library = new Set(r.ids); break;
      case 'backup': s.backups.set(r.id, { title: r.title, items: r.items, sets: new Set(r.items.map(i => i[1])) }); break;
      case 'match': s.matches.set(r.k, r.v ? { v: r.v } : { v: null, why: r.why }); break;
      case 'create': p.createOpen = true; s.sent.create.push(r.t); break;
      case 'createFailed': p.createOpen = false; if (r.lost) p.lostCreates++; break;
      case 'created': p.createOpen = false; p.id = r.id; p.made = true; p.createdAt = r.t; break;
      case 'add': p.open = { b: r.b, vids: r.vids }; p.done = false; s.sent.write.push(r.t); break;
      case 'addResp': // the server said yes: remember its ids at once, before verifying
        if (p.open && p.open.b === r.b) p.open.map = r.map;
        break;
      case 'addDone':
        p.open = null;
        for (const [v, set, sub] of r.own) { p.own.set(v, { set, sub: !!sub }); p.ownSets.add(set); }
        for (const v of r.tried || []) p.tries.set(v, (p.tries.get(v) || 0) + 1);
        for (const v of r.unclear || []) p.unclear.add(v);
        if (r.status === 'rejected') for (const v of r.tried || []) p.refused.add(v);
        break;
      case 'claim': for (const [v, set] of r.own) { p.own.set(v, { set, sub: false }); p.ownSets.add(set); } break;
      case 'vanished': for (const v of r.vids) { p.own.delete(v); p.tries.set(v, (p.tries.get(v) || 0) + 1); } break;
      case 'foreign': for (const x of r.sets) p.foreign.add(x); break;
      case 'failed': for (const v of r.vids) p.failed.set(v, r.why); break;
      case 'done': p.done = true; break;
      case 'throttled': s.streak++; s.hold.all = r.until; break;
      case 'calm': s.streak = 0; break;
      case 'gate': s.hold.create = r.until; break;
      case 'shrink': for (const x of r.sets) s.shrink.add(x); break;
      case 'undoStart': s.undo = true; break;
      case 'remove': s.sent.write.push(r.t); break;
      case 'deleted': p.deleted = true; break;
      default: break; // stop, note
    }
  }

  // ---------------------------------------------------------------- runner
  class Runner {
    constructor(o) {
      this.t = o.transport; this.store = o.storage; this.clock = o.clock; this.rng = o.rng || Math.random;
      this.o = Object.assign({}, DEFAULTS, o.options || {});
      this.on = o.onEvent || (() => {});
      this.lock = o.lock || (fn => fn()); // in a page: fn => navigator.locks.request('job', {ifAvailable: true}, l => l ? fn() : busy())
      this.s = null; this.next = {}; this.stopping = false; this.searches = 0;
    }
    stop() { this.stopping = true; }

    /** Start (give a plan) or resume (plan is read back from the journal). */
    run(plan) { return this.lock(() => this._guarded(() => this._run(plan))); }
    /** Remove only what this job added. Songs first, then playlists it created and that hold nothing else. */
    undo() { return this.lock(() => this._guarded(() => this._undo())); }
    /** Read everything again and list copies this job may have caused. Changes nothing. */
    audit() { return this.lock(async () => { await this._load(); return this._audit(); }); }
    /** Remove the copies audit() found. */
    repairDuplicates() { return this.lock(() => this._guarded(() => this._repair())); }

    async _guarded(fn) {
      try { await this._load(); await fn(); return this._result('complete'); }
      catch (e) {
        if (e instanceof TransportError) e = new Stop('YouTube Music refused a request: ' + e.message);
        if (!(e instanceof Stop)) throw e;
        await this._log({ type: 'stop', why: e.reason, resumeAt: e.resumeAt });
        return this._result('paused', e);
      }
    }
    async _load() {
      this.s = emptyState();
      for (const r of await this.store.readAll()) apply(this.s, r);
      this.s.sent.create = [...new Set([...(this.o.earlier || []), ...this.s.sent.create])].sort((a, b) => a - b); // other jobs count too
      // keep the spacing across restarts, so a crash loop cannot turn into a burst
      for (const c of ['write', 'create']) {
        const a = this.s.sent[c]; if (a.length) this.next[c] = a[a.length - 1] + this._gap(c);
      }
    }
    async _log(r) {
      r = Object.assign({ v: 1, n: this.s.n, t: this.clock.now() }, r);
      await this.store.append(r);
      apply(this.s, r);
      this.on(r);
    }

    // ---- pacing, holds, retries
    _gap(c) { const p = this.o.pace[c]; return p.base + this.rng() * p.jitter; }
    async _pace(c) {
      if (this.stopping) throw new Stop('stopped by user');
      const cap = this.o.perDay[c];
      if (cap) {
        const now = this.clock.now(), day = this.s.sent[c].filter(t => t > now - DAY);
        if (day.length >= cap) throw new Stop(c === 'create' ? 'enough new playlists for one day' : 'enough changes for one day', day[day.length - 1] + DAY);
      }
      if (c === 'search' && this.searches && this.searches % this.o.breather.every === 0) await this.clock.sleep(this.o.breather.ms);
      const until = Math.max(this.next[c] || 0, this.s.hold.all || 0), wait = until - this.clock.now();
      if (wait > 0) await this.clock.sleep(wait);
      if (this.stopping) throw new Stop('stopped by user');
      this.next[c] = this.clock.now() + this._gap(c);
    }
    async _throttled(e) {
      if (this.s.streak >= this.o.throttle.maxStreak) throw new Stop('YouTube keeps rate limiting', this.clock.now() + this.o.throttle.stopFor);
      await this._log({ type: 'throttled', until: this.clock.now() + backoff(this.o.throttle, this.s.streak, this.rng, e.retryAfterMs) });
    }
    _fatal(e) {
      if (e.kind === 'auth') throw new Stop('signed out of YouTube Music');
      if (e.kind === 'blocked') throw new Stop('YouTube refused the account: ' + e.message);
    }
    /** For requests that change nothing: safe to repeat. */
    async _read(cls, fn) {
      for (let n = 0; ;) {
        await this._pace(cls);
        try { const r = await fn(); if (this.s.streak) await this._log({ type: 'calm' }); return r; }
        catch (e) {
          if (!(e instanceof TransportError)) throw e;
          this._fatal(e);
          if (e.kind === 'throttled') { await this._throttled(e); continue; }
          if (e.kind === 'rejected' || e.kind === 'gated') throw e;
          if (n >= this.o.transient.max) throw new Stop('No usable answer from YouTube Music: ' + e.message);
          await this.clock.sleep(backoff(this.o.transient, n++, this.rng));
        }
      }
    }

    // ---- the job
    async _run(plan) {
      if (this.s.undo) throw new Stop('this job was undone');
      if (!this.s.plan) { if (!plan) throw new Error('no job to resume'); await this._log({ type: 'plan', plan }); }
      const pls = this.s.plan.playlists;

      // 1. backup before any write
      if (!this.s.library) await this._log({ type: 'library', ids: (await this._read('read', () => this.t.listPlaylists())).map(p => p.id) });
      const ids = new Set([...pls.map(p => p.targetId).filter(Boolean), ...(this.s.plan.alsoBackUp || [])]);
      for (const id of ids) {
        if (this.s.backups.has(id)) continue;
        const r = await this._readAll(id);
        await this._log({ type: 'backup', id, title: r.title, items: r.items.map(i => [i.videoId, i.setVideoId, i.title || '']) });
      }

      // 2. playlist by playlist: match, create, append, verify
      let deferred = null;
      for (const p of pls) {
        const ps = plState(this.s, p.key);
        if (ps.done) continue;
        for (const tr of p.tracks) await this._match(tr);
        await this._flushHeld();
        let id = p.targetId;
        if (!id) {
          try { id = await this._ensureCreated(p, ps); }
          catch (e) { if (e instanceof Stop && e.deferOnly) { deferred = e; continue; } throw e; }
        }
        await this._fill(p, ps, id);
        await this._log({ type: 'done', key: p.key });
      }
      if (deferred) throw deferred;
    }

    async _flushHeld() {
      if (!this.held || !this.held.length) return;
      if (!this.searchOk) throw new Stop('YouTube Music search is not answering as expected');
      for (const k of this.held.splice(0)) await this._log({ type: 'match', k, v: null, why: 'search refused' });
    }
    async _match(tr) {
      if (this.s.matches.has(tr.k)) return;
      let v = tr.v || null, why = 'not found';
      if (!v) {
        try { v = await this._read('search', () => { this.searches++; return this.t.search(tr); }); this.refused = 0; this.searchOk = true; }
        catch (e) {
          if (!(e instanceof TransportError)) throw e;
          // One odd song is normal. Several in a row means search itself is broken: stop, journal nothing, retry on Continue.
          this.refused = (this.refused || 0) + 1;
          if (this.refused >= 3) throw new Stop('YouTube Music search is not answering as expected');
          (this.held = this.held || []).push(tr.k); return;            // not written off until search is known to work
        }
      }
      if (this.searchOk) await this._flushHeld();
      await this._log(v ? { type: 'match', k: tr.k, v } : { type: 'match', k: tr.k, v: null, why });
    }

    // ---- create. An unclear create is resolved by looking for our marker in the description.
    _marker(p) { return this.o.marker + ':' + this.s.plan.jobId + ':' + p.key; }
    async _findCreated(p, waits) {
      const mark = this._marker(p), taken = new Set([...this.s.pl.values()].map(x => x.id).filter(Boolean));
      for (const w of waits) {
        await this.clock.sleep(w);
        for (const c of await this._read('read', () => this.t.listPlaylists())) {
          if (this.s.library.has(c.id) || taken.has(c.id)) continue;
          const r = await this._read('read', () => this.t.readPlaylist(c.id));
          if ((r.description || '').split(/\s+/).includes(mark)) return c.id;
        }
      }
      return null;
    }
    async _ensureCreated(p, ps) {
      const defer = (why, at) => Object.assign(new Stop(why, at), { deferOnly: true });
      for (let tries = 0; !ps.id;) {
        if (ps.createOpen) {
          const id = await this._findCreated(p, this.o.findCreated);
          await this._log(id ? { type: 'created', key: p.key, id, found: true } : { type: 'createFailed', key: p.key, why: 'unclear, not found', lost: true });
          if (id) break;
        }
        if (tries++ >= this.o.maxUnclear) throw new Stop('cannot create playlists right now');
        if ((this.s.hold.create || 0) > this.clock.now()) throw defer('YouTube is limiting new playlists', this.s.hold.create);
        try { await this._pace('create'); }
        catch (e) { if (e instanceof Stop && e.resumeAt) e.deferOnly = true; throw e; }
        const mark = this._marker(p);
        await this._log({ type: 'create', key: p.key, title: p.title });
        try {
          const id = await this.t.createPlaylist({ title: p.title, description: ((p.description || '') + ' ' + mark).trim() });
          await this._log({ type: 'created', key: p.key, id });
        } catch (e) {
          if (!(e instanceof TransportError)) throw e;
          if (e.kind === 'unclear') continue;                        // createOpen stays set -> look for it first
          await this._log({ type: 'createFailed', key: p.key, why: e.kind });
          this._fatal(e);
          if (e.kind === 'throttled') await this._throttled(e);
          else if (e.kind === 'gated') await this._log({ type: 'gate', until: this.clock.now() + this.o.createGate });
          else throw new Stop('YouTube refused to create "' + p.title + '"');
        }
      }
      return ps.id;
    }

    // ---- append until a fresh read shows every wanted song
    _wanted(p) {
      const out = new Map();
      for (const tr of p.tracks) { const m = this.s.matches.get(tr.k); if (m && m.v && !out.has(m.v)) out.set(m.v, tr); }
      return out;
    }
    _index(cur) {
      const vids = new Set(), sets = new Set();
      for (const i of cur.items) { sets.add(i.setVideoId); vids.add(i.videoId); if (i.altVideoId) vids.add(i.altVideoId); }
      return { cur, vids, sets };
    }
    _has(ps, ix, v, tr) {
      const o = ps.own.get(v);
      if (o && ix.sets.has(o.set)) return true;     // our item, even if YTM lists it under another videoId
      if (ix.vids.has(v)) return true;
      return !!this.o.sameSong && ix.cur.items.some(i => this.o.sameSong(tr, i));
    }
    /** A read that lost a page would make songs look missing. If the header count disagrees, only trust two equal reads. */
    async _readAll(id) {
      for (let prev = -1, n = 0; ; n++) {
        const r = await this._read('read', () => this.t.readPlaylist(id));
        if (typeof r.count !== 'number' || r.count === r.items.length || r.items.length === prev) return r;
        if (n >= 5) throw new Stop('cannot read "' + r.title + '" reliably');
        prev = r.items.length;
        await this.clock.sleep(this.o.settle[0]);
      }
    }
    async _fullRead(p, id) {
      const base = this.s.backups.get(id);
      for (let n = 0; ; n++) {
        const ix = this._index(await this._readAll(id));
        const lost = base ? [...base.sets].filter(x => !ix.sets.has(x) && !this.s.shrink.has(x)) : [];
        if (!lost.length) return ix;
        if (n < 2) { await this.clock.sleep(this.o.settle[n] || SEC); continue; }
        await this._log({ type: 'shrink', id, sets: lost });         // recorded, so the next run may go on
        throw new Stop(lost.length + ' song(s) that were in "' + base.title + '" before the run are gone; nothing here removes songs, please check');
      }
    }
    /** Close the open batch: which of our songs are really there, under which setVideoId? */
    async _close(p, ps, ix, wanted, status) {
      const open = ps.open, base = this.s.backups.get(p.targetId), own = [];
      const known = new Set([...ps.ownSets, ...ps.foreign, ...(base ? base.sets : [])]);
      const news = ix.cur.items.filter(i => !known.has(i.setVideoId)), used = new Set();
      const told = new Map((open.map || []).map(([v, set]) => [v, set]));
      const pick = f => news.find(i => !used.has(i.setVideoId) && f(i));
      for (const v of open.vids) {
        const it = (told.has(v) && pick(i => i.setVideoId === told.get(v))) || pick(i => i.videoId === v || i.altVideoId === v);
        if (it) { used.add(it.setVideoId); own.push([v, it.setVideoId, it.videoId !== v]); }
      }
      if (this.o.sameSong) for (const v of open.vids) { // stored under another videoId and the answer got lost
        if (own.some(o => o[0] === v)) continue;
        const it = pick(i => this.o.sameSong(wanted.get(v), i));
        if (it) { used.add(it.setVideoId); own.push([v, it.setVideoId, true]); }
      }
      const got = new Set(own.map(o => o[0])), gone = open.vids.filter(v => !got.has(v));
      await this._log({ type: 'addDone', key: p.key, b: open.b, status, own,
        tried: status === 'ok' || (status === 'rejected' && open.vids.length === 1) ? gone : [], unclear: status === 'unclear' || status === 'throttled' ? open.vids : [] });
      return gone;
    }
    async _settle(p, ps, id, wanted, waits) {
      let ix;
      for (const w of waits) {
        await this.clock.sleep(w);
        ix = await this._fullRead(p, id);
        const told = new Map((ps.open.map || []).map(([v, set]) => [v, set]));
        if (ps.open.vids.every(v => ix.sets.has(told.get(v)) || ix.vids.has(v))) break;
      }
      return ix;
    }
    async _fill(p, ps, id) {
      const wanted = this._wanted(p), o = this.o;
      let ix;
      if (ps.open) { // a previous run died somewhere around a write
        ix = await this._settle(p, ps, id, wanted, o.settle);
        await this._close(p, ps, ix, wanted, ps.open.map ? 'ok' : 'unclear');
      } else ix = await this._fullRead(p, id);
      let sure = true, size = o.batchSize, rejects = 0, unclear = 0;

      for (;;) {
        await this._noteForeign(p, ps, ix);
        const missing = [...wanted].filter(([v, tr]) => !ps.failed.has(v) && !this._has(ps, ix, v, tr)).map(([v]) => v);
        if (missing.some(v => ps.own.has(v))) { // confirmed earlier, not in this read: a stale read, or really gone?
          const gone = () => missing.filter(v => ps.own.has(v) && !this._has(ps, ix, v, wanted.get(v)));
          for (const w of o.settle) { await this.clock.sleep(w); ix = await this._fullRead(p, id); if (!gone().length) break; }
          sure = true;
          const v = gone(); if (v.length) await this._log({ type: 'vanished', key: p.key, vids: v });
          continue;
        }
        const given = missing.filter(v => (ps.tries.get(v) || 0) >= o.maxTries);
        if (given.length) { await this._log({ type: 'failed', key: p.key, vids: given, why: given.every(v => ps.refused.has(v)) ? 'YouTube Music refused it' : 'YouTube Music did not keep it' }); continue; }
        if (!missing.length) {
          if (sure) return;
          ix = await this._fullRead(p, id); sure = true; continue;   // final check against a full read
        }
        if (rejects >= o.maxRejects) { await this._log({ type: 'failed', key: p.key, vids: missing, why: 'playlist refuses more songs' }); continue; }
        if (unclear >= o.maxUnclear) throw new Stop('no clear answers from YouTube Music');

        const vids = missing.slice(0, size), b = this.s.n;
        await this._pace('write');
        await this._log({ type: 'add', key: p.key, id, b, vids });   // intent first
        let err = null;
        try {
          const res = await this.t.addItems(id, vids);
          await this._log({ type: 'addResp', key: p.key, b, map: res.map(r => [r.videoId, r.setVideoId]) });
        } catch (e) { if (!(e instanceof TransportError)) throw e; err = e; }

        if (!err) {
          rejects = 0; unclear = 0;
          if (this.s.streak) await this._log({ type: 'calm' });
          // cheap check: ids for every song, and the header count grew by exactly that many
          const map = ps.open.map, told = new Set(map.map(m => m[0]));
          const before = ix.cur.count;
          if (before !== null && before !== undefined && map.every(m => m[1]) && vids.every(v => told.has(v))) {
            const count = await this._read('read', () => this.t.readCount(id));
            if (count === before + vids.length) {
              for (const [v, set] of map) { ix.cur.items.push({ videoId: v, setVideoId: set }); }
              ix.cur.count = count; ix = this._index(ix.cur); sure = false;
              await this._log({ type: 'addDone', key: p.key, b, status: 'ok', own: map.map(m => [m[0], m[1], false]), tried: [] });
              size = Math.min(o.batchSize, size * 2);
              continue;
            }
          }
          ix = await this._settle(p, ps, id, wanted, o.settle);
          sure = true;
          await this._close(p, ps, ix, wanted, 'ok');
          size = Math.min(o.batchSize, size * 2);
          continue;
        }

        sure = true;
        if (err.kind === 'auth' || err.kind === 'blocked') {
          await this._close(p, ps, ix, wanted, 'rejected-all'); this._fatal(err);
        }
        if (err.kind === 'throttled' || err.kind === 'gated') {
          await this._throttled(err);
          ix = await this._settle(p, ps, id, wanted, [0]);
          await this._close(p, ps, ix, wanted, 'throttled');
        } else if (err.kind === 'rejected') {
          const young = ps.made && this.clock.now() - ps.createdAt < o.freshPlaylist;
          ix = await this._settle(p, ps, id, wanted, [young ? 20 * SEC : 5 * SEC]);
          await this._close(p, ps, ix, wanted, young ? 'too early' : 'rejected');
          if (!young) { rejects++; size = Math.max(1, Math.floor(vids.length / 2)); }
        } else {
          unclear++;
          ix = await this._settle(p, ps, id, wanted, o.settle);
          await this._close(p, ps, ix, wanted, 'unclear');
        }
      }
    }
    /** New items that no batch explains. A song we sent without a clear answer that turns up late is ours;
     *  anything else was added by somebody else (you, on another device): never ours, never removed by undo. */
    async _noteForeign(p, ps, ix) {
      const base = this.s.backups.get(p.targetId), own = [], sets = [], took = new Set();
      for (const i of ix.cur.items) {
        const x = i.setVideoId;
        if (ps.ownSets.has(x) || ps.foreign.has(x) || (base && base.sets.has(x))) continue;
        const v = [i.videoId, i.altVideoId].find(y => y && ps.unclear.has(y) && !ps.own.has(y) && !took.has(y));
        if (v) { took.add(v); own.push([v, x]); } else sets.push(x);
      }
      if (own.length) await this._log({ type: 'claim', key: p.key, own });
      if (sets.length) await this._log({ type: 'foreign', key: p.key, sets });
    }

    // ---- undo / repair: the only code that removes anything
    async _remove(p, ps, id, pickItems) {
      const base = this.s.backups.get(id);
      if (!ps.made && !base) throw new Error('refusing to remove from a playlist without a backup');
      for (let n = 0; ; n++) {
        const ix = await this._fullRead(p, id);
        const items = pickItems(ix).filter(i => !(base && base.sets.has(i.setVideoId)));
        if (!items.length) return ix;
        if (n > 200) throw new Stop('YouTube keeps refusing removals');
        const part = items.slice(0, this.o.batchSize).map(i => ({ videoId: i.videoId, setVideoId: i.setVideoId }));
        await this._pace('write');
        await this._log({ type: 'remove', key: p.key, id, sets: part.map(i => i.setVideoId) });
        try { await this.t.removeItems(id, part); }
        catch (e) {
          if (!(e instanceof TransportError)) throw e;
          this._fatal(e);
          if (e.kind === 'throttled') await this._throttled(e); else await this.clock.sleep(this.o.settle[0]);
        }
      }
    }
    async _undo() {
      if (!this.s.plan) throw new Error('no job to undo');
      if (!this.s.undo) await this._log({ type: 'undoStart' });
      for (const p of this.s.plan.playlists) {
        const ps = plState(this.s, p.key);
        if (ps.createOpen) {
          const id = await this._findCreated(p, this.o.findCreated);
          await this._log(id ? { type: 'created', key: p.key, id, found: true } : { type: 'createFailed', key: p.key, why: 'unclear, not found', lost: true });
        }
        const id = p.targetId || ps.id;
        if (!id || ps.deleted || (!ps.made && !this.s.backups.has(id))) continue;
        if (ps.open) {
          const w = this._wanted(p), ix = await this._settle(p, ps, id, w, this.o.settle);
          await this._close(p, ps, ix, w, ps.open.map ? 'ok' : 'unclear');
        }
        if (!ps.ownSets.size && !ps.made) continue;
        // a playlist of ours that is already gone (deleted just before a crash, or by hand) needs no undo
        if (ps.made) {
          try { await this._read('read', () => this.t.readPlaylist(id)); }
          catch (e) {
            if (!(e instanceof TransportError) || (await this._read('read', () => this.t.listPlaylists())).some(c => c.id === id)) throw e;
            await this._log({ type: 'deleted', key: p.key }); continue;
          }
        }
        const ix = await this._remove(p, ps, id, x => x.cur.items.filter(i => ps.ownSets.has(i.setVideoId)));
        if (ps.made && !ix.cur.items.length && (ix.cur.description || '').split(/\s+/).includes(this._marker(p))) {
          await this._pace('write');
          await this._log({ type: 'remove', key: p.key, id, playlist: true });
          try { await this.t.deletePlaylist(id); } catch (e) { if (!(e instanceof TransportError)) throw e; this._fatal(e); if (e.kind !== 'unclear') continue; }
          await this._log({ type: 'deleted', key: p.key });
        }
      }
    }
    /** A copy counts as ours only if we once sent that song and never got a clear answer. */
    _copies(p, ps, ix) {
      const base = this.s.backups.get(p.targetId), out = [], seen = new Set();
      for (const i of ix.cur.items) {
        if (!seen.has(i.videoId)) { seen.add(i.videoId); continue; }
        if (ps.unclear.has(i.videoId) && !(base && base.sets.has(i.setVideoId))) out.push(i);
      }
      return out;
    }
    async _audit() {
      const copies = [], strays = await this._strays();
      for (const p of this.s.plan.playlists) {
        const ps = plState(this.s, p.key), id = p.targetId || ps.id;
        if (id && !ps.deleted) for (const i of this._copies(p, ps, await this._fullRead(p, id))) copies.push({ key: p.key, videoId: i.videoId, setVideoId: i.setVideoId });
      }
      return { copies, strays };
    }
    /** Playlists we created without getting an answer, which showed up only after we had created another one. */
    async _strays() {
      const pls = this.s.plan.playlists.filter(p => plState(this.s, p.key).lostCreates);
      if (!pls.length) return [];
      const marks = new Set(pls.map(p => this._marker(p))), out = [];
      const taken = new Set([...this.s.pl.values()].map(x => x.id).filter(Boolean));
      for (const c of await this._read('read', () => this.t.listPlaylists())) {
        if (this.s.library.has(c.id) || taken.has(c.id)) continue;
        const r = await this._read('read', () => this.t.readPlaylist(c.id));
        if (!r.items.length && (r.description || '').split(/\s+/).some(w => marks.has(w))) out.push(c.id);
      }
      return out;
    }
    async _repair() {
      for (const id of await this._strays()) {
        await this._pace('write');
        await this._log({ type: 'remove', id, playlist: true });
        try { await this.t.deletePlaylist(id); } catch (e) { if (!(e instanceof TransportError)) throw e; this._fatal(e); }
      }
      for (const p of this.s.plan.playlists) {
        const ps = plState(this.s, p.key), id = p.targetId || ps.id;
        if (id && !ps.deleted && ps.unclear.size) await this._remove(p, ps, id, x => this._copies(p, ps, x));
      }
    }

    // ---- what happened to every single track
    _result(status, stop) {
      const report = (this.s.plan ? this.s.plan.playlists : []).map(p => {
        const ps = plState(this.s, p.key), r = { key: p.key, title: p.title, id: p.targetId || ps.id, created: ps.made, done: ps.done,
          added: [], otherVersion: [], alreadyThere: [], notFound: [], failed: [], waiting: [] };
        for (const tr of p.tracks) {
          const m = this.s.matches.get(tr.k);
          if (!m) r.waiting.push(tr.k);
          else if (!m.v) r.notFound.push(tr.k);
          else if (ps.failed.has(m.v)) r.failed.push([tr.k, ps.failed.get(m.v)]);
          else if (ps.own.has(m.v)) (ps.own.get(m.v).sub ? r.otherVersion : r.added).push(tr.k);
          else if (ps.done) r.alreadyThere.push(tr.k);
          else r.waiting.push(tr.k);
        }
        return r;
      });
      return { status, reason: stop ? stop.reason : null, resumeAt: stop ? stop.resumeAt : null, report };
    }
  }

  return { Runner, TransportError, Stop, classify, backoff, DEFAULTS, emptyState, apply };
});

};
defs["./engine.js"] = function (module, exports, require) {
'use strict';
/* Joins the parts: YouTube Music client, playlist pairing, song matcher and the append-only job runner. */
const YTM = require('./ytm.js'), Matcher = require('./matcher.js'), Pairing = require('./pairing.js'), { Runner, TransportError } = require('./runner.js');

const KIND = { 'rate-limited': 'throttled', gated: 'gated', 'signed-out': 'auth', 'wrong-account': 'auth', uncertain: 'unclear' };
async function translated(fn) {
  try { return await fn(); } catch (e) { if (e.name !== 'YtmError') throw e; throw new TransportError(KIND[e.kind] || 'rejected', e.message, { status: e.status }); }
}
const toTrack = t => ({ videoId: t.videoId, title: t.title, artists: t.artists, album: t.album, durationMs: t.seconds ? t.seconds * 1000 : null, videoType: t.type, isAvailable: t.available });

/** Every playlist in the library with its songs. A short read is repeated once; two equal reads are believed. */
async function scan(yt, sleep, onProgress, extra = []) {
  let readOk = 0, unread = 0, last = null;
  const out = [], lib = (await yt.library()).filter(p => !/^(LM|SE|WL)$/.test(p.id));
  for (const id of extra) if (!lib.some(p => p.id === id)) lib.push({ id, title: '', owned: null }); // made by us, maybe not listed yet
  for (const [i, p] of lib.entries()) {
    onProgress(i, lib.length, p.title);
    if (p.owned === false) { out.push({ id: p.id, name: p.title, editable: false, tracks: [] }); continue; }
    let r;
    try { r = await yt.playlist(p.id); } catch (e) {
      if (p.owned || !['not-found', 'bad-shape', 'http'].includes(e.kind)) throw e;
      if (e.kind !== 'not-found') { unread++; last = e; }
      if (!extra.includes(p.id)) out.push({ id: p.id, name: p.title, editable: false, tracks: [] });
      continue;
    }
    readOk++;
    if (!r.complete) { await sleep(3000); const again = await yt.playlist(p.id); again.complete = again.complete || again.tracks.length === r.tracks.length; r = again; }
    out.push({ id: p.id, name: r.title || p.title, editable: r.owned, description: r.description, complete: r.complete, tracks: r.tracks.map(toTrack), raw: r.tracks.map(t => [t.videoId, t.setVideoId, t.title, t.artists.map(a => a.name).join(', ')]) });
    await sleep(500);
  }
  // Planning without knowing the existing playlists would create second copies of them.
  if (unread && !readOk) throw last;
  out.unread = unread;
  return out;
}

const memoryOf = (t, memory) => { const key = t.uri || Matcher.trackKey(t); return memory.get('s2:' + key) || memory.get('s:' + key); };
/** What is there and what is not, using what earlier searches resolved to. A song accepted by hand counts as there. */
function planned(pair, memory) {
  const resolved = {}, ids = new Set(((pair.ytm && pair.ytm.tracks) || []).map(t => t.videoId));
  for (const s of pair.sources) for (const t of s.tracks) { const m = memoryOf(t, memory); if (t.uri && m && m.status === 'match') resolved[t.uri] = m.hit; }
  const add = Pairing.planAdditions(pair, { resolved });
  add.byHand = add.toAdd.filter(x => { const m = memoryOf(x.track, memory); return m && m.hit && ids.has(m.hit.videoId); });
  add.toAdd = add.toAdd.filter(x => !add.byHand.includes(x));
  return add;
}
/** Read-only comparison, one line per Spotify playlist. */
function compare(sources, decisions, ytmLists, memory) {
  return sources.map(sp => {
    const id = decisions[sp.id], ytm = ytmLists.find(p => p.id === id) || null, out = { name: sp.name, total: sp.tracks.length, target: ytm && ytm.name, leftOut: id === 'skip', there: 0, repeats: 0, missing: [], removed: sp.skipped || [], blocked: null };
    if (out.leftOut) return out;
    const add = planned({ ytm, sources: [sp], title: sp.name }, memory);
    out.blocked = add.blocked; out.there = add.alreadyThere.length + add.byHand.length; out.repeats = add.duplicatesInSource.length;
    out.missing = add.toAdd.concat(add.overflow, add.cannotAdd).map(x => { const m = memoryOf(x.track, memory); return { title: x.track.title, artists: x.track.artists || [], closest: m && m.hit ? m.hit.title + ' - ' + m.hit.artists.map(a => a.name).join(', ') : '' }; });
    return out;
  });
}

/** pairing + choices -> the runner's plan. Existing playlists come first: they need no "create", which YouTube limits most. */
function makePlan(pairing, decisions, ytmLists, jobId, trial, memory = new Map()) {
  let work = Pairing.applyDecisions(pairing, decisions, ytmLists).map(pair => ({ pair, add: planned(pair, memory) }));
  const notes = [];
  for (const { pair, add } of work) {
    const name = pair.ytm ? pair.ytm.name : pair.title;
    if (add.blocked) notes.push(name + ': could not be read completely, so it was left alone. Run again later.');
    const lost = pair.sources.reduce((n, s) => n + (s.skipped || []).length, 0) + add.cannotAdd.length;
    if (lost) notes.push(name + ': ' + lost + ' podcast episodes or removed songs were left out.');
    if (add.overflow.length) notes.push(name + ': ' + add.overflow.length + ' songs do not fit (YouTube Music allows 5,000 per playlist).');
  }
  work = work.filter(w => !w.add.blocked && w.add.toAdd.length).sort((a, b) => !a.pair.ytm - !b.pair.ytm);
  if (trial) { const fresh = work.filter(w => !w.pair.ytm); work = (fresh.length ? fresh : work).sort((a, b) => a.add.toAdd.length - b.add.toAdd.length).slice(0, 1); }
  const playlists = work.map(({ pair, add }) => {
    const key = pair.sources[0].id;
    return { key, title: pair.ytm ? pair.ytm.name : pair.title, targetId: pair.ytm ? pair.ytm.id : null, description: pair.description || '',
      tracks: add.toAdd.slice(0, trial ? 5 : undefined).map((x, i) => ({ k: key + ':' + i, target: pair.ytm ? pair.ytm.id : undefined, uri: x.track.uri, title: x.track.title, artists: x.track.artists, album: x.track.album, durationMs: x.track.durationMs, isrc: x.track.isrc, explicit: x.track.explicit })) };
  });
  return { plan: { jobId, playlists }, notes };
}

/** notes: {get(key), put(key, value)} remembers search results, so a restart or a second playlist never repeats a search. */
function transport(yt, notes, sleep) {
  const sessions = new Map();
  const answerFor = async tr => {
    const key = tr.uri || Matcher.trackKey(tr), known = notes.get('s2:' + key) || (o => (o && o.status === 'match' ? o : null))(notes.get('s:' + key)); // 1.0.2 missed top results: only its matches count
    if (known) return known;
    let n = 0;
    const look = async (q, filter) => {
      if (n++) await sleep(1200);
      return (await yt.search(q, filter)).map(c => ({ ...c, resultType: filter === 'songs' || /_ATV$/.test(c.type || '') ? 'song' : 'video', videoType: c.type, durationSec: c.seconds, isAvailable: c.available }));
    };
    let r = await Matcher.matchTrack(tr, look);
    if (r.status !== 'match') {                                    // the open search shows the best-known version on top
      const wide = Matcher.pickBest(tr, await look(Matcher.buildQueries(tr)[0].query, null));
      const official = x => [x, ...(x.alternatives || [])].find(y => y.candidate && y.candidate.resultType === 'song');
      const best = wide.status === 'match' ? wide : (r.status === 'unsure' && official(r)) || (wide.status === 'unsure' && official(wide)) || (r.status === 'none' ? wide : r);
      r = { status: best.status || 'unsure', candidate: best.candidate, reasons: best.reasons };
    }
    const slim = c => c && { videoId: c.videoId, title: c.title, artists: c.artists, album: c.album, durationMs: c.durationSec ? c.durationSec * 1000 : null, videoType: c.videoType };
    const out = { status: r.status, hit: slim(r.candidate), why: (r.reasons || []).filter(x => /^doubt/.test(x)).join('; ').replace(/doubt: /g, '') };
    await notes.put('s2:' + key, out);
    return out;
  };
  return {
    listPlaylists: () => translated(() => yt.library()),
    readPlaylist: id => translated(async () => {
      const p = await yt.playlist(id).catch(e => { if (e.kind === 'bad-shape' || e.kind === 'not-found') throw new TransportError('unclear', e.message); throw e; }); // new playlists take a moment
      return { title: p.title, description: p.description, count: p.count, items: p.tracks }; }),
    readCount: id => translated(async () => { const d = YTM.parsePlaylist(await yt.call('browse', { browseId: 'VL' + id })); return d.count; }),
    search: tr => translated(async () => {
      if (tr.v) return tr.v;
      const r = await answerFor(tr);
      if (r.status !== 'match') { await notes.put('u:' + tr.k, { status: r.status, hit: r.hit, why: r.why }); return null; }
      if (!tr.target) return r.hit.videoId;
      if (!sessions.has(tr.target)) {
        const p = await yt.playlist(tr.target);
        sessions.set(tr.target, Pairing.createSession({ ytm: { id: tr.target, name: p.title, editable: true, complete: true, tracks: p.tracks.map(toTrack) } }));
      }
      const a = sessions.get(tr.target).offer(tr, r.hit);      // same song, other upload: it is already there
      return a.action === 'skip' && a.existing ? a.existing.videoId : r.hit.videoId;
    }),
    createPlaylist: ({ title, description }) => translated(async () => (await yt.create(title, description)).id),
    // No dedupeOption on purpose: YouTube Music then refuses a batch that holds a song already there.
    addItems: (id, vids) => translated(async () => {
      const r = YTM.parseEdit(await yt.call('browse/edit_playlist', { playlistId: id, actions: vids.map(v => ({ action: 'ACTION_ADD_VIDEO', addedVideoId: v })) }));
      if (r.outcome === 'ok') return r.added;
      throw new TransportError(r.outcome === 'gated' ? 'gated' : 'rejected', 'YouTube Music answered: ' + r.outcome);
    }),
    removeItems: (id, items) => translated(() => yt.call('browse/edit_playlist', { playlistId: id, actions: items.map(i => ({ action: 'ACTION_REMOVE_VIDEO', setVideoId: i.setVideoId, removedVideoId: i.videoId })) })),
    deletePlaylist: id => translated(() => yt.call('playlist/delete', { playlistId: id })),
  };
}
module.exports = { YTM, Pairing, Runner, scan, makePlan, compare, transport };

};
defs["./app.js"] = function (module, exports, require) {
'use strict';
/* The screens. Runs inside music.youtube.com. No innerHTML (Trusted Types) and no page-world assumptions. */
const { YTM, Pairing, Runner, scan, makePlan, compare, transport } = require('./engine.js'), { readFiles } = require('./source.js');
const TEST = false; // replaced by the browser test only, to shorten the pauses
const sleepMs = ms => new Promise(r => setTimeout(r, TEST ? Math.min(ms, 2) : ms));

// ---- storage: IndexedDB, append only
const openLog = name => new Promise((ok, no) => {
  const q = indexedDB.open('cratehop-' + name, 1);
  q.onupgradeneeded = () => q.result.createObjectStore('j', { autoIncrement: true });
  q.onerror = () => no(q.error);
  q.onsuccess = () => { const db = q.result; ok({
    append: r => new Promise((y, n) => { const t = db.transaction('j', 'readwrite', { durability: 'strict' }); t.objectStore('j').add(JSON.stringify(r)); t.oncomplete = () => y(); t.onabort = t.onerror = () => n(t.error); }),
    readAll: () => new Promise((y, n) => { const g = db.transaction('j').objectStore('j').getAll(); g.onsuccess = () => y(Array.from(g.result, x => JSON.parse(x))); g.onerror = () => n(g.error); }) }); };
});
const openNotes = async () => { const log = await openLog('notes'), m = new Map((await log.readAll()).map(r => [r.k, r.v])); return { get: k => m.get(k), put: async (k, v) => { m.set(k, v); await log.append({ k, v }); } }; };

// ---- page access, whichever world the script manager put us in
const page = window.wrappedJSObject || window;
function config() {
  try { const c = YTM.readPageConfig(page); if (c.context) return Object.assign(c, { context: JSON.parse(JSON.stringify(c.context)) }); } catch (e) { /* isolated world */ }
  return YTM.configFromHtml([...document.scripts].map(s => s.textContent).join('\n'));
}
/* global content */
const pageFetch = typeof content === 'object' && content && content.fetch ? content.fetch.bind(content) : window.fetch.bind(window);
const client = () => YTM.createClient({ fetch: pageFetch, getConfig: config, getCookie: () => document.cookie, origin: location.origin, sleep: sleepMs });

// ---- little DOM kit
const CSS = {
  button: 'position:fixed;right:14px;bottom:150px;z-index:2147483646;border:0;border-radius:14px;padding:13px 17px;background:#0b6e5f;color:#fff;font:700 15px system-ui,sans-serif;box-shadow:0 3px 14px #0007;',
  sheet: 'position:fixed;inset:0;z-index:2147483647;overflow:auto;background:#f6f1e7;color:#1d2b2a;font:16px/1.5 system-ui,sans-serif;',
  box: 'max-width:620px;margin:0 auto;padding:18px 18px 60px;',
  main: 'display:block;width:100%;min-height:52px;margin:14px 0 0;border:0;border-radius:12px;background:#0b6e5f;color:#fff;font:700 17px system-ui,sans-serif;',
  plain: 'display:block;width:100%;min-height:48px;margin:10px 0 0;border:2px solid #0b6e5f;border-radius:12px;background:transparent;color:#0b6e5f;font:600 16px system-ui,sans-serif;',
  h: 'font:800 25px/1.2 system-ui,sans-serif;margin:14px 0 8px;', h2: 'font:700 18px/1.3 system-ui,sans-serif;margin:24px 0 6px;', p: 'margin:8px 0;', small: 'margin:4px 0;font-size:14px;color:#4b5a58;',
  card: 'background:#fff;border-radius:12px;padding:12px 14px;margin:10px 0;', select: 'width:100%;min-height:46px;margin-top:8px;padding:0 8px;border:2px solid #b9c4c0;border-radius:10px;background:#fff;color:#1d2b2a;font:16px system-ui,sans-serif;',
  err: 'background:#fbe3dc;color:#7a1f0c;border-radius:12px;padding:12px 14px;margin:12px 0;', track: 'height:12px;border-radius:6px;background:#d9ded6;overflow:hidden;margin:14px 0;', fill: 'height:100%;background:#0b6e5f;',
};
const el = (tag, css, ...kids) => { const n = document.createElement(tag); if (css) n.style.cssText = CSS[css] || css; for (const k of kids) if (k != null) n.append(k); return n; };
const tap = (label, fn, css = 'main') => { const b = el('button', css, label); b.type = 'button'; b.addEventListener('click', async () => { if (b.disabled) return; b.disabled = true; try { await fn(); } catch (e) { fail(e); } b.disabled = false; }); return b; };
const save = (name, text, type) => { const a = el('a'); a.href = URL.createObjectURL(new Blob([text], { type })); a.download = name; a.click(); /* never attached: YouTube Music swallows clicks on links in its page */ setTimeout(() => URL.revokeObjectURL(a.href), 60000); };
const copy = async text => {
  try { await navigator.clipboard.writeText(text); return true; } catch (e) { /* older way below */ }
  const t = el('textarea', 'width:100%;height:120px'); t.value = text; box.append(t); t.select(); const ok = document.execCommand('copy'); if (ok) t.remove(); return ok;
};
const many = (n, one, more) => n.toLocaleString() + ' ' + (n === 1 ? one : more || one + 's');

let host, sheet, box, opener;
function show(...kids) { box.replaceChildren(el('div', 'display:flex;justify-content:space-between;align-items:center', el('b', 'color:#0b6e5f', 'Cratehop'), tap('Close', async () => { sheet.style.display = 'none'; }, 'border:0;background:none;color:#0b6e5f;font:600 16px system-ui;padding:10px;')), ...kids.filter(k => k != null)); sheet.scrollTop = 0; }
const PLAIN = { 'signed-out': 'You are not signed in to YouTube Music in this browser. Sign in with the button at the top of the page, then open Cratehop again.', 'wrong-account': 'The account on this page changed. Reload the page and check which account is signed in.', 'rate-limited': 'YouTube asked for a break. Wait about 15 minutes, then try again.', uncertain: 'There was no answer from YouTube Music. Check your connection and try again.' };
function fail(e) { console.error('[Cratehop]', e); box.append(el('div', 'err', PLAIN[e.kind] || e.message || String(e), el('div', 'small', 'Nothing of yours was removed. Technical detail: ' + (e.kind || e.name) + ' - ' + e.message + ' [' + (window.wrappedJSObject ? 'isolated' : 'page') + ']')));
  if (!runner) box.append(tap('Try again', home, 'plain')); sheet.scrollTop = sheet.scrollHeight; }

// ---- screens
let notes, yt, account, runner;
const who = a => a.email || a.handle || a.name;
async function home() {
  notes = notes || await openNotes();
  const job = notes.get('job');
  if (job && !job.closed) return resumeScreen(job);
  const src = notes.get('source');
  const input = el('input', 'display:none'); input.type = 'file'; input.multiple = true; input.accept = '.zip,.csv,.json,application/zip,text/csv,application/json';
  input.addEventListener('change', async () => { try {
    const files = await Promise.all([...input.files].map(async f => ({ name: f.name, bytes: new Uint8Array(await f.arrayBuffer()) })));
    if (!files.length) return;
    await notes.put('source', await readFiles(files)); await accountScreen();
  } catch (e) { fail(e); } });
  const link = el('a', 'color:#0b6e5f;font-weight:700', 'exportify.net'); link.href = 'https://exportify.net'; link.target = '_blank'; link.rel = 'noreferrer';
  show(el('h1', 'h', 'Bring your Spotify playlists here'),
    el('p', 'p', '1. Open ', link, ', sign in to Spotify and tap Export All. It saves one ZIP file.'), el('p', 'p', '2. Come back and pick that file.'),
    input, tap('Pick the ZIP file', async () => input.click()),
    src ? tap('Use the file from last time (' + many(src.length, 'playlist') + ')', accountScreen, 'plain') : null,
    src ? tap('Check what is already there', checkScreen, 'plain') : null,
    el('p', 'small', 'Your songs and sign-in stay in this browser. Cratehop only talks to YouTube Music.'));
}
async function accountScreen() {
  yt = client(); show(el('h1', 'h', 'Checking your account…'));
  account = await yt.account(); const lib = await yt.library();
  show(el('h1', 'h', 'Is this the right account?'), el('div', 'card', el('b', '', account.name), el('div', 'small', who(account))),
    el('p', 'p', 'It has ' + many(lib.length, 'playlist') + (lib.length ? ', such as ' + lib.slice(0, 5).map(p => '“' + p.title + '”').join(', ') + '.' : '.')),
    tap('Yes, use this account', pairScreen), el('p', 'small', 'If not, switch account with your picture at the top of YouTube Music, then open Cratehop again. Nothing has been changed.'));
}
function choice(sp, dflt, linked, editable) {
  const kept = (notes.get('picks') || {})[sp.id];
  if (kept === 'skip' || (!linked && (kept === 'create' || editable.some(p => p.id === kept)))) return kept;
  return sp.savedAlbums || !sp.tracks.length ? 'skip' : dflt;
}
/** Compares the Spotify files with YouTube Music. Changes nothing. */
async function checkScreen() {
  const src = notes.get('source'); if (!src) throw new Error('Pick your Spotify files first.');
  const line = el('p', 'p', 'Starting…'); show(el('h1', 'h', 'Comparing Spotify with YouTube Music'), line, el('p', 'small', 'This only reads. Nothing is changed.'));
  yt = client(); account = await yt.account(); await keepAwake();
  const job = notes.get('job'); if (job && who(account) !== job.account) throw new Error('The transfer went to ' + job.account + ', but this page is signed in as ' + who(account) + '. Switch account first.');
  let mine; try { mine = await scan(yt, sleepMs, (i, n, t) => { line.textContent = (i + 1) + ' of ' + n + ': ' + t; }, notes.get('made') || []); } finally { rest(); }
  const pairing = Pairing.pairPlaylists(src, mine), editable = mine.filter(p => p.editable), picks = {};
  for (const a of pairing.auto) picks[a.spotify.id] = choice(a.spotify, a.ytm.id, a.linked, editable);
  for (const r of pairing.review) picks[r.spotify.id] = choice(r.spotify, r.suggested === 'merge' ? r.candidates[0].ytm.id : 'create', false, editable);
  for (const c of pairing.create) picks[c.spotify.id] = choice(c.spotify, 'create', false, editable);
  const rep = compare(src, picks, mine, notes), used = rep.filter(r => !r.leftOut), miss = used.reduce((n, r) => n + r.missing.length, 0), there = used.reduce((n, r) => n + r.there, 0);
  const text = used.map(r => r.name + ': ' + r.there + ' there, ' + r.missing.length + ' missing\n' + r.missing.map(m => '  - ' + m.title + ' - ' + m.artists.join(', ')).join('\n')).join('\n\n');
  const card = r => el('div', 'card', el('b', '', r.name), el('div', 'small', r.leftOut ? 'You left this one out.' : r.blocked ? 'Could not be read completely. Check again later.' : (r.target ? 'In “' + r.target + '”: ' : 'Not on YouTube Music yet: ') + r.there + ' there, ' + r.missing.length + ' missing' + (r.repeats ? ', ' + many(r.repeats, 'repeat') + ' in the Spotify list' : '') + (r.removed.length ? ', ' + r.removed.length + ' no longer on Spotify or podcasts' : '')),
    r.missing.length ? el('details', 'margin-top:8px', el('summary', 'min-height:40px;font-weight:600;color:#0b6e5f', 'Show the ' + many(r.missing.length, 'missing song')), ...r.missing.map(m => el('p', 'small', m.title + ' - ' + m.artists.join(', ')))) : null);
  const said = el('p', 'small', '');
  show(el('h1', 'h', miss ? many(miss, 'song') + ' missing' : 'Everything is there'), el('p', 'p', many(there, 'song') + ' from your Spotify files ' + (there === 1 ? 'is' : 'are') + ' in YouTube Music.'),
    mine.unread ? el('div', 'err', many(mine.unread, 'playlist') + ' could not be read, so this list may show too many missing songs.') : null,
    miss ? tap('Look for the missing songs again', async () => {
      const id = Date.now().toString(36), { plan, notes: remarks } = makePlan(pairing, picks, mine, id, false, notes);
      if (!plan.playlists.length) throw new Error('There is nothing to look for right now.');
      const next = { id, remarks, account: who(account) }; await notes.put('job', next); await work(next, plan);
    }) : null, miss ? el('p', 'small', 'Songs it is sure about are added. The rest are shown for you to tick. After this, the previous transfer can no longer be undone here.') : null,
    ...rep.map(card), miss ? tap('Copy the missing list', async () => { said.textContent = await copy(text) ? 'Copied. Paste it into any notes app.' : 'Select the text above and copy it.'; }, 'plain') : null, said, tap('Back', home, 'plain'));
}
async function pairScreen() {
  const line = el('p', 'p', 'Starting…'); show(el('h1', 'h', 'Reading your YouTube Music playlists'), line);
  await keepAwake();
  const mine = await scan(yt, sleepMs, (i, n, t) => { line.textContent = (i + 1) + ' of ' + n + ': ' + t; }, notes.get('made') || []);
  const src = notes.get('source'), pairing = Pairing.pairPlaylists(src, mine), editable = mine.filter(p => p.editable), picks = {};
  const row = (sp, dflt, why, linked) => {
    dflt = choice(sp, dflt, linked, editable);
    picks[sp.id] = dflt;
    const s = el('select', 'select'), opt = (v, t) => { const o = el('option', '', t); o.value = v; s.append(o); };
    opt('create', 'Make a new playlist'); opt('skip', 'Leave this one out'); for (const p of editable) opt(p.id, 'Add missing songs to “' + p.name + '” (' + p.tracks.length + ')');
    s.value = dflt; s.dataset.name = sp.name; s.addEventListener('change', () => { picks[sp.id] = s.value; notes.put('picks', { ...notes.get('picks'), [sp.id]: s.value }).catch(fail); });
    return el('div', 'card', el('b', '', sp.name), el('div', 'small', many(sp.tracks.length, 'song') + (why ? ' · ' + why : '')), s);
  };
  const join = pairing.auto.map(a => row(a.spotify, a.ytm.id, a.why, a.linked)), ask = pairing.review.map(r => row(r.spotify, r.suggested === 'merge' ? r.candidates[0].ytm.id : 'create', r.why)), make = pairing.create.map(c => row(c.spotify, 'create', c.spotify.savedAlbums ? 'saved albums, not a playlist' : c.note));
  const section = (t, d, rows) => (rows.length ? [el('h2', 'h2', t + ' (' + rows.length + ')'), el('p', 'small', d), ...rows] : []);
  const begin = trial => async () => {
    const id = Date.now().toString(36), { plan, notes: remarks } = makePlan(pairing, picks, mine, id, trial, notes);
    if (!plan.playlists.length) return show(el('h1', 'h', 'Nothing to add'), el('p', 'p', 'Every song you chose is already in YouTube Music.'), ...remarks.map(x => el('p', 'small', x)), tap('Start over', home));
    save('youtube-music-backup-' + new Date().toISOString().slice(0, 10) + '.json', JSON.stringify(mine.map(p => ({ id: p.id, name: p.name, songs: p.raw || [] }))), 'application/json');
    const job = { id, trial, remarks, account: who(account) };
    await notes.put('job', job); await work(job, plan);
  };
  show(el('h1', 'h', 'Check the plan'), el('p', 'p', 'Change anything that looks wrong. Existing playlists only gain songs; nothing is removed or moved.'),
    mine.unread ? el('div', 'err', many(mine.unread, 'playlist') + ' could not be read and cannot be paired. Check that nothing below would make a second copy.') : null,
    ...section('Please check', 'These look related, but I am not sure.', ask), ...section('Same playlist on both', 'Only the missing songs will be added.', join), ...section('New to YouTube Music', 'Each becomes a new private playlist.', make),
    tap('Try it with 5 songs first', begin(true)), tap('Move everything', begin(false), 'plain'), el('p', 'small', 'A backup list of your current playlists is saved to Downloads first.'));
}
async function resumeScreen(job) {
  show(el('h1', 'h', 'You have a transfer in progress'), el('p', 'p', 'It picks up exactly where it stopped.'),
    tap('Continue', async () => { yt = client(); account = await yt.account(); if (who(account) !== job.account) throw new Error('This transfer was started with ' + job.account + ', but the page is signed in as ' + who(account) + '. Switch account first.'); await work(job); }),
    notes.get('source') ? tap('Check what is already there', checkScreen, 'plain') : null,
    tap('Stop this transfer for good', async () => { await notes.put('job', { ...job, closed: true }); await home(); }, 'plain'));
}

let lock = null, awake = false;
async function keepAwake() { awake = true; try { lock = await navigator.wakeLock.request('screen'); } catch (e) { lock = null; } }
document.addEventListener('visibilitychange', () => { if (awake && document.visibilityState === 'visible') keepAwake(); });
function rest() { awake = false; if (lock) lock.release().catch(() => {}); lock = null; }

function makeRunner(job, log, onEvent) {
  const halt = { on: false };
  const nap = async ms => { for (let end = Date.now() + ms; !halt.on && Date.now() < end;) await sleepMs(Math.min(500, end - Date.now())); };
  const r = new Runner({ transport: transport(yt, notes, nap), storage: log, clock: { now: () => Date.now() + shift, sleep: async ms => { if (TEST) { shift += ms; await sleepMs(1); } else await nap(ms); } },
    options: { earlier: notes.get('creates') || [] },
    onEvent: r => {
      if (r.type === 'create') notes.put('creates', [...(notes.get('creates') || []), r.t]).catch(() => {});
      if (r.type === 'created') notes.put('made', [...(notes.get('made') || []), r.id]).catch(() => {});
      onEvent(r);
    },
    lock: async fn => {
      if (!navigator.locks) return fn();
      let out; await navigator.locks.request('cratehop', { ifAvailable: true }, async l => { if (!l) throw new Error('Cratehop is already working in another tab.'); out = await fn(); });
      return out;
    } });
  const stop = r.stop.bind(r); r.stop = () => { halt.on = true; stop(); };
  return r;
}
let shift = 0;
async function work(job, plan) {
  if (runner) return;
  const log = await openLog('job-' + job.id), old = await log.readAll();
  if (!plan && !old.length) { await notes.put('job', { ...job, closed: true }); return home(); }
  plan = plan || old.find(r => r.type === 'plan').plan;
  const total = plan.playlists.reduce((n, p) => n + p.tracks.length, 0), names = new Map(plan.playlists.map(p => [p.key, p.title]));
  let looked = 0, added = 0, done = 0;
  const line = el('p', 'p'), sub = el('p', 'small'), fill = el('div', 'fill');
  const onEvent = r => {
    if (r.type === 'match') looked++; else if (r.type === 'addDone') added += r.own.length; else if (r.type === 'done') done++;
    fill.style.width = Math.round(100 * (looked + added) / (2 * total)) + '%';
    line.textContent = many(looked, 'song') + ' of ' + total.toLocaleString() + ' looked up, ' + many(added, 'song') + ' added, ' + done + ' of ' + many(plan.playlists.length, 'playlist') + ' finished.';
    if (r.type === 'throttled') sub.textContent = 'YouTube asked for a break. Continuing at about ' + new Date(r.until).toLocaleTimeString() + '.';
    else if (r.key && names.has(r.key)) sub.textContent = 'Now: ' + names.get(r.key);
  };
  old.forEach(onEvent); if (!old.length) line.textContent = 'Starting with ' + many(total, 'song') + '…';
  show(el('h1', 'h', job.trial ? 'Trying 5 songs' : 'Moving your music'), el('div', 'track', fill), line, sub, el('p', 'p', el('b', '', 'Keep this tab open with the screen on.'), ' Plug your phone in. If it gets interrupted, open Cratehop again and tap Continue.'), tap('Pause', async () => { sub.textContent = 'Pausing after this step…'; runner && runner.stop(); }, 'plain'));
  await keepAwake(); runner = makeRunner(job, log, onEvent);
  let res; try { res = await runner.run(old.length ? undefined : plan); } finally { runner = null; rest(); }
  await results(job, plan, res, log);
}
async function results(job, plan, res, log) {
  const track = new Map(plan.playlists.flatMap(p => p.tracks.map(t => [t.k, t]))), label = t => t.title + ' - ' + (t.artists || []).join(', ');
  const sum = f => res.report.reduce((n, r) => n + f(r), 0), complete = res.status === 'complete';
  const doubt = [], missing = [];
  for (const r of res.report) for (const k of r.notFound) { const u = notes.get('u:' + k), x = { r, t: track.get(k), hit: u && u.status === 'unsure' ? u.hit : null, why: u && u.why }; (x.hit ? doubt : missing).push(x); }
  const failed = res.report.flatMap(r => r.failed.map(([k, why]) => ({ r, t: track.get(k), why })));
  const got = sum(r => r.added.length + r.otherVersion.length + r.alreadyThere.length);
  const kids = [el('h1', 'h', complete ? (job.trial ? (got ? 'The test worked' : 'The test added nothing') : 'All done') : 'Paused'),
    complete ? null : el('div', 'card', res.reason, res.resumeAt ? '. Continue after ' + new Date(res.resumeAt).toLocaleString() + '.' : '.'),
    el('p', 'p', many(sum(r => r.added.length + r.otherVersion.length), 'song') + ' added, ' + sum(r => r.alreadyThere.length) + ' already there, ' + doubt.length + ' to check, ' + (missing.length + failed.length) + ' not available or not found.'), ...(job.remarks || []).map(x => el('p', 'small', x))];
  if (!complete) kids.push(tap('Continue', () => work(job)));
  else if (job.trial && got) kids.push(el('p', 'p', 'Open “' + plan.playlists[0].title + '” in YouTube Music and check it looks right. Then come back for the rest.'), tap('Do the rest', async () => { await notes.put('job', { ...job, closed: true }); await pairScreen(); }));
  if (complete && !job.trial) kids.push(tap('Check what is there and what is missing', checkScreen));
  if (complete && doubt.length && !job.trial) {
    const yes = new Set();
    kids.push(el('h2', 'h2', 'Is it the same song?'), el('p', 'small', 'Tick the ones that are right, then add them.'), ...doubt.map(x => { const c = el('input', 'width:22px;height:22px;margin-right:12px;flex:none'); c.type = 'checkbox'; c.addEventListener('change', () => (c.checked ? yes.add(x) : yes.delete(x))); return el('label', 'display:flex;align-items:center;background:#fff;border-radius:12px;padding:12px 14px;margin:10px 0;', c, el('span', '', el('b', '', label(x.t)), el('div', 'small', 'Found: ' + x.hit.title + ' - ' + x.hit.artists.map(a => a.name).join(', ') + (x.why ? ' (' + x.why + ')' : '')))); }),
      tap('Add the ticked songs', async () => {
        if (!yes.size) return; const by = new Map();
        for (const x of yes) { if (!by.has(x.r.id)) by.set(x.r.id, { key: x.r.key + 'r', title: x.r.title, targetId: x.r.id, tracks: [] }); const p = by.get(x.r.id); p.tracks.push({ ...x.t, k: p.key + ':' + p.tracks.length, v: x.hit.videoId }); }
        const next = { id: Date.now().toString(36), account: job.account, remarks: [] }; await notes.put('job', next); await work(next, { jobId: next.id, playlists: [...by.values()] });
      }));
  }
  if (missing.length + failed.length) kids.push(el('h2', 'h2', 'Could not be added'), ...missing.concat(failed).slice(0, 200).map(x => el('p', 'small', x.r.title + ': ' + label(x.t) + (x.why ? ' (' + x.why + ')' : ''))));
  const cell = s => '"' + String(s == null ? '' : s).replace(/"/g, '""') + '"';
  kids.push(tap('Save the list of songs to check', async () => save('cratehop-not-added.csv', '\ufeffPlaylist,Song,Artists,Closest result\n' + doubt.concat(missing, failed).map(x => [x.r.title, x.t.title, (x.t.artists || []).join('; '), x.hit ? x.hit.title : x.why || ''].map(cell).join(',')).join('\n'), 'text/csv'), 'plain'));
  if (complete && !job.trial) kids.push(el('p', 'small', 'After Finish, this transfer can no longer be undone here.'), tap('Finish', async () => { await notes.put('job', { ...job, closed: true }); await home(); }, 'plain'));
  let armed = false; const note = el('p', 'small', '');
  kids.push(tap('Undo this transfer', async () => { if (!armed) { armed = true; note.textContent = 'This removes only what this transfer added. Tap Undo again to confirm.'; return; } note.textContent = 'Undoing…'; await keepAwake(); runner = makeRunner(job, log, () => {}); try { const u = await runner.undo(); if (u.status !== 'complete') { note.textContent = 'Paused: ' + u.reason + '. Tap Undo again to go on.'; return; } } finally { runner = null; rest(); } await notes.put('job', { ...job, closed: true }); show(el('h1', 'h', 'Undone'), el('p', 'p', 'The songs and playlists from this transfer were removed.'), tap('Start again', home)); }, 'plain'), note);
  show(...kids);
}

function mount() {
  if (host && host.isConnected) return;
  if (!host) {
    host = el('div'); host.id = 'cratehop'; const root = host.attachShadow({ mode: 'open' });
    sheet = el('div', 'sheet', box = el('div', 'box')); sheet.style.display = 'none';
    opener = el('button', 'button', 'Cratehop'); opener.addEventListener('click', () => { sheet.style.display = 'block'; if (!box.childNodes.length || !runner && !box.dataset.on) { box.dataset.on = '1'; home().catch(fail); } });
    for (const t of ['keydown', 'keyup', 'keypress']) host.addEventListener(t, e => e.stopPropagation());
    root.append(opener, sheet);
  }
  document.documentElement.append(host);
}
mount(); setInterval(mount, 2000);
window.addEventListener('beforeunload', e => { if (runner) e.preventDefault(); });

};
load('./app.js');
})();
