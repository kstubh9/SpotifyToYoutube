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
  add.byHand = add.toAdd.filter(x => { const m = memoryOf(x.track, memory); return m && m.hit && [m.hit.videoId, ...(m.was || [])].some(v => ids.has(v)); }); // was: versions it was exchanged for elsewhere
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
  const all = work.filter(w => !w.add.blocked);
  work = work.filter(w => !w.add.blocked && w.add.toAdd.length).sort((a, b) => !a.pair.ytm - !b.pair.ytm);
  if (trial) { const fresh = work.filter(w => !w.pair.ytm); work = (fresh.length ? fresh : work).sort((a, b) => a.add.toAdd.length - b.add.toAdd.length).slice(0, 1); }
  const playlists = work.map(({ pair, add }) => {
    const key = pair.sources[0].id;
    return { key, title: pair.ytm ? pair.ytm.name : pair.title, targetId: pair.ytm ? pair.ytm.id : null, description: pair.description || '',
      tracks: add.toAdd.slice(0, trial ? 5 : undefined).map((x, i) => ({ k: key + ':' + i, target: pair.ytm ? pair.ytm.id : undefined, uri: x.track.uri, title: x.track.title, artists: x.track.artists, album: x.track.album, durationMs: x.track.durationMs, isrc: x.track.isrc, explicit: x.track.explicit })) };
  });
  const full = all.flatMap(({ pair, add }) => add.overflow.map(x => ({ key: pair.sources[0].id, title: pair.ytm ? pair.ytm.name : pair.title, target: pair.ytm ? pair.ytm.id : null, track: x.track })));
  return { plan: { jobId, playlists }, notes, full };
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
      r = { status: best.status || 'unsure', candidate: best.candidate, reasons: best.reasons, alternatives: [...(r.alternatives || []), r, wide, ...(wide.alternatives || [])] };
    }
    const slim = c => c && { videoId: c.videoId, title: c.title, artists: c.artists, album: c.album, durationMs: c.durationSec ? c.durationSec * 1000 : null, videoType: c.videoType };
    const seen = new Set([r.candidate && r.candidate.videoId]), others = r.status === 'unsure' ? (r.alternatives || []).map(x => slim(x.candidate)).filter(c => c && !seen.has(c.videoId) && seen.add(c.videoId)).slice(0, 5) : [];
    const out = { status: r.status, hit: slim(r.candidate), why: (r.reasons || []).filter(x => /^doubt/.test(x)).join('; ').replace(/doubt: /g, '') };
    if (others.length) out.others = others;                       // shown to the person next to the suggestion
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
module.exports = { YTM, Pairing, Runner, scan, makePlan, compare, transport, planned, memoryOf };
