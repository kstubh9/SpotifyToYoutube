# 04 - InnerTube from inside the signed-in music.youtube.com page (2026-12-26)

## 1. Answer
1. Yes. Eight calls cover it, sent with plain same-origin `fetch` from the page. An open-source desktop app already works this way, with signed-in captures from Nov 2026. No password, cookie or token leaves the page.
2. Writing is cheap (100 songs per request). The slow parts are searching and creating many playlists, because YouTube blocks bursts of either.
3. Nothing here ran against live YouTube (blocked from this container). First step on the phone: account name, library read, one test playlist.

## 2. Findings
Sources are GitHub checkouts from Dec 2026 unless dated.

**(a) Auth**
- One `SAPISIDHASH` is enough; the 1P/3P variants are optional. [VERIFIED: read ytmusicapi, yt-dlp, innertubex, omarchy-solfa `engine/agent.js`]
- `SAPISID` is readable from `document.cookie`. HttpOnly cookies go along automatically. [VERIFIED: read agent.js; ran in Chromium 159 on a local page]
- Brand account: page id is `DELEGATED_SESSION_ID`, or the first half of `DATASYNC_ID` (`page||user`). Send `X-Goog-PageId` and `context.user.onBehalfOfUser`, as YouTube.js does. [VERIFIED: read]
- A Trusted Types CSP blocks `innerHTML`, not `fetch`, `crypto.subtle` or `createElement`. [VERIFIED: local page]. Whether music.youtube.com enforces it: not confirmed. Build UI with `createElement`/`textContent`.

**(b) Library**: 25-ish tiles per page. An "Edit playlist" menu entry proves ownership; without it, open the playlist and look for `musicEditablePlaylistDetailHeaderRenderer`. [VERIFIED: read]

**(c) Reading**: 100 rows per page. `playlistItemData` has both ids on every row of five real responses, and on greyed rows. My parser matches ytmusicapi's on all 241 rows. [VERIFIED: ran]

**(d) Create**
- Use PRIVATE: public/unlisted needs a channel. Strip `<` and `>`. [VERIFIED: read Metrolist, ytmusicapi]
- After about 20 creations in a short time YouTube refuses. Older form: 429 "creating too many playlists". [REPORTED: ytmusicapi #19, 2020; spotify_to_ytmusic #82, 2023-24]. Current form: HTTP 200, no `playlistId`, panel `PAfeature_enablement`, lasting over an hour, end unknown. [REPORTED: ytmusicapi PR 963, 2026-07-25]
- One user reported losing their channel within 48 h of hitting the limit; restored on appeal. [REPORTED: #82, June 2024]
- A new playlist can refuse edits (409, or 400 precondition) for about 20 s. [REPORTED: ytmusicapi]. Seeding `videoIds` at creation avoids most of it. [INFERRED]

**(e) Adding**
- Metrolist caps requests at 100 songs, 500 ms apart. [VERIFIED: read, PR 6252, 2026-12-15]. The server's real maximum: unknown.
- `DEDUPE_OPTION_SKIP` skips the *check* and stores a second copy. [REPORTED: solfa live test, 2026-11-18, 889 to 890 tracks]
- `CHECK`, or omitting it: one song already present refuses the request with HTTP 200 and `STATUS_FAILED`. [VERIFIED: read captures]
- `DROP_DUPLICATE` adds only new ones; it is what the web dialog's cancel button sends. [VERIFIED: read ytm-rs]. No live proof seen, so ytm.js falls back to re-reading.

**(f) Likes**: one request per song, no batch, and they affect YouTube recommendations. Recommend a private "Liked Songs (Spotify)" playlist by default, real likes optional. [VERIFIED: read / INFERRED]

**(g) Search**: bursts get 429, or 403 "automated queries", for several minutes per network address. Metrolist runs 4 at once, then pauses 30 s, 1, 2, 3, 4, 5 min. [VERIFIED: read SearchLimits.kt, 2026-12-25]

**(h) Size**: 5,000 songs per playlist. [REPORTED: search extracts only]

**(i) Account**: `account/account_menu` gives name and email (handle sometimes). [VERIFIED: read Nov 2026 capture]

## 3. What would break this
- `ytcfg` out of reach: needs the page's main world (WebView `evaluateJavascript`, or `@grant none`). Fallback: `configFromHtml`.
- Google refusing sign-in inside a WebView (reports 07 and 10).
- Switching account mid-run: ytm.js stops.
- Reads lagging after writes: an immediate re-read may miss new songs.
- New page shapes: ytm.js raises `bad-shape` rather than returning a short list.

## 4. For the builder
All `POST /youtubei/v1/<endpoint>?prettyPrint=false`, `credentials:"include"`, body `{context: ytcfg INNERTUBE_CONTEXT, ...}`.
Headers: `Authorization: SAPISIDHASH <sec>_<sha1("<sec> <SAPISID> https://music.youtube.com")>`, `X-Origin`, `X-Goog-AuthUser` = `SESSION_INDEX`, `X-Goog-Visitor-Id`, `X-Youtube-Client-Name: 67`, `X-Youtube-Client-Version` from ytcfg; `X-Goog-PageId` for brand accounts.

| Need | Endpoint | Body |
|---|---|---|
| Account | account/account_menu | `{}` |
| Library | browse | `browseId:"FEmusic_liked_playlists"` |
| Playlist | browse | `browseId:"VL"+id` (Liked: `VLLM`) |
| Next page | browse | `continuation` |
| Search | search | `query`, `params` (songs `EgWKAQIIAWoMEA4QChADEAQQCRAF`, videos `EgWKAQIQAWoMEA4QChADEAQQCRAF`) |
| Create | playlist/create | `title, privacyStatus:"PRIVATE", videoIds` |
| Add | browse/edit_playlist | `playlistId, actions:[{action:"ACTION_ADD_VIDEO", addedVideoId, dedupeOption}]` |
| Like | like/like, like/removelike | `target:{videoId}` |

Code in `work/04-ytm-innertube/`: `ytm.js` (`YTM.fromPage(window)`; evidence tag on each shape), `fixtures/`, `ytm.test.js`, `browser-check.js`. Node tests: 30 pass, 11 of them on real responses from other projects.
Rules: save progress after each batch; on `uncertain` from `create`, call `findCreated` before retrying; on `gated`, stop creating for hours but keep filling existing playlists. Suggested pace: one creation every few minutes [INFERRED].

## 5. Not settled
- `DROP_DUPLICATE` live; largest accepted batch and `videoIds` seed.
- Exact creation threshold and how long the block lasts.
- Whether the phone layout exposes the same `ytcfg`.
- Official confirmation of the 5,000 limit.
- The video-filtered search answer: params come from ytmusicapi source; no capture of that reply was found.
