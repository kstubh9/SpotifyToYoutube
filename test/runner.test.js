'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { Runner, classify, emptyState, apply } = require('../src/runner.js');
const { Crash, VClock, FakeYTM, Killer, MemStore, rngFrom, T_METHODS } = require('./fake-ytm.js');

const OPT = { batchSize: 4, perDay: { write: 1e9, create: 1e9 } };
const T = (n, from = 1) => Array.from({ length: n }, (_, i) => ({ k: 't' + (from + i) }));
// one existing playlist that already has 3 of 11 songs + 2 of its own, two new ones, one unmatched song, one doubled song
const PLAN = () => ({ jobId: 'j1', playlists: [
  { key: 'a', title: 'Road trip', targetId: 'OLD', tracks: [...T(11), { k: 'none1' }] },
  { key: 'b', title: 'New one', tracks: [...T(6, 9), { k: 't10b', same: 't10' }] },
  { key: 'c', title: 'New one', tracks: T(3, 30) },               // same title on purpose
] });
const OLD = ['mine1', 'vt2', 'vt5', 'mine2', 'vt9'];

function world(opt) { const c = new VClock(), y = new FakeYTM(c, opt); y.seed('OLD', 'road trip!', OLD); y.seed('KEEP', 'Unrelated', ['x', 'y']); return { c, y, st: new MemStore(), before: { OLD: y.pl.get('OLD').items.slice(), KEEP: y.pl.get('KEEP').items.slice() } }; }
function runner(w, killer, options, seed = 7) {
  const k = killer || new Killer(-1);
  w.c.guard = () => { if (k.dead) throw new Crash('dead'); };
  return new Runner({ transport: k.wrap(w.y, T_METHODS), storage: k.wrap(w.st, ['append', 'readAll']), clock: w.c, rng: rngFrom(seed), options: Object.assign({}, OPT, options) });
}
/** Resume until it says complete, waiting out pauses like a user who comes back later. */
async function finish(w, options, max = 60) {
  for (let i = 0; i < max; i++) {
    const r = await runner(w, null, options, i + 1).run(PLAN());
    if (r.status === 'complete') return r;
    if (r.resumeAt) w.c.adv(Math.max(0, r.resumeAt - w.c.now()) + 1);
  }
  throw new Error('never finished');
}
function check(w, r, { except = new Set() } = {}) {
  const real = v => w.y.o.swap.get(v) || v;
  // untouched: same songs, same order, same ids, at the front
  for (const id of ['OLD', 'KEEP']) assert.deepEqual(w.y.pl.get(id).items.slice(0, w.before[id].length), w.before[id], id + ' changed');
  assert.equal(w.y.pl.get('KEEP').items.length, 2);
  const made = [...w.y.pl.values()].filter(p => p.made); assert.equal(made.length, 2, 'playlists created: ' + made.length);
  for (const p of PLAN().playlists) {
    const rep = r.report.find(x => x.key === p.key), items = w.y.pl.get(rep.id).items.map(i => i.videoId);
    assert.equal(new Set(items).size, items.length, p.key + ' has duplicates: ' + items);
    for (const t of p.tracks) {
      if (t.k.startsWith('none')) { assert.ok(rep.notFound.includes(t.k)); continue; }
      const v = 'v' + (t.same || t.k);
      if (except.has(v)) { assert.ok(rep.failed.some(f => f[0] === t.k), t.k + ' lost silently'); continue; }
      assert.ok(items.includes(real(v)), p.key + ' lost ' + t.k);
      assert.ok(rep.added.includes(t.k) || rep.alreadyThere.includes(t.k) || rep.otherVersion.includes(t.k), t.k + ' missing from report');
    }
    const n = rep.added.length + rep.alreadyThere.length + rep.notFound.length + rep.failed.length + rep.otherVersion.length;
    assert.equal(n, p.tracks.length, 'every track is accounted for once');
  }
  assert.equal(w.y.removed.length, 0);
}

