"use strict"
const test = require("node:test"), assert = require("node:assert/strict"), fs = require("node:fs"), path = require("node:path"), crypto = require("node:crypto")
const Y = require("./ytm.js"), F = require("./fixtures")

const VALUES = { INNERTUBE_CONTEXT: { client: { clientName: "WEB_REMIX", clientVersion: "1.20261215.01.00", hl: "de", gl: "DE", visitorData: "ctx-visitor" }, user: { lockedSafetyMode: false } },
  INNERTUBE_CLIENT_VERSION: "1.20261215.01.00", INNERTUBE_CONTEXT_CLIENT_NAME: 67, VISITOR_DATA: "visitor", LOGGED_IN: true, SESSION_INDEX: "1", DATASYNC_ID: "1111||" }
const page = (over = {}) => { const v = Object.assign({}, VALUES, over); return { ytcfg: { get: (k) => v[k] }, set: (k, x) => { v[k] = x } } }
const reply = (data, status = 200) => ({ ok: status < 400, status, text: async () => (typeof data === "string" ? data : JSON.stringify(data)) })
const apiError = (code, status, message) => reply({ error: { code, status, message } }, code)

function setup(handler, { cfg = {}, opts = {} } = {}) {
  const p = page(cfg), calls = [], slept = []
  let clock = 1_800_000_000_000
  const client = Y.createClient(Object.assign({
    getConfig: () => Y.readPageConfig(p), getCookie: () => "PREF=x; __Secure-3PAPISID=third; SAPISID=abc/def", now: () => clock, sleep: async (ms) => { slept.push(ms); clock += ms },
    fetch: async (url, init) => { const c = { url, endpoint: url.replace(/^\/youtubei\/v1\/|\?.*$/g, ""), headers: init.headers, init, body: JSON.parse(init.body), at: clock }; calls.push(c); return handler(c, calls.length) },
  }, opts))
  return { client, calls, slept, page: p }
}

