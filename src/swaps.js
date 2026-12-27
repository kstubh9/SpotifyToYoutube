'use strict';
/*
 * Better versions of songs that Cratehop added: looking for them (changes nothing) and exchanging one the person approved.
 * An exchange is decided anew from every fresh read of the playlist, so it can be cut off anywhere: write down, add, read, write down, remove, read.
 * The old song is only removed right after a read that shows both, and only if the journal of the run that added it says it is ours.
 * The new song is only ours if YouTube Music named its row in an answer. If the answer got lost, the person may have added the same song: then it stays, even after undo.
 */
const Matcher = require('./matcher.js'), { Stop, TransportError, emptyState, apply } = require('./runner.js');
const SEC = 1000, MIN = 60 * SEC, DAY = 24 * 60 * MIN, WAITS = [10 * SEC, 30 * SEC, 60 * SEC], TRIES = 3, PER_DAY = 200;

const asCandidate = c => ({ ...c, resultType: /_(OMV|UGC|OFFICIAL_SOURCE_MUSIC)$/.test(c.type || '') ? 'video' : 'song', videoType: c.type, durationSec: c.seconds, isAvailable: c.available });
const slim = c => ({ videoId: c.videoId, title: c.title, artists: c.artists, album: c.album, durationMs: c.seconds ? c.seconds * 1000 : null, videoType: c.type });
const KINDS = { live: 'a live take', remix: 'a remix', cover: 'a cover', karaoke: 'a karaoke version', instrumental: 'an instrumental version', acoustic: 'an acoustic version', spedup: 'a sped-up version', slowed: 'a slowed-down version', demo: 'a demo' };
/** What is wrong with the song in the playlist, or null when it is the track itself. */
function flaw(track, row) {
  const type = row.type || '';
  if (!/_ATV$/.test(type) && /\blyrics?\b|\blyrical\b/i.test(row.title)) return 'a lyric video';
  if (/_UGC$/.test(type)) return 'somebody’s upload, not the artist’s own release';
  if (/_OMV$|_OFFICIAL_SOURCE_MUSIC$/.test(type)) return 'a music video, not the song itself';
  for (const why of Matcher.scoreCandidate(track, asCandidate(row)).reasons) {
    const other = /different version: (\w+)/.exec(why), lacks = /result is not labelled (\w+)/.exec(why);
    if (other) return KINDS[other[1]] || 'a different version';
    if (lacks) return 'not the ' + (lacks[1] in KINDS ? lacks[1] : 'same') + ' version you have on Spotify';
    if (/different remix/.test(why)) return 'a different remix';
    if (/different language/.test(why)) return 'in another language';
  }
  return track.explicit && /_ATV$/.test(type) && row.explicit === false ? 'the clean version' : null;
}
/** The official song among search results, only when the matcher is sure and nothing about the version differs. */
function official(track, found) {
  const r = Matcher.pickBest(track, found.filter(c => /_ATV$/.test(c.type || '')).map(asCandidate));
  return r.status === 'match' && !r.flags.includes('explicit_mismatch') ? r.candidate : null;
}

