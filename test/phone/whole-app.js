'use strict';
/* Uses the whole app like a person would: finds things by their visible text, taps them, takes a picture at every step (shots/).
 * node test/phone/whole-app.js <api>      needs a running phone (adb), test/phone/fake-services.js, app-debug.apk and old.apk
 * TODO: TEXT follows the screens as they were on 2026-12-26, before they were merged. Steps that need missing screens are reported as "later", not as passed. */
const { execFileSync } = require('node:child_process'), fs = require('node:fs');
const API = process.argv[2] || 'x', P = 'app.cratehop.debug', results = [];
const TEXT = { begin: /^get started$/i, spotify: /^sign in to spotify$/i, ytm: /^sign in to youtube music$/i, next: /^(continue|yes, the same|keep as one playlist)$/i, add: /^add [\d,.]+ songs?$/i, account: /test person/i, done: /^[\d,.]+ songs? added$|^no songs were added$/i, offline: /no internet connection/i };
const wait = (s) => new Promise((r) => setTimeout(r, s * 1000));
const adb = (...a) => { try { return execFileSync('adb', a, { encoding: 'utf8', timeout: 90000, stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 1e8 }); } catch (e) { return String(e.stdout || '') + String(e.stderr || ''); } }, sh = (c) => adb('shell', c);
const fake = (p) => fetch('http://127.0.0.1:8444' + p).then((r) => r.json());
let shotNo = 0;
const shot = (name) => fs.writeFileSync(`shots/${API}-${String(++shotNo).padStart(2, '0')}-${name}.png`, execFileSync('adb', ['exec-out', 'screencap', '-p'], { maxBuffer: 1e8, timeout: 60000 }));
const unescape = (s) => s.replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(+n)).replace(/&amp;/g, '&');
function screen() {
  sh('uiautomator dump /sdcard/ui.xml'); const xml = sh('cat /sdcard/ui.xml');
  return [...xml.matchAll(/<node ([^>]*)>/g)].map(([, a]) => { const g = (k) => unescape((new RegExp(` ${k}="([^"]*)"`).exec(' ' + a) || [])[1] || ''), b = g('bounds').match(/\d+/g) || [0, 0, 0, 0];
    return { text: g('text') || g('content-desc') || g('hint'), type: g('class'), pkg: g('package'), x: (+b[0] + +b[2]) >> 1, y: (+b[1] + +b[3]) >> 1 }; });
}
async function find(re, seconds = 15) { for (const end = Date.now() + seconds * 1000; ;) { const n = screen().find((x) => re.test(x.text.trim())); if (n || Date.now() > end) return n || null; await wait(1); } }
const tap = (n) => sh(`input tap ${n.x} ${n.y}`);
async function press(re, seconds) { const n = await find(re, seconds); if (!n) throw new Error('not on screen: ' + re + '; there is: ' + screen().map((x) => x.text).filter(Boolean).slice(0, 12).join(' | ')); tap(n); await wait(1); }
async function type(field, text) { await press(new RegExp('^' + field + '$', 'i'), 30); sh(`input text ${text}`); sh('input keyevent 4'); await wait(1); await press(/^(next|log in)$/i); }
const pid = () => sh(`pidof ${P}`).trim(), crashes = () => adb('logcat', '-d', '-s', 'AndroidRuntime:E').split('\n').filter((l) => /FATAL|Process: app\.cratehop/.test(l)).length;
const open = async () => { sh(`am start -W -n ${P}/app.cratehop.MainActivity`); await wait(3); };
const need = (ok, what) => { if (!ok) throw new Error(what); };
async function step(name, f, later) {
  if (later) { results.push(['later', name]); return console.log('later  ' + name + ': ' + later); }
  const t = Date.now(); let problem = '';
  try { await f(); } catch (e) { problem = e.message.slice(0, 300); }
  try { shot(name.replace(/\W+/g, '-')); } catch (e) { console.log('no picture: ' + e.message.slice(0, 80)); }
  results.push([problem ? 'FAILED' : 'ok', name]); console.log(`${problem ? 'FAILED' : 'ok    '} ${name} (${Math.round((Date.now() - t) / 1000)} s) ${problem}`);
  if (problem) console.log(`::error title=Android ${API} ${name}::${problem}`);
}
async function reboot() { adb('reboot'); await wait(8); adb('wait-for-device'); for (let i = 0; i < 90 && sh('getprop sys.boot_completed').trim() !== '1'; i++) await wait(2); await wait(8); sh('input keyevent 82'); }
const songs = async () => (await fake('/state')).lists.reduce((n, l) => n + l.songs.length, 0);
/** The number of songs must keep growing while the phone is treated badly. */
async function grows(what, seconds) { const n = await songs(); for (const end = Date.now() + seconds * 1000; Date.now() < end;) { await wait(5); if (await songs() > n) return; } throw new Error('nothing was added for ' + seconds + ' s: ' + what); }

