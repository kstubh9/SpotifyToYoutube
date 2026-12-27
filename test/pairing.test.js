/* node --test pairing.test.js      All songs and artists are made up. */
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const P = require('../src/pairing.js');
const { describe, compare, describeName, compareNames } = P._internals;

// ---------- helpers
let uid = 0;
const sp = (title, artists, sec, extra) => Object.assign({ id: 's' + ++uid, title, artists: [].concat(artists), durationMs: sec ? sec * 1000 : null }, extra);
const yt = (title, artists, sec, extra) => Object.assign({ videoId: 'v' + ++uid, title, artists: [].concat(artists).map((name) => ({ name })), duration_seconds: sec || null, videoType: 'MUSIC_VIDEO_TYPE_ATV', isAvailable: true }, extra);
const SP = (id, name, tracks, extra) => Object.assign({ id, name, tracks }, extra);
const YT = (id, title, tracks, extra) => Object.assign({ playlistId: id, title, owned: true, tracks }, extra);
const songs = (artist, from, to) => Array.from({ length: to - from }, (_, i) => ['Tune Number ' + (from + i), artist, 180 + ((from + i) % 60)]);
const S = (l) => l.map((x) => sp(...x)), Y = (l) => l.map((x) => yt(...x));
const same = (a, b) => compare(describe(a), describe(b));
const names = (a, b) => compareNames(describeName(a), describeName(b));
const where = (r, id) => ['auto', 'review', 'create'].filter((k) => r[k].some((x) => x.spotify.id === id)).join('+');
const get = (r, k, id) => r[k].find((x) => x.spotify.id === id);

// ---------- names
test('names that are the same apart from decoration', () => {
  for (const [a, b] of [['Gym', 'gym songs 💪'], ['Road Trip', 'roadtrip 🚗'], ['trip road', 'ROAD  TRIP!!'], ['Chill²', 'chill 2'], ['Chill 2️⃣', 'Chill II'], ['Chill Vol. 2', 'chill 2'],
    ['Chill', 'Chill 1'], ["Summer '23", 'Summer 2023'], ['Hip-Hop', 'hip hop mix'], ['R&B', 'rnb vibes'], ['Café Azul', 'cafe azul'], ['Workout', 'Gym'], ['運動', '運動歌單'], ['운동 노래', '운동노래'],
    ['Тренировка', 'тренировка 💪'], ['हिन्दी गाने', 'हिन्दी'], ['أغاني حزينة', 'حزينة'], ['💪', '💪💪'], ['ＧＹＭ', 'gym'], ['Best of 2019', '2019'], ['1990s Rock', '90s rock']]) {
    assert.equal(names(a, b).level, 'same', a + ' / ' + b);
    assert.equal(names(b, a).level, 'same', b + ' / ' + a);
  }
});
test('names that look alike but are not the same list', () => {
  for (const [a, b] of [['Chill', 'Chill 2'], ['Chill 2', 'Chill 3'], ['Summer 2023', 'Summer 2024'], ['My Playlist #1', 'My Playlist #2'], ['80s Rock', '90s Rock'], ['Top 50', 'Top 100']]) assert.equal(names(a, b).clash, true, a + ' / ' + b);
  for (const [a, b] of [['Sad songs', 'Happy songs'], ['June 2024', 'July 2024'], ['💪', 'Gym'], ['Songs', 'Music'], ['', 'Gym'], ['音楽', '運動']]) assert.equal(names(a, b).level, 'different', a + ' / ' + b);
  assert.equal(names('Gym 2024', 'Gym').level, 'related');
  assert.equal(names('My Playlist', 'my playlist').generic, true);
});

