'use strict';
/* The screens. Runs inside music.youtube.com. No innerHTML (Trusted Types) and no page-world assumptions. */
const { YTM, Pairing, Runner, scan, makePlan, compare, transport } = require('./engine.js'), { readFiles } = require('./source.js');
const TEST = false; // replaced by the browser test only, to shorten the pauses
const sleepMs = ms => new Promise(r => setTimeout(r, TEST ? Math.min(ms, 2) : ms));

// ---- storage: IndexedDB, append only
const openLog = name => new Promise((ok, no) => {
  const q = indexedDB.open('cratehop-' + name, 1);
  q.onupgradeneeded = () => q.result.createObjectStore('j', { autoIncrement: true });
  q.onerror = () => no(q.error);
  q.onsuccess = () => { const db = q.result; ok({
    append: r => new Promise((y, n) => { const t = db.transaction('j', 'readwrite', { durability: 'strict' }); t.objectStore('j').add(JSON.stringify(r)); t.oncomplete = () => y(); t.onabort = t.onerror = () => n(t.error); }),
    readAll: () => new Promise((y, n) => { const g = db.transaction('j').objectStore('j').getAll(); g.onsuccess = () => y(Array.from(g.result, x => JSON.parse(x))); g.onerror = () => n(g.error); }) }); };
});
const openNotes = async () => { const log = await openLog('notes'), m = new Map((await log.readAll()).map(r => [r.k, r.v])); return { get: k => m.get(k), put: async (k, v) => { m.set(k, v); await log.append({ k, v }); } }; };

// ---- page access, whichever world the script manager put us in
const page = window.wrappedJSObject || window;
function config() {
  try { const c = YTM.readPageConfig(page); if (c.context) return Object.assign(c, { context: JSON.parse(JSON.stringify(c.context)) }); } catch (e) { /* isolated world */ }
  return YTM.configFromHtml([...document.scripts].map(s => s.textContent).join('\n'));
}
/* global content */
const pageFetch = typeof content === 'object' && content && content.fetch ? content.fetch.bind(content) : window.fetch.bind(window);
const client = () => YTM.createClient({ fetch: pageFetch, getConfig: config, getCookie: () => document.cookie, origin: location.origin, sleep: sleepMs });

// ---- little DOM kit
const CSS = {
  button: 'position:fixed;right:14px;bottom:150px;z-index:2147483646;border:0;border-radius:14px;padding:13px 17px;background:#0b6e5f;color:#fff;font:700 15px system-ui,sans-serif;box-shadow:0 3px 14px #0007;',
  sheet: 'position:fixed;inset:0;z-index:2147483647;overflow:auto;background:#f6f1e7;color:#1d2b2a;font:16px/1.5 system-ui,sans-serif;',
  box: 'max-width:620px;margin:0 auto;padding:18px 18px 60px;',
  main: 'display:block;width:100%;min-height:52px;margin:14px 0 0;border:0;border-radius:12px;background:#0b6e5f;color:#fff;font:700 17px system-ui,sans-serif;',
  plain: 'display:block;width:100%;min-height:48px;margin:10px 0 0;border:2px solid #0b6e5f;border-radius:12px;background:transparent;color:#0b6e5f;font:600 16px system-ui,sans-serif;',
  h: 'font:800 25px/1.2 system-ui,sans-serif;margin:14px 0 8px;', h2: 'font:700 18px/1.3 system-ui,sans-serif;margin:24px 0 6px;', p: 'margin:8px 0;', small: 'margin:4px 0;font-size:14px;color:#4b5a58;',
  card: 'background:#fff;border-radius:12px;padding:12px 14px;margin:10px 0;', select: 'width:100%;min-height:46px;margin-top:8px;padding:0 8px;border:2px solid #b9c4c0;border-radius:10px;background:#fff;color:#1d2b2a;font:16px system-ui,sans-serif;',
  err: 'background:#fbe3dc;color:#7a1f0c;border-radius:12px;padding:12px 14px;margin:12px 0;', track: 'height:12px;border-radius:6px;background:#d9ded6;overflow:hidden;margin:14px 0;', fill: 'height:100%;background:#0b6e5f;',
};
const el = (tag, css, ...kids) => { const n = document.createElement(tag); if (css) n.style.cssText = CSS[css] || css; for (const k of kids) if (k != null) n.append(k); return n; };
const tap = (label, fn, css = 'main') => { const b = el('button', css, label); b.type = 'button'; b.addEventListener('click', async () => { if (b.disabled) return; b.disabled = true; try { await fn(); } catch (e) { fail(e); } b.disabled = false; }); return b; };
const save = (name, text, type) => { const a = el('a'); a.href = URL.createObjectURL(new Blob([text], { type })); a.download = name; a.click(); /* never attached: YouTube Music swallows clicks on links in its page */ setTimeout(() => URL.revokeObjectURL(a.href), 60000); };
const copy = async text => {
  try { await navigator.clipboard.writeText(text); return true; } catch (e) { /* older way below */ }
  const t = el('textarea', 'width:100%;height:120px'); t.value = text; box.append(t); t.select(); const ok = document.execCommand('copy'); if (ok) t.remove(); return ok;
};
const many = (n, one, more) => n.toLocaleString() + ' ' + (n === 1 ? one : more || one + 's');

