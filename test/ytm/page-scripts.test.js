'use strict';
/* Runs the Android app's page scripts (raw strings in PageScripts.kt) in Chromium, on a local page with YouTube-like rules (CSP with Trusted Types).
 * Everything except 127.0.0.1 is blocked. It is NOT a test against music.youtube.com.   Run: NODE_PATH=$(npm root -g) node --test test/ytm/page-scripts.test.js */
const test = require('node:test'), http = require('node:http'), fs = require('node:fs'), path = require('node:path'), assert = require('node:assert/strict');
const { chromium } = require('playwright'), F = require('./fixtures'), YTM = require('../../src/ytm.js');
const root = path.join(__dirname, '../..'), kt = fs.readFileSync(path.join(root, 'android/app/src/main/kotlin/app/cratehop/ytm/PageScripts.kt'), 'utf8');
const S = Object.fromEntries([...kt.matchAll(/const val (\w+) = """([\s\S]*?)"""/g)].map(m => [m[1], m[2]]));
const CLIENT = `const YTM=(()=>{const module={exports:{}};${fs.readFileSync(path.join(root, 'src/ytm.js'), 'utf8')}\n;return module.exports})();`;
const CSP = "require-trusted-types-for 'script'; trusted-types app-only; script-src 'nonce-abc'; connect-src 'self'; object-src 'none'";
const tone = () => { const n = 800, b = Buffer.alloc(44 + n * 2); b.write('RIFF'); b.writeUInt32LE(36 + n * 2, 4); b.write('WAVEfmt ', 8); b.writeUInt32LE(16, 16); b.writeUInt16LE(1, 20); b.writeUInt16LE(1, 22); b.writeUInt32LE(8000, 24); b.writeUInt32LE(16000, 28); b.writeUInt16LE(2, 32); b.writeUInt16LE(16, 34); b.write('data', 36); b.writeUInt32LE(n * 2, 40); return b; };
const config = { INNERTUBE_CONTEXT: { client: { clientName: 'WEB_REMIX', clientVersion: '1' } }, LOGGED_IN: true, SESSION_INDEX: '0', DATASYNC_ID: '1||', IS_SUBSCRIBER: true };

let srv, origin, browser, answer, seen;
test.before(async () => {
  srv = http.createServer((q, r) => {
    const u = new URL(q.url, 'http://x');
    if (u.pathname.startsWith('/youtubei/')) { let b = ''; q.on('data', d => b += d).on('end', () => { seen.push({ url: q.url, headers: q.headers, body: b }); answer(r, b); }); return; }
    if (u.pathname === '/tone.wav') { r.setHeader('content-type', 'audio/wav'); return r.end(tone()); }
    r.setHeader('content-type', 'text/html'); r.setHeader('content-security-policy', CSP); r.setHeader('set-cookie', ['SAPISID=fake/value; Path=/', 'SID=hidden; HttpOnly; Path=/']);
    r.end(`<title>t</title><div id="movie_player"></div><script nonce="abc">const v=${JSON.stringify(config)};window.ytcfg={get:k=>v[k],set:(k,x)=>{v[k]=x}}</script>`);
  });
  await new Promise(r => srv.listen(0, '127.0.0.1', r)); origin = `http://127.0.0.1:${srv.address().port}`;
  browser = await chromium.launch({ args: ['--autoplay-policy=no-user-gesture-required'] });
});
test.after(async () => { await browser.close(); srv.close(); });

async function open(init) {
  seen = []; answer = r => r.end('{}');
  const p = await browser.newPage(); await p.route('**', r => r.request().url().startsWith(origin) ? r.continue() : r.abort());
  await p.addInitScript(() => { window.mtest = { log: [], postMessage(s) { this.log.push(s); } }; });
  if (init) await p.addInitScript(init);
  await p.goto(origin + '/watch?v=song1'); return p;
}
const script = (body, a) => S.FRAME.replace('BODY', () => body) + '(' + JSON.stringify({ bridge: 'mtest', id: 'id1', origin, ...a }) + ')';
const request = a => script(S.FETCH, { path: '/youtubei/v1/browse', headers: { 'Content-Type': 'application/json', 'X-Test': 'é'.normalize('NFD')[0] }, body: '{}', who: JSON.stringify(['1||', null, '0', true]), until: Date.now() + 20000, chunk: 131072, ...a });
/** Same reading rules as WebYtmPage.message(). */
async function read(p) {
  await p.waitForFunction(() => window.mtest.log.some(s => / (done|fail|end)\n/.test(s)));
  const log = await p.evaluate(() => window.mtest.log.splice(0)), of = k => log.filter(s => s.startsWith('id1 ' + k + '\n')).map(s => s.slice(s.indexOf('\n') + 1));
  return { log, done: of('done')[0], fail: of('fail')[0], head: of('head')[0] && JSON.parse(of('head')[0]), parts: of('part') };
}

