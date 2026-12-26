# 15 - Risk and reliability (2026-12-26)

## 1. Answer
- **Both services' terms forbid automated access, and neither names an exception for your own data.** Real risk sits on the YouTube side: I found 3 user reports of YouTube accounts removed after using playlist scripts built on YTM's internal API (2020-2024; cause never proven, one restored within an hour). I found none for a Spotify account that only read its own playlists.
- **Fewer, larger, slower writes are the main protection.** 50 songs per request, 15-30 s apart, private playlists, at most 20 new playlists a day. Simulated active time (0-1% faults, 0.6 s per request): 500 songs 0.3-0.4 h, 2000 songs 1.2-1.4 h, 5000 songs 3.2-3.8 h; over 20 new playlists adds a second day.
- **`runner.js` works:** against a fake YTM, no tested crash or fault lost a song. Duplicates appeared in one forced case only (a write landing 30 min late on a server that accepts duplicates), and its repair step removed them. It has never talked to the real YTM.

**Lead, check first:** YTM has its own import (Settings > Privacy & data > "Transfer playlists from other apps"), reportedly TuneMyMusic underneath and free with YouTube Premium. It is the lowest-risk route for the playlists that only need creating.

## 2. Findings
**(a) Terms and accounts**
- Spotify User Guidelines ban "'crawling' or 'scraping', whether manually or by automated means, or otherwise using any automated means ... to view, access or collect information"; penalty is suspension or termination. Terms of Use last updated 4 Sep 2026. [DOCUMENTED, read in the Open Terms Archive copy: spotify.com/legal/user-guidelines; copy date of the guidelines unknown]
- YouTube ToS ban access "using any automated means (such as robots, botnets or scrapers)" and allow suspending the *Google account*. Two European copies add "or (c) as permitted by applicable law"; the Canadian copy does not. [DOCUMENTED, archive copies dated 5 Jan 2022: youtube.com/t/terms] Search shows a version dated 9 Jan 2026; I could not open it.
- GDPR Art. 20 covers playlists; Spotify's answer to it is the "Download your data" export (JSON, includes playlists and saved songs). [DOCUMENTED via search snippets: support.spotify.com/article/understanding-your-data] It does not license scraping. [INFERRED]
- YouTube reports: permanent ban "a few weeks later" for spam policy (Aug 2024), plus a commenter saying the tool gets accounts flagged [REPORTED: github.com/linsomniac/spotify_to_ytmusic/issues/75]; channels removed two days after use, restored within an hour of appeal (Jun 2024) [REPORTED: same repo, /issues/77]; a suspension the maintainer doubted was related (Nov 2020) [REPORTED: sigma67/ytmusicapi/issues/104].
- That tool sends **one request per song with a 0.1 s pause** [VERIFIED: read backend.py]. Reddit and Google's forum were not readable, so more cases may exist.
- Spotify suspensions found concern downloaders or librespot logins, not playlist reading. [REPORTED: community.spotify.com threads; zotify-dev/zotify/issues/314]

**(b) Limits**
- Creating playlists is the tight one: about 20 in 15 min triggered "You are creating too many playlists" (2020, ytmusicapi/issues/19); 26 create/edit/delete cycles in a loop (2023, PR 400); in Jul 2026 HTTP 200 with a dialog instead of an id, account-wide, "over an hour so far" (PR 963). [REPORTED]
- YouTube Help: daily limit on *public* playlists, number unpublished (support.google.com/youtube/answer/57792). [DOCUMENTED, snippet] Create them PRIVATE.
- Search: 5,678 calls before a limit (PR 400); the ytmusicapi author reports "hundreds to thousands of searches per hour" without one. [REPORTED]
- New playlists reject edits (409/400) for up to ~20 s. [REPORTED: PR 963]
- Spotify: `api.spotify.com` with the web-player token gives 429s, while Pathfinder still served playlists on 21 Dec 2026 (ReChord-iOS/issues/3). Retry-After seen: 1-10 s (stiefenm/spoton/issues/155). [REPORTED]

**(c) Runner** [VERIFIED: ran it]
- 27 tests pass: a crash at all 168 steps x 4 server behaviours, 783 double crashes, 10 fault types on every request, 1,500 random storms with 2,457 crashes, undo with a crash at every step.
- Breaking 10 safety rules one at a time turned the tests red every time.
- In real Chromium with IndexedDB, 55 tabs killed over 25 runs: all completed correctly.

## 3. What would break this
- YTM changing response shapes: unknown answers count as "unclear" and are re-read, never blindly repeated.
- A write landing after the ~100 s re-read window, if YTM accepts duplicates: `audit()` finds the copy and `repairDuplicates()` removes it.
- YTM storing another version of a song (ytmusicapi/issues/674) *and* the answer being lost: needs the `sameSong` hook, else one near-duplicate.

## 4. For the builder
- **Files** in `work/15-risk-reliability/`: `runner.js`, `idb-storage.js`, `fake-ytm.js`, `runner.test.js`, `mutants.js`, `browser-kill.js`, `estimate.js`. Transport interface: header of `runner.js`.
- **Pacing:** search 1.2-2 s, 2 min rest per 400; reads 0.7-1.3 s; writes 15-30 s; creates 90-150 s, 20 per 24 h; 200 writes per 24 h.
- **Backoff:** 429 or "automated queries": about 1, 4, 16, 60 min with jitter, never under Retry-After, then stop 12 h. Dialog or "too many playlists": no creates for 24 h, keep filling existing ones. 401/403: stop at once.
- **Adding:** `browse/edit_playlist` with `ACTION_ADD_VIDEO`, **without** `dedupeOption`: ytmusicapi documents that YTM then rejects the whole batch if a song is already there. Use it as a second net only.
- **Verify:** compare returned `setVideoId`s and the header count after each batch; full re-read on any mismatch and at the end of each playlist. Match on `setVideoId`; take both the play-button `videoId` and the menu's `removedVideoId` (as `altVideoId`).
- **Backup:** journal record `{type:'backup', id, title, items:[[videoId,setVideoId,title]]}` for every target before the first write. Offer it as a download too.
- **Unclear create:** the description carries `ref:<jobId>:<key>`; on resume, look for it before creating again.
- **Undo:** removes only journaled `setVideoId`s absent from the backup, then playlists the job created that are empty.
- **Lock:** pass `navigator.locks` so two tabs cannot run at once. Pair only playlists the user owns.
- **Storage:** IndexedDB with `durability:'strict'` (Chrome defaults to relaxed since 121).
- **Privacy:** journal, backup and matches stay on the phone; only requests to Spotify and YouTube leave it. Never store cookies or tokens.
- **Updates:** a hostile update runs inside both logged-in pages and could act as the user. No `@updateURL`/`@downloadURL`, no `@require`, no remote code, minimal `@connect`/`@match`; for an APK, no self-update. Offer "delete all data"; uninstall afterwards.

## 5. Open
- Real YTM batch maximum (101 in one request appears in ytmusicapi's tests) and the real duplicate-rejection response.
- Whether the built-in import merges into existing playlists, and whether it lifts the 500-song cap for Premium: sources conflict.
- Whether transfers ever caused spam enforcement; export delivery time; EU Data Act/DMA.
