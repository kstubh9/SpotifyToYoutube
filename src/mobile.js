'use strict';
/*
 * The app's way into the shared scripts. Pure logic: everything that touches the outside comes in through `host`.
 *   now() ms, sleep(ms) promise, random(), halted() bool (the person paused, or the system wants us to stop)
 *   fetch(path, headers, body) promise {status, body} or {notSent}, config() promise {config} or {fail}, cookie()
 *   append(job, type, t, json) durable when it returns, journal(job) [records], creates() [ms], writes(job) [ms] of the other jobs
 *   notes() {key: value}, note(key, json), progress(object), settled(object)
 * Ids of Spotify playlists are letters and digits only: they go into the marker in the playlist's description.
 */
const { YTM, Pairing, Runner, scan, makePlan, transport, planned, memoryOf } = require('./engine.js'), { Stop } = require('./runner.js'), { parseCsv } = require('./source.js'), Swaps = require('./swaps.js');
const MIN = 60000, LONG = 6 * MIN, TRIAL = 5;
const { describeName, compareNames } = Pairing._internals;

module.exports = host => {
  // ---------------------------------------------------------------- outside world
  const nap = async ms => {
    if (host.halted()) throw new Stop('stopped by user');
    if (ms > LONG) throw new Stop('long wait', host.now() + ms);       // saved and taken up again later, instead of keeping the phone awake
    await host.sleep(ms);
    if (host.halted()) throw new Stop('stopped by user');
  };
  let last = null;                                                     // kind of the latest YouTube Music error; the runner only keeps a sentence
  let cfg = null, cfgAt = 0, raw = null;
  async function fresh() {
    if (cfg && host.now() - cfgAt < 20000) return;
    const r = await host.config();
    if (r.fail) throw new YTM.YtmError(r.fail === 'SIGNED_OUT' ? 'signed-out' : 'uncertain', 'the page is not ready');
    cfg = r.config; cfgAt = host.now();
  }
  /** ytm.js, with a fresh look at the page before every call. */
  async function client() {
    if (raw) return raw;
    await fresh();
    const c = YTM.createClient({ getConfig: () => cfg, getCookie: () => host.cookie(), sleep: nap, now: () => host.now(),
      fetch: async (path, o) => {
        let r = await host.fetch(path, o.headers, o.body);
        if (r.notSent) { cfgAt = 0; await fresh(); r = await host.fetch(path, o.headers, o.body); }   // certainly never left the phone, so once more is safe
        if (!r.status) { cfgAt = 0; throw new Error('no clear answer'); }
        return { ok: r.status >= 200 && r.status < 300, status: r.status, text: async () => r.body };
      } });
    raw = {};
    for (const m of ['call', 'account', 'library', 'playlist', 'search', 'create']) raw[m] = async (...a) => { try { await fresh(); const v = await c[m](...a); last = null; return v; } catch (e) { last = e.kind || null; throw e; } };
    return raw;
  }
  const memory = (() => { let m = null; const all = () => m || (m = new Map(Object.entries(host.notes()))); return { get: k => all().get(k), put: async (k, v) => { if (k.startsWith('u:')) return; all().set(k, v); host.note(k, JSON.stringify(v)); } }; })();
  /** Looked up before without a sure answer: it waits for the person or is listed as missing, and is not searched again. */
  const open = t => { const m = memoryOf(t, memory); return !!m && m.status !== 'match'; };
  /** ...unless the question was never asked for this playlist: then it costs no search and belongs on the list. */
  const settledBefore = (key, t, asked) => open(t) && asked.has(key + '|' + t.uri);

  // ---------------------------------------------------------------- the plan
  let S = null;
  const markers = p => [...String(p.description || '').matchAll(/\b(?:spotify:(?:playlist|collection):|ref:[A-Za-z0-9]+:)([A-Za-z0-9]+)/g)].map(m => m[1]);
  /** The browser version named playlists after a hash of the exported file's name. */
  const aliases = s => {
    const names = s.liked ? ['Liked_Songs', 'liked_songs'] : [s.name.replace(/[\x00-\x1F\x7F/\\<>:;"|=,.?*[\] ]+/g, '_'), s.name.replace(/[^a-z0-9\- ]/gi, '').replace(/ /g, '_').toLowerCase()];
    return names.map(n => parseCsv({ name: n + '.csv', text: 'Track Name,Artist Name(s)\n' }).id);
  };
  const groupId = (sid, g) => sid + 'x' + (/^[A-Za-z0-9]+$/.test(g.id) ? g.id : Array.from(g.id, c => c.codePointAt(0).toString(36)).join('z'));
  function groupsOf(s) {
    const sp = S.splits[s.id]; if (!sp || sp.mode === 'ONE') return [];
    const by = new Map(s.tracks.map(t => [t.uri, t]));
    return sp.groups.map(g => ({ id: groupId(s.id, g), name: g.name, tracks: g.uris.map(u => by.get(u)).filter(Boolean), skipped: [], from: s.id })).filter(g => g.tracks.length);
  }
  /** One YouTube Music library read that survives a playlist it cannot open. */
  async function look(yt, only, extra, onProgress, young = []) {
    const bad = [], mineFor = new Set(young);                          // young: made just now, so "not found" may mean "not yet"
    const mild = { library: async () => (only ? only.map(id => ({ id, title: '', owned: null })) : await yt.library()).map(p => { if (p.owned) mineFor.add(p.id); return p.owned ? { ...p, owned: null } : p; }),
      playlist: id => yt.playlist(id).catch(e => { if (['bad-shape', 'http'].includes(e.kind) || (e.kind === 'not-found' && mineFor.has(id))) bad.push(id); throw e; }) };
    const mine = await scan(mild, nap, onProgress, extra);
    return { mine, unread: bad.map(id => mine.find(p => p.id === id) || { id, name: '' }) };
  }
  const twinOf = s => {
    const name = describeName(Pairing.titleForCreate({ ...s, kind: s.liked ? 'liked' : undefined }));
    return S.unread.find(u => u.id === S.links[s.id] || (u.name && (n => !n.clash && ['same', 'close', 'related'].includes(n.level))(compareNames(name, describeName(u.name)))));
  };
  function pairUp() {
    const { sources, mine, links } = S, editable = new Map(mine.filter(p => p.editable).map(p => [p.id, p]));
    const isGroup = p => markers(p).some(m => sources.some(s => m.startsWith(s.id + 'x')));
    const known = {}, taken = new Map();
    for (const s of sources) for (const a of aliases(s)) taken.set(a, taken.has(a) && taken.get(a) !== s.id ? null : s.id);
    for (const s of sources) {
      if (editable.has(links[s.id])) { known[s.id] = links[s.id]; continue; }
      const own = [...editable.values()].sort((a, b) => b.tracks.length - a.tracks.length), hit = own.find(p => markers(p).includes(s.id)) || own.find(p => markers(p).some(m => taken.get(m) === s.id));
      if (hit) known[s.id] = hit.id;
    }
    const pairing = Pairing.pairPlaylists(sources.map(s => ({ ...s, kind: s.liked ? 'liked' : undefined })), mine.filter(p => !isGroup(p)), { links: known });
    const set = (sp, o) => S.dflt.set(sp.id, Object.assign({ target: null, linked: false, sure: true, reason: null, near: [], blocked: null }, o));
    S.dflt = new Map(); S.pairing = pairing; S.editable = editable;
    for (const a of pairing.auto) set(a.spotify, { target: a.ytm.id, linked: !!a.linked, reason: a.why, near: [a.ytm.id] });
    for (const r of pairing.review) set(r.spotify, { target: r.suggested === 'merge' ? r.candidates[0].ytm.id : null, sure: false, reason: r.why, near: r.candidates.map(c => c.ytm.id) });
    for (const c of pairing.create) set(c.spotify, { reason: c.note || null });
    // A playlist that could not be opened may be the one we are about to make a second copy of.
    for (const s of sources) {
      const d = S.dflt.get(s.id); if (!d || d.target) continue;
      const twin = twinOf(s);
      const sorted = S.splits[s.id] ? [] : mine.filter(p => p.editable && markers(p).some(m => m.startsWith(s.id + 'x')));
      if (sorted.length) { d.reason = 'You sorted it into ' + sorted.slice(0, 3).map(p => '“' + p.name + '”').join(', ') + (sorted.length > 3 ? ' and others' : '') + ' before. This makes one more playlist with all the songs'; d.sure = false; }
      if (twin) { d.blocked = 'You already have' + (twin.name ? ' “' + twin.name + '”' : ' this playlist') + ' on YouTube Music, but it could not be read just now. Try again later.'; d.reason = null; d.sure = false; }
    }
  }
  const pairGroups = gs => { const links = {}; for (const g of gs) links[g.id] = S.editable.has(S.links[g.id]) ? S.links[g.id] : 'create'; return Pairing.pairPlaylists(gs, S.mine, { links }); };
  function choice(s) {
    const d = S.dflt.get(s.id), p = S.picks[s.id] || {};
    const chosen = p.target !== undefined && (p.target === null ? !d.linked || !!p.now : S.editable.has(p.target));
    const target = chosen ? p.target : d.target, blocked = !chosen && d.blocked;
    return { target, blocked, chosen, on: !blocked && (p.on !== undefined ? p.on : s.tracks.length > 0 && !s.savedAlbums) };
  }
  function count(ytm, s) {
    const a = planned({ ytm, sources: [s], title: s.name }, memory), adds = a.toAdd.filter(x => !S.never.has(x.track.uri) && !open(x.track));
    const there = a.alreadyThere.length + a.byHand.length;
    return { blocked: a.blocked, toAdd: adds.length, there, searches: adds.filter(x => !memoryOf(x.track, memory)).length, creates: ytm || !adds.length ? 0 : 1, full: a.overflow.length, odd: a.cannotAdd.length };
  }
  function rowOf(s) {
    const d = S.dflt.get(s.id), c = choice(s), sp = S.splits[s.id], groups = groupsOf(s), parts = [];
    if (!groups.length || sp.mode === 'BOTH') parts.push(count(c.target ? S.editable.get(c.target) : null, s));
    if (groups.length) { const pg = pairGroups(groups), at = new Map(pg.auto.map(a => [a.spotify.id, a.ytm])); for (const g of groups) parts.push(!at.has(g.id) && twinOf(g) ? { ...count(null, g), blocked: 'unread' } : count(at.get(g.id) || null, g)); }
    const sum = k => parts.reduce((n, p) => n + p[k], 0), stuck = parts.some(p => p.blocked), split = groups.length && sp.mode === 'SPLIT';
    const blocked = (split ? null : c.blocked) || (stuck ? 'This playlist could not be read completely. Try again later.' : null);
    return { id: s.id, target: split ? null : c.target, near: d.near, sure: c.chosen || d.sure || !!split, reason: c.chosen ? null : d.reason, blocked,
      selected: !blocked && (split ? (S.picks[s.id] || {}).on !== false : c.on), toAdd: sum('toAdd'), there: sum('there'), leftOut: (s.skipped || []).length + (split ? sum('odd') : (parts[0].odd || 0)), full: sum('full'), searches: sum('searches'), creates: sum('creates') };
  }
  const rows = ids => S.sources.filter(s => !ids || ids.includes(s.id)).map(rowOf);

  // ---------------------------------------------------------------- running
  const NO_ANSWER = /^No usable answer|no clear answers/;
  function code(reason) {
    if (/stopped by user/.test(reason)) return 'halt';
    if (/rate limiting|long wait/.test(reason)) return 'rate';
    if (/enough new playlists|limiting new playlists/.test(reason)) return 'creates';
    if (/enough changes/.test(reason)) return 'writes';
    if (/signed out/.test(reason)) return last === 'wrong-account' ? 'account' : 'signedOut';
    if (/refused the account/.test(reason)) return 'blocked';
    if (NO_ANSWER.test(reason)) return last === 'not-found' ? 'gone' : last === 'bad-shape' ? 'changed' : 'network';
    if (/search is not answering/.test(reason)) return 'search';
    if (/before the run are gone/.test(reason)) return 'shrunk';
    return 'other';
  }
  const add = (id, r) => host.append(id, r.type, r.t || host.now(), JSON.stringify(r));
  const journal = id => host.journal(id);
  /** The trial's "done" must not count once the whole plan follows it in the same journal. */
  function replay(id) {
    let out = [], whole = false;
    for (const r of journal(id)) {
      if (r.type === 'plan') { if (r.plan.whole && !whole) out = out.filter(x => x.type !== 'done'); whole = !!r.plan.whole; }
      out.push(r);
    }
    return out;
  }
  /** What became of one playlist, with the songs the person still has to look at. */
  function outcome(r, row) {
    const p = r.s.plan.playlists.find(x => x.key === row.key), by = new Map(p.tracks.map(t => [t.k, t])), doubts = [], missing = [];
    const plain = t => ({ uri: t.uri || 'ytm:' + t.v, title: t.title || '', artists: (t.artists || []).map(a => (a && a.name) || a), album: (t.album && t.album.name) || t.album || null, durationMs: t.durationMs || null, isrc: t.isrc || null, explicit: !!t.explicit });
    if (row.done) {
      for (const k of row.notFound) { const t = by.get(k), m = memoryOf(t, memory); if (m && m.status === 'unsure' && m.hit) doubts.push({ track: plain(t), hit: m.hit, others: m.others || [], why: m.why || '' }); else missing.push({ track: plain(t), why: 'Not found on YouTube Music' }); }
      for (const [k, why] of row.failed) missing.push({ track: plain(by.get(k)), why });
    }
    const ps = r.s.pl.get(row.key), got = row.added.concat(row.otherVersion, row.alreadyThere).map(k => by.get(k).uri).filter(Boolean);
    return { key: row.key, id: row.id || null, title: row.title, description: p.description || '', created: row.created, done: row.done, added: row.added.length + row.otherVersion.length, there: (p.there || 0) + row.alreadyThere.length,
      missing: row.notFound.length + row.failed.length, got: row.done ? got : [], doubts, missingSongs: missing, deleted: !!(ps && ps.deleted) };
  }
  function progress(r, total, song, video) {
    let done = 0, writes = 0, creates = 0, songs = 0;
    for (const p of r.s.plan.playlists) {
      const ps = r.s.pl.get(p.key); songs += p.tracks.length;
      if (ps && ps.done) { done += p.tracks.length; continue; }
      const here = ps ? ps.own.size + ps.failed.size : 0; done += here;
      writes += Math.ceil((p.tracks.length - here) / 50); if (!p.targetId && !(ps && ps.id)) creates++;
    }
    host.progress({ title: r.title || null, looked: r.s.matches.size, done, total: total || songs, searches: Math.max(0, (total || songs) - r.s.matches.size), writes, creates, until: r.until || null, song: song || null, video: video || null });
  }
  async function runner(id, total, only) {
    const yt = await client(), titles = new Map(), songs = new Map(); let now = null, video = null; // the song in hand, for the picture on the screen
    const r = new Runner({ transport: transport(yt, memory, nap), rng: () => host.random(), clock: { now: () => { if (host.halted()) r.stopping = true; return host.now(); }, sleep: nap },
      storage: { append: async x => add(id, x), readAll: async () => replay(id) }, options: { earlier: host.creates(), earlierWrites: host.writes(id) },
      onEvent: x => {
        if (x.type === 'plan' || !titles.size) for (const p of r.s.plan ? r.s.plan.playlists : []) { titles.set(p.key, p.title); for (const t of p.tracks) songs.set(t.k, t); }
        r.title = titles.get(x.key || String(x.k || '').replace(/:\d+$/, '')) || r.title; r.until = x.type === 'throttled' ? x.until : null;
        const song = x.type === 'match' && songs.get(x.k); if (song) { now = [song.title].concat((song.artists || [])[0] || []).join(', '); video = x.v || null; }
        progress(r, total, now, video);
        if (x.type === 'done' && r.s.plan.whole) host.settled(outcome(r, r._result('').report.find(y => y.key === x.key)));
      } });
    const load = r._load.bind(r);
    r._load = async () => { await load(); if (r.s.plan) { if (only) r.s.plan = { ...r.s.plan, playlists: r.s.plan.playlists.filter(only) }; progress(r, total); } };
    return r;
  }
  const whole = t => (t ? Math.ceil(t) : null);
  const answer = (r, res, extra) => Object.assign({ status: res.status, reason: res.reason, code: res.reason ? code(res.reason) : null, resumeAt: whole(res.resumeAt), moved: r.s.matches.size + [...r.s.pl.values()].reduce((n, p) => n + p.own.size + p.done + p.deleted, 0), left: [...r.s.pl.values()].reduce((n, p) => n + p.left, 0), rows: r.s.plan ? res.report.map(x => outcome(r, x)) : [] }, extra);

  /** A few songs of one playlist: a new one if allowed, because that touches nothing of the person's. */
  function trial(plan, size) {
    const full = host.creates().length >= 20, fresh = plan.playlists.filter(p => !p.targetId), old = plan.playlists.filter(p => p.targetId);
    const from = (full && old.length) || !fresh.length ? old : fresh, p = from.slice().sort((a, b) => a.tracks.length - b.tracks.length)[0];
    return { jobId: plan.jobId, size, playlists: [{ ...p, tracks: p.tracks.slice(0, size) }] };
  }
  /** Read the trial playlist once more, independently of the runner. */
  async function shows(r) {
    const p = r.s.plan.playlists[0], ps = r.s.pl.get(p.key), base = r.s.backups.get(p.targetId);
    for (let n = 0; ; n++) {                                           // one answer may be a little behind
      const now = (await (await client()).playlist(p.targetId || ps.id)).tracks, sets = new Set(now.map(t => t.setVideoId)), vids = new Set(now.map(t => t.videoId));
      if ([...ps.own].every(([v, o]) => sets.has(o.set) || vids.has(v)) && (!base || base.items.every(i => sets.has(i[1]) || vids.has(i[0]) || r.s.shrink.has(i[1])))) return true;
      if (n > 2) return false;
      await nap([10, 30, 60][n] * 1000);
    }
  }
  /** The browser engine may send "create" twice and tell us about the second only. The runner's own rule decides what is a copy: our exact marker, empty, not there before. */
  const twins = s => { let any = false; for (const p of s.pl.values()) if (p.made) { any = true; p.lostCreates = p.lostCreates || 1; } return any && s.library; };
  async function copies(r) {
    if (!twins(r.s)) return [];
    try { const n = (await r._strays()).length; return n ? ['YouTube Music made ' + (n > 1 ? n + ' empty extra copies' : 'an empty extra copy') + ' of a new playlist. You can delete ' + (n > 1 ? 'them' : 'it') + '; Undo does that too.'] : []; }
    catch (e) { if (e instanceof Stop || e.name === 'TransportError') return []; throw e; }
  }
  /** Is this playlist really gone? The library list may be a little behind, so its word alone is not enough to make a second copy. */
  async function isGone(yt, here, id) {
    if (here.has(id)) return false;
    try { await yt.playlist(id); return false; } catch (e) { if (e.kind !== 'not-found') throw e; return true; }
  }
  /** A playlist the person deleted while we were busy: leave it out, and go on with the rest. */
  async function dropGone(id, r) {
    const yt = await client(), here = new Set((await yt.library()).map(p => p.id)), gone = [];
    for (const p of r.s.plan.playlists) {
      const ps = r.s.pl.get(p.key), at = p.targetId || (ps && ps.id); if (!at || here.has(at) || (ps && (ps.done || (ps.made && host.now() - ps.createdAt < 60 * MIN)))) continue; // a new one may take a while to show up
      if (await isGone(yt, here, at)) gone.push(p);
    }
    if (gone.length) add(id, { type: 'plan', t: host.now(), plan: { ...r.s.plan, playlists: r.s.plan.playlists.filter(p => !gone.includes(p)) } });
    return gone.map(p => '“' + p.title + '” is no longer on YouTube Music, so it was left out.');
  }

  const api = {
    async account() { return (await client()).account(); },

    async prepare(o) {
      const yt = await client(), made = [...new Set(Object.values(o.links))];
      const { mine, unread } = await look(yt, null, made, (i, n, title) => host.progress({ reading: title, done: i, total: n }), o.young);
      S = { sources: o.sources, picks: o.picks, links: o.links, splits: o.splits, never: new Set(o.never), asked: new Set(o.asked), mine, unread }; pairUp();
      return api.view();
    },
    view: () => ({ lists: S.mine.map(p => ({ id: p.id, name: p.name, count: p.tracks.length, editable: p.editable })), unread: S.unread.length, rows: rows() }),
    pick({ id, target }) { S.picks[id] = { ...S.picks[id], target, now: true }; return rows([id]); },
    on({ id, on }) { S.picks[id] = { ...S.picks[id], on }; return rows([id]); },
    split({ id, split }) { if (split) S.splits[id] = split; else delete S.splits[id]; return rows([id]); },

    /** The person said yes: turn the rows into work for the runner. */
    job({ id }) {
      const decisions = {}, groups = [], links = {};
      for (const s of S.sources) {
        const r = rowOf(s), sp = groupsOf(s).length ? S.splits[s.id].mode : 'ONE';
        decisions[s.id] = !r.selected || sp === 'SPLIT' ? 'skip' : r.target || 'create';
        if (r.selected && r.target) links[s.id] = r.target;
        if (r.selected && sp !== 'ONE') groups.push(...groupsOf(s));
      }
      const pg = pairGroups(groups), all = { auto: S.pairing.auto.concat(pg.auto), review: S.pairing.review.concat(pg.review), create: S.pairing.create.concat(pg.create) };
      for (const a of pg.auto) links[a.spotify.id] = a.ytm.id;
      const { plan, notes, full } = makePlan(all, decisions, S.mine, id, false, memory), there = new Map(S.sources.map(s => [s.id, rowOf(s).there]));
      for (const p of plan.playlists) { p.tracks = p.tracks.filter(t => !S.never.has(t.uri) && !settledBefore(p.key, t, S.asked)); if (decisions[p.key]) p.there = there.get(p.key) || 0; }
      plan.playlists = plan.playlists.filter(p => p.targetId ? p.tracks.length : p.tracks.some(t => !open(t)));
      return { plan, notes, links, full: full.filter(x => !S.never.has(x.track.uri)) };
    },

    /** Starts or continues. The journal says how far it got. */
    async run({ id, plan, canary }) {
      const total = plan.playlists.reduce((n, p) => n + p.tracks.length, 0), whole = { ...plan, whole: true }, remarks = [];
      let proved = false;
      for (;;) {
        const now = journal(id).filter(x => x.type === 'plan').map(x => x.plan).pop() || (canary ? trial(plan, TRIAL) : whole), r = await runner(id, total), res = await r.run(now);
        if (res.status !== 'complete') {
          if (now.whole && code(res.reason) === 'gone') { const g = await dropGone(id, r); if (g.length) { remarks.push(...g); continue; } }
          return answer(r, res, { remarks, proved });
        }
        if (now.whole) return answer(r, res, { remarks: remarks.concat(await copies(r)), proved });
        const x = res.report[0], got = x.added.length + x.otherVersion.length + x.alreadyThere.length;
        if ((!got && x.failed.length) || (got && !await shows(r))) return answer(r, { ...res, status: 'failed' }, { remarks, proved });
        const bigger = trial(plan, now.size * 3), more = !got && now.playlists[0].tracks.length < plan.playlists.find(p => p.key === x.key).tracks.length;
        proved = !!got; add(id, { type: 'plan', t: host.now(), plan: more ? { ...bigger, playlists: [{ ...now.playlists[0], tracks: plan.playlists.find(p => p.key === x.key).tracks.slice(0, now.size * 3) }] } : whole });
      }
    },

    /** Takes back what this job added: everything, or one playlist. */
    async undo({ id, row }) {
      const plan = replay(id).filter(x => x.type === 'plan').map(x => x.plan).pop(); if (!plan) return { status: 'complete', rows: [] };
      const yt = await client(), here = new Set((await yt.library()).map(p => p.id)), gone = new Set();
      // Already deleted, by the person or by us just before the app was killed: nothing left to take back there.
      const old = replay(id), made = new Map(old.filter(x => x.type === 'created').map(x => [x.key, x])), hit = new Set(old.filter(x => x.type === 'remove').map(x => x.id));
      for (const p of plan.playlists) {
        const m = made.get(p.key), at = p.targetId || (m && m.id); if (!at || here.has(at) || (row && row !== p.key)) continue;
        if (!p.targetId && !hit.has(at) && host.now() - m.t < 60 * MIN) continue;                    // new ones may take a while to show up
        if (await isGone(yt, here, at)) gone.add(p.key);
      }
      for (let n = 0; ; n++) {
        const r = await runner(id, 0, p => (!row || p.key === row) && !gone.has(p.key)), res = await r.undo();
        if (res.reason && code(res.reason) === 'shrunk' && n < 20) continue;   // the person removed songs themselves; that is noted now and no reason to stop taking ours back
        if (res.status === 'complete' && !row) {
          const t = await runner(id, 0), read = t._load; t._load = async () => { await read(); if (!t.s.plan) return; for (const p of t.s.pl.values()) p.unclear = new Set(); if (!twins(t.s)) t.s.plan = { ...t.s.plan, playlists: [] }; };
          const tidy = await t.repairDuplicates(); if (tidy.status !== 'complete') return answer(r, tidy);
        }
        return answer(r, res);
      }
    },

    /** Songs that were there before that job and are missing now. */
    async restore({ id, from }) {
      const yt = await client(), here = new Set((await yt.library()).map(p => p.id)), playlists = [];
      const old = journal(from), now = new Map(old.filter(x => x.type === 'shrink' && x.to).flatMap(x => x.sets.map(s => [x.id + '|' + s, x.to])));   // exchanged for a better version since
      for (const b of old.filter(x => x.type === 'backup')) {
        const gone = await isGone(yt, here, b.id), rows = new Set(gone ? [] : (await yt.playlist(b.id)).tracks.map(t => t.setVideoId));
        // A row that is still there is not missing, even if YouTube shows another version of the song in it now.
        const key = 'back' + playlists.length, seen = new Set(), items = b.items.filter(i => !rows.has(i[1])).map(i => [now.get(b.id + '|' + i[1]) || i[0], i[1], i[2]]).filter(i => i[0] && !seen.has(i[0]) && seen.add(i[0]));
        if (items.length) playlists.push({ key, title: b.title, was: b.id, targetId: gone ? null : b.id, description: 'Restored by SongMover.', tracks: items.map((i, n) => ({ k: key + ':' + n, v: i[0], title: i[2] })) });
      }
      return { plan: { jobId: id, playlists } };
    },

    /** Songs the person approved one by one. */
    async approved({ id, songs }) {
      const yt = await client(), here = new Set((await yt.library()).map(p => p.id)), by = new Map(), gone = [], lost = new Set();
      for (const id of new Set(songs.map(s => s.target).filter(Boolean))) if (await isGone(yt, here, id)) lost.add(id);
      for (const s of songs) {
        if (lost.has(s.target)) { gone.push(s.id); continue; }
        const at = s.target || 'new ' + s.key;
        if (!by.has(at)) by.set(at, { key: s.key, title: s.title, targetId: s.target || null, description: s.description, tracks: [] });
        const p = by.get(at); p.tracks.push({ ...s.track, k: p.key + ':' + p.tracks.length, v: s.video });
      }
      return { plan: { jobId: id, playlists: [...by.values()] }, gone };
    },

    /** New songs of playlists that were copied before. Only ever adds to playlists that are still there. */
    async sync({ id, lists, never, asked }) {
      const no = new Set(never), old = new Set(asked), targets = [...new Set(lists.map(l => l.target))], { mine } = await look(await client(), targets, [], () => {});
      const at = new Map(mine.filter(p => p.editable && p.complete !== false).map(p => [p.id, p])), auto = [], left = [];
      for (const l of lists) if (at.has(l.target)) auto.push({ spotify: { id: l.id, name: l.name, tracks: l.tracks.filter(t => !no.has(t.uri) && !settledBefore(l.id, t, old)), skipped: [] }, ytm: at.get(l.target) }); else left.push(l.id);
      return { ...makePlan({ auto, review: [], create: [] }, {}, mine, id, false, memory), left };
    },
  };
  Object.assign(api, Swaps({ client, transport, memory, nap, host, journal, add }));
  const KINDS = { 'signed-out': 'signedOut', 'wrong-account': 'account', 'rate-limited': 'rate', gated: 'creates', uncertain: 'network', 'not-found': 'gone', 'bad-shape': 'changed' };
  /** name + JSON in, JSON out. Errors keep their kind and the place in our own code, never their text: that could name a song. */
  return async (name, args) => {
    try { return JSON.stringify({ ok: await api[name](JSON.parse(args)) }); }
    catch (e) {
      if (e instanceof Stop) return JSON.stringify({ code: code(e.reason), resumeAt: whole(e.resumeAt) });
      if (e && e.name === 'YtmError') return JSON.stringify({ code: KINDS[e.kind] || 'other' });
      return JSON.stringify({ code: 'bug', where: (e instanceof TypeError ? 'TypeError' : e instanceof RangeError ? 'RangeError' : 'Error') + ' ' + (String((e && e.stack) || '').match(/\w+\.js:\d+/g) || []).slice(0, 4).join(' < ') });
    }
  };
};