test("request: signed, same-origin, page context reused, English labels", async () => {
  const { client, calls } = setup(() => reply(F.accountMenu.data))
  assert.deepEqual(await client.account(), { name: "Alex Example", email: "alex@example.com", handle: null })
  const c = calls[0], t = 1_800_000_000
  const hash = crypto.createHash("sha1").update(`${t} abc/def https://music.youtube.com`).digest("hex")
  assert.equal(c.url, "/youtubei/v1/account/account_menu?prettyPrint=false")
  assert.equal(c.headers.Authorization, `SAPISIDHASH ${t}_${hash}`)
  assert.equal(c.headers["X-Goog-AuthUser"], "1")
  assert.equal(c.headers["X-Goog-PageId"], undefined)
  assert.equal(c.init.credentials, "include")
  assert.equal(c.body.context.client.hl, "en"); assert.equal(c.body.context.client.gl, "DE"); assert.equal(c.body.context.user.onBehalfOfUser, undefined)
  assert.deepEqual(Y.parseAccount(F.accountMenuRuns.data), { name: "Alex Example", email: null, handle: "@alexexample" })
})
test("brand account: page id in header and body, from either ytcfg key", async () => {
  for (const cfg of [{ DELEGATED_SESSION_ID: "9999", DATASYNC_ID: "9999||1111" }, { DATASYNC_ID: "9999||1111" }]) {
    const { client, calls } = setup(() => reply(F.accountMenu.data), { cfg }); await client.account()
    assert.equal(calls[0].headers["X-Goog-PageId"], "9999"); assert.equal(calls[0].body.context.user.onBehalfOfUser, "9999")
  }
})
test("stops when signed out, or when the page switches account mid-run", async () => {
  await assert.rejects(setup(() => reply({}), { cfg: { LOGGED_IN: false } }).client.account(), { kind: "signed-out" })
  await assert.rejects(setup(() => reply({ responseContext: { serviceTrackingParams: [{ params: [{ key: "logged_in", value: "0" }] }] } })).client.library(), { kind: "signed-out" })
  const s = setup(() => reply(F.accountMenu.data)); await s.client.account(); s.page.set("DATASYNC_ID", "2222||")
  await assert.rejects(s.client.account(), { kind: "wrong-account" }); assert.equal(s.calls.length, 1)
})
test("config can be read from page HTML when ytcfg itself is out of reach", () => {
  const c = Y.configFromHtml(`<script>ytcfg.set({"LOGGED_IN":true,"SESSION_INDEX":"2"});</script><script>ytcfg.set({"INNERTUBE_CONTEXT":{"client":{"clientVersion":"1.2"}},"DATASYNC_ID":"9||1"});</script>`)
  assert.equal(c.loggedIn, true); assert.equal(c.sessionIndex, "2"); assert.equal(c.clientVersion, "1.2"); assert.equal(c.pageId, "9")
})
test("library: pages, de-duplicates, skips the 'New playlist' tile, tells owned from unknown", async () => {
  const { client, calls } = setup((c) => reply(c.body.continuation ? F.library2.data : F.library1.data))
  assert.deepEqual((await client.library()).map((p) => [p.id, p.title, p.count, p.owned]),
    [["LM", "Liked Music", null, false], ["PLown", "Road Trip", 1245, true], ["PLsaved", "Someone's Mix", 49, null], ["PLlast", "Quiet Evening", 7, true]])
  assert.equal(calls[1].body.continuation, "lib-2")
})
test("playlist, old continuations: ids, greyed row, and suggestions token is not followed", async () => {
  const { client, calls } = setup((c) => reply({ "old-2": F.playlistOld2.data, "old-3": F.playlistOld3.data }[c.body.continuation] || F.playlistOwned.data))
  const p = await client.playlist("PLown")
  assert.equal(calls[0].body.browseId, "VLPLown"); assert.equal(calls.length, 3)
  assert.deepEqual([p.id, p.title, p.owned, p.privacy, p.count, p.complete], ["PLown", "Road Trip", true, "PRIVATE", 4, true])
  assert.deepEqual(p.tracks.map((t) => [t.videoId, t.setVideoId, t.seconds, t.available]), [["aaaaaaaaaaa", "SETA", 185, true], ["greyvideo01", "SETGREY", 253, false], ["bbbbbbbbbbb", "SETB", 3723, true], ["ccccccccccc", "SETC", 120, true]])
  assert.deepEqual([p.tracks[0].artists[0].name, p.tracks[0].album.name, p.tracks[0].type], ["Artist One", "Album One", "MUSIC_VIDEO_TYPE_ATV"])
  assert.deepEqual([p.tracks[1].artists[0].name, p.tracks[1].album.name], ["Plain Artist", "Plain Album"])
})
test("playlist, continuationItemRenderer shape: both token places; not editable", async () => {
  const { client } = setup((c) => reply({ "new-2": F.playlistNew2.data, "new-3": F.playlistNew3.data }[c.body.continuation] || F.playlistNew1.data))
  const p = await client.playlist("VLPLnew")
  assert.deepEqual([p.owned, p.count, p.tracks.map((t) => t.setVideoId).join()], [false, 3, "SETA,SETB,SETC"])
})
test("a repeated token and an unknown shape fail loudly instead of returning a short list", async () => {
  await assert.rejects(setup((c) => reply(c.body.continuation ? { continuationContents: { musicPlaylistShelfContinuation: { contents: [], continuations: [{ nextContinuationData: { continuation: "old-2" } }] } } } : F.playlistOwned.data)).client.playlist("PLown"), { kind: "bad-shape" })
  await assert.rejects(setup((c) => reply(c.body.continuation ? { somethingNew: {} } : F.playlistOwned.data)).client.playlist("PLown"), { kind: "bad-shape" })
})
test("search: songs, videos, unlinked uploader", async () => {
  const { client, calls } = setup(() => reply(F.search.data)); const r = await client.search("anything", "videos")
  assert.equal(calls[0].body.params, Y.SEARCH_PARAMS.videos)
  assert.deepEqual(r.map((t) => [t.videoId, t.type.slice(17), t.artists.map((a) => a.name).join("+"), t.album && t.album.name, t.seconds, t.explicit]),
    [["sssssssssss", "ATV", "Artist One+Artist Two", "Album One", 338, true], ["vvvvvvvvvvv", "OMV", "Artist One", null, 193, false], ["uuuuuuuuuuu", "UGC", "Unlinked Uploader", null, 240, false]])
})
test("edit replies: ok, duplicate (toast and dialog), plain refusal, gate", () => {
  assert.deepEqual(Y.parseEdit(F.editOk.data), { outcome: "ok", added: [{ videoId: "aaaaaaaaaaa", setVideoId: "SETA" }] })
  assert.equal(Y.parseEdit(F.editDuplicateToast.data).outcome, "duplicate"); assert.equal(Y.parseEdit(F.editDuplicateDialog.data).outcome, "duplicate")
  assert.equal(Y.parseEdit({ status: "STATUS_FAILED" }).outcome, "refused"); assert.equal(Y.parseEdit(F.createGated.data).outcome, "gated")
})
test("create: PRIVATE, cleaned title, seeded with <=100 unique ids, never auto-repeated", async () => {
  const ids = Array.from({ length: 150 }, (_, i) => "v" + i)
  const a = setup(() => reply(F.createOk.data)); const r = await a.client.create("<Mix> 1", "", ["v0", ...ids])
  assert.equal(r.id, "PLnew123"); assert.equal(r.seeded.length, 100)
  assert.deepEqual([a.calls[0].body.title, a.calls[0].body.privacyStatus, a.calls[0].body.videoIds.length], ["Mix 1", "PRIVATE", 100])
  await assert.rejects(setup(() => reply(F.createGated.data)).client.create("x"), { kind: "gated" })
  await assert.rejects(setup(() => apiError(429, "RESOURCE_EXHAUSTED", "You are creating too many playlists. Please wait")).client.create("x"), { kind: "gated" })
  const u = setup(() => { throw new Error("offline") }); await assert.rejects(u.client.create("x"), { kind: "uncertain" }); assert.equal(u.calls.length, 1)
})
test("like / unlike payload", async () => {
  const { client, calls } = setup(() => reply({})); await client.like("aaaaaaaaaaa"); await client.unlike("aaaaaaaaaaa")
  assert.deepEqual(calls.map((c) => [c.endpoint, c.body.target]), [["like/like", { videoId: "aaaaaaaaaaa" }], ["like/removelike", { videoId: "aaaaaaaaaaa" }]])
})

