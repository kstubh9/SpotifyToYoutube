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
