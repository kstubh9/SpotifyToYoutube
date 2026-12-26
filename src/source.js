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
