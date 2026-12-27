'use strict';
/* In-memory YouTube Music with a virtual clock, scripted faults and crash points. */
const { TransportError, classify } = require('../src/runner.js');

class Crash extends Error {}

class VClock {
  constructor() { this.t = 1.8e12; this.q = []; this.guard = null; }
  now() { return this.t; }
  at(ms, fn) { this.q.push({ at: this.t + ms, fn }); }
  adv(ms) { this.t += ms; for (const e of this.q.filter(e => e.at <= this.t)) e.fn(); this.q = this.q.filter(e => e.at > this.t); }
  async sleep(ms) { if (this.guard) this.guard(); this.adv(ms); }
}

function rngFrom(seed) { let a = seed >>> 0; return () => { a = (a + 0x6D2B79F5) | 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; }

class FakeYTM {
  /** opt: dedupe (server refuses duplicates, default true), readLag ms, listLag ms, latency ms, fault(method, n, args) -> name|null */
  constructor(clock, opt = {}) {
    this.c = clock; this.o = Object.assign({ dedupe: true, readLag: 0, listLag: 0, latency: 0, fault: () => null, bad: new Set(), swap: new Map(), settleNew: 0 }, opt);
    this.pl = new Map(); this.seq = 0; this.calls = {}; this.n = 0; this.removed = [];
  }
  seed(id, title, vids, extra) { this.pl.set(id, Object.assign({ id, title, description: '', born: -1e15, items: vids.map(v => this._item(v)), hist: [] }, extra)); }
  _item(v) { return { videoId: this.o.swap.get(v) || v, setVideoId: 'S' + (++this.seq), title: 'title ' + v }; }
  _snap(p) { p.hist.push({ t: this.c.now(), items: p.items.slice() }); }
  _seen(p) { // eventual consistency: a read shows the state readLag ms ago
    if (!this.o.readLag) return p.items;
    const cut = this.c.now() - this.o.readLag, late = p.hist.find(h => h.t > cut);   // hist entries hold the state BEFORE each change
    return late ? late.items : p.items;
  }
  _err(status, body, headers) { return classify(status, body === undefined ? { error: { code: status } } : body, headers) || new Error('classify said ok'); }
  async _call(m, args, effect, partial) {
    this.calls[m] = (this.calls[m] || 0) + 1;
    const f = this.o.fault(m, this.n++, args);
    this.c.adv(this.o.latency);
    switch (f) {
      case '429': throw this._err(429, 'We\'re sorry... automated queries', { 'retry-after': '30' });
      case '500before': throw this._err(500);
      case '500after': effect(); throw this._err(500);
      case 'dropBefore': throw this._err(0);
      case 'dropAfter': effect(); throw this._err(0);
      case 'late': this.c.at(45000, () => { try { effect(); } catch (e) { /* refused as duplicate */ } }); throw this._err(0);
      case 'veryLate': this.c.at(30 * 60000, () => { try { effect(); } catch (e) { /* refused as duplicate */ } }); throw this._err(0);
      case '401': throw this._err(401);
      case '403': throw this._err(403);
      case 'gate': throw this._err(200, { actions: [{ showEngagementPanelEndpoint: { identifier: { tag: 'PAfeature_enablement' } } }] });
      case 'toomany': throw this._err(400, { error: { message: 'You are creating too many playlists. Please wait a while before creating further playlists.' } });
      case 'partial': if (partial) return partial(true); break;     // says so in the answer
      case 'lying': if (partial) return partial(false); break;      // claims all were stored
      default:
    }
    return effect();
  }
  async listPlaylists() { return this._call('list', [], () => [...this.pl.values()].filter(p => this.c.now() - p.born >= this.o.listLag).map(p => ({ id: p.id, title: p.title }))); }
  async readPlaylist(id) {
    return this._call('read', [id], () => { const p = this.pl.get(id); if (!p) throw this._err(404); const items = this._seen(p).map(i => ({ ...i })); return { title: p.title, description: p.description, count: items.length, items }; },
      () => { const p = this.pl.get(id), items = this._seen(p); return { title: p.title, description: p.description, count: items.length, items: items.slice(0, Math.floor(items.length / 2)).map(i => ({ ...i })) }; }); // truncated read
  }
  async readCount(id) { return this._call('count', [id], () => this._seen(this.pl.get(id)).length); }
  async search(tr) { return this._call('search', [tr], () => (tr.k.startsWith('none') ? null : 'v' + (tr.same || tr.k))); }
  async createPlaylist({ title, description }) {
    return this._call('create', [title], () => { const id = 'PL' + (++this.seq); this.pl.set(id, { id, title, description, born: this.c.now(), items: [], hist: [], made: true }); return id; });
  }
  async addItems(id, vids) {
    const p = this.pl.get(id);
    const add = vs => { this._snap(p); return vs.map(v => { const it = this._item(v); p.items = p.items.concat(it); return { videoId: v, setVideoId: it.setVideoId }; }); };
    const check = () => {
      if (this.c.now() - p.born < this.o.settleNew) throw this._err(409);
      if (vids.some(v => this.o.bad.has(v))) throw this._err(400);
      if (this.o.dedupe && vids.some(v => p.items.some(i => i.videoId === v))) throw this._err(200, { status: 'STATUS_FAILED' });
    };
    return this._call('add', [id, vids], () => { check(); return add(vids); }, honest => {
      check(); const keep = vids.filter((_, i) => i % 3 !== 1), got = add(keep), by = new Map(got.map(g => [g.videoId, g]));
      return honest ? got : vids.map(v => by.get(v) || { videoId: v, setVideoId: 'S-ghost-' + v });
    });
  }
  async removeItems(id, items) {
    const p = this.pl.get(id);
    return this._call('remove', [id], () => { this._snap(p); const s = new Set(items.map(i => i.setVideoId)); this.removed.push(...s); p.items = p.items.filter(i => !s.has(i.setVideoId)); });
  }
  async deletePlaylist(id) { return this._call('delete', [id], () => { this.removed.push(id); this.pl.delete(id); }); }
}

/** Kills the "tab" at step N: every storage/transport call has a point before and a point after its effect. */
class Killer {
  constructor(at) { this.at = at; this.step = 0; this.dead = false; }
  tick() { if (this.dead) throw new Crash('dead'); if (++this.step === this.at) { this.dead = true; throw new Crash('step ' + this.step); } }
  wrap(obj, methods) {
    const k = this, out = {};
    for (const m of methods) out[m] = async (...a) => { k.tick(); let r, e; try { r = await obj[m](...a); } catch (x) { e = x; } k.tick(); if (e) throw e; return r; };
    return out;
  }
}
class MemStore { constructor() { this.a = []; } async append(r) { this.a.push(JSON.stringify(r)); } async readAll() { return this.a.map(x => JSON.parse(x)); } }

const T_METHODS = ['listPlaylists', 'readPlaylist', 'readCount', 'search', 'createPlaylist', 'addItems', 'removeItems', 'deletePlaylist'];
module.exports = { Crash, VClock, FakeYTM, Killer, MemStore, rngFrom, T_METHODS, TransportError };