// A pretend server holding one playlist. `honoursDrop:false` models the unproven case where DROP_DUPLICATE acts like CHECK.
function server({ start = [], honoursDrop = true, bad = [], before = () => null, after = () => null } = {}) {
  const list = [...start]; let n = 0
  return { list, handler: (c) => {
    if (c.endpoint === "browse") return reply(F.build.playlistPage({ id: "PLown", title: "T", count: list.length + " songs", owned: true, items: list.map((v, i) => F.build.song(v, "S" + i, v, "A", "B", "1:00")) }))
    n++; const early = before(n, c); if (early) return early
    const ids = c.body.actions.map((a) => a.addedVideoId)
    assert.ok(c.body.actions.every((a) => a.action === "ACTION_ADD_VIDEO" && a.dedupeOption !== "DEDUPE_OPTION_SKIP"), "only adds, never SKIP")
    assert.equal(new Set(ids).size, ids.length); assert.ok(ids.length <= 100)
    if (ids.some((v) => bad.includes(v))) return reply({ status: "STATUS_FAILED" })
    if (!honoursDrop && ids.some((v) => list.includes(v))) return reply(F.editDuplicateDialog.data)
    const fresh = ids.filter((v) => !list.includes(v)); list.push(...fresh)
    return after(n, c) || reply({ status: "STATUS_SUCCEEDED", playlistEditResults: fresh.map((v) => ({ playlistEditVideoAddedResultData: { videoId: v, setVideoId: "N" + v } })) })
  } }
}
const ids = (n, p = "v") => Array.from({ length: n }, (_, i) => p + i)
test("add: batches of 100, spaced, order kept, present and repeated ids left out", async () => {
  const s = server({ start: ["v3"] }), t = setup(s.handler)
  const r = await t.client.add("VLPLown", [...ids(250), "v0"], { present: ["v3"] })
  assert.deepEqual(t.calls.map((c) => c.body.actions.length), [100, 100, 49]); assert.equal(t.calls[0].body.playlistId, "PLown")
  assert.ok(t.calls[1].at - t.calls[0].at >= 1000); assert.equal(r.added.length, 249); assert.deepEqual(s.list, ["v3", ...ids(250).filter((v) => v !== "v3")])
})
test("add: fresh playlist refuses for a while (409, 400 precondition), then works", async () => {
  const s = server({ before: (n) => n === 1 ? apiError(409, "ABORTED", "Conflict") : n <= 3 ? apiError(400, "FAILED_PRECONDITION", "Precondition check failed.") : null }), t = setup(s.handler)
  assert.equal((await t.client.add("PLown", ids(5))).added.length, 5); assert.deepEqual(t.slept, [5000, 5000, 5000])
})
test("add: the answer is lost after the songs landed -> repeated without duplicates", async () => {
  for (const honoursDrop of [true, false]) {
    const s = server({ honoursDrop, after: (n) => { if (n === 1) throw new Error("connection lost"); return null } }), t = setup(s.handler)
    await t.client.add("PLown", ids(5)); assert.deepEqual(s.list, ids(5), "honoursDrop=" + honoursDrop)
  }
})
test("add: server refuses a batch over one song already there -> only the missing ones go in", async () => {
  const s = server({ start: ["v1", "v4"], honoursDrop: false }), t = setup(s.handler)
  const r = await t.client.add("PLown", ids(6)); assert.deepEqual(s.list, ["v1", "v4", "v0", "v2", "v3", "v5"]); assert.equal(r.added.length, 4)
})
test("add: one bad id is isolated; a playlist that refuses everything stops early", async () => {
  const a = server({ bad: ["v7"] }), t = setup(a.handler); const r = await t.client.add("PLown", ids(20))
  assert.deepEqual(r.failed, ["v7"]); assert.equal(a.list.length, 19)
  const full = setup(server({ bad: ids(100) }).handler); await assert.rejects(full.client.add("PLown", ids(100)), (e) => e.kind === "refused" && e.progress.failed.length === 3); assert.ok(full.calls.length < 15)
})
test("add: 429 waits a minute and goes on; progress is attached when it gives up", async () => {
  const t = setup(server({ before: (n) => n === 1 ? reply("<html>sorry</html>", 429) : null }).handler); await t.client.add("PLown", ids(3)); assert.ok(t.slept.includes(60000))
  const u = setup(server({ before: (n) => n > 1 ? reply("<html>sorry</html>", 429) : null }).handler); await assert.rejects(u.client.add("PLown", ids(150)), (e) => e.kind === "rate-limited" && e.progress.added.length === 100)
})
test("search gate: a refusal pauses everyone, then one at a time", async () => {
  let clock = 0, running = 0, peak = 0; const pauses = [], starts = []
  const gate = Y.createGate({ now: () => clock, sleep: async (ms) => { clock = Math.max(clock, clock + ms) }, onPause: (ms) => pauses.push(ms) })
  let refusals = 2
  const job = (i) => async () => { running++; peak = Math.max(peak, running); starts.push(clock); await null; running--; if (i === 0 && refusals-- > 0) throw new Y.YtmError("rate-limited", "x"); return i }
  assert.deepEqual(await Promise.all(ids(10).map((_, i) => gate(job(i)))), [0, 1, 2, 3, 4, 5, 6, 7, 8, 9])
  assert.deepEqual(pauses, [30000, 60000]); assert.ok(peak <= 4)
})