test('request: headers, cookies and body arrive, answer comes back', async () => {
  const p = await open(); answer = (r, b) => { r.statusCode = 409; r.setHeader('x-extra', 'yes'); r.end('got ' + b); };
  assert.equal(await p.evaluate(request({ body: '{"q":"</script> \u2028 $& 😀"}' })), 'ok'); const r = await read(p);
  assert.equal(r.head.status, 409); assert.equal(r.head.headers['x-extra'], 'yes'); assert.equal(r.parts.join(''), 'got {"q":"</script> \u2028 $& 😀"}'); assert.match(seen[0].headers.cookie, /SID=hidden/); assert.equal(seen[0].headers['x-test'], 'e'); await p.close();
});
test('huge answer: cut into parts, never through an emoji', async () => {
  const p = await open(), big = 'a' + '😀é'.repeat(1500000); answer = r => r.end(big);
  await p.evaluate(request({ chunk: 1000 * 100 })); const r = await read(p);
  assert.ok(r.parts.length > 40); assert.equal(r.head.length, big.length); assert.ok(r.parts.join('') === big); assert.ok(r.parts.every(x => { const c = x.charCodeAt(x.length - 1); return c < 0xD800 || c > 0xDBFF; })); await p.close();
});
test('dropped connection, half an answer and a redirect: "lost", sent once', async () => {
  const p = await open(); srv.closeAllConnections();                     // a fresh connection, see the next test
  for (const a of [r => r.destroy(), r => { r.setHeader('content-length', 100); r.write('half'); setTimeout(() => r.destroy(), 50); }, r => { r.statusCode = 302; r.setHeader('location', '/elsewhere'); r.end(); }]) {
    seen = []; answer = a; assert.equal(await p.evaluate(request()), 'ok'); const r = await read(p); assert.equal(r.fail, 'lost'); assert.equal(r.parts.length, 0); assert.equal(seen.length, 1); srv.closeAllConnections(); await new Promise(r => setTimeout(r, 50));
  }
  await p.close();
});
test('KNOWN LIMIT: Chromium itself repeats a POST when a reused connection drops before any answer', async () => {
  const p = await open(); await p.evaluate(request()); await read(p); seen = [];
  answer = r => seen.length === 1 ? r.destroy() : r.end('second'); await p.evaluate(request()); const r = await read(p);
  assert.equal(r.parts.join(''), 'second'); assert.equal(seen.length, 2); await p.close();   // so writes need a check even after a clear answer
});
test('nothing is sent: too late, other account, no settings, wrong site, inside a frame', async () => {
  const p = await open();
  assert.equal(await p.evaluate(request({ until: Date.now() - 1 })), 'no late');
  assert.equal(await p.evaluate(request({ origin: 'https://music.youtube.com' })), 'no page');
  assert.equal(await p.evaluate(request({ bridge: 'other' })), 'no page');
  await p.evaluate(() => { const f = document.createElement('iframe'); f.src = '/x'; document.body.append(f); return new Promise(r => { f.onload = r; }); });
  assert.equal(await p.frames()[1].evaluate(request()), 'no page');
  await p.evaluate(() => ytcfg.set('DATASYNC_ID', '2||')); assert.equal(await p.evaluate(request()), 'no account');
  await p.evaluate(() => ytcfg.set('INNERTUBE_CONTEXT', null)); assert.equal(await p.evaluate(request()), 'no config');
  assert.equal(seen.length, 0); await p.close();
});
test('settings and account, leaving no global behind', async () => {
  const p = await open(), names = () => p.evaluate(() => Object.getOwnPropertyNames(window).sort().join()), before = await names();
  await p.evaluate(script(CLIENT + S.CONFIG)); const c = JSON.parse((await read(p)).done); assert.equal(c.config.datasyncId, '1||'); assert.equal(c.who, JSON.stringify(['1||', null, '0', true]));
  answer = r => r.end(JSON.stringify(F.accountMenu.data)); await p.evaluate(script(CLIENT + S.ACCOUNT)); const a = JSON.parse((await read(p)).done);
  assert.equal(a.name, YTM.parseAccount(F.accountMenu.data).name); assert.equal(a.premium, true); assert.equal(a.noChannel, false); assert.match(seen[0].headers.authorization, /^SAPISIDHASH /);
  answer = r => r.end(JSON.stringify({ ...F.accountMenu.data, x: [{ channelCreationFormEndpoint: {} }] })); await p.evaluate(script(CLIENT + S.ACCOUNT)); assert.equal(JSON.parse((await read(p)).done).noChannel, true);
  for (const [status, kind] of [[401, 'signed-out'], [429, 'rate-limited'], [500, 'uncertain']]) { seen = []; answer = r => { r.statusCode = status; r.end('{}'); }; await p.evaluate(script(CLIENT + S.ACCOUNT)); assert.equal((await read(p)).fail, kind); assert.equal(seen.length, 1); }
  await p.evaluate(script(S.PROBE)); assert.equal((await read(p)).done, '');
  assert.equal(await names(), before); await p.close();
});
test('ytm.js works through the bridge', async () => {
  const p = await open(); answer = r => r.end(JSON.stringify(F.accountMenu.data));
  const y = YTM.createClient({ getConfig: () => YTM.configFromHtml(`ytcfg.set(${JSON.stringify(config)});`), getCookie: () => 'SAPISID=x', fetch: async (u, o) => { await p.evaluate(request({ path: u, headers: o.headers, body: o.body })); const r = await read(p); if (!r.head) throw Error('lost'); return { ok: r.head.status < 400, status: r.head.status, text: async () => r.parts.join('') }; } });
  assert.equal((await y.account()).name, YTM.parseAccount(F.accountMenu.data).name); await p.close();
});
test('player: plays the song, stops the next one, allows a replay, an ad and the song\'s twin', async () => {
  const run = async (first, body) => {
    const p = await open(S.PLAYER + '("song1","bridge")');
    try { return await p.evaluate(`(async()=>{const box=document.getElementById('movie_player'),m=document.createElement('audio');box.append(m);m.src='/tone.wav';let id=${JSON.stringify(first)};box.getVideoData=()=>({video_id:id});m.loop=false;
      const start=async next=>{id=next;m.currentTime=0;await m.play().catch(()=>{});await new Promise(r=>setTimeout(r,30));return !m.paused||m.ended};const over=()=>m.ended?0:new Promise(r=>m.addEventListener('ended',r,{once:true}));const ad=on=>box.classList.toggle('ad-showing',on);${body}})()`); } finally { await p.close(); }
  };
  assert.deepEqual(await run('song1', `const a=await start('song1');await over();const b=await start('next1');const c=await start('song1');return [a,b,c]`), [true, false, true]);
  assert.deepEqual(await run('ad', `ad(true);const a=await start('ad');await over();ad(false);const b=await start('song1');await over();const c=await start('next1');return [a,b,c]`), [true, true, false]);
  assert.deepEqual(await run('twin1', `const a=await start('twin1');await over();const b=await start('next1');return [a,b]`), [true, false]);
});
test('player: the switch between song and video works, and what follows by itself is still stopped', async () => {
  const p = await open(S.PLAYER + '("song1","bridge")');
  try {
    await p.evaluate(`(()=>{const box=document.getElementById('movie_player'),m=document.createElement('audio');box.append(m);m.src='/tone.wav';window.now='song1';box.getVideoData=()=>({video_id:window.now});
      window.start=async next=>{window.now=next;m.currentTime=0;await m.play().catch(()=>{});await new Promise(r=>setTimeout(r,30));return !m.paused||m.ended};window.over=()=>m.ended?0:new Promise(r=>m.addEventListener('ended',r,{once:true}))})()`);
    const start = id => p.evaluate(x => start(x), id);
    assert.equal(await start('song1'), true); assert.equal(await start('other'), false, 'nobody touched anything');
    assert.equal(await start('song1'), true); await p.mouse.click(5, 5); assert.equal(await start('audio1'), true, 'switched to the song'); await p.mouse.click(5, 5); assert.equal(await start('song1'), true, 'and back');
    await p.mouse.click(5, 5); assert.equal(await start('audio1'), true); await p.evaluate(() => over()); assert.equal(await start('next1'), false, 'the next one by itself');
  } finally { await p.close(); }
});
test('player: tells once whether there is something to hear', async () => {
  const run = async body => { const p = await open('window.said=[];window.bridge={postMessage:m=>said.push(m)};' + S.PLAYER + '("song1","bridge")'); try { return await p.evaluate(`(async()=>{const box=document.getElementById('movie_player');${body};await new Promise(r=>setTimeout(r,1300));return said})()`); } finally { await p.close(); } };
  assert.deepEqual(await run(`box.getPlayerResponse=()=>({playabilityStatus:{status:'UNPLAYABLE'}})`), ['cannot']);
  assert.deepEqual(await run(`box.getPlayerResponse=()=>({playabilityStatus:{status:'OK'}})`), []);
  assert.deepEqual(await run(`box.getPlayerResponse=()=>({playabilityStatus:{status:'OK'}});const m=document.createElement('audio');box.append(m);m.src='/tone.wav';await m.play().catch(()=>{})`), ['media']);
});