// ---------- song identity
test('one song under different labels', () => {
  const base = sp('Paper Lanterns', 'Velvet Harbor', 200);
  for (const v of [yt('Paper Lanterns', 'Velvet Harbor', 201), yt('Paper Lanterns (2011 Remaster)', 'Velvet Harbor', 203), yt('Paper Lanterns - Remastered 2011', 'Velvet Harbor', 200),
    yt('Paper Lanterns (feat. Orla Finch)', 'Velvet Harbor', 200), yt('Paper Lanterns ft. Orla Finch', ['Velvet Harbor', 'Orla Finch'], 200), yt('PAPER LANTERNS', 'The Velvet Harbor', 199),
    yt('Paper Lanterns (Official Video)', 'Velvet Harbor', 245, { videoType: 'MUSIC_VIDEO_TYPE_OMV' }), yt('Velvet Harbor - Paper Lanterns (Official Music Video) [HD]', 'Velvet Harbor', 230, { videoType: 'MUSIC_VIDEO_TYPE_OMV' }),
    yt('Velvet Harbor - Paper Lanterns [Lyrics]', 'some uploader', 201, { videoType: 'MUSIC_VIDEO_TYPE_UGC' }), yt('Paper Lanterns', 'Velvet Harbor - Topic', 200), yt('Paper Lanterns', 'VelvetHarborVEVO', 210, { videoType: 'MUSIC_VIDEO_TYPE_OMV' }),
    yt('Paper Lanterns', 'Velvet Harbor & Orla Finch', 200), yt('Paper Lantern', 'Velvet Harbor', 200)]) assert.equal(same(base, v), 'same', v.title + ' / ' + v.artists.map((a) => a.name));
});
test('other versions and other songs stay apart', () => {
  const base = sp('Paper Lanterns', 'Velvet Harbor', 200);
  for (const v of ['Paper Lanterns (Live)', 'Paper Lanterns - Live at Northgate Hall', 'Paper Lanterns (Kitefall Remix)', 'Paper Lanterns (Acoustic)', 'Paper Lanterns (Instrumental)', 'Paper Lanterns (Karaoke Version)', 'Paper Lanterns (Sped Up)',
    'Paper Lanterns - Slowed + Reverb', 'Paper Lanterns (Extended Mix)', "Paper Lanterns (Harbor's Version)", 'Paper Lanterns (Demo)', 'Paper Lanterns, Pt. 2', 'Paper Lanterns (Part 2)', 'Lanterns']) assert.notEqual(same(base, yt(v, 'Velvet Harbor', 200)), 'same', v);
  assert.equal(same(base, yt('Paper Lanterns', 'Somebody Else', 200)), 'different');
  assert.equal(same(sp('Glow (Kitefall Remix)', 'Nim', 200), yt('Glow (Mossback Remix)', 'Nim', 200)), 'different');
  assert.equal(same(sp('Glow - Kitefall Remix', ['Nim', 'Kitefall'], 200), yt('Glow (Kitefall Remix)', 'Nim', 201)), 'same');
  assert.equal(same(sp('Glow - Live at Northgate', 'Nim', 200), yt('Glow (Live from Southpier)', 'Nim', 200)), 'different');
  assert.equal(same(sp('Glow (Part 1)', 'Nim', 200), yt('Glow (Part 2)', 'Nim', 201)), 'different');
  assert.equal(same(sp('Glow, Pt. II', 'Nim', 200), yt('Glow (Part 2)', 'Nim', 201)), 'same');
});
test('"live" as an ordinary word is not a version label', () => {
  assert.equal(same(sp('Live Wire Heart', 'Nim', 200), yt('Live Wire Heart', 'Nim', 200)), 'same');
  assert.equal(describe(sp('Live Wire Heart', 'Nim')).kinds.size, 0);
});
test('length decides doubtful cases', () => {
  assert.equal(same(sp('Glow', 'Nim', 200), yt('Glow', 'Nim', 420)), 'maybe');                      // single vs album cut
  assert.equal(same(sp('Glow', 'Nim', 200), yt('Glow', 'Nim', 420, { videoType: 'MUSIC_VIDEO_TYPE_OMV' })), 'same');
  assert.equal(same(sp('Intro', 'Nim', 60), yt('Intro', 'Nim', 95)), 'different');                  // two albums, two intros
  assert.equal(same(sp('Intro', 'Nim', 60), yt('Intro', 'Nim', 61)), 'same');
});
test('non-Latin and symbol titles', () => {
  assert.equal(same(sp('灯りの道', '青い港', 200), yt('灯りの道', '青い港', 200)), 'same');
  assert.equal(same(sp('がまん', '青い港', 200), yt('かまん', '青い港', 240)), 'different');            // voicing marks matter
  assert.equal(same(sp('Огонёк', 'Мира', 200), yt('Огонек', 'Мира', 200)), 'same');
  assert.equal(same(sp('?', 'Nim', 200), yt('?', 'Nim', 200)), 'same');
  assert.equal(same(sp('?', 'Nim', 200), yt('!', 'Nim', 200)), 'different');
});

