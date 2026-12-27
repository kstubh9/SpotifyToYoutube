'use strict';
/* Uses the whole app like a person would: finds things by their visible text, taps them, takes a picture at every step (shots/).
 * node test/phone/whole-app.js <api> <scenario>    needs a running phone (adb), test/phone/fake-services.js and the apk files
 *   GitHub does this by itself after a push that changes the rig; on a computer with KVM: bash .github/phone-test.sh 34 basic
 *   basic: update, install, sign in, transfer, home button, screen off, rotation, no network, finish, undo
 *   hard:  a long transfer whose process is killed in every way Android has, then a restart of the phone. Measures when requests go on by themselves.
 * APK=<file> PKG=<package> choose another build, such as the minified one. TEXT follows res/values/strings.xml. */
const { execFileSync } = require('node:child_process'), fs = require('node:fs');
const API = process.argv[2] || 'x', KIND = process.argv[3] || 'basic', SDK = parseInt(API, 10), P = process.env.PKG || 'app.cratehop.debug', APK = process.env.APK || 'app-debug.apk', results = [], NAME = `${API}-${KIND}${process.env.PKG ? '-release' : ''}`;
const TEXT = { begin: /^get started$/i, spotify: /^sign in to spotify$/i, ytm: /^sign in to youtube music$/i, google: /^sign in to youtube music$|fake google sign in/i, next: /^(continue|yes, the same)$/i, one: /^keep as one playlist$/i, add: /^add [\d,.]+ songs?$/i, account: /test person/i, allow: /^allow$/i,
  done: /^[\d,.]+ songs? added(,|$)/i, offline: /no internet connection/i, progress: /^see progress$/i, look: /^see details or undo$/i, history: /^activity$/i, transfer: /^copied playlists/i, undoAll: /^undo everything$/i, undo: /^undo( everything)?$/i, undone: /^undone/i };
const wait = (s) => new Promise((r) => setTimeout(r, s * 1000));
const adb = (...a) => { try { return execFileSync('adb', a, { encoding: 'utf8', timeout: 90000, stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 1e8 }); } catch (e) { return String(e.stdout || '') + String(e.stderr || ''); } }, sh = (c) => adb('shell', c);
const fake = (p) => fetch('http://127.0.0.1:8444' + p).then((r) => r.json());
let shotNo = 0;
const shot = (name) => fs.writeFileSync(`shots/${NAME}-${String(++shotNo).padStart(2, '0')}-${name}.png`, execFileSync('adb', ['exec-out', 'screencap', '-p'], { maxBuffer: 1e8, timeout: 60000 }));
const unescape = (s) => s.replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(+n)).replace(/&amp;/g, '&');
function screen() {
  let xml = ''; for (let i = 0; i < 4 && !xml.includes('<node'); i++) { sh('rm -f /sdcard/ui.xml'); sh('uiautomator dump /sdcard/ui.xml'); xml = sh('cat /sdcard/ui.xml 2>/dev/null'); }
  return [...xml.matchAll(/<node ([^>]*)>/g)].map(([, a]) => { const g = (k) => unescape((new RegExp(` ${k}="([^"]*)"`).exec(' ' + a) || [])[1] || ''), b = g('bounds').match(/\d+/g) || [0, 0, 0, 0];
    return { text: g('text') || g('content-desc') || g('hint'), type: g('class'), pkg: g('package'), x: (+b[0] + +b[2]) >> 1, y: (+b[1] + +b[3]) >> 1 }; });
}
async function find(re, seconds = 15) { for (const end = Date.now() + seconds * 1000; ;) { const n = screen().find((x) => re.test(x.text.trim())); if (n || Date.now() > end) return n || null; await wait(1); } }
const tap = (n) => sh(`input tap ${n.x} ${n.y}`);
async function press(re, seconds, scroll) { let n = await find(re, scroll ? 2 : seconds); for (let i = 0; !n && scroll && i < 8; i++) { sh('input swipe 500 1500 500 700 300'); await wait(1); n = await find(re, 1); } if (!n) throw new Error('not on screen: ' + re + '; there is: ' + screen().map((x) => x.text).filter(Boolean).slice(0, 12).join(' | ')); tap(n); await wait(1); }
async function type(page, text) { need(await find(page, 40), 'the page did not open: ' + page); for (let i = 0; ; i++) { const n = screen().find((x) => /EditText/.test(x.type)); if (n) { tap(n); break; } need(i < 10, 'nothing to type in'); await wait(1); } await wait(1); sh(`input text ${text}`); sh('input keyevent 66'); await wait(2); }
const pid = () => sh(`pidof ${P}`).trim(), crashes = () => adb('logcat', '-d', '-s', 'AndroidRuntime:E').split('\n').filter((l) => /FATAL|Process: app\.cratehop/.test(l)).length;
const open = async () => { sh(`am start -W -n ${P}/app.cratehop.MainActivity`); await wait(3); };
const need = (ok, what) => { if (!ok) throw new Error(what); };
async function step(name, f, vital) {
  const t = Date.now(); let problem = '';
  try { await f(); } catch (e) { problem = e.message.slice(0, 300); }
  try { shot(name.replace(/\W+/g, '-')); } catch (e) { console.log('no picture: ' + e.message.slice(0, 80)); }
  results.push([problem ? 'FAILED' : 'ok', name]); console.log(`${problem ? 'FAILED' : 'ok    '} ${name} (${Math.round((Date.now() - t) / 1000)} s) ${problem}`);
  if (problem) console.log(`::error title=Android ${NAME} ${name}::${problem}`);
  if (problem && vital) throw new Error('stopped after: ' + name);
}
async function booted() { for (let i = 0; i < 120 && sh('getprop sys.boot_completed').trim() !== '1'; i++) await wait(2); }
async function reboot() { adb('reboot'); await wait(8); adb('wait-for-device'); await booted(); if (process.env.AFTER_BOOT) execFileSync('bash', [process.env.AFTER_BOOT], { stdio: 'inherit' }); await wait(8); sh('input keyevent 82'); }
const api = async () => (await fake('/state')).api, last = (x) => (x.length ? x[x.length - 1][0] : 0);
/** Seconds until the app talks to YouTube Music again after now, without anybody touching it. The pretend services count the requests. */
async function goesOn(what, seconds, min = 2) {
  const from = Date.now(); for (;;) { const n = (await api()).filter((x) => x[0] > from); if (n.length >= min) { const s = Math.round((n[0][0] - from) / 1000); console.log(`       ${what}: next request after ${s} s`); return s; }
    if (Date.now() > from + seconds * 1000) throw new Error(`${what}: no request for ${seconds} s; ${work()}`); await wait(3); } }