test('plain run: pairs, creates, appends in order, reports', async () => {
  const w = world(), r = await finish(w);
  check(w, r);
  assert.deepEqual(w.y.pl.get('OLD').items.map(i => i.videoId).slice(5), ['vt1', 'vt3', 'vt4', 'vt6', 'vt7', 'vt8', 'vt10', 'vt11']);
  assert.deepEqual(r.report[0].alreadyThere, ['t2', 't5', 't9']);
  const j = await w.st.readAll(), firstWrite = j.findIndex(x => x.type === 'add' || x.type === 'create');
  assert.ok(j.findIndex(x => x.type === 'backup') < firstWrite, 'backup comes before any write');
  const again = w.y.calls.add; await runner(w).run(); assert.equal(w.y.calls.add, again, 'a second run writes nothing');
});

test('crash at every possible step, then resume: no duplicate, nothing lost', async () => {
  const probe = new Killer(-1), w0 = world(); await runner(w0, probe).run(PLAN());
  assert.ok(probe.step > 150, 'steps ' + probe.step);
  for (const opt of [{}, { dedupe: false }, { settleNew: 20000 }, { readLag: 25000, listLag: 100000 }]) for (let s = 1; s <= probe.step; s++) {
    const w = world(opt);
    await assert.rejects(runner(w, new Killer(s)).run(PLAN()), Crash, 'step ' + s);
    w.c.adv(5000);
    try { check(w, await finish(w)); } catch (e) { e.message = `crash at step ${s} ${JSON.stringify(opt)}: ${e.message}`; throw e; }
  }
  console.log('    crash points tested:', probe.step, 'x 4 server behaviours');
});

test('crash, then crash again anywhere during the resume', async () => {
  let n = 0;
  const probe = new Killer(-1), w0 = world(); await runner(w0, probe).run(PLAN());
  for (let a = 1; a <= probe.step; a += 3) for (let b = 1; ; b += 7) {
    const w = world({ dedupe: false }); n++;
    await assert.rejects(runner(w, new Killer(a)).run(PLAN()), Crash);
    let dead = true; try { await runner(w, new Killer(b), null, 9).run(PLAN()); dead = false; } catch (e) { if (!(e instanceof Crash)) throw e; }
    check(w, await finish(w));
    if (!dead) break;
  }
  console.log('    double crashes tested:', n);
});

for (const f of ['429', '500before', '500after', 'dropBefore', 'dropAfter', 'late', 'partial', 'lying', 'gate', 'toomany'])
  test('fault "' + f + '" on each single request in turn', async () => {
    const w0 = world(); await finish(w0);
    for (let at = 0; at < w0.y.n; at++) for (const dedupe of [true, false]) {
      if (f === 'late' && !dedupe) continue;                     // see the late-write test
      const w = world({ dedupe, fault: (m, n) => (n === at && !((f === 'gate' || f === 'toomany') && m !== 'create') ? f : null) });
      try { check(w, await finish(w)); } catch (e) { e.message = `${f} at request ${at} dedupe=${dedupe}: ${e.message}`; throw e; }
    }
  });

test('random storms: faults on 25% of requests plus random crashes', async () => {
  const kinds = ['429', '500before', '500after', 'dropBefore', 'dropAfter', 'late', 'partial', 'lying'];
  let crashes = 0;
  for (let seed = 1; seed <= 1500; seed++) {
    const r = rngFrom(seed), w = world({ readLag: seed % 3 ? 0 : 8000, listLag: seed % 5 ? 0 : 60000, settleNew: 15000, fault: () => (r() < 0.25 ? kinds[Math.floor(r() * kinds.length)] : null) });
    let res = null;
    for (let i = 0; i < 400 && !res; i++) {
      const k = new Killer(r() < 0.7 ? 1 + Math.floor(r() * 120) : -1);
      try { const x = await runner(w, k, null, seed + i).run(PLAN()); if (x.status === 'complete') res = x; else if (x.resumeAt) w.c.adv(Math.max(0, x.resumeAt - w.c.now()) + 1); }
      catch (e) { if (!(e instanceof Crash)) throw e; crashes++; w.c.adv(3000); }
    }
    assert.ok(res, 'seed ' + seed + ' never finished');
    try { check(w, res); } catch (e) { e.message = 'seed ' + seed + ': ' + e.message; throw e; }
  }
  console.log('    1500 storms,', crashes, 'crashes');
});