let host, sheet, box, opener;
function show(...kids) { box.replaceChildren(el('div', 'display:flex;justify-content:space-between;align-items:center', el('b', 'color:#0b6e5f', 'Cratehop'), tap('Close', async () => { sheet.style.display = 'none'; }, 'border:0;background:none;color:#0b6e5f;font:600 16px system-ui;padding:10px;')), ...kids.filter(k => k != null)); sheet.scrollTop = 0; }
const PLAIN = { 'signed-out': 'You are not signed in to YouTube Music in this browser. Sign in with the button at the top of the page, then open Cratehop again.', 'wrong-account': 'The account on this page changed. Reload the page and check which account is signed in.', 'rate-limited': 'YouTube asked for a break. Wait about 15 minutes, then try again.', uncertain: 'There was no answer from YouTube Music. Check your connection and try again.' };
function fail(e) { console.error('[Cratehop]', e); box.append(el('div', 'err', PLAIN[e.kind] || e.message || String(e), el('div', 'small', 'Nothing of yours was removed. Technical detail: ' + (e.kind || e.name) + ' - ' + e.message + ' [' + (window.wrappedJSObject ? 'isolated' : 'page') + ']')));
  if (!runner) box.append(tap('Try again', home, 'plain')); sheet.scrollTop = sheet.scrollHeight; }