// ---------- pairing
test('similar name + common songs: automatic; the rest: created', () => {
  const r = P.pairPlaylists(
    [SP('a', 'Gym', S(songs('Nim', 0, 30))), SP('b', 'Dinner Jazz', S(songs('Orla', 100, 120)))],
    [YT('PL1', 'gym songs 💪', Y(songs('Nim', 10, 25)))]);
  assert.equal(where(r, 'a'), 'auto'); assert.equal(get(r, 'auto', 'a').ytm.playlistId, 'PL1');
  assert.equal(where(r, 'b'), 'create'); assert.equal(get(r, 'create', 'b').title, 'Dinner Jazz');
});
test('similar kinds of songs with no identical song: artists are enough when the name fits', () => {
  const r = P.pairPlaylists([SP('a', 'Gym', S([...songs('Nim', 0, 10), ...songs('Kitefall', 20, 30)])), SP('z', 'Calm', S(songs('Orla', 0, 10)))],
    [YT('PL1', 'GYM 🔥', Y([...songs('Nim', 50, 60), ...songs('Kitefall', 70, 80)]))]);
  assert.equal(where(r, 'a'), 'auto');
});
test('same name, nothing in common: one tap, merge suggested', () => {
  const r = P.pairPlaylists([SP('a', 'Chill', S(songs('Nim', 0, 20)))], [YT('PL1', 'chill', Y(songs('Orla', 100, 120)))]);
  assert.equal(where(r, 'a'), 'review'); assert.equal(get(r, 'review', 'a').suggested, 'merge');
});
test('the "Chill" vs "Chill 2" trap', () => {
  const r = P.pairPlaylists([SP('a', 'Chill', S(songs('Nim', 0, 20))), SP('b', 'Chill 2', S(songs('Nim', 30, 50)))],
    [YT('PL2', 'chill 2 🌙', Y(songs('Nim', 30, 40))), YT('PL1', 'chill', Y(songs('Nim', 0, 10)))]);
  assert.equal(get(r, 'auto', 'a').ytm.playlistId, 'PL1'); assert.equal(get(r, 'auto', 'b').ytm.playlistId, 'PL2');
  const only = P.pairPlaylists([SP('b', 'Chill 2', S(songs('Nim', 30, 50)))], [YT('PL1', 'Chill', Y(songs('Nim', 0, 28)))]);
  assert.equal(where(only, 'b'), 'create');                                                       // a sequel shares artists, that is not enough
  const years = P.pairPlaylists([SP('b', 'Summer 2024', S(songs('Nim', 0, 20)))], [YT('PL1', 'Summer 2023', Y(songs('Nim', 18, 40)))]);
  assert.equal(where(years, 'b'), 'create');
});
test('year on one side needs real overlap', () => {
  const r = (n) => where(P.pairPlaylists([SP('a', 'Gym 2024', S(songs('Nim', 0, 20)))], [YT('PL1', 'Gym', Y(songs('Nim', n, n + 20)))]), 'a');
  assert.equal(r(5), 'auto'); assert.equal(r(40), 'review');
});
test('half-similar names with a little overlap: ask, but default to a new playlist', () => {
  const r = P.pairPlaylists([SP('a', 'Old Rock', S([...songs('Nim', 0, 3), ...songs('Orla', 100, 130)]))], [YT('PL1', 'New Rock', Y([...songs('Nim', 0, 3), ...songs('Kite', 200, 226)]))]);
  assert.equal(get(r, 'review', 'a').suggested, 'create');
});
test('a small playlist swallowed by a huge one is not merged into it', () => {
  const r = P.pairPlaylists([SP('a', 'Gym', S(songs('Nim', 0, 20)))], [YT('PL1', 'Everything', Y(songs('Nim', 0, 900)))]);
  assert.equal(where(r, 'a'), 'create');
});
test('same songs under another name: ask', () => {
  const r = P.pairPlaylists([SP('a', 'Night drive', S(songs('Nim', 0, 20)))], [YT('PL1', 'coche', Y(songs('Nim', 0, 18)))]);
  assert.equal(where(r, 'a'), 'review'); assert.equal(get(r, 'review', 'a').suggested, 'merge');
});
test('default names ("My Playlist #1") prove nothing', () => {
  const r = P.pairPlaylists([SP('a', 'My Playlist #1', S(songs('Nim', 0, 20)))], [YT('PL1', 'My Playlist #1', Y(songs('Orla', 100, 120)))]);
  assert.notEqual(where(r, 'a'), 'auto'); assert.equal(get(r, 'review', 'a').suggested, 'create');
});
test('many Spotify lists, one YTM list', () => {
  const r = P.pairPlaylists([SP('a', 'Gym', S(songs('Nim', 0, 20))), SP('b', 'GYM 💪', S(songs('Nim', 5, 30))), SP('c', 'Gym 2', S(songs('Nim', 60, 80)))], [YT('PL1', 'gym', Y(songs('Nim', 0, 15)))]);
  assert.equal(r.auto.length, 1);
  const rest = get(r, 'review', r.auto[0].spotify.id === 'a' ? 'b' : 'a');
  assert.equal(rest.suggested, 'merge'); assert.ok(rest.candidates[0].alsoUsedBy);
  assert.equal(where(r, 'c'), 'create');
  const work = P.applyDecisions(r); assert.equal(work.length, 2);
  const pair = work.find((w) => w.ytm); assert.equal(pair.sources.length, 2);
  const plan = P.planAdditions(pair); assert.equal(plan.toAdd.length, 15); assert.equal(plan.duplicatesInSource.length, 15);
});
test('one Spotify list, two equally good YTM lists: ask', () => {
  const r = P.pairPlaylists([SP('a', 'Gym', S(songs('Nim', 0, 20)))], [YT('PL1', 'gym songs', Y(songs('Nim', 0, 10))), YT('PL2', 'gym 💪', Y(songs('Nim', 10, 20)))]);
  assert.equal(where(r, 'a'), 'review'); assert.equal(get(r, 'review', 'a').candidates.length, 2);
});
test('only editable playlists are targets', () => {
  const t = Y(songs('Nim', 0, 20));
  const r = P.pairPlaylists([SP('a', 'Gym', S(songs('Nim', 0, 20)))], [YT('PL9', 'Gym', t, { owned: false }), YT('LM', 'Gym', t), YT('OLAK5uy_x', 'Gym', t), { playlistId: 'PL8', title: 'Gym', tracks: t }]);
  assert.equal(where(r, 'a'), 'create'); assert.match(get(r, 'create', 'a').note, /someone else/);
  assert.equal(P.planAdditions({ spotify: SP('a', 'Gym', S(songs('Nim', 0, 2))), ytm: YT('PL9', 'Gym', t, { owned: false }) }).blocked, 'target-not-editable');
});
test('liked songs, empty lists, titles YTM rejects', () => {
  const r = P.pairPlaylists([SP('liked', 'Liked Songs', S(songs('Nim', 0, 5)), { kind: 'liked' }), SP('e', 'Later', []), SP('x', '<3 songs <3', [])], [YT('LM', 'Liked Music', Y(songs('Nim', 0, 5))), YT('PL1', 'later', [])]);
  assert.equal(get(r, 'create', 'liked').title, 'Liked Songs (Spotify)'); assert.equal(get(r, 'create', 'liked').note, undefined);
  assert.equal(where(r, 'e'), 'auto');
  assert.doesNotMatch(get(r, 'create', 'x').title, /[<>]/);
  assert.equal(Array.from(P.titleForCreate({ name: '🎧'.repeat(400) })).length, 150);
});
test('links and markers beat guessing; a deleted target is reported', () => {
  const lists = [YT('PL1', 'Gym', Y(songs('Nim', 0, 20))), YT('PL2', 'renamed by me', Y(songs('Orla', 0, 5)))];
  const a = SP('a', 'Gym', S(songs('Nim', 0, 20)));
  assert.equal(P.pairPlaylists([a], lists, { links: { a: 'VLPL2' } }).auto[0].ytm.playlistId, 'PL2');
  lists[1].description = P.markerFor(a);
  assert.equal(P.pairPlaylists([a], lists).auto[0].ytm.playlistId, 'PL2');
  const gone = P.pairPlaylists([SP('q', 'Quiet', S(songs('Kite', 0, 9)))], lists, { links: { q: 'PLgone' } });
  assert.match(get(gone, 'create', 'q').note, /no longer there/);
});
test('a playlist we made for one Spotify list is not offered to its namesake', () => {
  const twin = S(songs('Nim', 0, 20)), r = P.pairPlaylists([SP('a', 'Gym', twin), SP('b', 'Gym', S(songs('Nim', 0, 20)))], [YT('PL5', 'Gym', Y(songs('Nim', 0, 20)), { description: P.markerFor({ id: 'a' }) })]);
  assert.equal(where(r, 'a'), 'auto'); assert.equal(where(r, 'b'), 'create');
});
test('frozen choices survive a restart', () => {
  const lists = [YT('PL1', 'chill', Y(songs('Orla', 100, 120))), YT('PL2', 'gym', Y(songs('Nim', 0, 20)))], L = P.newLedger();
  const mine = [SP('a', 'Chill', S(songs('Nim', 0, 20))), SP('b', 'Gym', S(songs('Nim', 0, 20))), SP('c', 'Kite', [])];
  P.freeze(L, P.pairPlaylists(mine, lists), { b: 'create', c: 'skip' });
  const r = P.pairPlaylists(mine, lists, { links: L.links });
  assert.equal(where(r, 'a'), 'auto'); assert.equal(where(r, 'b'), 'create'); assert.deepEqual(r.skipped.map((x) => x.id), ['c']); assert.equal(r.review.length, 0);
});
test('decisions', () => {
  const lists = [YT('PL1', 'chill', Y(songs('Orla', 100, 120))), YT('PL7', 'other', [])];
  const r = P.pairPlaylists([SP('a', 'Chill', S(songs('Nim', 0, 20)))], lists);
  assert.equal(P.applyDecisions(r)[0].ytm.playlistId, 'PL1');
  assert.equal(P.applyDecisions(r, { a: 'create' })[0].ytm, null);
  assert.equal(P.applyDecisions(r, { a: 'PL7' }, lists)[0].ytm.playlistId, 'PL7');
  assert.equal(P.applyDecisions(r, { a: 'skip' }).length, 0);
  assert.throws(() => P.applyDecisions(r, { a: 'PLnope' }));
});

