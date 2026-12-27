'use strict';
/* Drives the built script in a browser against a pretend YouTube Music. Proves our logic, NOT the live site.  Run: node build.js && node test/e2e.js */
const { chromium, firefox } = require('playwright'), fs = require('fs'), path = require('path'), zlib = require('zlib'), assert = require('assert');
const { build } = require('./fixtures/shapes.js');
const script = fs.readFileSync(path.join(__dirname, '../cratehop.user.js'), 'utf8').replace('const TEST = false', 'const TEST = true');

// ---- pretend server
let seq = 0, broken = true, topBox = true; const T = n => ({ videoId: 'v' + n, title: 'Song Number ' + n, artist: 'Artist ' + (n % 7) });
const lists = new Map(), put = (id, title, ns) => lists.set(id, { id, title, description: '', items: ns.map(n => ({ ...T(n), set: 'S' + ++seq })) });
put('PLgym', 'gym songs 💪', [1, 2, 3, 4, 5, 6]); put('PLother', 'Sunday Jazz', [900, 901]);
lists.get('PLgym').items[5].videoId = 'v6alt';                                      // same song under another upload
const before = JSON.parse(JSON.stringify([...lists.values()])), calls = {};
const row = t => ({ musicResponsiveListItemRenderer: { playlistItemData: { videoId: t.videoId, playlistSetVideoId: t.set }, flexColumns: [[{ text: t.title }], [{ text: t.artist, navigationEndpoint: { browseEndpoint: { browseId: 'UC1', browseEndpointContextSupportedConfigs: { browseEndpointContextMusicConfig: { pageType: 'MUSIC_PAGE_TYPE_ARTIST' } } } } }]].map(runs => ({ musicResponsiveListItemFlexColumnRenderer: { text: { runs } } })), fixedColumns: [{ musicResponsiveListItemFixedColumnRenderer: { text: { runs: [{ text: '3:20' }] } } }] } });
const phone = process.env.LAYOUT === 'phone', seen = new Set();
const pageOf = p => phone ? phonePage(p) : ({ contents: { twoColumnBrowseResultsRenderer: { tabs: [{ tabRenderer: { content: { sectionListRenderer: { contents: [{ musicEditablePlaylistDetailHeaderRenderer: { playlistId: p.id, header: { musicResponsiveHeaderRenderer: { title: { runs: [{ text: p.title }] }, description: { musicDescriptionShelfRenderer: { description: { runs: [{ text: p.description }] } } }, secondSubtitle: { runs: [{ text: p.items.length + ' tracks' }] } } } } }] } } } }], secondaryContents: { sectionListRenderer: { contents: [{ musicPlaylistShelfRenderer: { playlistId: p.id, contents: p.items.map(row) } }] } } } } });
function phonePage(p) {
  if (p.id.startsWith('PLnew') && !seen.has(p.id)) { seen.add(p.id); return { contents: { messageRenderer: {} } }; }   // not ready right after creation
  return { header: { musicEditablePlaylistDetailHeaderRenderer: { playlistId: p.id, header: { musicDetailHeaderRenderer: { title: { runs: [{ text: p.title }] }, description: { runs: [{ text: p.description }] }, secondSubtitle: { runs: [{ text: p.items.length + ' songs' }] } } } } }, contents: { singleColumnBrowseResultsRenderer: { tabs: [{ tabRenderer: { content: { sectionListRenderer: { contents: [{ musicPlaylistShelfRenderer: { playlistId: p.id, contents: p.items.map(row) } }] } } } }] } } };
}
function api(ep, b) {
  calls[ep] = (calls[ep] || 0) + 1;
  if (ep === 'account/account_menu') return { x: { activeAccountHeaderRenderer: { accountName: { simpleText: 'Test Person' }, email: { simpleText: 'test@example.com' } } } };
  if (ep === 'browse' && b.browseId === 'FEmusic_liked_playlists') return { contents: { gridRenderer: { items: [build.tile('PLbroken', 'Someone else', '9 tracks', false), ...[...lists.values()].map(p => build.tile(p.id, p.title, p.items.length + ' tracks', true))] } } };
  if (ep === 'browse') return !lists.has(b.browseId.slice(2)) ? 404 : pageOf(lists.get(b.browseId.slice(2)));
  if (ep === 'search' && broken) return { nonsense: true };
  const famous = ep === 'search' && /Song Number (8[1-3])\b/.exec(b.query);
  if (famous) {                                                   // official version only in the "Top result" box, and only in the open search
    const t = T(+famous[1]), upload = row({ videoId: 'lyr' + famous[1], title: t.artist + ' - ' + t.title + ' (Lyrics)', artist: 'Some Uploader' });
    if (b.params || !topBox) return { contents: { musicShelfRenderer: { contents: [upload] } } };
    return { contents: [{ musicCardShelfRenderer: { title: { runs: [{ text: t.title }] }, subtitle: { runs: [{ text: 'Song' }, { text: ' • ' }, row(t).musicResponsiveListItemRenderer.flexColumns[1].musicResponsiveListItemFlexColumnRenderer.text.runs[0], { text: ' • ' }, { text: '3:20' }] }, onTap: { watchEndpoint: { videoId: t.videoId, watchEndpointMusicSupportedConfigs: { watchEndpointMusicConfig: { musicVideoType: 'MUSIC_VIDEO_TYPE_ATV' } } } }, contents: [upload] } }] };
  }
  if (ep === 'search') { if (calls.search % 40 === 0) return 429; const m = /Song Number (\d+)/.exec(b.query); return { contents: { musicShelfRenderer: { contents: m && +m[1] !== 666 ? [row(T(+m[1])), row({ ...T(+m[1]), videoId: 'x' + m[1], title: T(+m[1]).title + ' (Live)' })] : [] } } }; }
  if (ep === 'playlist/create') { assert.equal(b.privacyStatus, 'PRIVATE'); const id = 'PLnew' + ++seq; lists.set(id, { id, title: b.title, description: b.description, items: [] }); return { playlistId: id }; }
  if (ep === 'playlist/delete') { lists.delete(b.playlistId); return {}; }
  if (ep === 'browse/edit_playlist') {
    const p = lists.get(b.playlistId);
    if (b.actions[0].action === 'ACTION_REMOVE_VIDEO') { const s = new Set(b.actions.map(a => a.setVideoId)); p.items = p.items.filter(i => !s.has(i.set)); return { status: 'STATUS_SUCCEEDED' }; }
    if (b.actions.some(a => p.items.some(i => i.videoId === a.addedVideoId))) return { status: 'STATUS_FAILED' };
    const add = b.actions.map(a => ({ ...T(+a.addedVideoId.slice(1)), set: 'S' + ++seq })); p.items.push(...add);
    return { status: 'STATUS_SUCCEEDED', playlistEditResults: add.map(i => ({ playlistEditVideoAddedResultData: { videoId: i.videoId, setVideoId: i.set } })) };
  }
  throw new Error('unexpected call ' + ep);
}
// ---- Exportify-style ZIP
const csv = ns => 'Track URI,ISRC,Track Name,Album Name,Artist Name(s),Release Date,Duration (ms),Popularity,Explicit\n' + ns.map(n => `spotify:track:t${n},,"Song Number ${n}","Album, ${n}","Artist ${n % 7}",2020,200000,1,false`).join('\n') + '\n';
function zip(files) {
  const parts = [], dir = []; let at = 0;
  for (const [name, text] of Object.entries(files)) {
    const n = Buffer.from(name), raw = Buffer.from(text), z = zlib.deflateRawSync(raw), l = Buffer.alloc(30), c = Buffer.alloc(46);
    l.writeUInt32LE(0x04034b50, 0); l.writeUInt16LE(8, 8); l.writeUInt32LE(z.length, 18); l.writeUInt32LE(raw.length, 22); l.writeUInt16LE(n.length, 26);
    c.writeUInt32LE(0x02014b50, 0); c.writeUInt16LE(8, 10); c.writeUInt32LE(z.length, 20); c.writeUInt32LE(raw.length, 24); c.writeUInt16LE(n.length, 28); c.writeUInt32LE(at, 42);
    parts.push(l, n, z); dir.push(c, n); at += 30 + n.length + z.length;
  }
  const d = Buffer.concat(dir), e = Buffer.alloc(22); e.writeUInt32LE(0x06054b50, 0); e.writeUInt16LE(Object.keys(files).length, 10); e.writeUInt32LE(d.length, 12); e.writeUInt32LE(at, 16);
  return Buffer.concat([...parts, d, e]);
}
const range = (a, b) => Array.from({ length: b - a + 1 }, (_, i) => a + i);
const file = { name: 'spotify_playlists.zip', mimeType: 'application/zip', buffer: zip({ 'Gym.csv': csv([...range(1, 12), 3]), 'Road_Trip.csv': csv([...range(20, 90), 666]), 'Liked_Songs.csv': csv(range(80, 110)), 'Saved_Albums.csv': csv([500]) }) };

