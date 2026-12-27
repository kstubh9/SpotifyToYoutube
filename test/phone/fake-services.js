'use strict';
/* Pretends to be Spotify, Google sign-in and YouTube Music for a virtual phone. Everything in it is invented.
 * node test/phone/fake-services.js [folder]   https on 8443 (all hosts), control on 8444, certificate made in [folder], its key hash in [folder]/spki.txt
 * Control (plain GET): /state  /reset?liked=20  /fault?on=edit_playlist&kind=lost&times=1&ms=0  /session?google=out|a|b&spotify=out|in
 * kind: 429, 500, lost (does the work, then cuts the line), unsent (cuts it without doing the work), hang (does the work, never answers),
 *       double (does the work twice, answers the second), slow (waits ms first), stale (signed out until the page is loaded again) */
const http = require('node:http'), http2 = require('node:http2'), fs = require('node:fs'), path = require('node:path'), crypto = require('node:crypto');
const { execFileSync } = require('node:child_process');
const { build } = require('../fixtures/shapes.js'), { fakePlayer } = require('../spotify/fake-player.js');
const COOKIES = { a: 'fakeA', b: 'fakeB' }, WHO = { a: ['1001||', 'Test Person', '@testperson'], b: ['2002||', 'Other Person', '@otherperson'] };
const pause = (ms) => new Promise((r) => setTimeout(r, ms));

function createWorld(o = {}) {
  const w = { faults: [], log: [], api: [], hosts: {}, unknown: [], removed: 0, deleted: 0, writes: {}, seq: 0, stale: false, spotify: 'in', google: '', lists: new Map(), next: new Map() };
  const item = (n) => ({ n, videoId: 's' + String(n).padStart(10, '0'), set: 'SET' + ++w.seq });
  const add = (id, title, songs, extra) => w.lists.set(id, Object.assign({ id, title, description: '', items: songs.map(item), owned: true }, extra));
  add('PLfakeGym', 'Gym', [0, 1, 2, 3, 4]); add('PLfakeJazz', 'Sunday Jazz', [9001, 9002]); add('PLfakeSaved', 'Someone else', [7001], { owned: false });
  if (+o.ytm) add('PLfakeBig', 'Big one', Array.from({ length: +o.ytm }, (_, i) => i));
  const liked = +(o.liked || 20);
  w.player = fakePlayer({ liked, playlists: [{ n: 1, size: 12, name: 'Gym', odd: true }, { n: 2, size: +(o.size || 30), name: 'Road trip' }, { n: 3, size: 5, name: 'Shared mix', owner: 'friend' }] });
  w.guest = fakePlayer({ anonymous: true });
  w.before = [...w.lists.values()].map((p) => [p.id, p.items.map((i) => i.set)]);
  w.item = item;
  /** What was there at the start and is not any more. Must always be empty unless a test undoes something. */
  w.gone = () => w.before.flatMap(([id, sets]) => { const now = new Set((w.lists.get(id) || { items: [] }).items.map((i) => i.set)); return sets.filter((s) => !now.has(s)).map((s) => id + '/' + s); });
  w.state = () => ({ lists: [...w.lists.values()].map((p) => ({ id: p.id, title: p.title, description: p.description, songs: p.items.map((i) => i.videoId) })),
    removed: w.removed, deleted: w.deleted, gone: w.gone(), writes: w.writes, hosts: w.hosts, unknown: w.unknown, spotifyOps: w.player.log.ops.length, api: w.api, log: w.log.slice(-400) });
  return w;
}