// ---------- planning
test('plan: buckets, order, reports', () => {
  const first = sp('Glow', 'Nim', 200);
  const src = [first, sp('Paper Lanterns', 'Velvet Harbor', 200), sp('Glow - Remastered', 'Nim', 201), first, { type: 'episode', id: 'e', title: 'Talk', artists: [] }, null, sp('Glow (Live)', 'Nim', 200), sp('Zeta', 'Nim', 100), sp('Alpha', 'Nim', 100)];
  const have = [yt('Velvet Harbor - Paper Lanterns (Official Video)', 'Velvet Harbor', 240, { videoType: 'MUSIC_VIDEO_TYPE_OMV' }), yt('Old One', 'Kite', 100), yt('Old One', 'Kite', 100)];
  const plan = P.planAdditions({ spotify: SP('a', 'x', src), ytm: YT('PL1', 'x', have) });
  assert.deepEqual(plan.toAdd.map((x) => x.track.title), ['Glow', 'Glow (Live)', 'Zeta', 'Alpha']);
  assert.equal(plan.alreadyThere.length, 1); assert.equal(plan.duplicatesInSource.length, 2);
  assert.deepEqual(plan.cannotAdd.map((x) => x.reason), ['podcast', 'no-details']); assert.equal(plan.duplicatesInTarget.length, 1);
});
test('plan: a partly read playlist is refused, not guessed at', () => {
  const s = SP('a', 'x', S(songs('Nim', 0, 200)));
  assert.equal(P.planAdditions({ spotify: s, ytm: YT('PL1', 'x', Y(songs('Nim', 0, 100)), { trackCount: 200 }) }).blocked, 'target-incomplete');
  assert.equal(P.planAdditions({ spotify: s, ytm: YT('PL1', 'x', Y(songs('Nim', 0, 100)), { complete: false }) }).blocked, 'target-incomplete');
  assert.equal(P.planAdditions({ spotify: s, ytm: YT('PL1', 'x', undefined) }).blocked, 'target-not-read');
  assert.equal(P.planAdditions({ spotify: s, ytm: YT('PL1', 'x', Y(songs('Nim', 0, 199)), { trackCount: 200 }) }).blocked, null);
  assert.throws(() => P.createSession({ ytm: YT('PL1', 'x', [], { complete: false }) }));
});
test('plan: size limit, greyed-out songs', () => {
  const plan = P.planAdditions({ spotify: SP('a', 'x', S(songs('Nim', 0, 30))), ytm: null }, { maxSize: 20 });
  assert.equal(plan.toAdd.length, 20); assert.equal(plan.overflow.length, 10);
  const grey = yt('Glow', 'Nim', 200, { isAvailable: false }), pair = { spotify: SP('a', 'x', [sp('Glow', 'Nim', 200)]), ytm: YT('PL1', 'x', [grey]) };
  assert.equal(P.planAdditions(pair).toAdd.length, 1);
  assert.equal(P.createSession(pair).offer(pair.spotify.tracks[0], { ...grey, isAvailable: true }).reason, 'unavailable-in-playlist');
});
test('after search: same video, other upload of the same song, two tracks to one video', () => {
  const pair = { ytm: YT('PL1', 'x', [yt('Aoi Minato', 'Blue Port', 200, { videoId: 'V1' }), yt('Glow', 'Nim', 200, { videoId: 'V2' })]) }, s = P.createSession(pair);
  assert.equal(s.offer(sp('青い港', '港', 200), yt('Aoi Minato', 'Blue Port', 200, { videoId: 'V1' })).reason, 'already-there');
  assert.equal(s.offer(sp('Glow', 'Nim', 400), yt('Glow (Official Audio)', 'Nim', 201, { videoId: 'V3' })).reason, 'already-there');
  const hit = yt('Zeta', 'Nim', 100, { videoId: 'V4' });
  assert.equal(s.offer(sp('Zeta', 'Nim', 100), hit).action, 'add'); assert.equal(s.offer(sp('Zeta (Album Cut)', 'Nim', 150), hit).action, 'skip');
  assert.equal(s.offer(sp('Nope', 'Nim', 100), null).reason, 'no-match');
});
test('the videoId alone is enough when the listing shows another title', () => {
  const s = P.createSession({ ytm: YT('PL1', 'x', [yt('Path of Lights', 'Blue Port', 200, { videoId: 'V1' })]) });
  assert.equal(s.offer(sp('灯りの道', '青い港', 200), yt('灯りの道', '青い港', 200, { videoId: 'V1' })).reason, 'already-there');
});
test('recover: only what is really missing is sent again', () => {
  const L = P.newLedger();
  P.begin(L, 'PL1', ['V1', 'V2', 'V3', 'V3']);
  assert.throws(() => P.begin(L, 'PL1', ['V9']));
  assert.deepEqual(P.recover(L, 'PL1', ['old', 'V1']), ['V2', 'V3']);
  assert.deepEqual(P.recover(L, 'PL1', ['old', 'V1']), []);
  P.begin(L, 'PL1', ['V2']); P.commit(L, 'PL1');
  assert.deepEqual(P.verify(L, 'PL1', ['old', 'V1']), ['V2']);                                     // accepted by YTM, never appeared
});
test('a song the person took out of YTM again is not put back', () => {
  const L = P.newLedger(), t = sp('Glow', 'Nim', 200), pair = (tr) => ({ spotify: SP('a', 'x', [t]), ytm: YT('PL1', 'x', tr) });
  const hit = yt('Glow', 'Nim', 200, { videoId: 'V1' });
  P.remember(L, 'PL1', t, hit, { action: 'add', videoId: 'V1' }); P.begin(L, 'PL1', ['V1']); P.commit(L, 'PL1');
  assert.equal(P.planAdditions(pair([]), { ledger: L }).toAdd.length, 1);                          // not verified yet: could be a lost write
  P.verify(L, 'PL1', ['V1']);
  assert.equal(P.planAdditions(pair([]), { ledger: L }).removedByUser.length, 1);
});
test('a song looked up once is not searched for again in another playlist', () => {
  const L = P.newLedger(), t = sp('灯りの道', '青い港', 200), hit = yt('Path of Lights', 'Blue Port', 200, { videoId: 'V1' });
  P.remember(L, 'PL1', t, hit, { action: 'add', videoId: 'V1' });
  const other = (tr) => P.planAdditions({ spotify: SP('b', 'y', [t]), ytm: YT('PL2', 'y', tr) }, { ledger: L });
  assert.equal(other([]).toAdd[0].hit.videoId, 'V1');
  assert.equal(other([yt('Path of Lights (Official Video)', 'Blue Port', 230, { videoType: 'MUSIC_VIDEO_TYPE_OMV' })]).alreadyThere.length, 1);
});
test('another matcher can be plugged in', () => {
  const identity = P.makeIdentity({ describe: (t) => t.title.toLowerCase(), compare: (a, b) => (a === b ? 'same' : 'different'), keys: (r) => [r], artist: () => '' });
  const plan = P.planAdditions({ spotify: SP('a', 'x', [sp('A', 'x'), sp('B', 'x')]), ytm: YT('PL1', 'x', [yt('a', 'completely else')]) }, { identity });
  assert.deepEqual(plan.toAdd.map((x) => x.track.title), ['B']);
});

