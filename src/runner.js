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
      foreign: new Set(), tries: new Map(), failed: new Map(), unclear: new Set(), told: new Map(), maybe: new Map(), left: 0, refused: new Set(), lostCreates: 0, done: false, deleted: false });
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
        for (const [v, set] of r.map) if (set) p.told.set(set, v);
        break;
      case 'addDone':
        p.open = null;
        for (const [v, set, sub] of r.own) { p.own.set(v, { set, sub: !!sub }); p.ownSets.add(set); }
        for (const v of r.tried || []) p.tries.set(v, (p.tries.get(v) || 0) + 1);
        for (const v of r.unclear || []) p.unclear.add(v);
        if (r.status === 'rejected') for (const v of r.tried || []) p.refused.add(v);
        // A batch goes in whole or not at all. Without a yes it may still turn up later; once one of its songs was accepted again, it never went in.
        for (const [v] of r.own) { const all = p.maybe.get(v); if (all) for (const x of all) if (p.maybe.get(x) === all) p.maybe.delete(x); }
        if (r.batch) for (const v of r.batch) p.maybe.set(v, r.batch);
        break;
      case 'claim': for (const [v, set] of r.own) { p.own.set(v, { set, sub: false }); p.ownSets.add(set); } break;
      case 'vanished': for (const v of r.vids) { p.own.delete(v); p.tries.set(v, (p.tries.get(v) || 0) + 1); } break;
      case 'foreign': for (const x of r.sets) p.foreign.add(x); break;
      case 'failed': for (const v of r.vids) p.failed.set(v, r.why); break;
      case 'arrived': for (const v of r.vids) p.failed.delete(v); break;
      case 'done': p.done = true; break;
      case 'throttled': s.streak++; s.hold.all = r.until; break;
      case 'calm': s.streak = 0; break;
      case 'gate': s.hold.create = r.until; break;
      case 'shrink': for (const x of r.sets) s.shrink.add(x); break;
      case 'undoStart': s.undo = true; break;
      case 'remove': s.sent.write.push(r.t); break;
      case 'deleted': p.deleted = true; break;
      case 'doubt': for (const v of r.vids) p.maybe.set(v, [v]); break;                  // there, but maybe put in by the person
      case 'left': p.left = r.count; break;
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
      this.s.sent.write = [...(this.o.earlierWrites || []), ...this.s.sent.write].sort((a, b) => a - b);
      for (const c of ['write', 'create']) {
        const a = this.s.sent[c]; if (a.length) this.next[c] = a[a.length - 1] + this._gap(c);
      }
    }
    async _log(r) {
      r = Object.assign({ v: 1, n: this.s.n, t: this.clock.now() }, r);
      await this.store.append(r);
      apply(this.s, r);
      const c = { add: 'write', remove: 'write', create: 'create' }[r.type]; if (c) this.next[c] = this.clock.now() + this._gap(c);   // counted from the request itself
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
      // Only some of a batch there, and no yes from the server: those were put in by somebody else, so undo must not touch them.
      // The same goes for a single song without a yes: the person may have added just that one.
      const whole = open.vids.length > 1 && open.vids.every(v => ix.vids.has(v) || (this.o.sameSong && ix.cur.items.some(i => this.o.sameSong(wanted.get(v), i))));
      const ours = v => (open.map ? !open.map.length || told.has(v) : whole);
      for (const v of open.vids) {
        const it = (told.has(v) && pick(i => i.setVideoId === told.get(v))) || (ours(v) && pick(i => i.videoId === v || i.altVideoId === v));
        if (it) { used.add(it.setVideoId); own.push([v, it.setVideoId, it.videoId !== v]); }
      }
      if (this.o.sameSong) for (const v of open.vids) { // stored under another videoId and the answer got lost
        if (own.some(o => o[0] === v) || !ours(v)) continue;
        const it = pick(i => this.o.sameSong(wanted.get(v), i));
        if (it) { used.add(it.setVideoId); own.push([v, it.setVideoId, true]); }
      }
      const got = new Set(own.map(o => o[0])), gone = open.vids.filter(v => !got.has(v));
      await this._log({ type: 'addDone', key: p.key, b: open.b, status, own, batch: !open.map && !own.length ? open.vids : undefined,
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
          if (sure) {
            const after = [...ps.failed.keys()].filter(v => wanted.has(v) && this._has(ps, ix, v, wanted.get(v)));   // there after all, the reads were behind
            if (after.length) await this._log({ type: 'arrived', key: p.key, vids: after });
            return;
          }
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
        const there = y => { const all = ps.maybe.get(y); return all && all.length > 1 && all.every(z => ix.vids.has(z)); };
        const v = ps.told.get(x) || [i.videoId, i.altVideoId].find(y => y && there(y) && !ps.own.has(y) && !took.has(y));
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
        const base = this.s.backups.get(id), stay = new Set([...[...ps.own.keys()], ...ps.maybe.keys()].filter(v => ix.vids.has(v) && !(base && base.items.some(i => i[0] === v)))).size;
        if (stay) await this._log({ type: 'left', key: p.key, count: stay });
        if (ps.made && !ix.cur.items.length && (ix.cur.description || '').split(/\s+/).includes(this._marker(p))) {
          for (let n = 0, gone = false; !gone; n++) {
            if (n > 5) throw new Stop('No usable answer from YouTube Music: playlist not deleted');
            await this._pace('write');
            if (!await this._empty(id, ix)) break;
            await this._log({ type: 'remove', key: p.key, id, playlist: true });
            try { await this.t.deletePlaylist(id); gone = true; }
            catch (e) {
              if (!(e instanceof TransportError)) throw e;
              this._fatal(e); if (e.kind === 'throttled') await this._throttled(e);
              gone = !(await this._read('read', () => this.t.listPlaylists())).some(c => c.id === id);   // it may have worked all the same
            }
            if (gone) await this._log({ type: 'deleted', key: p.key });
          }
        }
      }
    }
    /** Deleting takes everything with it, so one read is not enough: it may be behind, or show fewer songs than there are. */
    async _empty(id, ix) {
      for (let n = 0; ; n++) {
        if (ix.cur.items.length || ix.cur.count > 0) return false;
        if (n > 1) return true;
        await this.clock.sleep(this.o.settle[n]); ix = this._index(await this._readAll(id));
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