// ---------- YouTube Music ----------
const row = (i) => i.n < 0 ? build.song(i.videoId, i.set, 'Song ' + i.videoId, 'Someone', 'Somewhere', '3:00') : build.song(i.videoId, i.set, 'Söng "' + i.n + '"', 'Artist ' + (i.n % 40), 'Album ' + (i.n % 50), '3:20');
function musicApi(w, ep, b) {
  const later = (items, make) => { const t = 'NEXT' + ++w.seq; w.next.set(t, { items, make }); return t; };
  if (ep === 'account/account_menu') { const [, name, handle] = WHO[w.google]; return { actions: [{ openPopupAction: { popup: { multiPageMenuRenderer: { header: { activeAccountHeaderRenderer: { accountName: { runs: [{ text: name }] }, channelHandle: { runs: [{ text: handle }] } } } } } } }] }; }
  if (ep === 'browse' && b.continuation) { const c = w.next.get(b.continuation); if (!c) return 400; const rest = c.items.slice(100);
    return { continuationContents: { musicPlaylistShelfContinuation: Object.assign({ contents: c.items.slice(0, 100).map(row) }, rest.length ? { continuations: [{ nextContinuationData: { continuation: later(rest) } }] } : {}) } }; }
  if (ep === 'browse' && b.browseId === 'FEmusic_liked_playlists') return { contents: { singleColumnBrowseResultsRenderer: { tabs: [{ tabRenderer: { content: { sectionListRenderer: { contents: [{ gridRenderer: { items: [build.tile('LM', 'Liked Music', 'Auto playlist'), ...[...w.lists.values()].map((p) => build.tile(p.id, p.title, p.items.length + ' tracks', p.owned))] } }] } } } }] } } };
  if (ep === 'browse') { const p = w.lists.get(String(b.browseId).slice(2)); if (!p) return 404; const rest = p.items.slice(100);
    const d = build.playlistPage({ id: p.id, title: p.title, count: p.items.length + ' tracks', owned: p.owned, items: p.items.slice(0, 100).map(row), next: rest.length ? later(rest) : null });
    if (p.description) d.contents.twoColumnBrowseResultsRenderer.tabs[0].tabRenderer.content.sectionListRenderer.contents[0].musicEditablePlaylistDetailHeaderRenderer.header.musicResponsiveHeaderRenderer.description = { musicDescriptionShelfRenderer: { description: { runs: [{ text: p.description }] } } };
    return d; }
  if (ep === 'search') { const n = /\b(\d+)\b/.exec(b.query || ''); return { contents: { tabbedSearchResultsRenderer: { tabs: [{ tabRenderer: { content: { sectionListRenderer: { contents: [{ musicShelfRenderer: { contents: n ? [row({ n: +n[1], videoId: w.item(+n[1]).videoId, set: undefined })] : [] } }] } } } }] } } }; }
  const make = (v) => { const m = /^s(\d{10})$/.exec(v); return m ? w.item(+m[1]) : { n: -1, videoId: v, set: 'SET' + ++w.seq }; };
  if (ep === 'playlist/create') { const id = 'PLfakeNew' + ++w.seq; w.lists.set(id, { id, title: b.title, description: b.description || '', privacy: b.privacyStatus, items: (b.videoIds || []).map(make), owned: true }); return { playlistId: id, status: 'STATUS_SUCCEEDED' }; }
  if (ep === 'playlist/delete') { w.deleted++; w.lists.delete(b.playlistId); return { status: 'STATUS_SUCCEEDED' }; }
  if (ep === 'browse/edit_playlist') { const p = w.lists.get(b.playlistId); if (!p) return 404; if (!p.owned) return 403;
    const acts = b.actions || [], out = [];
    if (acts.some((a) => a.action === 'ACTION_ADD_VIDEO' && a.dedupeOption !== 'DEDUPE_OPTION_DROP_DUPLICATE' && p.items.some((i) => i.videoId === a.addedVideoId)))
      return { status: 'STATUS_FAILED', actions: [{ addToToastAction: { item: { notificationActionRenderer: { actionButton: { buttonRenderer: { command: { playlistEditEndpoint: { actions: [{ dedupeOption: 'DEDUPE_OPTION_SKIP' }] } } } } } } } }] };
    for (const a of acts) {
      if (a.action === 'ACTION_ADD_VIDEO') { if (p.items.some((i) => i.videoId === a.addedVideoId)) continue; const i = make(a.addedVideoId); p.items.push(i); out.push({ playlistEditVideoAddedResultData: { videoId: i.videoId, setVideoId: i.set } }); }
      else if (a.action === 'ACTION_REMOVE_VIDEO') { w.removed++; p.items = p.items.filter((i) => i.set !== a.setVideoId); }
      else w.unknown.push('edit ' + a.action);
    }
    return { status: 'STATUS_SUCCEEDED', playlistEditResults: out }; }
  return 404;
}