/** How Android runs the work right now. */
function work() {
  const j = sh(`dumpsys jobscheduler ${P}`), jobs = [...j.matchAll(/^ *JOB .*$/gm)].map((m) => m[0].replace(/.*\//, '').trim()), ui = /TransferJob/.test((/Active jobs:[\s\S]*?(?=\n\S|\n\s*\n\s*\n|$)/.exec(j) || [''])[0]), s = sh(`dumpsys activity services ${P}`);
  return `process ${pid() || 'none'}, transfer job ${jobs.some((x) => /TransferJob/.test(x)) ? 'known' : 'none'}${ui ? ' and active' : ''}, service ${/TransferService/.test(s) ? (/isForeground=true/.test(s) ? 'in front' : 'behind') : 'none'}, other jobs ${jobs.filter((x) => !/TransferJob/.test(x)).length}, notification ${new RegExp('pkg=' + P + ' ').test(sh('dumpsys notification --noredact')) ? 'yes' : 'no'}`;
}
const rate = async (name, seconds) => { const from = Date.now(); await wait(seconds); const t = (await api()).filter((x) => x[0] > from).map((x) => x[0]), gaps = t.slice(1).map((x, i) => x - t[i]); console.log(`       ${name}: ${(t.length / seconds * 60).toFixed(1)} requests a minute, longest gap ${Math.max(0, ...gaps) / 1000} s, per 30 s: ${Array.from({ length: Math.ceil(seconds / 30) }, (_, i) => t.filter((x) => x >= from + i * 3e4 && x < from + (i + 1) * 3e4).length).join(' ')}; ${work()}`); need(t.length > 0, name + ': nothing happened'); };
async function signInAndStart() {
  await step('sign in to Spotify', async () => { await press(TEXT.begin); await press(TEXT.spotify); await type(/fake spotify log in/i, '5550100'); await type(/fake spotify code/i, '000000'); need(await find(TEXT.google, 60), 'the app did not go on to YouTube Music'); }, true);
  await step('sign in to YouTube Music', async () => { if (!await find(/fake google sign in/i, 20)) await press(TEXT.ytm); await type(/fake google sign in/i, 'a'); await type(/fake google password/i, 'x'); need(await find(/^continue$/i, 180), 'the playlists do not appear'); }, true);
  await step('plan and start', async () => { for (let i = 0; i < 12 && !await find(TEXT.add, 2); i++) { const one = await find(TEXT.one, 1); if (one) { tap(one); await wait(1); shot('mood'); } await press(TEXT.next, 60); await wait(2); }
    need(await find(TEXT.account, 5), 'the account is not shown before the start'); shot('confirm'); await press(TEXT.add); if (SDK >= 33) { const a = await find(TEXT.allow, 10); if (a) tap(a); } await goesOn('after Start', 60); await wait(5); console.log('       ' + work()); }, true);
}
const safe = (s) => { need(!s.removed && !s.deleted && !s.gone.length, 'something was removed: ' + JSON.stringify([s.removed, s.deleted, s.gone])); for (const l of s.lists) need(new Set(l.songs).size === l.songs.length, 'songs twice in ' + l.title); need(new Set(s.lists.map((l) => l.title)).size === s.lists.length, 'a playlist was made twice'); };
const back = async () => { sh('input keyevent 224'); sh('input keyevent 82'); await open(); };

const scenarios = {
  async basic() {
    if (fs.existsSync('old.apk') && !process.env.PKG) await step('update over an older build', async () => { need(/Success/.test(adb('install', '-r', 'old.apk')), 'the old build does not install'); await open(); need(pid(), 'the old build does not open');
      const r = adb('install', '-r', APK); need(/Success/.test(r), r.trim()); await open(); need(pid(), 'closed after the update'); need(await find(TEXT.begin, 10), 'no welcome screen'); });
    await install(); await signInAndStart();
    await step('home button', async () => { sh('input keyevent 3'); await goesOn('in the background', 60); });
    await step('screen off', async () => { sh('dumpsys battery unplug'); sh('input keyevent 223'); await wait(2); await rate('screen off', 60); sh('cmd deviceidle enable; cmd deviceidle force-idle'); await rate('forced idle', 90); sh('cmd deviceidle unforce'); sh('dumpsys battery reset'); await back(); });
    await step('killed while the screen is off', async () => { sh('input keyevent 223'); const p = pid(); sh('su 0 kill -9 ' + p); await goesOn('kill -9', 1100); need(pid() !== p, 'still the same process'); console.log('       ' + work()); await back(); });
    await step('rotation', async () => { sh('settings put system accelerometer_rotation 0'); for (const r of [1, 0]) { sh('settings put system user_rotation ' + r); await wait(3); need(pid(), 'closed while turning'); if (r) shot('sideways'); } });
    await step('no network', async () => { sh('svc wifi disable'); sh('svc data disable'); const said = await find(TEXT.offline, 60), there = screen().map((x) => x.text).filter(Boolean).slice(0, 12).join(' | '); shot('offline'); sh('svc wifi enable'); sh('svc data enable'); await goesOn('network back', 400); need(said, 'did not say why it waited; there was: ' + there); });
    await step('finished', async () => { await open(); const t = Date.now(); while (Date.now() - t < 1500e3 && !await find(TEXT.done, 10)) { const p = await find(TEXT.progress, 1); if (p) tap(p); await wait(10); } need(await find(TEXT.done, 1), 'never finished; ' + work()); const s = await fake('/state'); safe(s);
      const want = { Gym: 12, 'Road trip': 30, 'Liked Songs (Spotify)': 20, 'Shared mix': 5 }, got = Object.fromEntries(s.lists.map((l) => [l.title, l.songs.length])); console.log('       ' + JSON.stringify(got)); for (const [k, n] of Object.entries(want)) need(got[k] === n, `${k} has ${got[k]} songs instead of ${n}`); });
    await step('swipe between the tabs', async () => { const home = await find(/^go to home$/i, 5); if (home) { tap(home); await wait(2); } const slide = async (x, y) => { sh(`input swipe ${x} 700 ${y} 700 250`); await wait(2); }; need(await find(/^sync now$/i, 10), 'not on Home'); shot('tab-home');
      await slide(950, 150); need(await find(/^your playlists$/i, 5), 'swiping left does not show the playlists'); shot('tab-lists'); await slide(950, 150); need(await find(/^better versions$/i, 5), 'swiping left again does not show the activity'); shot('tab-activity'); sh('cmd uimode night yes'); await wait(3); shot('tab-activity-dark');
      await slide(150, 950); await slide(150, 950); need(await find(/^sync now$/i, 5), 'swiping back does not show Home'); shot('tab-home-dark'); sh('cmd uimode night no'); await wait(3); });
    await step('undo', async () => { if (await find(TEXT.look, 3)) await press(TEXT.look, 3); else { await press(TEXT.history, 10); await press(TEXT.transfer, 10); } await press(TEXT.undoAll, 10, true); shot('undo-question'); await press(TEXT.undo, 10); const t = Date.now(); let s; do { await wait(5); s = await fake('/state'); } while (Date.now() - t < 900e3 && (s.lists.length > 3 || s.lists.find((l) => l.title === 'Gym').songs.length > 5));
      await wait(5); s = await fake('/state'); need(!s.gone.length, 'undo took songs that were there before: ' + s.gone); need(s.lists.length === 3, 'left: ' + s.lists.map((l) => l.title)); console.log(`       took back ${s.removed} songs and ${s.deleted} playlists in ${Math.round((Date.now() - t) / 1000)} s`); });
  },
  async hard() {
    await install(); await signInAndStart(); sh('input keyevent 3'); await wait(5);
    await step('am kill in the background', async () => { const p = pid(); sh('am kill ' + P); await wait(1); console.log(`       process ${p} is now ${pid() || 'gone'} (Android spares a process that is working)`); await goesOn('am kill', 120); });
    await step('killed by Android', async () => { sh(`su 0 kill -9 ${pid()}`); await goesOn('kill -9', 1100); console.log('       ' + work()); await rate('after the kill', 120); });
    await step('crash', async () => { const p = pid(); console.log('       am crash: ' + (sh('am crash ' + P).trim() || 'accepted')); await wait(4); if (pid() === p) { console.log('       that did nothing, so it gets a crash signal'); sh('su 0 kill -11 ' + p); await wait(2); } need(pid() !== p, 'still the same process'); await goesOn('am crash', 1100); console.log('       ' + work()); expectedCrashes++; });
    await step('restart of the phone', async () => { await reboot(); const s = await goesOn('restart, app never opened', 1200); console.log('       ' + work()); await rate('after the restart', 600); console.log(adb('logcat', '-d').split('\n').filter((l) => /WM-(WorkerWrapper|Processor|SystemJob|GreedyS)|cratehop.*(stop|Stop|quota)|TransferJob/.test(l) && !/tiktok/.test(l)).slice(-25).map((l) => '       ' + l.slice(0, 220)).join('\n')); });
    await step('stopped by the person, then opened', async () => { sh('am force-stop ' + P); await wait(5); await open(); await goesOn('opened again', 120); });
    await step('nothing lost or doubled', async () => { const s = await fake('/state'); safe(s); console.log('       ' + JSON.stringify(Object.fromEntries(s.lists.map((l) => [l.title, l.songs.length])))); });
  },
};
let expectedCrashes = 0;
const install = () => step('fresh install', async () => { adb('uninstall', P); const r = adb('install', APK); need(/Success/.test(r), r.trim()); await open(); need(pid(), 'the app closed'); need(await find(TEXT.begin, 15), 'no welcome screen'); }, true);
(async () => {
  adb('uninstall', P); adb('logcat', '-c'); sh('settings put global animator_duration_scale 0'); sh('settings put secure show_ime_with_hard_keyboard 0'); await fake('/session?google=out&spotify=out'); await fake('/reset?liked=' + (KIND === 'hard' ? 1500 : 20));
  try { await scenarios[KIND](); } catch (e) { console.log(e.message + '; there is: ' + screen().map((x) => x.text).filter(Boolean).slice(0, 15).join(' | ')); }
  await step('nothing crashed', async () => need(crashes() <= expectedCrashes * 2, adb('logcat', '-d', '-s', 'AndroidRuntime:E').slice(-900)));
  const bad = results.filter((r) => r[0] === 'FAILED').length;
  if (bad) console.log('== log\n' + adb('logcat', '-d').split('\n').filter((l) => /cratehop|TransferJob|TransferService|WM-|JobScheduler|ForegroundService/.test(l)).slice(-60).map((l) => l.slice(0, 260)).join('\n'));
  console.log(`::notice title=Android ${NAME}::${results.filter((r) => r[0] === 'ok').length} ok, ${bad} failed`); process.exit(bad ? 1 : 0);
})();
