'use strict';
// By hand only: node test/spotify/live-public.js. Reads ONE public playlist, signed out, from Spotify's live player.
const { chromium } = require('/opt/node22/lib/node_modules/playwright');
const fs = require('node:fs'), path = require('node:path'), lib = fs.readFileSync(path.join(__dirname, '..', '..', 'src', 'spotify-reader.js'), 'utf8');
const LIST = process.argv[2] || 'spotify:playlist:37i9dQZF1DX5Ejj0EkURtP';
(async () => {
  const browser = await chromium.launch({ proxy: process.env.HTTPS_PROXY ? { server: process.env.HTTPS_PROXY } : undefined });
  const major = browser.version().split('.')[0];
  const page = await (await browser.newContext({ viewport: { width: 1280, height: 900 }, userAgent: `Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${major}.0.0.0 Safari/537.36` })).newPage();
  await page.addInitScript({ content: lib + '\nif(window===top)window.__cratehop=SpotifyReader.createPageApi(window);' });
  await page.goto('https://open.spotify.com/', { waitUntil: 'domcontentloaded' });
  const wait = (ms) => new Promise((r) => setTimeout(r, ms)), start = Date.now(); let s;
  do { await wait(300); s = await page.evaluate(() => window.__cratehop && window.__cratehop.state()); } while (!(s && s.token) && Date.now() - start < 45000);
  console.log('state', s, Date.now() - start, 'ms');
  const job = async (what, arg) => {
    const t = Date.now(); await page.evaluate(([w, a]) => window.__cratehop.start(w, a), [what, arg]); let p;
    do { await wait(200); p = await page.evaluate((n) => window.__cratehop.poll(n), Date.now()); } while (p.state === 'run' && Date.now() - t < 90000);
    console.log(what, JSON.stringify(p), Date.now() - t, 'ms'); return p;
  };
  const p = await job('tracks', LIST);
  if (p.state === 'ok') {
    const rows = await page.evaluate(() => window.__cratehop.take(0, 1000));
    console.log(rows.length, 'rows;', rows.filter((r) => r.k === 'track' && r.t && r.a.length && r.i.length && r.d && r.l).length, 'with title, artists, artist ids, album and length;', new Set(rows.map((r) => r.u)).size, 'unique');
    console.log(rows[0]);
  }
  await job('profile'); // must fail or be empty: nobody is signed in
  await browser.close();
})().catch((e) => { console.error('FAIL', String(e).slice(0, 600)); process.exit(1); });