// ---------- pages ----------
const html = (title, body, script = '') => ({ type: 'text/html; charset=utf-8', body: `<!doctype html><meta name="viewport" content="width=device-width"><title>${title}</title><body style="font:20px sans-serif;padding:24px"><h1>${title}</h1>${body}<script nonce="fake">${script}</script>`, headers: { 'cache-control': 'no-store', 'content-security-policy': "require-trusted-types-for 'script'; script-src 'nonce-fake' https://open.spotifycdn.com; object-src 'none'" } });
const form = (action, fields, button, more = '') => `<form method="get" action="${action}">${fields.map((f) => `<p><input name="${f}" placeholder="${f}" aria-label="${f}" style="font-size:20px;width:90%;padding:12px">`).join('')}<p><button id="go" style="font-size:20px;padding:16px">${button}</button>${more}</form>`;
const go = (to, set = []) => ({ status: 302, body: '', headers: { location: to, 'cache-control': 'no-store', 'set-cookie': set } });
const googleCookies = (id, domain) => [...['SAPISID', '__Secure-1PAPISID', '__Secure-3PAPISID'].map((n) => `${n}=${COOKIES[id]}/${n.length}; Path=/; Domain=${domain}; Secure${n[0] === '_' ? '; SameSite=None' : ''}; Max-Age=9999999`),
  ...['SID', 'HSID', '__Secure-3PSID'].map((n) => `${n}=${COOKIES[id]}secret; Path=/; Domain=${domain}; Secure; HttpOnly; SameSite=None; Max-Age=9999999`)];