test('a write that lands 30 minutes late: refused by YTM, or found and removed by repair', async () => {
  for (const dedupe of [true, false]) {
    let first = true;
    const w = world({ dedupe, fault: m => (m === 'add' && first ? ((first = false), 'veryLate') : null) });
    const r = await finish(w); w.c.adv(HOUR);
    const { copies } = await runner(w).audit();
    if (dedupe) assert.equal(copies.length, 0); else { assert.equal(copies.length, 4); await runner(w).repairDuplicates(); assert.deepEqual((await runner(w).audit()).copies, []); w.y.removed = []; }
    check(w, r);
  }
});
const HOUR = 3600e3;

test('a create that shows up late leaves an empty stray, which repair removes', async () => {
  let first = true;
  const w = world({ listLag: 20 * 60e3, fault: m => (m === 'create' && first ? ((first = false), 'dropAfter') : null) });
  await finish(w); w.c.adv(HOUR);
  const a = await runner(w).audit(); assert.equal(a.strays.length, 1);
  await runner(w).repairDuplicates(); assert.equal([...w.y.pl.values()].filter(p => p.made).length, 2);
});

test('a song YTM refuses is isolated and reported; the others go in', async () => {
  const w = world({ bad: new Set(['vt4', 'vt31']) }), r = await finish(w);
  check(w, r, { except: new Set(['vt4', 'vt31']) });
  assert.match(r.report[0].failed[0][1], /refused/);
});

test('YTM stores another version (different videoId): counted once, never re-added', async () => {
  const same = (tr, i) => i.title === 'title v' + (tr.same || tr.k);
  for (const fault of [null, 'dropAfter', '500after']) {
    let first = true;
    const w = world({ dedupe: false, swap: new Map([['vt3', 'OTHER3'], ['vt31', 'OTHER31']]), fault: m => (m === 'add' && first && fault ? ((first = false), fault) : null) });
    const r = await finish(w, { sameSong: same }); check(w, r);
  }
});

test('gate on new playlists: existing ones still get filled, the rest waits 24 h', async () => {
  const w = world({ fault: m => (m === 'create' && w.c.now() < t0 + 3600e3 ? 'gate' : null) }), t0 = w.c.now();
  const r = await runner(w).run(PLAN());
  assert.equal(r.status, 'paused'); assert.ok(r.resumeAt > t0 + 23 * HOUR);
  assert.ok(r.report[0].done); assert.equal(w.y.calls.create, 1, 'asked once, not hammered');
  check(w, await finish(w));
});

test('stops at once when signed out or refused; resumes after', async () => {
  for (const f of ['401', '403']) {
    let bad = true; const w = world({ fault: (m, n) => (bad && n >= 20 ? f : null) });
    const r = await runner(w).run(PLAN()); assert.equal(r.status, 'paused'); assert.equal(w.y.n, 21, 'no further request');
    bad = false; check(w, await finish(w));
  }
});

test('steady rate limiting: few requests, growing gaps, then a long pause', async () => {
  const w = world({ fault: (m, n) => (n >= 10 ? '429' : null) }), t0 = w.c.now();
  const r = await runner(w).run(PLAN());
  assert.equal(r.status, 'paused'); assert.ok(w.y.n - 10 <= 5, 'requests while limited: ' + (w.y.n - 10));
  assert.ok(w.c.now() - t0 > 30 * 60e3);
});

test('daily budget is counted from the journal, also across restarts', async () => {
  const w = world(), r = await runner(w, null, { perDay: { write: 2, create: 1e9 } }).run(PLAN());
  assert.equal(r.status, 'paused'); assert.equal(w.y.calls.add, 2);
  const r2 = await runner(w, null, { perDay: { write: 2, create: 1e9 } }).run(); assert.equal(r2.status, 'paused'); assert.equal(w.y.calls.add, 2);
  check(w, await finish(w));
});

test('no journal, no write: a full or broken store stops before the request is sent', async () => {
  const w = world(), good = w.st.append.bind(w.st); w.st.append = async r => { if (r.type === 'add') throw new Error('QuotaExceededError'); return good(r); };
  await assert.rejects(runner(w).run(PLAN()), /Quota/); assert.equal(w.y.calls.add || 0, 0);
});