// ---- the same parsers against the real responses found in other projects (skipped when the checkouts are not there) ----
const SRC = process.env.SRC04 || path.join(__dirname, "../../../src04/git")
const real = (name, rel, fn) => test("real response: " + name, { skip: !fs.existsSync(path.join(SRC, rel)) }, () => fn(JSON.parse(fs.readFileSync(path.join(SRC, rel), "utf8"))))
const YT = "ytmusicapi/tests/data/", SO = "omarchy-solfa/tests/fixtures/innertube/"
const ORACLE = JSON.parse(fs.readFileSync(path.join(__dirname, "fixtures/oracle-ytmusicapi.json"), "utf8")) // rows as ytmusicapi's own Python parser reads them
for (const f of Object.keys(ORACLE))
  real(f + ": every row equals ytmusicapi's own parser", YT + f + ".json", (d) => {
    const p = Y.parsePlaylist(d), exp = JSON.parse(fs.readFileSync(path.join(SRC, YT, "expected_output", f + ".json"), "utf8"))
    assert.equal(p.owned, exp.owned); if (f !== "2025_12_get_playlist_audio") assert.deepEqual([p.id, p.title, p.count], [exp.id, exp.title, exp.trackCount])
    assert.equal(p.tracks.length, ORACLE[f].length)
    p.tracks.forEach((t, i) => {
      const [videoId, setVideoId, title, artists, album, duration, available, type] = ORACLE[f][i]
      assert.deepEqual([t.videoId, t.title, t.artists.map((a) => a.name), t.album && t.album.name, t.duration, t.available, t.type], [videoId, title, artists.map((a) => a.trim()), album, duration, available, type], "row " + i) // we trim names
      assert.ok(t.setVideoId && (setVideoId == null || t.setVideoId === setVideoId))
    })
    if (f === "2024_03_get_playlist") { assert.equal(p.privacy, "PRIVATE"); assert.ok(p.next); assert.equal(Y.answeredLoggedIn(d), true) }
  })
