/*
 * ytm.js - small YouTube Music (WEB_REMIX) InnerTube client meant to run INSIDE the user's own signed-in
 * music.youtube.com page (WebView evaluateJavascript, userscript or extension main world). No dependencies.
 * The cookie value is only hashed in the page; it is never returned, logged or stored by this file.
 *
 * Evidence tags used in the comments (none of this could be run against the live site from the build container):
 *  [CAPTURE]  a real response with this shape was read (ytmusicapi tests/data, omarchy-solfa Nov 2026 captures,
 *             Metrolist captured rows, limusic / ytm-rs "trimmed captures")
 *  [SOURCE]   shape or behaviour read in the source of a maintained client, no capture seen
 *  [REPORTED] issue / PR text only
 *  [GUESS]    our own defensive choice
 */
(function (root, factory) {
  if (typeof module === "object" && module.exports) module.exports = factory()
  else root.YTM = factory()
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict"

  // ---------- tiny helpers ----------
  const dig = (o, ...path) => path.reduce((v, k) => (v == null ? undefined : v[k]), o)
  const arr = (v) => (Array.isArray(v) ? v : [])
  const text = (t) => (!t ? "" : typeof t.simpleText === "string" ? t.simpleText : arr(t.runs).map((r) => r.text || "").join(""))
  const stripVL = (id) => String(id || "").replace(/^VL/, "")
  const uniq = (a) => [...new Set(a)]
  function collect(node, key, out = []) {
    if (Array.isArray(node)) for (const v of node) collect(v, key, out)
    else if (node && typeof node === "object")
      for (const k in node) { if (k === key) out.push(node[k]); collect(node[k], key, out) }
    return out
  }
  function seconds(s) {
    return /^\d+(:\d{2}){1,2}$/.test(s || "") ? s.split(":").reduce((a, n) => a * 60 + Number(n), 0) : null
  }
  const firstNumber = (s) => { const m = /\d[\d.,\s\u00a0\u202f']*/.exec(s || ""); return m ? Number(m[0].replace(/\D/g, "")) : null }

  class YtmError extends Error {
    /** kind: signed-out | wrong-account | rate-limited | gated | needs-channel | not-settled | not-found | refused | uncertain | http | bad-shape */
    constructor(kind, message, extra = {}) { super(message); this.name = "YtmError"; this.kind = kind; Object.assign(this, extra) }
  }

  // ---------- (a) page config + auth ----------
  // Keys read from ytcfg. [SOURCE] omarchy-solfa agent.js (in-page), yt-dlp, YouTube.js.
  function configFrom(get) {
    const delegated = get("DELEGATED_SESSION_ID") || splitDatasync(get("DATASYNC_ID")).pageId || null
    return {
      context: get("INNERTUBE_CONTEXT") || null,
      apiKey: get("INNERTUBE_API_KEY") || null, // optional: requests work without it in current clients [SOURCE]
      clientName: String(get("INNERTUBE_CONTEXT_CLIENT_NAME") || 67),
      clientVersion: get("INNERTUBE_CLIENT_VERSION") || dig(get("INNERTUBE_CONTEXT"), "client", "clientVersion") || null,
      visitorData: get("VISITOR_DATA") || dig(get("INNERTUBE_CONTEXT"), "client", "visitorData") || null,
      loggedIn: get("LOGGED_IN") === true,
      sessionIndex: String(get("SESSION_INDEX") == null || get("SESSION_INDEX") === "" ? 0 : get("SESSION_INDEX")),
      pageId: delegated,
      datasyncId: get("DATASYNC_ID") || null,
    }
  }
  // DATASYNC_ID is "<delegated>||<user>" on a brand account and "<user>||" on the main one. [SOURCE: yt-dlp]
  function splitDatasync(id) {
    const [a, b] = String(id || "").split("||")
    return b ? { pageId: a, userId: b } : { pageId: null, userId: a || null }
  }
  function readPageConfig(win) {
    const y = win && win.ytcfg
    if (!y) throw new YtmError("bad-shape", "ytcfg is not visible: not on music.youtube.com, still loading, or not in the page's main world")
    return configFrom((k) => (typeof y.get === "function" ? y.get(k) : dig(y, "data_", k)))
  }
  // For an isolated world: read the ytcfg.set({...}) calls out of the page HTML. Regex as in ytmusicapi. [SOURCE]
  function configFromHtml(html) {
    const all = {}
    for (const m of String(html).matchAll(/ytcfg\.set\s*\(\s*({.+?})\s*\)\s*;/g)) { try { Object.assign(all, JSON.parse(m[1])) } catch (e) { /* not JSON */ } }
    return configFrom((k) => all[k])
  }
  function sapisidFrom(cookieString) {
    const c = {}
    for (const part of String(cookieString || "").split(/;\s*/)) { const i = part.indexOf("="); if (i > 0) c[part.slice(0, i)] = part.slice(i + 1) }
    return c.SAPISID || c["__Secure-3PAPISID"] || c["__Secure-1PAPISID"] || null
  }
  async function sha1Hex(s) {
    const d = await globalThis.crypto.subtle.digest("SHA-1", new TextEncoder().encode(s))
    return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("")
  }
  // "SAPISIDHASH <sec>_<sha1("<sec> <sapisid> <origin>")>". [SOURCE: ytmusicapi, agent.js, innertubex, yt-dlp]
  async function authorization(sapisid, origin, nowMs) {
    const t = Math.floor(nowMs / 1000)
    return `SAPISIDHASH ${t}_${await sha1Hex(`${t} ${sapisid} ${origin}`)}`
  }

  // ---------- continuations ----------
  // New shape: last row is a continuationItemRenderer. [CAPTURE: Metrolist header fixture; SOURCE: ytmusicapi]
  function tokenFromItem(item) {
    const ep = dig(item, "continuationItemRenderer", "continuationEndpoint")
    const direct = dig(ep, "continuationCommand", "token")
    if (direct) return direct
    for (const c of arr(dig(ep, "commandExecutorCommand", "commands")))
      if (dig(c, "continuationCommand", "request") === "CONTINUATION_REQUEST_TYPE_BROWSE") return c.continuationCommand.token
    return null
  }
  // Old shape: sibling continuations[]. [CAPTURE]
  function tokenFromHolder(h) {
    for (const c of arr(dig(h, "continuations"))) { const t = dig(c, "nextContinuationData", "continuation"); if (t) return t }
    return null
  }
  const nextToken = (holder, items) => tokenFromHolder(holder) || arr(items).map(tokenFromItem).filter(Boolean).pop() || null

  function appendedItems(data) {
    for (const k of ["onResponseReceivedActions", "onResponseReceivedCommands", "onResponseReceivedEndpoints"])
      for (const a of arr(data[k])) { const i = dig(a, "appendContinuationItemsAction", "continuationItems"); if (i) return i }
    return null
  }

  // ---------- (b) library ----------
  const NOT_USER_PLAYLIST = /^(LM$|SE$|LM:|MPRE|OLAK|RD|FE|MPSP|LP)/ // [SOURCE: Metrolist]
  function parseLibraryItem(item) {
    const card = item.musicTwoRowItemRenderer, row = item.musicResponsiveListItemRenderer // both [CAPTURE]
    const r = card || row
    const browseId = dig(r, "navigationEndpoint", "browseEndpoint", "browseId") || dig(r, "title", "runs", 0, "navigationEndpoint", "browseEndpoint", "browseId")
    if (!browseId || !browseId.startsWith("VL")) return null // "New playlist" tile and anything else
    const id = stripVL(browseId)
    const col = (i) => dig(row, "flexColumns", i, "musicResponsiveListItemFlexColumnRenderer", "text")
    const sub = arr(dig(card ? card.subtitle : col(1), "runs"))
    // Proof of ownership in the tile itself: an "Edit playlist" menu entry. [SOURCE: ytmusicapi Aug 2026 + its fixture]
    const editable = collect(r.menu, "playlistEditorEndpoint").some((e) => stripVL(e.playlistId) === id)
    const counted = sub.map((s) => s.text).filter((t) => /\d/.test(t || "") && t.trim() !== "•").pop()
    return {
      id, title: text(card ? card.title : col(0)), count: firstNumber(counted),
      owned: NOT_USER_PLAYLIST.test(id) ? false : editable ? true : null, // null = open the playlist to find out
    }
  }
  function parseLibrary(data) {
    const cont = dig(data, "continuationContents", "gridContinuation") || dig(data, "continuationContents", "sectionListContinuation")
    const grid = cont || collect(data, "gridRenderer")[0] || { items: appendedItems(data) }
    if (!grid.items && !grid.contents) {
      if (collect(data, "messageRenderer").length) return { playlists: [], next: null } // empty library [GUESS]
      throw new YtmError("bad-shape", "library page has no grid")
    }
    const items = arr(grid.items || grid.contents)
    return { playlists: items.map(parseLibraryItem).filter(Boolean), next: nextToken(grid, items) }
  }

  // ---------- (c) playlist ----------
  function pageTypeOf(run) {
    return dig(run, "navigationEndpoint", "browseEndpoint", "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType") || ""
  }
  const ARTIST = /_(ARTIST|USER_CHANNEL|UNKNOWN)$/, ALBUM = /_(ALBUM|AUDIOBOOK)$/
  const flexText = (r, i) => dig(r, "flexColumns", i, "musicResponsiveListItemFlexColumnRenderer", "text")

  function parseRow(item) {
    const r = item && item.musicResponsiveListItemRenderer
    if (!r) return null
    const play = dig(r, "overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint")
    const titleRun = dig(flexText(r, 0), "runs", 0)
    const watch = dig(titleRun, "navigationEndpoint", "watchEndpoint") || play
    // playlistItemData is on every row of every capture, greyed rows included. [CAPTURE]
    let videoId = dig(r, "playlistItemData", "videoId") || dig(watch, "videoId") || null
    let setVideoId = dig(r, "playlistItemData", "playlistSetVideoId") || null
    if (!videoId || !setVideoId)
      for (const e of collect(r.menu, "playlistEditEndpoint")) { // owner-only "Remove from playlist" [CAPTURE]
        const a = dig(e, "actions", 0)
        if (a && a.setVideoId) { setVideoId = setVideoId || a.setVideoId; videoId = videoId || a.removedVideoId || null }
      }
    const artists = []
    let album = null, duration = null, views = null
    arr(r.flexColumns).slice(1).forEach((_, k) => {
      const runs = arr(dig(flexText(r, k + 1), "runs"))
      runs.forEach((run) => {
        const t = (run.text || "").trim(), type = pageTypeOf(run)
        const id = dig(run, "navigationEndpoint", "browseEndpoint", "browseId") || null
        if (ARTIST.test(type)) artists.push({ name: t, id })
        else if (ALBUM.test(type)) album = { name: t, id }
        else if (seconds(t) != null) duration = t // collaborative playlists and search put it here [CAPTURE]
        else if (/\d.*\b(plays|views)$/i.test(t)) views = t
      })
    })
    if (!artists.length) { // unlinked artist: plain text in column 1, possibly "Type • Artist • ..." [CAPTURE for greyed rows]
      const parts = text(flexText(r, 1)).split(" • ").map((s) => s.trim()).filter((s) => s && s !== duration && s !== views && s !== dig(album, "name") && !/^(Song|Video|Episode)$/i.test(s))
      if (parts[0]) artists.push({ name: parts[0], id: null })
    }
    const available = r.musicItemRendererDisplayPolicy !== "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" // [CAPTURE]
    if (!album && !available) { // greyed rows lose their links, so the album is plain text in column 2 [CAPTURE]
      const t = text(flexText(r, 2)).trim()
      if (t && t !== views && seconds(t) == null) album = { name: t, id: null }
    }
    const fixed = text(dig(r, "fixedColumns", 0, "musicResponsiveListItemFixedColumnRenderer", "text"))
    if (seconds(fixed) != null) duration = fixed
    return {
      videoId, setVideoId, title: text(flexText(r, 0)), artists, album, duration, seconds: seconds(duration),
      type: dig(watch, "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType") || null, // ..._ATV = song
      explicit: arr(r.badges).some((b) => dig(b, "musicInlineBadgeRenderer", "icon", "iconType") === "MUSIC_EXPLICIT_BADGE"),
      available,
      addedAt: Number(dig(r, "playlistItemData", "voteSortValue")) || null,
    }
  }

  /** Which renderers an unexpected answer consists of. Structure names only, so it is safe to show in a screenshot. */
  function outline(data) {
    const names = new Set()
    const walk = (n, depth) => { if (!n || typeof n !== "object" || depth > 14) return; for (const k in n) { if (!Array.isArray(n) && /Renderer$|Continuation$/.test(k)) names.add(k); walk(n[k], depth + 1) } }
    walk(dig(data, "header"), 0); walk(dig(data, "contents"), 0)
    return [...Object.keys(data || {}), ">", ...[...names].slice(0, 8)].join(" ")
  }
  function parsePlaylist(data) {
    const two = dig(data, "contents", "twoColumnBrowseResultsRenderer")
    // Phones get another arrangement of the same parts than the two-column desktop page, so look for the parts by name.
    const editable = collect(data, "musicEditablePlaylistDetailHeaderRenderer")[0] // only on playlists this account can edit [CAPTURE]
    const find = (n) => collect(n, "musicResponsiveHeaderRenderer")[0] || collect(n, "musicDetailHeaderRenderer")[0]
    const header = find(dig(editable, "header")) || find(dig(data, "header")) || find(dig(data, "contents"))
    const shelf = collect(dig(two, "secondaryContents", "sectionListRenderer", "contents") || dig(data, "contents"), "musicPlaylistShelfRenderer")[0]
    if (!header && !shelf) throw new YtmError("bad-shape", "not a playlist page {" + outline(data) + "}") // names of parts only, never content
    const runs = arr(dig(header, "secondSubtitle", "runs"))
    const items = arr(dig(shelf, "contents"))
    return {
      id: dig(editable, "playlistId") || dig(shelf, "playlistId") || null,
      title: text(dig(header, "title")),
      owned: !!editable,
      description: text(dig(header, "description", "musicDescriptionShelfRenderer", "description") || dig(header, "description")),
      privacy: dig(editable, "editHeader", "musicPlaylistEditHeaderRenderer", "privacy") || null,
      count: runs.length ? firstNumber(dig(runs[runs.length > 3 ? 2 : 0], "text")) : null, // index rule from ytmusicapi
      tracks: items.map(parseRow).filter(Boolean),
      // Only the shelf's own token: secondaryContents.sectionListRenderer.continuations are suggestions. [CAPTURE]
      next: nextToken(shelf, items),
    }
  }
  function parsePlaylistPage(data) {
    const shelf = dig(data, "continuationContents", "musicPlaylistShelfContinuation")
    const items = shelf ? arr(shelf.contents) : appendedItems(data)
    if (!items) throw new YtmError("bad-shape", "unknown playlist continuation shape", { keys: Object.keys(data || {}) })
    return { tracks: items.map(parseRow).filter(Boolean), next: nextToken(shelf, items) }
  }

  // ---------- (g) search ----------
  const SEARCH_PARAMS = { songs: "EgWKAQIIAWoMEA4QChADEAQQCRAF", videos: "EgWKAQIQAWoMEA4QChADEAQQCRAF" } // [SOURCE: ytmusicapi]
  // The "Top result" box. Shape as read by ytmusicapi's parse_top_result. [SOURCE]
  function parseCard(c) {
    const watch = dig(c, "onTap", "watchEndpoint") || dig(c, "title", "runs", 0, "navigationEndpoint", "watchEndpoint")
    if (!watch || !watch.videoId) return null                                     // an artist, album or playlist
    const artists = []; let album = null, duration = null
    for (const run of arr(dig(c, "subtitle", "runs"))) {
      const t = (run.text || "").trim(), type = pageTypeOf(run)
      if (ARTIST.test(type)) artists.push({ name: t, id: null }); else if (ALBUM.test(type)) album = { name: t, id: null }; else if (seconds(t) != null) duration = t
    }
    return { videoId: watch.videoId, setVideoId: null, title: text(c.title), artists, album, duration, seconds: seconds(duration),
      type: dig(watch, "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType") || null, explicit: JSON.stringify(c.subtitleBadges || "").includes("EXPLICIT"), available: true, addedAt: null }
  }
  function parseSearch(data) {
    if (!data || !data.contents) throw new YtmError("bad-shape", "search answer has no contents")
    const rows = collect(data.contents, "musicShelfRenderer").flatMap((s) => arr(s.contents))
      .concat(collect(data.contents, "itemSectionRenderer").flatMap((s) => arr(s.contents)))
    const cards = collect(data.contents, "musicCardShelfRenderer")
    for (const c of cards) rows.push(...arr(c.contents))
    const seen = new Set()
    return cards.map(parseCard).concat(rows.map(parseRow)).filter((t) => t && t.videoId && t.title && !seen.has(t.videoId) && seen.add(t.videoId))
  }

  // ---------- (d)(e) writes ----------
  const gated = (d) => collect(dig(d, "actions"), "showEngagementPanelEndpoint").some((e) => dig(e, "identifier", "tag") === "PAfeature_enablement") // [REPORTED: ytmusicapi PR 963]
  function parseCreate(d) {
    if (d && d.playlistId) return { id: d.playlistId } // [CAPTURE: limusic]
    if (gated(d)) throw new YtmError("gated", "YouTube answered with its 'enable this feature' dialog: too many playlists created recently. Pause for hours, then resume.")
    if (collect(d, "channelCreationFormEndpoint").length) throw new YtmError("needs-channel", "this account has no channel; create the playlist as PRIVATE") // [SOURCE: Metrolist]
    throw new YtmError("refused", "playlist was not created", { status: dig(d, "status") })
  }
  function parseEdit(d) {
    const added = arr(dig(d, "playlistEditResults")).map((r) => r.playlistEditVideoAddedResultData).filter(Boolean)
      .map((r) => ({ videoId: r.videoId, setVideoId: r.setVideoId }))
    if (dig(d, "status") === "STATUS_SUCCEEDED") return { outcome: "ok", added } // [CAPTURE]
    if (gated(d)) return { outcome: "gated", added: [] }
    // The refusal offers "Add anyway", i.e. the same add with DEDUPE_OPTION_SKIP. Locale independent. [CAPTURE]
    if (collect(dig(d, "actions"), "dedupeOption").includes("DEDUPE_OPTION_SKIP")) return { outcome: "duplicate", added: [] }
    return { outcome: "refused", added: [] }
  }
  // Never DEDUPE_OPTION_SKIP: it skips the CHECK and stores a second copy. [SOURCE: solfa live check 889 -> 890 tracks]
  const addAction = (id) => ({ action: "ACTION_ADD_VIDEO", addedVideoId: id, dedupeOption: "DEDUPE_OPTION_DROP_DUPLICATE" })

  // ---------- (i) account ----------
  function parseAccount(data) {
    const h = collect(data, "activeAccountHeaderRenderer")[0] // [CAPTURE; simpleText or runs]
    if (!h) throw new YtmError("signed-out", "no active account in the account menu")
    return { name: text(h.accountName), email: text(h.email) || null, handle: text(h.channelHandle) || null }
  }
  // Every browse/search answer carries this flag; "0" means YouTube treated us as signed out. [CAPTURE]
  function answeredLoggedIn(data) {
    for (const s of arr(dig(data, "responseContext", "serviceTrackingParams")))
      for (const p of arr(s.params)) if (p.key === "logged_in") return p.value === "1"
    return null
  }

  // ---------- search gate: at most N at once, everyone pauses after a refusal ----------
  // Numbers from Metrolist SearchLimits.kt (Dec 2026): 4 at once; 30 s, 1..5 min; then one at a time for 15 min. [SOURCE]
  function createGate({ limit = 4, pauses = [30, 60, 120, 180, 240, 300], calmMs = 900000, sleep, now, onPause = () => {} }) {
    let active = 0, until = 0, step = 0, lastRefusal = -Infinity
    const waiting = []
    const max = () => (now() - lastRefusal < calmMs ? 1 : limit)
    const release = () => { active--; const next = waiting.shift(); if (next) next() }
    return async function run(job) {
      while (active >= max()) await new Promise((r) => waiting.push(r))
      active++
      try {
        for (;;) {
          while (now() < until) await sleep(until - now())
          const started = now()
          try { const v = await job(); if (started >= until) step = 0; return v } catch (e) {
            if (e.kind !== "rate-limited") throw e
            if (started >= until || until === 0) { // the first job of a burst to be refused sets the pause for all
              if (step >= pauses.length) throw e
              const ms = pauses[step++] * 1000
              until = now() + ms; lastRefusal = now(); onPause(ms)
            }
          }
        }
      } finally { release() }
    }
  }

  // ---------- client ----------
  function createClient(options) {
    const o = Object.assign({
      origin: "https://music.youtube.com",
      hl: "en", // English labels make "Song", "views" etc. predictable; ytmusicapi does the same by default
      batch: 100, editGapMs: 1000, // Metrolist: <=100 per request, >=500 ms apart
      settleMs: 5000, settleTries: 8, // a fresh playlist refuses edits (409/400) for up to ~20 s [REPORTED: ytmusicapi]
      sleep: (ms) => new Promise((r) => setTimeout(r, ms)), now: () => Date.now(), log: () => {},
    }, options)
    if (!o.fetch || !o.getConfig || !o.getCookie) throw new Error("fetch, getConfig and getCookie are required")
    const boundTo = accountKey(o.getConfig())
    let lastEdit = -Infinity, visitor = null

    function accountKey(c) { return c.datasyncId || `${c.pageId || ""}#${c.sessionIndex}` }

    async function call(endpoint, body, { signed = true } = {}) {
      const cfg = o.getConfig()
      if (!cfg.context) throw new YtmError("bad-shape", "INNERTUBE_CONTEXT missing")
      if (accountKey(cfg) !== boundTo) throw new YtmError("wrong-account", "the page switched to another account")
      const sid = sapisidFrom(o.getCookie())
      if (signed && (!cfg.loggedIn || !sid)) throw new YtmError("signed-out", "music.youtube.com is not signed in")
      const context = JSON.parse(JSON.stringify(cfg.context))
      if (o.hl && context.client) context.client.hl = o.hl
      visitor = visitor || cfg.visitorData
      const headers = {
        "Content-Type": "application/json", "X-Origin": o.origin,
        "X-Youtube-Client-Name": cfg.clientName, "X-Youtube-Client-Version": cfg.clientVersion || dig(context, "client", "clientVersion") || "",
      }
      if (visitor) headers["X-Goog-Visitor-Id"] = visitor
      if (sid && cfg.loggedIn) {
        headers.Authorization = await authorization(sid, o.origin, o.now())
        headers["X-Goog-AuthUser"] = cfg.sessionIndex
        if (cfg.pageId) { // brand account: header (innertubex, yt-dlp) and body (ytmusicapi); YouTube.js sends both
          headers["X-Goog-PageId"] = cfg.pageId
          context.user = Object.assign({}, context.user, { onBehalfOfUser: cfg.pageId })
        }
      }
      let res, raw
      try {
        res = await o.fetch(`/youtubei/v1/${endpoint}?prettyPrint=false`, { method: "POST", credentials: "include", headers, body: JSON.stringify(Object.assign({ context }, body)) })
        raw = await res.text()
      } catch (e) { throw new YtmError("uncertain", `no answer from ${endpoint}: ${e.message}`) }
      let data = null
      try { data = JSON.parse(raw) } catch (e) { /* an HTML block page */ }
      if (!res.ok) throw httpError(res.status, data, endpoint)
      if (!data) throw new YtmError("uncertain", `${endpoint} answered something that is not JSON`)
      if (signed && answeredLoggedIn(data) === false) throw new YtmError("signed-out", "YouTube answered as if signed out")
      return data
    }
    function httpError(status, data, endpoint) {
      const err = dig(data, "error") || {}
      const msg = `HTTP ${status} on ${endpoint}: ${err.message || "no JSON error body"}`
      const extra = { status, reason: err.status || null }
      if (/too many playlists/i.test(err.message || "")) return new YtmError("gated", msg, extra) // 2020-2024 wording [REPORTED]
      if (status === 429 || err.status === "RESOURCE_EXHAUSTED" || (status === 403 && !data)) return new YtmError("rate-limited", msg, extra)
      if (status === 401 || status === 403) return new YtmError("signed-out", msg, extra)
      if (status === 404) return new YtmError("not-found", msg, extra)
      if (status === 409 || /precondition/i.test(err.message || "") || err.status === "FAILED_PRECONDITION") return new YtmError("not-settled", msg, extra)
      if (status >= 500 || status === 408) return new YtmError("uncertain", msg, extra)
      return new YtmError("http", msg, extra)
    }
    // Reads can be repeated freely.
    async function read(endpoint, body, opts) {
      for (let i = 0; ; i++) {
        try { return await call(endpoint, body, opts) } catch (e) {
          if (i >= 3 || !["uncertain", "rate-limited"].includes(e.kind) || (endpoint === "search" && e.kind === "rate-limited")) throw e
          await o.sleep(e.kind === "rate-limited" ? 30000 * (i + 1) : 1000 * 2 ** i)
        }
      }
    }
    async function pages(first, body, onPage) {
      const seen = new Set()
      let token = first
      while (token) {
        if (seen.has(token)) throw new YtmError("bad-shape", "continuation token repeated")
        seen.add(token)
        token = onPage(await read("browse", { continuation: token })) // body form [SOURCE: agent.js, live Nov 2026]
      }
    }

    const api = {
      call, account: async () => parseAccount(await read("account/account_menu", {})),

      async library() {
        const byId = new Map()
        const take = (p) => { for (const x of p.playlists) if (!byId.has(x.id)) byId.set(x.id, x); return p.next }
        await pages(take(parseLibrary(await read("browse", { browseId: "FEmusic_liked_playlists" }))), null, (d) => take(parseLibrary(d)))
        return [...byId.values()]
      },

      /** Whole playlist. `complete` is false when fewer rows came back than the header announced. */
      async playlist(id) {
        const pl = parsePlaylist(await read("browse", { browseId: "VL" + stripVL(id) }))
        pl.id = stripVL(id)
        await pages(pl.next, null, (d) => { const p = parsePlaylistPage(d); pl.tracks.push(...p.tracks); return p.next })
        delete pl.next
        pl.complete = pl.count == null || pl.tracks.length >= pl.count
        return pl
      },

      async search(query, kind = "songs") { return parseSearch(await read("search", { query, params: SEARCH_PARAMS[kind] })) },

      /**
       * Creates a PRIVATE playlist, seeded with the first batch (avoids most "not settled" refusals).
       * Never repeated automatically: on kind "uncertain" call findCreated() before trying again.
       */
      async create(title, description = "", videoIds = []) {
        const clean = title.replace(/[<>]/g, "").trim() || "Untitled" // < and > make it fail [SOURCE: ytmusicapi, ytm-rs]
        const seed = uniq(videoIds).slice(0, o.batch)
        const body = { title: clean, description: description.replace(/[<>]/g, ""), privacyStatus: "PRIVATE" }
        if (seed.length) body.videoIds = seed
        return Object.assign(parseCreate(await call("playlist/create", body)), { title: clean, seeded: seed })
      },
      async findCreated(title, idsBefore) {
        const before = new Set(idsBefore), clean = title.replace(/[<>]/g, "").trim()
        return (await api.library()).find((p) => p.title === clean && !before.has(p.id)) || null
      },

      /**
       * Adds only what is missing. Safe to call again after a crash: the server is told to drop what is already
       * there, ids are unique within a request, and nothing is ever removed or moved.
       * Returns { added, unconfirmed, failed }. "unconfirmed" = accepted but not named in the reply: re-read to be sure.
       */
      async add(playlistId, videoIds, { present = [], onBatch = () => {} } = {}) {
        const id = stripVL(playlistId), have = new Set(present)
        const todo = uniq(videoIds).filter((v) => v && !have.has(v))
        const out = { added: [], unconfirmed: [], failed: [] }
        const queue = []
        for (let i = 0; i < todo.length; i += o.batch) queue.push(todo.slice(i, i + o.batch))
        let reread = 0, singlesRefusedInARow = 0
        while (queue.length) {
          const ids = queue.shift()
          let r
          try { r = await edit(id, ids) } catch (e) { if (e.kind !== "http" || e.status !== 400) throw Object.assign(e, { progress: out }); r = { outcome: "refused", added: [] } }
          if (r.outcome === "ok") {
            singlesRefusedInARow = 0
            const ok = new Set(r.added.map((a) => a.videoId))
            for (const v of ids) (ok.has(v) ? out.added : out.unconfirmed).push(v)
            await onBatch(ids)
          } else if (r.outcome === "gated") throw new YtmError("gated", "YouTube asks to enable the feature first", { progress: out })
          else if (r.outcome === "duplicate" && reread < 3) { // server ignored DROP_DUPLICATE: work it out ourselves
            reread++
            const now = new Set((await api.playlist(id)).tracks.map((t) => t.videoId))
            const left = ids.filter((v) => !now.has(v))
            if (left.length === ids.length && ids.length > 1) queue.unshift(ids.slice(0, ids.length >> 1), ids.slice(ids.length >> 1))
            else if (left.length) queue.unshift(left)
          } else if (ids.length > 1) queue.unshift(ids.slice(0, ids.length >> 1), ids.slice(ids.length >> 1)) // isolate a bad id [GUESS]
          else {
            out.failed.push(ids[0])
            if (++singlesRefusedInARow >= 3) throw new YtmError("refused", "YouTube refuses every song: playlist full or not editable", { progress: out })
          }
        }
        return out
      },

      /** One request per song, no batch form exists. Also changes what plain YouTube recommends. */
      like: (videoId) => call("like/like", { target: { videoId } }),
      unlike: (videoId) => call("like/removelike", { target: { videoId } }),
    }

    async function edit(playlistId, ids) {
      for (let i = 0; ; i++) {
        const wait = lastEdit + o.editGapMs - o.now()
        if (wait > 0) await o.sleep(wait)
        try {
          const d = await call("browse/edit_playlist", { playlistId, actions: ids.map(addAction) })
          lastEdit = o.now()
          return parseEdit(d)
        } catch (e) {
          lastEdit = o.now()
          // Repeating is safe: with DROP_DUPLICATE (or CHECK) a request that did land cannot land twice.
          const ms = e.kind === "not-settled" ? o.settleMs : e.kind === "rate-limited" ? 60000 * (i + 1) : e.kind === "uncertain" ? 5000 * (i + 1) : 0
          if (!ms || i + 1 >= (e.kind === "not-settled" ? o.settleTries : 5)) throw e
          o.log(`${e.message}; trying again in ${ms / 1000} s`)
          await o.sleep(ms)
        }
      }
    }
    return api
  }

  /** Convenience for the page itself. */
  function fromPage(win, options) {
    return createClient(Object.assign({
      fetch: win.fetch.bind(win), getConfig: () => readPageConfig(win), getCookie: () => win.document.cookie, origin: win.location.origin,
    }, options))
  }

  return {
    createClient, fromPage, createGate, readPageConfig, configFromHtml, splitDatasync, sapisidFrom, authorization, YtmError, SEARCH_PARAMS,
    parseLibrary, parsePlaylist, parsePlaylistPage, parseRow, parseSearch, parseCreate, parseEdit, parseAccount, answeredLoggedIn,
  }
})