function answer(w, host, url, req, body) {
  const p = url.pathname, q = url.searchParams, jar = Object.fromEntries(String(req.headers.cookie || '').split(/;\s*/).map((c) => [c.split('=')[0], c.slice(c.indexOf('=') + 1)])), json = (d) => ({ type: 'application/json; charset=utf-8', body: typeof d === 'string' ? d : JSON.stringify(d) });
  if (p === '/favicon.ico' || p === '/robots.txt') return { status: 204, body: '' };
  // --- Spotify
  if (host === 'accounts.spotify.com') {
    if (p === '/login') return html('Fake Spotify log in', `<div style="height:100vh;overflow:hidden">${form('/code', ['phone'], 'Next')}</div>`);
    if (p === '/code') return html('Fake Spotify code', form('/done', ['code'], 'Log in'));
    if (p === '/done') { w.spotify = 'in'; return go('https://open.spotify.com/', ['sp_dc=fakespotify; Path=/; Domain=.spotify.com; Secure; HttpOnly; SameSite=None; Max-Age=9999999', 'sp_key=x; Path=/; Domain=.spotify.com; Secure; SameSite=None; Max-Age=9999999']); }
  }
  const player = w.spotify === 'in' && (jar.sp_dc === 'fakespotify' || /Bearer fake/.test(req.headers.authorization || '')) ? w.player : w.guest;
  if (host === 'open.spotify.com' && p === '/api/token') { const mine = jar.sp_dc === 'fakespotify' && w.spotify === 'in'; return json({ accessToken: mine ? 'fake' : 'guest', isAnonymous: !mine }); }
  if (host === 'open.spotify.com' && p === '/') return html('Fake Spotify player', '<p>Your library</p><script src="https://open.spotifycdn.com/cdn/build/web-player/web-player.abcdef12.js" crossorigin></script>');
  if (host === 'open.spotifycdn.com' || host === 'api-partner.spotify.com' || host === 'spclient.wg.spotify.com')
    return player.fetch(url.href, { body }).then(async (r) => ({ status: r.status, type: host === 'open.spotifycdn.com' ? 'text/javascript' : 'application/json',
      // The pretend player asks for a token and then sends one request, as the real one does.
      body: host !== 'open.spotifycdn.com' ? (await r.text()).replace(/"totalMilliseconds":18\d{4}\b/g, '"totalMilliseconds":200000') :   // as long as on YouTube Music, or the app rightly asks
        `var x={l:class{}};${await r.text()};fetch('/api/token?reason=init').then(r=>r.json()).then(t=>fetch('https://api-partner.spotify.com/pathfinder/v2/query',{method:'POST',headers:{authorization:'Bearer '+t.accessToken,'client-token':'c','app-platform':'WebPlayer','content-type':'application/json;charset=UTF-8'},body:JSON.stringify({operationName:'libraryV3',variables:{extra:1},extensions:{persistedQuery:{version:1,sha256Hash:'${'0'.repeat(64)}'}}})}))` }));
  // --- Google
  if (host === 'accounts.google.com') {
    if (p === '/ServiceLogin') return html('Fake Google sign in', form('/password', ['email'], 'Next'));
    if (p === '/password') return html('Fake Google password', form('/finish', ['password'], 'Next', `<input type="hidden" name="who" value="${q.get('email') === 'b' ? 'b' : 'a'}">`));
    if (p === '/finish') { w.google = q.get('who') === 'b' ? 'b' : 'a'; return go('https://accounts.youtube.com/accounts/SetSID?who=' + w.google, googleCookies(w.google, '.google.com')); }
    if (p === '/Logout') { w.google = ''; return html('Fake Google signed out', ''); }
  }
  if (host === 'accounts.youtube.com' && p === '/accounts/SetSID') return go('https://music.youtube.com/', googleCookies(q.get('who'), '.youtube.com'));
  if (host === 'music.youtube.com') {
    const mine = !!w.google && (jar.SAPISID || '').startsWith(COOKIES[w.google] + '/') && jar.SID === COOKIES[w.google] + 'secret';
    if (!p.startsWith('/youtubei/')) {
      w.stale = false;
      const cfg = { INNERTUBE_CONTEXT: { client: { clientName: 'WEB_REMIX', clientVersion: '1.20261201.01.00', hl: 'en', visitorData: 'fakevisitor' } }, INNERTUBE_API_KEY: 'fake', INNERTUBE_CLIENT_VERSION: '1.20261201.01.00', INNERTUBE_CONTEXT_CLIENT_NAME: 67, VISITOR_DATA: 'fakevisitor', LOGGED_IN: mine, SESSION_INDEX: mine ? '0' : null, DATASYNC_ID: mine ? WHO[w.google][0] : null, IS_SUBSCRIBER: false };
      const r = html('Fake YouTube Music', mine ? '<p>Home</p>' : '<p>Sign in</p>', `const v=${JSON.stringify(cfg)};window.ytcfg={data_:v,get:k=>v[k],set(){}}`);
      r.headers['set-cookie'] = [`__Secure-3PSIDTS=fake${++w.seq}; Path=/; Domain=.youtube.com; Secure; HttpOnly; SameSite=None; Max-Age=9999999`]; return r;
    }
    const auth = /^SAPISIDHASH (\d+)_([0-9a-f]{40})/.exec(req.headers.authorization || ''), sid = jar.SAPISID || jar['__Secure-3PAPISID'];
    if (w.stale || !mine || !auth || auth[2] !== crypto.createHash('sha1').update(`${auth[1]} ${sid} https://music.youtube.com`).digest('hex')) return { status: 401, ...json({ error: { code: 401, status: 'UNAUTHENTICATED', message: 'fake: not signed in' } }) };
    const ep = p.slice('/youtubei/v1/'.length); w.api.push([Date.now(), ep]);
    const d = musicApi(w, ep, JSON.parse(body || '{}'));
    if (/^(playlist|browse\/)/.test(ep)) w.writes[ep] = (w.writes[ep] || 0) + 1;
    if (typeof d === 'number') { if (d === 404 && !ep.startsWith('browse')) w.unknown.push(ep); return { status: d, ...json({ error: { code: d, status: 'FAKE', message: 'fake refusal' } }) }; }
    d.responseContext = { serviceTrackingParams: [{ service: 'GFEEDBACK', params: [{ key: 'logged_in', value: '1' }] }] };
    return json(d);
  }
  if (!/(googleapis|gvt\d|google)\.com$/.test(host)) w.unknown.push(host + p);   // the browser's own chatter (form help, updates) ends here too
  return { status: 404, body: 'not part of the fake' };
}