// ---------- random simulation of the whole job
function rng(seed) { let a = seed >>> 0; return () => { a = (a + 0x6d2b79f5) | 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; }

function world(seed) {
  const R = rng(seed), pick = (a) => a[Math.floor(R() * a.length)], int = (n) => Math.floor(R() * n);
  const A = ['Nim', 'Orla Finch', 'The Kitefalls', 'Мира', '青い港', 'Mossback & Co'], W = ['Glow', 'Paper', 'River', 'Intro', 'Огонь', '灯り', 'Zeta', '?', 'Slow Burn', 'Neon'];
  const V = ['', '', '', '', ' (Live)', ' (Acoustic)', ' - Kitefall Remix', ', Pt. 2'];
  const catalog = Array.from({ length: 90 }, (_, i) => ({ i, title: pick(W) + ' ' + (R() < 0.7 ? pick(W) + ' ' + int(40) : ''), ver: pick(V), artist: pick(A), sec: 90 + int(300), local: R() < 0.08 }));
  // Each song exists as several YTM videos. `local` songs are listed on YTM under an unrelated (translated) title.
  const upload = (c, k) => { const base = c.local ? 'Translated ' + c.i : c.title.trim();
    return { videoId: 'c' + c.i + 'k' + k, title: [base + c.ver, c.artist + ' - ' + base + c.ver + ' (Official Video)', base + c.ver + ' (Remastered 2012)'][k], artists: [{ name: c.artist }], duration_seconds: c.sec + (k === 1 ? 25 : k), videoType: k === 1 ? 'MUSIC_VIDEO_TYPE_OMV' : 'MUSIC_VIDEO_TYPE_ATV', isAvailable: true }; };
  const sRow = (c) => ({ id: 'S' + c.i + (R() < 0.2 ? 'x' : ''), c, title: c.title.trim() + c.ver + (R() < 0.15 ? ' - 2012 Remaster' : ''), artists: [c.artist], durationMs: c.sec * 1000 + int(1500) });
  const N = ['Gym', 'gym songs 💪', 'Chill', 'Chill 2', 'Summer 2023', 'Summer 2024', '運動', 'My Playlist #1', 'Rock', '90s rock', '🌙', 'Late drive'];
  const spotify = Array.from({ length: 1 + int(7) }, (_, i) => ({ id: 'P' + i, name: pick(N), tracks: Array.from({ length: int(30) }, () => (R() < 0.03 ? null : sRow(pick(catalog)))) }));
  const ytm = Array.from({ length: int(6) }, (_, i) => ({ playlistId: 'PL' + i, title: pick(N), owned: R() < 0.85, description: '', tracks: Array.from({ length: int(30) }, () => Object.assign(upload(pick(catalog), int(3)), R() < 0.05 ? { isAvailable: false } : {})) }));
  return { R, int, spotify, ytm, upload };
}
/** Runs the job like the app would. crash(): true = the process dies here. The server applies a batch, or half-tells us about it. */
function runJob(w, L, { crash = () => false, search }) {
  const lists = () => w.ytm.map((p) => ({ ...p, tracks: p.tracks.slice(), complete: true }));
  const pairing = P.pairPlaylists(w.spotify, lists(), { links: L.links });
  assert.equal(pairing.auto.length + pairing.review.length + pairing.create.length, w.spotify.length, 'every playlist lands once');
  P.freeze(L, pairing);
  let added = 0, created = 0, searches = 0, greyed = 0;
  for (const pair of P.applyDecisions(pairing)) {
    if (!pair.ytm) {
      const p = { playlistId: 'NEW' + w.ytm.length, title: pair.title, owned: true, description: pair.description, tracks: [] };
      w.ytm.push(p); created++;
      if (crash()) return null;                                                                   // created, but we never wrote it down
      pair.ytm = { ...p, tracks: [], complete: true };
    }
    const id = pair.ytm.playlistId, live = w.ytm.find((p) => p.playlistId === id);
    for (const s of pair.sources) P.link(L, s.id, id);
    P.recover(L, id, live.tracks.map((t) => t.videoId));
    const plan = P.planAdditions(pair, { ledger: L }), total = pair.sources.reduce((n, s) => n + s.tracks.length, 0);
    assert.equal(plan.toAdd.length + plan.alreadyThere.length + plan.duplicatesInSource.length + plan.cannotAdd.length + plan.removedByUser.length + plan.overflow.length, total, 'no song is lost from the report');
    assert.ok(plan.toAdd.every((x, i, a) => !i || a[i - 1].position < x.position), 'Spotify order');
    const session = P.createSession(pair), go = [];
    for (const item of plan.toAdd) { if (!item.hit) searches++; const hit = item.hit || search(item.track), a = session.offer(item.track, hit); P.remember(L, id, item.track, hit, a); if (a.reason === 'unavailable-in-playlist') greyed++; if (a.action === 'add') go.push(hit); if (crash()) return null; }
    for (let i = 0; i < go.length; i += 7) {
      const batch = go.slice(i, i + 7);
      P.begin(L, id, batch.map((h) => h.videoId));
      if (crash()) return null;                                                                   // written down, never sent
      live.tracks.push(...batch); added += batch.length;
      if (crash()) return null;                                                                   // sent, answer lost
      P.commit(L, id);
    }
    assert.deepEqual(P.verify(L, id, live.tracks.map((t) => t.videoId)), []);
  }
  return { added, created, searches, greyed };
}
const snapshot = (w) => new Map(w.ytm.map((p) => [p.playlistId, p.tracks.map((t) => t.videoId)]));
function onlyAppended(before, w) { for (const [id, ids] of before) { const now = w.ytm.find((p) => p.playlistId === id); assert.ok(now); assert.deepEqual(now.tracks.slice(0, ids.length).map((t) => t.videoId), ids, 'existing songs untouched and in place'); } }
function noNewDuplicates(before, w) {
  for (const p of w.ytm) {
    const old = new Set(before.get(p.playlistId) || []), fresh = p.tracks.slice((before.get(p.playlistId) || []).length).map((t) => t.videoId);
    assert.equal(new Set(fresh).size, fresh.length); for (const v of fresh) assert.ok(!old.has(v));
  }
}

test('random worlds: never removes, never duplicates, second run adds nothing (400 worlds)', () => {
  let moved = 0;
  for (let seed = 1; seed <= 400; seed++) {
    const w = world(seed), before = snapshot(w), L = P.newLedger();
    const steady = (t) => (t.c.i % 17 === 0 ? null : w.upload(t.c, t.c.i % 3));                    // always finds the same video
    const one = runJob(w, L, { search: steady }); moved += one.added;
    onlyAppended(before, w); noNewDuplicates(before, w);
    const mid = snapshot(w), two = runJob(w, L, { search: steady });
    assert.ok(two.searches <= one.searches * 0.2 + 5, 'the second run hardly searches');
    assert.deepEqual({ added: two.added, created: two.created }, { added: 0, created: 0 }, 'seed ' + seed);
    const three = runJob(w, P.newLedger(), { search: steady });                                   // app data wiped: rebuilt from markers and content
    assert.equal(three.created, 0, 'no second copy of a playlist, seed ' + seed); assert.deepEqual([three.added, seed], [0, seed]);
    onlyAppended(mid, w);
  }
  assert.ok(moved > 5000, 'the simulation really moves songs: ' + moved);
});
test('random worlds: search answers differently every time, ledger kept', () => {
  for (let seed = 1; seed <= 200; seed++) {
    const w = world(seed + 5000), before = snapshot(w), L = P.newLedger(), moody = (t) => w.upload(t.c, w.int(3));
    const one = runJob(w, L, { search: moody }), two = runJob(w, L, { search: moody });
    // The one allowed exception: run 1 only found the greyed-out copy that is already in the playlist, run 2 finds a playable one.
    assert.ok(two.added <= one.greyed, 'seed ' + seed); assert.equal(two.created, 0); onlyAppended(before, w); noNewDuplicates(before, w);
  }
});
test('random worlds: killed at random points, restarted until done = same result as one clean run', () => {
  for (let seed = 1; seed <= 200; seed++) {
    const clean = world(seed + 9000), broken = world(seed + 9000), R = rng(seed), before = snapshot(broken);
    const find = (w) => (t) => w.upload(t.c, t.c.i % 3);
    runJob(clean, P.newLedger(), { search: find(clean) });
    let L = P.newLedger(), done = null, tries = 0;
    while (!done && tries++ < 500) { done = runJob(broken, L, { search: find(broken), crash: () => R() < 0.02 }); L = JSON.parse(JSON.stringify(L)); }
    assert.ok(done); onlyAppended(before, broken); noNewDuplicates(before, broken);
    assert.equal(broken.ytm.length, clean.ytm.length, 'same number of playlists, seed ' + seed);
    const sizes = (w) => w.ytm.map((p) => p.tracks.length).sort((a, b) => a - b);
    assert.deepEqual(sizes(broken), sizes(clean), 'seed ' + seed);
  }
});
test('nothing in the module can remove, and inputs are not modified', () => {
  const src = require('node:fs').readFileSync(require.resolve('../src/pairing.js'), 'utf8');
  assert.doesNotMatch(src, /ACTION_|playlist\/delete|fetch\(|XMLHttpRequest/);
  const a = SP('a', 'Gym', S(songs('Nim', 0, 9))), y = YT('PL1', 'gym', Y(songs('Nim', 4, 9))), copy = JSON.stringify([a, y]);
  P.planAdditions(P.applyDecisions(P.pairPlaylists([a], [y]))[0]); assert.equal(JSON.stringify([a, y]), copy);
});
