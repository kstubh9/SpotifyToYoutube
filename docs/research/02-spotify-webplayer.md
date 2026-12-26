# 02 Reading Spotify from inside open.spotify.com

## 1. Answer
Hook `fetch` and XHR at document-start in the page's own world, reuse the bearer the player sends, and call pathfinder `libraryV3`, `fetchPlaylist` and `fetchLibraryTracks` from that page.
Load the page with a **desktop user agent**. The phone layout is a different app with other operations and no library page.
Find query hashes at run time (player's requests, then its bundles, then pinned). Do not use `api.spotify.com/v1`: it returns 429 to this token.

No live signed-in run was possible here (Spotify hosts are blocked). Live claims below come from other projects.

## 2. Findings
**(a) Token**
- Observing is the common method: Trackhop, PDP-Connect, lokal, Natki, VinylPC. [VERIFIED: read the source]
- Generating one needs a TOTP secret held in the bundle (versions 61/60/59 on 2026-12-03), and those versions rotate. [VERIFIED: read a bundle slice in MusicBot]
- Only `Authorization` is required. `client-token`, `app-platform` and `spotify-app-version` are optional; replay them if seen. [REPORTED: folia-android 2026-10-22; MusicBot 2026-12-03, anonymous; spclient header matrix, tal/spotify-playlist 2026-08-04]
- Reject `isAnonymous:true`. Tokens last about 1 h; on 401, reload the page and observe again. [VERIFIED: read the source]

**(b) Calls**
- Playlist, library and error shapes match published captures (June to Dec 2026). My parsers pass on trimmed copies. [VERIFIED: ran it]
- The Liked Songs shape has no public capture. Field names agree with a live account test of 1,288 songs. [REPORTED: Lumen 2026-11-26]
- Two of three pinned hashes changed between 3 and 21 Dec 2026. [VERIFIED: read Trackhop's hash registry]
- Liked Songs may now open as a normal playlist (`format:"liked-songs"`), so the player may never send `fetchLibraryTracks`. Take its hash from the bundle. [REPORTED: spotifusion 2026-10-15]
- One project says liked `totalCount` can describe only the returned window. My pager reads until a short page. [REPORTED: Switify source, undated]

**(c)** `/v1` returns 429 to web-player tokens. [REPORTED: Trackhop, since Dec 2025; folia 2026-10-22; Lumen 2026-11-26]

**(d)** ISRC is absent from pathfinder but available one track at a time from spclient `metadata/4`, 10 of 10. [REPORTED: Lumen 2026-11-26] An older note (songmirror, July 2026) got 404. Treat it as optional, for doubtful matches only.

**(e)** With `flatten:false`, playlists inside folders are hidden: 10 playlists + 4 folders, against 34 playlists with `flatten:true, includeFoldersWhenFlattening:false`. [REPORTED: Glidify, measured 2026-08-13]

**(f)** Scrolling the virtual list and collecting rows by `aria-rowindex` works on my stand-in page (500 rows). [VERIFIED: ran it] The selectors come from a liked-songs sorter userscript, not from the live page. It has no added-date and loses local files. Last resort only.

**(g)** In Chromium, on a stand-in page: [VERIFIED: ran it]
- CSP blocks an injected inline `<script>`; a document-start hook still runs.
- An active service worker does not hide calls from the hook.
- Requests made inside a Worker are not seen. Existing hooks succeed, so the player's calls run on the main thread. [INFERRED]
- A late hook sees nothing until the next request.

**Mobile:** a phone user agent gets the `mobile-web-player` bundle, with `queryPlaylist`-style operations and a "use the app" prompt in place of Your Library. [REPORTED: commercial-break-break Dec 2026; openfy, undated] Desktop UA loads the desktop bundle in an Android WebView. [REPORTED: openfy; Trackhop and lokal set one in source]

**Shortcut for the lead:** Trackhop (AGPL-3.0 Android app, pushed 2026-12-26) already does Spotify web login to YouTube Music on the phone. I did not run it.

## 3. What would break this
- Spotify moves calls into a Worker, enforces `client-token`, or drops persisted queries.
- Browser "Desktop site" not applied, or WebView UA still containing `wv`.
- Playlist edited while being read: detected by `revisionId`; retried once.
- Rate limits: thresholds unknown. Default is one request at a time, 250 ms apart, and it stops if asked to wait over 120 s.

## 4. Builder details
POST `https://api-partner.spotify.com/pathfinder/v2/query`
Body: `{variables, operationName, extensions:{persistedQuery:{version:1,sha256Hash}}}`

| Operation | Variables | Rows at | Page |
|---|---|---|---|
| libraryV3 | `filters:["Playlists"], order:null, textFilter:"", features:[…], limit, offset, flatten:true, expandedFolders:[], folderUri:null, includeFoldersWhenFlattening:false` | `data.me.libraryV3.items[].item.data` | 50 |
| fetchPlaylist | `uri, offset, limit, enableWatchFeedEntrypoint:false` | `data.playlistV2.content.items[].itemV2.data` | 100 |
| fetchLibraryTracks | `offset, limit` | `data.me.library.tracks.items[].track` | 50 |

- Track: `name`, `artists.items[].profile.name`, `albumOfTrack.name`, `playability.{playable,reason}`, `contentRating.label`.
- Playlist rows: `uri`, `trackDuration.totalMilliseconds`. Liked rows: URI is `track._uri`, and the field is `duration.totalMilliseconds`.
- Keep `playable:false` tracks; they may exist on YTM. Local files have `artistName`, `albumName`, `localTrackDuration`.
- Advance by raw row count, not parsed count.
- Stale hash: HTTP 200 `PersistedQueryNotFound`, or 412.
- Hash regex: `"NAME","query","<64 hex>"` in `open.spotifycdn.com/cdn/build/web-player/*.js`; more chunk URLs are in `/service-worker.js`.
- Second playlist list: spclient `playlist/v2/user/{username}/rootlist?decorate=…` with `accept: application/json` (otherwise protobuf). Folders are `start-group`/`end-group` rows.
- ISRC: spclient `metadata/4/track/{32-hex gid}?market=from_token`, then `external_id[type=isrc]`.

Code: `work/02-spotify-webplayer/spotify-reader.js`. Tests: `test/reader.test.js` (14 of 14 pass), `test/browser.test.js` (7 checks pass). Each JSON fixture states REAL or INFERRED in `_evidence`; most rows are trimmed captures. The liked page and ISRC sample are INFERRED.

## 5. Open questions
- Not run against a live signed-in account, on a phone or anywhere else.
- Does "Desktop site" in each Android browser yield the desktop bundle? (UA client hints untested.)
- Does `fetchLibraryTracks` still return everything for every account? Compare with the `count` on the Liked Songs row in `libraryV3`; the module does this.
- Largest safe page size: 200 to 1000 reported to work, but one project saw poorer metadata at 500.