real("signed-in library, three pages (Nov 2026)", SO + "library-playlists.json", (d) => {
  const load = (n) => Y.parseLibrary(JSON.parse(fs.readFileSync(path.join(SRC, SO, n + ".json"), "utf8"))), a = Y.parseLibrary(d), b = load("library-playlists-cont"), c = load("library-playlists-cont2")
  assert.deepEqual([a.next, b.next, c.next], ["tok-page-2", "tok-page-3", null]); assert.deepEqual([...a.playlists, ...b.playlists, ...c.playlists].map((p) => [p.title, p.count]), [["Liked music", null], ["Acoustic", 49], ["BBQ", 49], ["Brit Street", 32], ["Zoo", 7]])
})
real("signed-in add, refused duplicate (Nov 2026)", SO + "playlist-edit-added.json", (d) => {
  assert.equal(Y.parseEdit(d).outcome, "ok"); assert.ok(Y.parseEdit(d).added[0].setVideoId)
  assert.equal(Y.parseEdit(JSON.parse(fs.readFileSync(path.join(SRC, SO, "playlist-edit-duplicate.json"), "utf8"))).outcome, "duplicate")
})
real("account menu (Nov 2026)", SO + "account-menu.json", (d) => assert.deepEqual(Y.parseAccount(d), { name: "Alex Example", email: "alex@example.com", handle: null }))
real("song search (Nov 2026)", SO + "search-songs.json", (d) => {
  const s = Y.parseSearch(d); assert.ok(s.length >= 5); assert.ok(s.every((t) => t.type === "MUSIC_VIDEO_TYPE_ATV" && t.artists.length && t.album)); assert.ok(s.filter((t) => t.seconds > 0).length >= s.length - 1) // one capture row had its time removed
})
real("unfiltered search, one itemSectionRenderer per row (Nov 2026)", SO + "search-videos-first.json", (d) => {
  const s = Y.parseSearch(d); assert.deepEqual(s.map((t) => t.type.slice(17)), ["ATV", "OMV", "UGC"]); assert.ok(s.every((t) => t.title && t.artists.length)) // album and artist rows have no video id and are left out
})
real("greyed rows (Metrolist)", "Metrolist/shared/src/desktopTest/resources/youtube/unavailable-playlist.json", (d) => {
  const rows = d.contents[0].musicPlaylistShelfRenderer.contents.map(Y.parseRow); assert.deepEqual(rows.map((r) => r.available).sort(), [false, true]); assert.ok(rows.every((r) => r.videoId && r.setVideoId && r.artists.length && r.seconds))
})
