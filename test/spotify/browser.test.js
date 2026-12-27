'use strict';
// Runs the hook and the row reader in real Chromium against a small STAND-IN page of my own (not Spotify's page).
// Every request is answered locally; nothing leaves the machine. Proves browser mechanics only.
const { chromium } = require('/opt/node22/lib/node_modules/playwright');
const assert = require('node:assert/strict'), fs = require('node:fs'), path = require('node:path');
const lib = fs.readFileSync(path.join(__dirname, '..', '..', 'src', 'spotify-reader.js'), 'utf8');
const O = 'https://open.spotify.com', GQL = 'https://api-partner.spotify.com/pathfinder/v2/query', h = (c) => c.repeat(64);
const PAGE = `<!doctype html><body><script src="/app.js"></script></body>`;
const APP = `
const hdr = (t) => ({authorization:'Bearer '+t,'client-token':'ct','app-platform':'WebPlayer','spotify-app-version':'1.2'});
const body = (op,x) => JSON.stringify({operationName:op,variables:{offset:0},extensions:{persistedQuery:{version:1,sha256Hash:x.repeat(64)}}});
window.run = async () => {
  const out = [];
  await navigator.serviceWorker.register('/sw.js'); await navigator.serviceWorker.ready;
  if (!navigator.serviceWorker.controller) await new Promise(r => navigator.serviceWorker.addEventListener('controllerchange', r, {once:true}));
  out.push(await (await fetch('${GQL}',{method:'POST',headers:hdr('one'),body:body('opInit','a')})).text());
  out.push(await (await fetch(new Request('${GQL}',{method:'POST',headers:hdr('two'),body:body('opRequest','b')}))).text());
  out.push(await new Promise(r => { const x = new XMLHttpRequest(); x.open('POST','${GQL}'); for (const [k,v] of Object.entries(hdr('three'))) x.setRequestHeader(k,v); x.onload=()=>r(x.responseText); x.send(body('opXhr','c')); }));
  const w = new Worker('/worker.js'); await new Promise(r => w.onmessage = r);
  return out;
};
const V = 40, H = 20, N = 500, rows = document.createElement('div');
document.body.innerHTML = '<div id="s" style="height:400px;overflow:auto"><div role="grid" aria-rowcount="'+(N+1)+'" style="position:relative;height:'+N*H+'px"></div></div>';
const s = document.getElementById('s'), g = s.firstChild;
const draw = () => { const a = Math.floor(s.scrollTop/H); g.innerHTML=''; for (let i=a;i<Math.min(N,a+V);i++) { const d=document.createElement('div'); d.setAttribute('role','row'); d.setAttribute('aria-rowindex',i+2); d.style.cssText='position:absolute;height:20px;top:'+i*H+'px';
  d.innerHTML='<div data-testid="tracklist-row"><a data-testid="internal-track-link" href="/track/'+String(i).padStart(22,'0')+'">Song '+i+'</a> <a href="/artist/1">Artist '+i+'</a> <a href="/album/1">Album</a> <span>3:07</span></div>'; g.append(d);} };
s.addEventListener('scroll', draw); draw();`;
(async () => {
  const browser = await chromium.launch();
  const open = async (early) => {
    const ctx = await browser.newContext(), echoed = [];
    await ctx.route('**/*', (r) => {
      const u = r.request().url(), cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' };
      const js = (b) => r.fulfill({ status: 200, contentType: 'text/javascript', body: b });
      if (u === O + '/') return r.fulfill({ status: 200, contentType: 'text/html', headers: { 'content-security-policy': "script-src 'self'; worker-src 'self'" }, body: PAGE });
      if (u === O + '/app.js') return js(APP);
      if (u === O + '/sw.js') return js("self.addEventListener('install',()=>self.skipWaiting());self.addEventListener('activate',e=>e.waitUntil(clients.claim()));self.addEventListener('fetch',e=>e.respondWith(fetch(e.request)));");
      if (u === O + '/worker.js') return js(`fetch('${GQL}',{method:'POST',headers:{authorization:'Bearer worker'},body:JSON.stringify({operationName:'opWorker',extensions:{persistedQuery:{sha256Hash:'d'.repeat(64)}}})}).then(()=>postMessage(1))`);
      if (u === GQL) { if (r.request().method() === 'OPTIONS') return r.fulfill({ status: 204, headers: cors }); echoed.push(r.request().postData()); return r.fulfill({ status: 200, headers: cors, body: r.request().postData() || '' }); }
      return r.fulfill({ status: 404, body: '' });
    });
    if (early) await ctx.addInitScript({ content: lib + ';window.__s = SpotifyReader.installHook(window);' });
    const page = await ctx.newPage(); await page.goto(O + '/');
    return { page, ctx, echoed };
  };
  const a = await open(true);
  const inline = await a.page.evaluate(() => { const s = document.createElement('script'); s.textContent = 'window.__inline=1'; document.body.append(s); return window.__inline === 1; });
  const replies = await a.page.evaluate(() => window.run()); await a.page.waitForTimeout(100);
  const s = await a.page.evaluate(() => ({ ops: window.__s.ops, headers: window.__s.headers, sw: !!navigator.serviceWorker.controller }));
  assert.equal(inline, false); console.log('ok  injected inline <script> is blocked by script-src CSP; document-start hook still runs');
  assert.ok(s.sw); assert.deepEqual(Object.keys(s.ops).sort(), ['opInit', 'opRequest', 'opXhr']);
  assert.deepEqual([s.ops.opInit.hash, s.ops.opRequest.hash, s.ops.opXhr.hash], [h('a'), h('b'), h('c')]);
  console.log('ok  fetch(url,init), fetch(Request) and XHR all seen with an active service worker');
  assert.ok(replies.every((r) => r.includes('sha256Hash'))); console.log("ok  the page's own request bodies arrive intact");
  assert.equal(s.headers.authorization, 'Bearer three'); assert.equal(s.headers['client-token'], 'ct'); console.log('ok  four headers captured, newest token kept');
  assert.ok(a.echoed.some((b) => (b || '').includes('opWorker')) && !s.ops.opWorker); console.log('ok  a request made inside a Worker was sent but NOT seen (known blind spot)');
  const dom = await a.page.evaluate((l) => SpotifyReader.readVisibleList(document, document.getElementById('s'), { stepMs: 20 }), 0);
  assert.equal(dom.rows.length, 500); assert.ok(dom.complete); assert.deepEqual([dom.rows[499].title, dom.rows[499].artists, dom.rows[0].durationMs, dom.rows[0].position], ['Song 499', ['Artist 499'], 187000, 0]);
  console.log('ok  virtual list of 500 rows read by scrolling (stand-in markup)');
  const b = await open(false); await b.page.evaluate(() => window.run());
  await b.page.evaluate(lib + ';window.__s = SpotifyReader.installHook(window);0');
  assert.equal(await b.page.evaluate(() => window.__s.ready(300).then(() => 'token', (e) => e.code)), 'no-token'); console.log('ok  a late hook sees nothing until the player makes another request');
  await browser.close();
})().catch((e) => { console.error('FAIL', e); process.exit(1); });