// ---- screens
let notes, yt, account, runner;
const who = a => a.email || a.handle || a.name;
async function home() {
  notes = notes || await openNotes();
  const job = notes.get('job');
  if (job && !job.closed) return resumeScreen(job);
  const src = notes.get('source');
  const input = el('input', 'display:none'); input.type = 'file'; input.multiple = true; input.accept = '.zip,.csv,.json,application/zip,text/csv,application/json';
  input.addEventListener('change', async () => { try {
    const files = await Promise.all([...input.files].map(async f => ({ name: f.name, bytes: new Uint8Array(await f.arrayBuffer()) })));
    if (!files.length) return;
    await notes.put('source', await readFiles(files)); await accountScreen();
  } catch (e) { fail(e); } });
  const link = el('a', 'color:#0b6e5f;font-weight:700', 'exportify.net'); link.href = 'https://exportify.net'; link.target = '_blank'; link.rel = 'noreferrer';
  show(el('h1', 'h', 'Bring your Spotify playlists here'),
    el('p', 'p', '1. Open ', link, ', sign in to Spotify and tap Export All. It saves one ZIP file.'), el('p', 'p', '2. Come back and pick that file.'),
    input, tap('Pick the ZIP file', async () => input.click()),
    src ? tap('Use the file from last time (' + many(src.length, 'playlist') + ')', accountScreen, 'plain') : null,
    src ? tap('Check what is already there', checkScreen, 'plain') : null,
    el('p', 'small', 'Your songs and sign-in stay in this browser. Cratehop only talks to YouTube Music.'));
}
async function accountScreen() {
  yt = client(); show(el('h1', 'h', 'Checking your account…'));
  account = await yt.account(); const lib = await yt.library();
  show(el('h1', 'h', 'Is this the right account?'), el('div', 'card', el('b', '', account.name), el('div', 'small', who(account))),
    el('p', 'p', 'It has ' + many(lib.length, 'playlist') + (lib.length ? ', such as ' + lib.slice(0, 5).map(p => '“' + p.title + '”').join(', ') + '.' : '.')),
    tap('Yes, use this account', pairScreen), el('p', 'small', 'If not, switch account with your picture at the top of YouTube Music, then open Cratehop again. Nothing has been changed.'));
}
function choice(sp, dflt, linked, editable) {
  const kept = (notes.get('picks') || {})[sp.id];
  if (kept === 'skip' || (!linked && (kept === 'create' || editable.some(p => p.id === kept)))) return kept;
  return sp.savedAlbums || !sp.tracks.length ? 'skip' : dflt;
}
/** Compares the Spotify files with YouTube Music. Changes nothing. */
async function checkScreen() {
  const src = notes.get('source'); if (!src) throw new Error('Pick your Spotify files first.');
  const line = el('p', 'p', 'Starting…'); show(el('h1', 'h', 'Comparing Spotify with YouTube Music'), line, el('p', 'small', 'This only reads. Nothing is changed.'));
  yt = client(); account = await yt.account(); await keepAwake();
  const job = notes.get('job'); if (job && who(account) !== job.account) throw new Error('The transfer went to ' + job.account + ', but this page is signed in as ' + who(account) + '. Switch account first.');
  let mine; try { mine = await scan(yt, sleepMs, (i, n, t) => { line.textContent = (i + 1) + ' of ' + n + ': ' + t; }, notes.get('made') || []); } finally { rest(); }
  const pairing = Pairing.pairPlaylists(src, mine), editable = mine.filter(p => p.editable), picks = {};
  for (const a of pairing.auto) picks[a.spotify.id] = choice(a.spotify, a.ytm.id, a.linked, editable);
  for (const r of pairing.review) picks[r.spotify.id] = choice(r.spotify, r.suggested === 'merge' ? r.candidates[0].ytm.id : 'create', false, editable);
  for (const c of pairing.create) picks[c.spotify.id] = choice(c.spotify, 'create', false, editable);
  const rep = compare(src, picks, mine, notes), used = rep.filter(r => !r.leftOut), miss = used.reduce((n, r) => n + r.missing.length, 0), there = used.reduce((n, r) => n + r.there, 0);
  const text = used.map(r => r.name + ': ' + r.there + ' there, ' + r.missing.length + ' missing\n' + r.missing.map(m => '  - ' + m.title + ' - ' + m.artists.join(', ')).join('\n')).join('\n\n');
  const card = r => el('div', 'card', el('b', '', r.name), el('div', 'small', r.leftOut ? 'You left this one out.' : r.blocked ? 'Could not be read completely. Check again later.' : (r.target ? 'In “' + r.target + '”: ' : 'Not on YouTube Music yet: ') + r.there + ' there, ' + r.missing.length + ' missing' + (r.repeats ? ', ' + many(r.repeats, 'repeat') + ' in the Spotify list' : '') + (r.removed.length ? ', ' + r.removed.length + ' no longer on Spotify or podcasts' : '')),
    r.missing.length ? el('details', 'margin-top:8px', el('summary', 'min-height:40px;font-weight:600;color:#0b6e5f', 'Show the ' + many(r.missing.length, 'missing song')), ...r.missing.map(m => el('p', 'small', m.title + ' - ' + m.artists.join(', ')))) : null);
  const said = el('p', 'small', '');
  show(el('h1', 'h', miss ? many(miss, 'song') + ' missing' : 'Everything is there'), el('p', 'p', many(there, 'song') + ' from your Spotify files ' + (there === 1 ? 'is' : 'are') + ' in YouTube Music.'),
    mine.unread ? el('div', 'err', many(mine.unread, 'playlist') + ' could not be read, so this list may show too many missing songs.') : null,
    miss ? tap('Look for the missing songs again', async () => {
      const id = Date.now().toString(36), { plan, notes: remarks } = makePlan(pairing, picks, mine, id, false, notes);
      if (!plan.playlists.length) throw new Error('There is nothing to look for right now.');
      const next = { id, remarks, account: who(account) }; await notes.put('job', next); await work(next, plan);
    }) : null, miss ? el('p', 'small', 'Songs it is sure about are added. The rest are shown for you to tick. After this, the previous transfer can no longer be undone here.') : null,
    ...rep.map(card), miss ? tap('Copy the missing list', async () => { said.textContent = await copy(text) ? 'Copied. Paste it into any notes app.' : 'Select the text above and copy it.'; }, 'plain') : null, said, tap('Back', home, 'plain'));
}
async function pairScreen() {
  const line = el('p', 'p', 'Starting…'); show(el('h1', 'h', 'Reading your YouTube Music playlists'), line);
  await keepAwake();
  const mine = await scan(yt, sleepMs, (i, n, t) => { line.textContent = (i + 1) + ' of ' + n + ': ' + t; }, notes.get('made') || []);
  const src = notes.get('source'), pairing = Pairing.pairPlaylists(src, mine), editable = mine.filter(p => p.editable), picks = {};
  const row = (sp, dflt, why, linked) => {
    dflt = choice(sp, dflt, linked, editable);
    picks[sp.id] = dflt;
    const s = el('select', 'select'), opt = (v, t) => { const o = el('option', '', t); o.value = v; s.append(o); };
    opt('create', 'Make a new playlist'); opt('skip', 'Leave this one out'); for (const p of editable) opt(p.id, 'Add missing songs to “' + p.name + '” (' + p.tracks.length + ')');
    s.value = dflt; s.dataset.name = sp.name; s.addEventListener('change', () => { picks[sp.id] = s.value; notes.put('picks', { ...notes.get('picks'), [sp.id]: s.value }).catch(fail); });
    return el('div', 'card', el('b', '', sp.name), el('div', 'small', many(sp.tracks.length, 'song') + (why ? ' · ' + why : '')), s);
  };
  const join = pairing.auto.map(a => row(a.spotify, a.ytm.id, a.why, a.linked)), ask = pairing.review.map(r => row(r.spotify, r.suggested === 'merge' ? r.candidates[0].ytm.id : 'create', r.why)), make = pairing.create.map(c => row(c.spotify, 'create', c.spotify.savedAlbums ? 'saved albums, not a playlist' : c.note));
  const section = (t, d, rows) => (rows.length ? [el('h2', 'h2', t + ' (' + rows.length + ')'), el('p', 'small', d), ...rows] : []);
  const begin = trial => async () => {
    const id = Date.now().toString(36), { plan, notes: remarks } = makePlan(pairing, picks, mine, id, trial, notes);
    if (!plan.playlists.length) return show(el('h1', 'h', 'Nothing to add'), el('p', 'p', 'Every song you chose is already in YouTube Music.'), ...remarks.map(x => el('p', 'small', x)), tap('Start over', home));
    // songs is null where nothing was read: the file must not say that such a playlist was empty.
    save('youtube-music-backup-' + new Date().toISOString().slice(0, 10) + '.json', JSON.stringify(mine.map(p => ({ id: p.id, name: p.name, complete: !!p.complete, songs: p.raw || null }))), 'application/json');
    const job = { id, trial, remarks, account: who(account) };
    await notes.put('job', job); await work(job, plan);
  };
  show(el('h1', 'h', 'Check the plan'), el('p', 'p', 'Change anything that looks wrong. Existing playlists only gain songs; nothing is removed or moved.'),
    mine.unread ? el('div', 'err', many(mine.unread, 'playlist') + ' could not be read and cannot be paired. Check that nothing below would make a second copy.') : null,
    ...section('Please check', 'These look related, but I am not sure.', ask), ...section('Same playlist on both', 'Only the missing songs will be added.', join), ...section('New to YouTube Music', 'Each becomes a new private playlist.', make),
    tap('Try it with 5 songs first', begin(true)), tap('Move everything', begin(false), 'plain'), el('p', 'small', 'A backup list of your current playlists is saved to Downloads first.'));
}
async function resumeScreen(job) {
  show(el('h1', 'h', 'You have a transfer in progress'), el('p', 'p', 'It picks up exactly where it stopped.'),
    tap('Continue', async () => { yt = client(); account = await yt.account(); if (who(account) !== job.account) throw new Error('This transfer was started with ' + job.account + ', but the page is signed in as ' + who(account) + '. Switch account first.'); await work(job); }),
    notes.get('source') ? tap('Check what is already there', checkScreen, 'plain') : null,
    tap('Stop this transfer for good', async () => { await notes.put('job', { ...job, closed: true }); await home(); }, 'plain'));
}

