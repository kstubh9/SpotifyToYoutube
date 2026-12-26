'use strict';
/* Checks the pretend services in desktop Chrome, set up exactly like the phone's WebView, with the app's own page scripts. */
const { start } = require('./fake-services.js'), fs = require('node:fs'), os = require('node:os'), path = require('node:path'), assert = require('node:assert/strict');
const { chromium } = require(process.env.PLAYWRIGHT || 'playwright'), src = (n) => fs.readFileSync(path.join(__dirname, '../../src', n), 'utf8');
(async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'fake-')), s = await start({ dir, port: 18443, controlPort: 18444, options: { liked: 230 } });
  const ctl = (p) => fetch('http://127.0.0.1:18444' + p).then((r) => r.json());
  const c = await chromium.launchPersistentContext(path.join(dir, 'p'), { env: Object.fromEntries(Object.entries(process.env).filter(([k]) => !/proxy/i.test(k))), args: ['--no-proxy-server', '--host-resolver-rules=MAP * 127.0.0.1:18443', '--ignore-certificate-errors-spki-list=' + s.spki] });
  try {
    await c.addInitScript(`if(location.origin==='https://open.spotify.com'){${src('spotify-reader.js')};window.__cratehop=SpotifyReader.createPageApi(window)}`);
    const p = await c.newPage();
    await p.goto('https://accounts.spotify.com/login'); await p.fill('input', '5550100'); await p.click('#go'); await p.fill('input', '000000'); await p.click('#go'); await p.waitForURL('https://open.spotify.com/');
    await p.waitForFunction(() => __cratehop.state().token);
    const job = (what, arg) => p.evaluate(async ([a, b]) => { __cratehop.start(a, b); for (;;) { const s = __cratehop.poll(Date.now()); if (s.state !== 'run') return s; await new Promise((r) => setTimeout(r, 50)); } }, [what, arg]);
    assert.equal((await job('profile')).info.username, 'me'); assert.equal((await job('lists')).size, 3); assert.equal((await job('tracks', 'spotify:collection:tracks')).size, 230);
    await p.goto('https://accounts.google.com/ServiceLogin?continue=x'); await p.fill('input[name=email]', 'a'); await p.click('#go'); await p.fill('input[name=password]', 'x'); await p.click('#go'); await p.waitForURL('https://music.youtube.com/');
    await p.evaluate(src('ytm.js'));
    const run = (f, a) => p.evaluate(`(async()=>{const y=YTM.fromPage(window,{editGapMs:0,settleMs:10});return (${f})(y,${JSON.stringify(a)})})()`);
    assert.equal((await run('(y)=>y.account()')).handle, '@testperson');
    assert.deepEqual((await run('(y)=>y.library()')).filter((x) => x.owned).map((x) => x.count), [5, 2]);
    const id = (await run("(y)=>y.create('New one','made by a test')")).id;
    await run("(y,id)=>y.add(id,Array.from({length:250},(_,i)=>'s'+String(i).padStart(10,'0')))", id);
    const list = await run('(y,id)=>y.playlist(id)', id); assert.equal(list.tracks.length, 250); assert.equal(list.complete, true); assert.equal(list.description, 'made by a test');
    const hit = await run("(y)=>y.search('Söng \"12\" Artist 12')"); assert.equal(hit[0].videoId, 's0000000012');
    await ctl('/fault?on=edit_playlist&kind=lost'); const before = (await ctl('/state')).writes['browse/edit_playlist'];
    const raw = await p.evaluate(async (id) => { const y = YTM.fromPage(window); try { await y.call('browse/edit_playlist', { playlistId: id, actions: [{ action: 'ACTION_ADD_VIDEO', addedVideoId: 's0000000900' }] }); return 'ok'; } catch (e) { return e.kind; } }, id);
    const st = await ctl('/state'); console.log('dropped reply: page saw', raw + ', server got', st.writes['browse/edit_playlist'] - before, 'request(s)');
    assert.equal(st.lists.find((l) => l.id === id).songs.filter((v) => v === 's0000000900').length, 1);
    assert.deepEqual([st.gone, st.removed, st.deleted, st.unknown], [[], 0, 0, []]);
    await ctl('/session?google=out'); await p.reload(); assert.equal(await p.evaluate(() => ytcfg.get('LOGGED_IN')), false);
    console.log('fake services passed', JSON.stringify(st.hosts));
  } finally { await c.close(); s.stop(); }
  process.exit(0);
})().catch((e) => { console.error(e); process.exit(1); });
