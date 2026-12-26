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