function serve(box, req, res) {
  const host = String(req.headers[':authority'] || req.headers.host || '').replace(/:\d+$/, ''), url = new URL(req.url, 'https://' + (host || 'none')), t = Date.now(), parts = [], w = box.now;
  req.on('data', (c) => parts.push(c)); req.on('error', () => {}); res.on('error', () => {});
  req.on('end', async () => {
    const body = Buffer.concat(parts).toString(), entry = { t, host, path: url.pathname, m: req.method };
    w.hosts[host] = (w.hosts[host] || 0) + 1; w.log.push(entry); if (w.log.length > 5000) w.log.splice(0, 1000);
    const cors = req.headers.origin ? { 'access-control-allow-origin': req.headers.origin, 'access-control-allow-credentials': 'true', 'access-control-allow-headers': req.headers['access-control-request-headers'] || '*', 'access-control-max-age': '600' } : {};
    if (req.method === 'OPTIONS') { res.writeHead(204, cors); return res.end(); }
    const f = w.faults.find((x) => x.times > 0 && (host + url.pathname).includes(x.on)); if (f) { f.times--; entry.fault = f.kind; }
    const cut = () => { if (req.stream) (req.stream.session || req.stream).destroy(); else req.socket.destroy(); };
    try {
      if (f && f.kind === 'slow') await pause(f.ms);
      if (f && f.kind === 'unsent') return cut();
      if (f && f.kind === 'stale') w.stale = true;
      if (f && /^\d+$/.test(f.kind)) { res.writeHead(+f.kind, { ...cors, 'content-type': 'text/html' }); return res.end('<html>fake refusal</html>'); }
      let r = await answer(w, host, url, req, body);
      if (f && f.kind === 'double') r = await answer(w, host, url, req, body);
      if (f && f.kind === 'lost') return cut();
      if (f && f.kind === 'hang') return;
      entry.status = r.status || 200; entry.ms = Date.now() - t;
      res.writeHead(r.status || 200, { 'content-type': r.type || 'text/plain', ...cors, ...r.headers }); res.end(r.body);
    } catch (e) { w.unknown.push('error ' + e.message); try { res.writeHead(500); res.end(); } catch (x) { /* already gone */ } }
  });
}

function control(box, req, res) {
  const u = new URL(req.url, 'http://x'), q = Object.fromEntries(u.searchParams), w = box.now;
  if (u.pathname === '/reset') { const keep = { google: w.google, spotify: w.spotify }; box.now = Object.assign(createWorld(q), keep); }
  else if (u.pathname === '/fault') w.faults = q.kind ? [{ on: q.on, kind: q.kind, times: +(q.times || 1), ms: +(q.ms || 0) }] : [];
  else if (u.pathname === '/session') { if (q.google) w.google = q.google === 'out' ? '' : q.google; if (q.spotify) w.spotify = q.spotify; }
  res.writeHead(200, { 'content-type': 'application/json', connection: 'close' }); res.end(JSON.stringify(u.pathname === '/state' ? w.state() : { ok: true }));
}

/** A certificate that lives as long as this run. The phone is told its key's hash, and nothing else is ever trusted. */
function certificate(dir) {
  const key = path.join(dir, 'fake.key'), crt = path.join(dir, 'fake.crt');
  execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', key, '-out', crt, '-days', '3', '-subj', '/CN=cratehop fake',
    '-addext', 'subjectAltName=' + ['*.spotify.com', '*.wg.spotify.com', '*.spotifycdn.com', '*.google.com', '*.youtube.com'].map((d) => 'DNS:' + d).join()], { stdio: 'ignore' });
  const cert = fs.readFileSync(crt), spki = crypto.createHash('sha256').update(new crypto.X509Certificate(cert).publicKey.export({ type: 'spki', format: 'der' })).digest('base64');
  fs.writeFileSync(path.join(dir, 'spki.txt'), spki);
  return { key: fs.readFileSync(key), cert, spki };
}
async function start({ dir, port = 8443, controlPort = 8444, options } = {}) {
  const box = { now: createWorld(options) }, c = certificate(dir);
  const web = http2.createSecureServer({ key: c.key, cert: c.cert, allowHTTP1: true }, (q, s) => serve(box, q, s)), ctl = http.createServer((q, s) => control(box, q, s));
  web.on('sessionError', () => {}); web.on('tlsClientError', (e) => { box.tls = (box.tls || 0) + 1; if (box.tls < 5) console.log('tls', e.code || e.message); });
  await new Promise((r) => web.listen(port, r)); await new Promise((r) => ctl.listen(controlPort, r));
  return { box, spki: c.spki, stop: () => { web.close(); ctl.close(); } };
}
module.exports = { start };
if (require.main === module) { const dir = process.argv[2] || fs.mkdtempSync('/tmp/fake-'); start({ dir }).then((s) => console.log('ready', s.spki)); }