(async () => {
  const browser = await (process.argv[2] === 'firefox' ? firefox : chromium).launch({ proxy: { server: 'http://127.0.0.1:9' } }), ctx = await browser.newContext({ viewport: { width: 400, height: 800 }, acceptDownloads: true });
  await ctx.addCookies([{ name: 'SAPISID', value: 'fake', domain: 'music.youtube.com', path: '/', secure: true }]);
  await ctx.route('**/*', async r => {
    const u = new URL(r.request().url());
    if (!u.pathname.startsWith('/youtubei/v1/')) return r.fulfill({ contentType: 'text/html', headers: { 'content-security-policy': "require-trusted-types-for 'script'" }, body: '<!doctype html><meta name=viewport content="width=device-width"><body style="background:#000"><script>window.ytcfg={data_:{INNERTUBE_CONTEXT:{client:{clientName:"WEB_REMIX",clientVersion:"1"}},LOGGED_IN:true,SESSION_INDEX:"0",DATASYNC_ID:"u1||"},get(k){return this.data_[k]}};document.addEventListener("click",e=>{if(e.composedPath().some(n=>n.tagName==="A"))e.preventDefault()},true)</script>' });
    assert.match(r.request().headers().authorization || '', /^SAPISIDHASH /);
    const a = api(u.pathname.slice(13), r.request().postDataJSON());
    return typeof a === 'number' ? r.fulfill({ status: a, json: { error: { code: a } } }) : r.fulfill({ json: a });
  });
  const errors = []; let page;
  const open = async () => { page = await ctx.newPage(); page.on('pageerror', e => errors.push(e.message)); await page.goto('https://music.youtube.com/'); await page.evaluate(script); await page.locator('#cratehop button', { hasText: 'Cratehop' }).click(); };
  const tap = t => page.getByRole('button', { name: t }).click(), see = (t, ms = 60000) => page.getByRole('heading', { name: t, exact: true }).waitFor({ timeout: ms });
  const shot = n => process.env.SHOTS && page.screenshot({ path: path.join(process.env.SHOTS, n + '.png') });
  await open(); await shot('1-start');
  await page.locator('input[type=file]').setInputFiles(file); await see('Is this the right account?'); await shot('2-account'); await tap('Yes, use this account');
  await see('Check the plan'); await shot('3-plan');
  const pick = n => page.locator(`select[data-name="${n}"]`).inputValue();
  assert.equal(await pick('Gym'), 'PLgym'); assert.equal(await pick('Road Trip'), 'create'); assert.equal(await pick('Saved Albums'), 'skip');
  await page.locator('select[data-name="Saved Albums"]').selectOption('create'); await page.locator('select[data-name="Saved Albums"]').selectOption('skip');
  await page.locator('select[data-name="Liked Songs"]').selectOption('skip');
  await tap('Try it with 5 songs first'); await see('Paused'); assert.equal(lists.size, 2);   // broken search must not look like success
  broken = false; await tap('Continue'); await see('The test worked'); assert.equal(lists.size, 3); assert.equal([...lists.values()][2].items.length, 5); await shot('4-trial');
  await tap('Undo this transfer'); await tap('Undo this transfer'); await see('Undone'); assert.equal(lists.size, 2);
  await tap('Start again'); await tap(/Use the file from last time/); await tap('Yes, use this account'); await see('Check the plan'); assert.equal(await pick('Gym'), 'PLgym');
  await tap('Try it with 5 songs first'); await see('The test worked');
  await tap('Do the rest'); await see('Check the plan'); assert.equal(await pick('Liked Songs'), 'skip');   // choices survive the trial
  await page.locator('select[data-name="Liked Songs"]').selectOption('create'); await tap('Move everything');
  while ((calls.search || 0) < 50) await new Promise(r => setTimeout(r, 5));
  await shot('5-running'); await page.close({ runBeforeUnload: false });                // tab killed mid-run
  await open(); await tap('Continue'); await see('All done'); await shot('6-done');
  const by = t => [...lists.values()].find(p => p.title === t), ids = p => p.items.map(i => i.videoId);
  assert.deepEqual(ids(lists.get('PLgym')), ['v1', 'v2', 'v3', 'v4', 'v5', 'v6alt', ...range(7, 12).map(n => 'v' + n)]);
  assert.deepEqual(ids(by('Road Trip')).sort(), range(20, 90).map(n => 'v' + n).sort()); assert.equal(ids(by('Liked Songs (Spotify)')).length, 31); assert.equal(lists.size, 4);
  assert.ok(await page.getByText('Song Number 666').count());
  let [dl] = await Promise.all([page.waitForEvent('download', { timeout: 5000 }), tap('Save the list of songs to check')]); assert.match(dl.suggestedFilename(), /not-added\.csv$/);
  lists.get('PLgym').items.pop(); const edits = calls['browse/edit_playlist'];
  await tap('Check what is there and what is missing'); await see('2 songs missing'); await shot('7-check'); assert.equal(calls['browse/edit_playlist'], edits);      // only reads
  await tap('Look for the missing songs again'); await see('All done'); assert.equal(ids(lists.get('PLgym')).length, 12);
  await tap('Check what is there and what is missing'); await see('1 song missing'); await tap('Back'); await tap('Continue'); await see('All done');
  const n = calls['browse/edit_playlist'], c = calls['playlist/create'];
  assert.equal(await page.getByText('null', { exact: true }).count(), 0);
  await tap('Finish'); await tap(/Use the file from last time/); await see('Is this the right account?'); await tap('Yes, use this account'); await see('Check the plan'); await tap('Move everything'); await page.getByRole('heading', { name: /All done|Nothing to add/ }).waitFor();
  assert.equal(calls['browse/edit_playlist'], n); assert.equal(calls['playlist/create'], c);      // second run adds nothing
  for (const b of before) assert.deepEqual(lists.get(b.id).items.slice(0, b.items.length), b.items);
  assert.deepEqual(errors, []);
  console.log('e2e passed', browser.browserType().name(), browser.version(), calls); await browser.close();
})().catch(e => { console.error('e2e FAILED', e, calls); process.exit(1); });