/** o: {client, transport, memory, nap, host, journal(id), add(id, record)} from mobile.js */
module.exports = ({ client, transport, memory, nap, host, journal, add }) => {
  /** What a run added, by playlist key. sure: only songs a read confirmed as ours; own: also what came late or by a swap. Neither holds a song from the backup. */
  function history(id) {
    const s = emptyState(), sure = new Map(), own = new Map();
    for (const r of journal(id)) {
      apply(s, r);
      if (r.type !== 'addDone' && r.type !== 'claim') continue;
      for (const m of r.type === 'claim' ? [own] : [own, sure]) { if (!m.has(r.key)) m.set(r.key, new Map()); for (const [v, set] of r.own) m.get(r.key).set(set, v); }
    }
    const at = p => p.targetId || (s.pl.get(p.key) || {}).id, before = list => (s.backups.get(list) || { sets: new Set() }).sets;
    return { s, sure, own, at, before };
  }

  // ---------------------------------------------------------------- looking
  let odd = 0;
  async function find(yt, track) {
    const key = 'v1:' + track.uri, known = memory.get(key); if (known) return known.hit;
    const found = []; let best = null;
    for (const q of Matcher.buildQueries(track).filter(q => q.filter === 'songs' && q.query !== track.isrc).slice(0, 2)) {
      await nap(1500 + host.random() * 1500);
      try { found.push(...await yt.search(q.query, 'songs')); odd = 0; }
      catch (e) { if (!['http', 'bad-shape'].includes(e.kind) || ++odd >= 3) throw e; return null; }      // one odd song is normal, several mean that search is broken
      if ((best = official(track, found))) break;
    }
    const hit = best && slim(best); await memory.put(key, { status: hit ? 'match' : 'none', hit }); return hit;
  }
  async function look({ runs, skip }) {
    const yt = await client(), no = new Set(skip), lists = new Map(), swaps = [];
    for (const run of runs) {
      const h = history(run); if (!h.s.plan) continue;
      for (const p of h.s.plan.playlists) {
        const list = h.at(p), sure = h.sure.get(p.key); if (!list || !sure) continue;
        const by = new Map(); for (const t of p.tracks) { const m = h.s.matches.get(t.k); if (m && m.v && !by.has(m.v)) by.set(m.v, t); }
        if (!lists.has(list)) lists.set(list, new Map());
        for (const [set, v] of sure) if (by.has(v) && by.get(v).uri && !h.before(list).has(set)) lists.get(list).set(set, { run, key: p.key, track: by.get(v) });
      }
    }
    for (const [list, ours] of lists) {
      if (!ours.size) continue;
      await nap(1000 + host.random() * 1000);
      let p; try { p = await yt.playlist(list); } catch (e) { if (['not-found', 'bad-shape', 'http'].includes(e.kind)) continue; throw e; }
      if (!p.owned) continue;
      const taken = new Set();
      for (const row of p.tracks) {
        const o = ours.get(row.setVideoId), id = 'sw-' + list + '-' + row.setVideoId; if (!o || no.has(id)) continue;
        const why = flaw(o.track, row); if (!why) continue;
        const hit = await find(yt, o.track); if (!hit || hit.videoId === row.videoId || taken.has(hit.videoId)) continue;
        taken.add(hit.videoId);
        swaps.push({ id, run: o.run, key: o.key, list, playlist: p.title, uri: o.track.uri, title: o.track.title, set: row.setVideoId, now: slim(row), better: hit,
          why: 'The current one is ' + why + '.' + (p.tracks.some(r => r.videoId === hit.videoId) ? ' The official version is already in this playlist, so nothing is added.' : '') });
      }
    }
    return { swaps };
  }

  // ---------------------------------------------------------------- exchanging
  /** One direction of one swap, as the journal has it. had: copies of the wanted song that were there before us. */
  function step(id, key, back) {
    const s = { had: null, sent: 0, answered: 0, set: null, there: false, removed: 0, failed: false, result: null };
    for (const r of journal(id)) {
      if (r.key !== key || !!r.back !== back) continue;
      if (r.type === 'swapStart') s.had = r.had; else if (r.type === 'swapAdd') { s.sent++; s.set = null; s.there = false; } else if (r.type === 'swapAnswer') { s.answered++; if (r.set) s.set = r.set; }
      else if (r.type === 'swapIn') { s.set = r.set; s.there = r.there; } else if (r.type === 'swapOut') s.removed++; else if (r.type === 'swapFail') s.failed = true;
      else if (r.type === 'swapDone') { s.result = r.result === 'refused' ? null : r.result; s.answered = 0; }
    }
    return s;
  }
  /** The copy of a song that this step added, if it is in the playlist. */
  const ours = (s, rows) => (s.sent && !s.there && s.set && rows.find(r => r.setVideoId === s.set)) || null;

  /** A read that lost a page would make songs look missing: believe the count, or two equal reads. null = the playlist is gone. */
  async function read(yt, list) {
    for (let before = -1, n = 0; ; n++) {
      let p; try { p = await yt.playlist(list); } catch (e) { if (e.kind !== 'not-found' || (await yt.library()).some(x => x.id === list)) throw e; return null; }
      if (p.complete || p.tracks.length === before) return p;
      if (n >= 5) throw new Stop('cannot read the playlist reliably');
      before = p.tracks.length; await nap(WAITS[0]);
    }
  }
  /** Other runs hold a backup with the old song in it. Tell them that it was exchanged: its absence is no alarm, and Restore brings the new version. */
  function tell(runs, list, sets, to) {
    for (const run of runs) {
      const said = new Map(), here = new Set();
      for (const r of journal(run)) { if (r.type === 'backup' && r.id === list) r.items.forEach(i => here.add(i[1])); if (r.type === 'shrink' && r.id === list) r.sets.forEach(x => said.set(x, r.to)); }
      const news = sets.filter(x => here.has(x) && said.get(x) !== to);
      if (news.length) add(run, { type: 'shrink', id: list, sets: news, to });
    }
  }
  /** From now on this Spotify song means that version; a playlist that still has the other one is complete too. */
  async function remember(uri, now, was) {
    const key = 's2:' + uri, old = memory.get(key) || {}; if (old.hit && old.hit.videoId === now.videoId && (old.was || []).includes(was.videoId)) return;
    await memory.put(key, { status: 'match', hit: now, was: [...new Set([...(old.was || []), ...(old.hit && old.status === 'match' ? [old.hit.videoId] : []), was.videoId])].filter(v => v !== now.videoId) });
  }
  const stop = e => {
    if (e.kind === 'auth') throw new Stop('signed out of YouTube Music');
    if (e.kind === 'blocked') throw new Stop('YouTube refused the account');
    if (e.kind === 'throttled' || e.kind === 'gated') throw new Stop('YouTube keeps rate limiting', host.now() + 15 * MIN);
  };

  /**
   * x: a swap from look(). back: put the old version back. dropped: the run that added the old song was undone, so only take back what the swap added.
   * Result: done | returned (the new version did not stay, the old one is back) | lost (neither would stay) | gone (nothing of ours to exchange any more) | locked (playlist not editable) | refused (YouTube did not take the song; the other one stays)
   */
  async function swap(o) {
    const r = await exchange(o); if (r.result !== 'failed') return r;
    // The old version is gone and the new one does not stay: better the old one than none.
    const b = await exchange({ ...o, back: true }), result = b.result === 'done' ? 'returned' : b.result === 'refused' ? 'lost' : b.result;
    add(o.id, { type: 'swapDone', t: host.now(), key: o.swap.id, back: false, result }); return { result };
  }
  async function exchange({ id, swap: x, back, dropped, runs }) {
    back = !!back;
    const yt = await client(), t = transport(yt, memory, nap), log = r => add(id, { t: host.now(), key: x.id, back, ...r }), now = () => step(id, x.id, back), end = result => { log({ type: 'swapDone', result }); return { result }; };
    let S = now(); const F = back ? step(id, x.id, false) : S; if (S.result) return { result: S.result }; if (S.failed && !dropped) return { result: 'failed' };
    if ((back || dropped) && !F.sent && !F.there) return end('done');                                      // never begun
    const out = back ? x.better : x.now, into = back ? x.now : x.better;
    let waits = WAITS.slice(), rested = false, unclear = 0, adds = 0;
    for (;;) {
      const p = await read(yt, x.list); if (!p) return end('gone'); if (!p.owned) return end('locked');
      const rows = p.tracks, has = v => rows.find(r => r.videoId === v);
      if (!S.had) {
        if (!journal(id).some(r => r.type === 'backup' && r.id === x.list)) add(id, { type: 'backup', t: host.now(), id: x.list, title: p.title, items: rows.map(r => [r.videoId, r.setVideoId, r.title || '']) });
        log({ type: 'swapStart', had: rows.filter(r => r.videoId === into.videoId).map(r => r.setVideoId) }); S = now();
      }
      const mine = ours(S, rows), there = mine || has(into.videoId);
      const old = back ? ours(F, rows) : rows.find(r => r.setVideoId === x.set && r.videoId === out.videoId);
      // An answer is still open, or this read is older than the last change: look again before anything else.
      if (((S.sent && !there) || (S.removed && old) || (back && F.sent && !old && !S.removed)) && waits.length) { await nap(waits.shift()); continue; }

      let act;                                                                                             // 'add', or the row to remove
      if (dropped) { act = back ? mine || old : mine; if (!act) return end('done'); }
      else if (there) {
        if (!old && !back && !S.sent && !S.removed && !S.there) return end('gone');                        // the person exchanged it by hand
        const set = mine ? mine.setVideoId : null, doubt = !mine && S.sent && rows.every(r => r.videoId !== into.videoId || !S.had.includes(r.setVideoId));
        if (S.set !== set || S.there !== !mine || !journal(id).some(r => r.type === 'swapIn' && r.key === x.id && !!r.back === back)) { log({ type: 'swapIn', set, there: !mine }); S = now(); }
        const h = history(x.run);
        if (mine && !(h.own.get(x.key) || new Map()).has(set)) add(x.run, { type: 'claim', t: host.now(), key: x.key, own: [[into.videoId, set]] });       // undoing that run takes the new version with it
        if (doubt && !journal(x.run).some(r => r.type === 'doubt' && r.key === x.key && r.vids.includes(into.videoId))) add(x.run, { type: 'doubt', t: host.now(), key: x.key, vids: [into.videoId] });   // so that undo can say that it stays
        tell(runs, x.list, back ? [x.set, F.set].filter(Boolean) : [x.set], into.videoId); await remember(x.uri, into, out);
        if (!old) return end('done');
        act = old;
      }
      else if (old || S.removed || (back && (F.failed || (F.there && has(out.videoId))))) act = 'add';
      else return end(back ? 'done' : 'gone');                                                             // the person took the song out: leave it out

      if (act === 'add' && S.removed && adds >= TRIES) { if (back) throw new Stop('the old version did not stay'); log({ type: 'swapFail' }); return { result: 'failed' }; }
      if (act === 'add' && !S.removed && S.answered >= TRIES) return end('refused');
      if (unclear >= 4) throw new Stop('No usable answer from YouTube Music');
      if (!rested) {
        const day = journal(id).filter(r => (r.type === 'swapAdd' || r.type === 'swapOut') && r.t > host.now() - DAY); if (day.length >= PER_DAY) throw new Stop('enough changes for one day', day[0].t + DAY);
        await nap(15 * SEC + host.random() * 15 * SEC); rested = true; continue;                           // decide with a read from right before the change
      }
      rested = false; waits = WAITS.slice();
      if (act === 'add') {
        log({ type: 'swapAdd', v: into.videoId });
        try { const r = await t.addItems(x.list, [into.videoId]); adds++; log({ type: 'swapAnswer', set: r[0] && r[0].setVideoId }); }
        catch (e) { if (!(e instanceof TransportError)) throw e; if (e.kind === 'rejected') { adds++; log({ type: 'swapAnswer', why: e.kind }); } else unclear++; S = now(); stop(e); }
      } else {
        const h = history(x.run), set = act.setVideoId, added = act === mine || back;
        if (added ? journal(id).some(r => r.type === 'backup' && r.id === x.list && r.items.some(i => i[1] === set)) : !(h.sure.get(x.key) || new Map()).has(set) || h.before(x.list).has(set)) throw new Error('refusing to remove a song that is not ours');
        const owner = act === mine ? back : false, known = step(id, x.id, owner); if (added && known.set !== set) add(id, { type: 'swapIn', t: host.now(), key: x.id, back: owner, set, there: false });   // found by its song only: written down as ours first
        log({ type: 'swapOut', set });
        try { await t.removeItems(x.list, [{ videoId: act.videoId, setVideoId: set }]); } catch (e) { if (!(e instanceof TransportError)) throw e; unclear++; stop(e); }
      }
      S = now();
    }
  }
  return { look, swap };
};
Object.assign(module.exports, { flaw, official });