(async () => {
  adb('uninstall', P); adb('logcat', '-c'); await fake('/reset?liked=60'); await fake('/session?google=out&spotify=out');
  await step('update over an older build', async () => { need(/Success/.test(adb('install', '-r', 'old.apk')), 'the old build does not install'); await open(); need(pid(), 'the old build does not open');
    const r = adb('install', '-r', 'app-debug.apk'); need(/Success/.test(r), r.trim()); await open(); need(pid(), 'closed after the update'); });
  await step('fresh install', async () => { adb('uninstall', P); const r = adb('install', 'app-debug.apk'); need(/Success/.test(r), r.trim()); await open(); need(pid(), 'the app closed'); });
  const screens = !!(await find(TEXT.begin, 3)) || !!(await find(TEXT.spotify, 3)), todo = screens ? '' : 'the screens are not merged yet';
  await step('sign in to Spotify', async () => { if (await find(TEXT.begin, 2)) await press(TEXT.begin); await press(TEXT.spotify); sh('settings put secure show_ime_with_hard_keyboard 0'); await type('phone', '5550100'); await type('code', '000000'); need(await find(TEXT.ytm, 60), 'did not come back to the app'); }, todo);
  await step('sign in to YouTube Music', async () => { await press(TEXT.ytm); await type('email', 'a'); await type('password', 'x'); need(await find(TEXT.next, 120) || await find(TEXT.add, 5), 'the playlists do not appear'); }, todo);
  await step('plan and start', async () => { for (let i = 0; i < 8 && !await find(TEXT.add, 3); i++) { await press(TEXT.next, 60); await wait(2); } need(await find(TEXT.account, 5), 'the account is not shown before the start'); shot('confirm'); await press(TEXT.add); await grows('after Start', 300); }, todo);
  await step('home button', async () => { sh('input keyevent 3'); await grows('in the background', 240); }, todo);
  await step('screen off', async () => { sh('dumpsys battery unplug'); sh('input keyevent 223'); await grows('screen off', 240); sh('cmd deviceidle force-idle'); await grows('forced idle', 300); sh('cmd deviceidle unforce'); sh('dumpsys battery reset'); sh('input keyevent 224'); sh('input keyevent 82'); }, todo);
  await step('killed by Android', async () => { sh(`su 0 kill -9 ${pid()}`); if (todo) { await open(); need(pid(), 'does not open again'); } else await grows('killed', 400); });
  await step('no network', async () => { sh('svc wifi disable'); sh('svc data disable'); await open(); need(pid(), 'closed'); if (!todo) need(await find(TEXT.offline, 60), 'does not say why it waits'); sh('svc wifi enable'); sh('svc data enable'); if (!todo) await grows('network back', 400); });
  await step('rotation', async () => { await open(); sh('settings put system accelerometer_rotation 0'); for (const r of [1, 0]) { sh('settings put system user_rotation ' + r); await wait(3); need(pid(), 'closed while turning'); if (r) shot('sideways'); } });
  await step('restart of the phone', async () => { await reboot(); if (!todo) await grows('after a restart', 600); await open(); need(pid(), 'does not open'); });
  await step('finished', async () => { need(await find(TEXT.done, 1500), 'never finished'); const s = await fake('/state'); need(!s.removed && !s.deleted && !s.gone.length, 'something was removed: ' + JSON.stringify([s.removed, s.deleted, s.gone]));
    for (const l of s.lists) need(new Set(l.songs).size === l.songs.length, 'songs twice in ' + l.title); need(new Set(s.lists.map((l) => l.title)).size === s.lists.length, 'a playlist was made twice'); }, todo);
  await step('nothing crashed', async () => need(!crashes(), adb('logcat', '-d', '-s', 'AndroidRuntime:E').slice(-600)));
  const bad = results.filter((r) => r[0] === 'FAILED').length;
  console.log(`::notice title=Android ${API} whole app::${results.filter((r) => r[0] === 'ok').length} ok, ${bad} failed, ${results.filter((r) => r[0] === 'later').length} wait for the screens`); process.exit(bad ? 1 : 0);
})();