let lock = null, awake = false;
async function keepAwake() { awake = true; try { lock = await navigator.wakeLock.request('screen'); } catch (e) { lock = null; } }
document.addEventListener('visibilitychange', () => { if (awake && document.visibilityState === 'visible') keepAwake(); });
function rest() { awake = false; if (lock) lock.release().catch(() => {}); lock = null; }

function makeRunner(job, log, onEvent) {
  const halt = { on: false };
  const nap = async ms => { for (let end = Date.now() + ms; !halt.on && Date.now() < end;) await sleepMs(Math.min(500, end - Date.now())); };
  const r = new Runner({ transport: transport(yt, notes, nap), storage: log, clock: { now: () => Date.now() + shift, sleep: async ms => { if (TEST) { shift += ms; await sleepMs(1); } else await nap(ms); } },
    options: { earlier: notes.get('creates') || [] },
    onEvent: r => {
      if (r.type === 'create') notes.put('creates', [...(notes.get('creates') || []), r.t]).catch(() => {});
      if (r.type === 'created') notes.put('made', [...(notes.get('made') || []), r.id]).catch(() => {});
      onEvent(r);
    },
    lock: async fn => {
      if (!navigator.locks) return fn();
      let out; await navigator.locks.request('cratehop', { ifAvailable: true }, async l => { if (!l) throw new Error('Cratehop is already working in another tab.'); out = await fn(); });
      return out;
    } });
  const stop = r.stop.bind(r); r.stop = () => { halt.on = true; stop(); };
  return r;
}
let shift = 0;
async function work(job, plan) {
  if (runner) return;
  const log = await openLog('job-' + job.id), old = await log.readAll();
  if (!plan && !old.length) { await notes.put('job', { ...job, closed: true }); return home(); }
  plan = plan || old.find(r => r.type === 'plan').plan;
  const total = plan.playlists.reduce((n, p) => n + p.tracks.length, 0), names = new Map(plan.playlists.map(p => [p.key, p.title]));
  let looked = 0, added = 0, done = 0;
  const line = el('p', 'p'), sub = el('p', 'small'), fill = el('div', 'fill');
  const onEvent = r => {
    if (r.type === 'match') looked++; else if (r.type === 'addDone') added += r.own.length; else if (r.type === 'done') done++;
    fill.style.width = Math.round(100 * (looked + added) / (2 * total)) + '%';
    line.textContent = many(looked, 'song') + ' of ' + total.toLocaleString() + ' looked up, ' + many(added, 'song') + ' added, ' + done + ' of ' + many(plan.playlists.length, 'playlist') + ' finished.';
    if (r.type === 'throttled') sub.textContent = 'YouTube asked for a break. Continuing at about ' + new Date(r.until).toLocaleTimeString() + '.';
    else if (r.key && names.has(r.key)) sub.textContent = 'Now: ' + names.get(r.key);
  };
  old.forEach(onEvent); if (!old.length) line.textContent = 'Starting with ' + many(total, 'song') + '…';
  show(el('h1', 'h', job.trial ? 'Trying 5 songs' : 'Moving your music'), el('div', 'track', fill), line, sub, el('p', 'p', el('b', '', 'Keep this tab open with the screen on.'), ' Plug your phone in. If it gets interrupted, open Cratehop again and tap Continue.'), tap('Pause', async () => { sub.textContent = 'Pausing after this step…'; runner && runner.stop(); }, 'plain'));
  await keepAwake(); runner = makeRunner(job, log, onEvent);
  let res; try { res = await runner.run(old.length ? undefined : plan); } finally { runner = null; rest(); }
  await results(job, plan, res, log);
}
async function results(job, plan, res, log) {
  const track = new Map(plan.playlists.flatMap(p => p.tracks.map(t => [t.k, t]))), label = t => t.title + ' - ' + (t.artists || []).join(', ');
  const sum = f => res.report.reduce((n, r) => n + f(r), 0), complete = res.status === 'complete';
  const doubt = [], missing = [];
  for (const r of res.report) for (const k of r.notFound) { const u = notes.get('u:' + k), x = { r, t: track.get(k), hit: u && u.status === 'unsure' ? u.hit : null, why: u && u.why }; (x.hit ? doubt : missing).push(x); }
  const failed = res.report.flatMap(r => r.failed.map(([k, why]) => ({ r, t: track.get(k), why })));
  const got = sum(r => r.added.length + r.otherVersion.length + r.alreadyThere.length);
  const kids = [el('h1', 'h', complete ? (job.trial ? (got ? 'The test worked' : 'The test added nothing') : 'All done') : 'Paused'),
    complete ? null : el('div', 'card', res.reason, res.resumeAt ? '. Continue after ' + new Date(res.resumeAt).toLocaleString() + '.' : '.'),
    el('p', 'p', many(sum(r => r.added.length + r.otherVersion.length), 'song') + ' added, ' + sum(r => r.alreadyThere.length) + ' already there, ' + doubt.length + ' to check, ' + (missing.length + failed.length) + ' not available or not found.'), ...(job.remarks || []).map(x => el('p', 'small', x))];
  if (!complete) kids.push(tap('Continue', () => work(job)));
  else if (job.trial && got) kids.push(el('p', 'p', 'Open “' + plan.playlists[0].title + '” in YouTube Music and check it looks right. Then come back for the rest.'), tap('Do the rest', async () => { await notes.put('job', { ...job, closed: true }); await pairScreen(); }));
  if (complete && !job.trial) kids.push(tap('Check what is there and what is missing', checkScreen));
  if (complete && doubt.length && !job.trial) {
    const yes = new Set();
    kids.push(el('h2', 'h2', 'Is it the same song?'), el('p', 'small', 'Tick the ones that are right, then add them.'), ...doubt.map(x => { const c = el('input', 'width:22px;height:22px;margin-right:12px;flex:none'); c.type = 'checkbox'; c.addEventListener('change', () => (c.checked ? yes.add(x) : yes.delete(x))); return el('label', 'display:flex;align-items:center;background:#fff;border-radius:12px;padding:12px 14px;margin:10px 0;', c, el('span', '', el('b', '', label(x.t)), el('div', 'small', 'Found: ' + x.hit.title + ' - ' + x.hit.artists.map(a => a.name).join(', ') + (x.why ? ' (' + x.why + ')' : '')))); }),
      tap('Add the ticked songs', async () => {
        if (!yes.size) return; const by = new Map();
        for (const x of yes) { if (!by.has(x.r.id)) by.set(x.r.id, { key: x.r.key + 'r', title: x.r.title, targetId: x.r.id, tracks: [] }); const p = by.get(x.r.id); p.tracks.push({ ...x.t, k: p.key + ':' + p.tracks.length, v: x.hit.videoId }); }
        const next = { id: Date.now().toString(36), account: job.account, remarks: [] }; await notes.put('job', next); await work(next, { jobId: next.id, playlists: [...by.values()] });
      }));
  }
  if (missing.length + failed.length) kids.push(el('h2', 'h2', 'Could not be added'), ...missing.concat(failed).slice(0, 200).map(x => el('p', 'small', x.r.title + ': ' + label(x.t) + (x.why ? ' (' + x.why + ')' : ''))));
  const cell = s => '"' + String(s == null ? '' : s).replace(/"/g, '""') + '"';
  kids.push(tap('Save the list of songs to check', async () => save('cratehop-not-added.csv', '\ufeffPlaylist,Song,Artists,Closest result\n' + doubt.concat(missing, failed).map(x => [x.r.title, x.t.title, (x.t.artists || []).join('; '), x.hit ? x.hit.title : x.why || ''].map(cell).join(',')).join('\n'), 'text/csv'), 'plain'));
  if (complete && !job.trial) kids.push(el('p', 'small', 'After Finish, this transfer can no longer be undone here.'), tap('Finish', async () => { await notes.put('job', { ...job, closed: true }); await home(); }, 'plain'));
  let armed = false; const note = el('p', 'small', '');
  kids.push(tap('Undo this transfer', async () => { if (!armed) { armed = true; note.textContent = 'This removes only what this transfer added. Tap Undo again to confirm.'; return; } note.textContent = 'Undoing…'; await keepAwake(); runner = makeRunner(job, log, () => {}); try { const u = await runner.undo(); if (u.status !== 'complete') { note.textContent = 'Paused: ' + u.reason + '. Tap Undo again to go on.'; return; } } finally { runner = null; rest(); } await notes.put('job', { ...job, closed: true }); show(el('h1', 'h', 'Undone'), el('p', 'p', 'The songs and playlists from this transfer were removed.'), tap('Start again', home)); }, 'plain'), note);
  show(...kids);
}

function mount() {
  if (host && host.isConnected) return;
  if (!host) {
    host = el('div'); host.id = 'cratehop'; const root = host.attachShadow({ mode: 'open' });
    sheet = el('div', 'sheet', box = el('div', 'box')); sheet.style.display = 'none';
    opener = el('button', 'button', 'Cratehop'); opener.addEventListener('click', () => { sheet.style.display = 'block'; if (!box.childNodes.length || !runner && !box.dataset.on) { box.dataset.on = '1'; home().catch(fail); } });
    for (const t of ['keydown', 'keyup', 'keypress']) host.addEventListener(t, e => e.stopPropagation());
    root.append(opener, sheet);
  }
  document.documentElement.append(host);
}
mount(); setInterval(mount, 2000);
window.addEventListener('beforeunload', e => { if (runner) e.preventDefault(); });
