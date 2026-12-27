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