test('songs you add or remove by hand during the run are respected', async () => {
  const w = world(); let done = false;
  w.y.o.fault = (m, n) => { if (m === 'add' && !done) { done = true; w.y.pl.get('OLD').items.push(w.y._item('byhand')); } return null; };
  await finish(w); await runner(w).undo();
  assert.ok(w.y.pl.get('OLD').items.some(i => i.videoId === 'byhand'), 'undo keeps your song');
  const w2 = world(); let hit = false;
  w2.y.o.fault = (m, n) => { if (m === 'add' && !hit) { hit = true; w2.y.pl.get('OLD').items.shift(); } return null; };
  const r = await runner(w2).run(PLAN()); assert.equal(r.status, 'paused'); assert.match(r.reason, /are gone/);
  assert.equal((await finish(w2)).status, 'complete');
});

test('undo restores the exact old state, also with faults and a crash at every step', async () => {
  const probe = new Killer(-1), w0 = world(); await finish(w0); await runner(w0, probe).undo();
  const clean = w => { assert.deepEqual(w.y.pl.get('OLD').items, w.before.OLD); assert.deepEqual(w.y.pl.get('KEEP').items, w.before.KEEP); assert.equal(w.y.pl.size, 2); };
  clean(w0);
  for (let s = 1; s <= probe.step; s++) {
    const w = world(); await finish(w); let i = 0; w.y.o.fault = m => ((m === 'remove' || m === 'delete') && ++i % 3 === 1 ? 'dropAfter' : null);
    try { await runner(w, new Killer(s)).undo(); } catch (e) { if (!(e instanceof Crash)) throw e; }
    for (let g = 0; g < 5; g++) if ((await runner(w).undo()).status === 'complete') break;
    clean(w);
  }
  // undo of a half-finished job whose tab died at any point
  const p2 = new Killer(-1); await runner(world(), p2).run(PLAN());
  for (let s = 5; s <= p2.step; s++) {
    const w = world(); try { await runner(w, new Killer(s)).run(PLAN()); } catch (e) { if (!(e instanceof Crash)) throw e; }
    if (!(await w.st.readAll()).some(r => r.type === 'plan')) continue;
    await runner(w).undo(); clean(w);
  }
  assert.equal((await runner(w0).run()).status, 'paused', 'an undone job does not start again');
});

test('classify: shapes seen in the wild', () => {
  const k = (...a) => (classify(...a) || { kind: null }).kind;
  assert.equal(k(200, { status: 'STATUS_SUCCEEDED' }), null);
  assert.equal(k(200, { playlistId: 'PL1' }), null);
  assert.equal(k(200, { status: 'STATUS_FAILED' }), 'rejected');
  assert.equal(k(200, { actions: [{ showEngagementPanelEndpoint: {} }] }), 'gated');
  assert.equal(k(400, { error: { message: 'You are creating too many playlists. Please wait a while' } }), 'gated');
  assert.equal(k(429, ''), 'throttled'); assert.equal(classify(429, '', { 'retry-after': '60' }).retryAfterMs, 60000);
  assert.equal(k(403, "We're sorry... your computer or network may be sending automated queries"), 'throttled');
  assert.equal(k(403, {}), 'blocked'); assert.equal(k(401, {}), 'auth'); assert.equal(k(409, {}), 'rejected');
  assert.equal(k(503, ''), 'unclear'); assert.equal(k(0, ''), 'unclear'); assert.equal(k(200, '<html>'), 'unclear');
});

test('a read that lost a page is not taken for the backup, and causes no duplicate', async () => {
  for (const which of [[0], [0, 1], [0, 2], [1], [0, 1, 2, 3]]) {   // which reads of OLD come back cut in half
    let n = 0; const w = world({ dedupe: false, fault: (m, _, a) => (m === 'read' && a[0] === 'OLD' && which.includes(n++) && which.length < 4 ? 'lying' : null) });
    const r = await finish(w); check(w, r);
    if (which.length === 1) assert.equal((await w.st.readAll()).find(x => x.type === 'backup').items.length, 5, 'backup is complete');
  }
});
