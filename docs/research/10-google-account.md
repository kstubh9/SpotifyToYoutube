# 10 Google account: what about this user's Google situation could sink the plan?

## 1. Answer
1. Full storage does not block signing in and, as far as I can tell, does not touch YTM playlists. It does break inbound Gmail, new Drive/Docs files and Takeout-to-Drive. Avoid Apps Script, Colab, Sheets, Takeout, and any step that needs an email to arrive there.
2. The real risk is writing to the wrong identity: a second Google account, or a second channel on the same account (each has its own library). Use a sign-in space holding only the YTM account (Firefox, Edge or an app WebView; not Chrome), read the identity from the page, and show it once before writing.
3. The user already has YTM playlists, so the identity that shows them can own playlists. "I see your playlists" is the best check; a missing Premium flag is a second alarm.

support.google.com is blocked here. [DOCUMENTED*] = Google's wording as quoted by search results; pages undated, not opened.

## 2. Findings
**(a) Full storage**
- Sign-in still works. No Drive uploads, no new or edited Docs/Sheets/Slides/Forms, no Photos backup. [DOCUMENTED*: /drive/answer/6374270, /drive/answer/9312312]
- Gmail: "You can't send or receive messages. Messages sent to you are returned to the sender." [DOCUMENTED*: /accounts/answer/2736362] Assume it is lost.
- So a Spotify export confirmation or an emailed Spotify login code sent to that Gmail may never arrive. Spotify does use both. [REPORTED: community.spotify.com, shuffl.fm] Which address the Spotify account uses is unknown.
- Takeout "Add to Drive" counts toward storage. [DOCUMENTED*: /accounts/answer/3024190] New Apps Script projects and Colab notebooks are Drive files, so expect failure. [INFERRED]
- YouTube is not on Google's list of what uses storage, and no source links storage to playlist writes. [INFERRED, untested] YTM uploads: separate allowance, 100,000 songs. [REPORTED: community thread 346087656]

**(b) Two years over quota**: Gmail, Photos and Drive content may be deleted, with at least 3 months' notice. YouTube is exempt from this rule. [DOCUMENTED*: /googleone/answer/9312312] No 2026 change found.

**(c) Identity**
- Chrome on Android uses "Mirror", which puts the phone's Google accounts into web cookies when Chrome is signed in. [VERIFIED: Chromium source] So both accounts can appear, and index 0 may be the wrong one. [INFERRED]
- AuthUser/SESSION_INDEX is a position, not an identity, and it can shift. An out-of-range index returns HTTP 200 with no account header. [REPORTED: live tests 2026-11-18 ruta-wave, 2026-11-27 unrecorded; GitHub docs]
- Second/brand channels need `X-Goog-PageId` and/or `context.user.onBehalfOfUser`. [VERIFIED: ytmusicapi, yt-dlp source] A guessed value gives 401. [REPORTED: BitChord source]
- Metrolist put a user in the wrong account after they picked the right one. [REPORTED: #5385, 2026-11-26, open]
- No channel: the account still has a library, but `playlist/create` answers with `actions[].channelCreationFormEndpoint` instead of `playlistId`. [VERIFIED: handled in the source of 3 projects: SongMirror, MelodyShift, export-liked-yt-music; not reproduced live]

**(d) Sign-in**
- A plain Android WebView works today in shipping apps: Metrolist (16.7k stars, pushed 2026-12-26) and a BitChord fork open `accounts.google.com/ServiceLogin?continue=https://music.youtube.com` with the default user agent. [VERIFIED: source] Google can block it at any time; recent "may not be secure" reports I found are desktop or iPad. [REPORTED]
- WebView traps: a JS bridge plus wrapped fetch made Google refuse the page (mixmusic #1398, 2026-12-18); an old WebView froze (WaveBits #1, 2026-12-07); after login the page went to Google Play or `intent://` (Metrolist #5351, 2026-11-25; BitChord #2222, 2026-12-05). [REPORTED]
- WebView passkeys are off unless the app opts in; "Try another way" gives password or prompt. [DOCUMENTED*: Android docs, Google help] 2-step prompts go to any Android phone signed in to the account, so this same phone should get them. [DOCUMENTED* / INFERRED]
- Firefox and Edge Android: no 2026 block reports found; official supported list not opened.
- OAuth device-code tokens are refused by the YTM web client (HTTP 400). [REPORTED: mixmusic #1398; ytmusicapi #813, open]

**(e) Limits**: supervised accounts can use YTM; some features are off and playlists default to private. Under channel permissions only the Owner can create playlists. [DOCUMENTED*: /youtube/answer/10314074, /youtubemusic/answer/7205933] Workspace: not settled; an existing library makes it moot.

**(f) Premium**: no sign that writes need it. [INFERRED] Benefits cover every channel the paying account owns [DOCUMENTED*: /youtube/answer/6312076], so Premium identifies the account, not the channel. There is a daily cap on *public* playlists per channel, number unpublished. [DOCUMENTED*: /youtube/answer/57792] Create as PRIVATE.

**(g) Cleanup**
- Clearing cookies does not end Google's session; `accounts.google.com/Logout` does, for every account in that browser. [REPORTED: comments in a BitChord fork and unrecorded]
- Order: Logout page, then clear cookies and web storage. Optional check: Google Account > Security & sign-in > Your devices > Manage all devices. Sessions are signed out one by one. [DOCUMENTED*: /mail/answer/8154] Pick the browser session, not the phone itself, or the YTM and Gmail apps may be signed out. [INFERRED]

## 3. What would break this
Google blocking WebView sign-in; `getAccountSwitcherEndpoint` changing; Android opening music.youtube.com in the YTM app; Spotify's email being the full Gmail.

## 4. For the builder
Code: `work/10-google-account/preflight.mjs` (8 tests pass on synthetic fixtures; never run on a live account).

**Pre-flight, automatic**
1. Host is music.youtube.com. ytcfg: `LOGGED_IN` true; read `SESSION_INDEX`, `DELEGATED_SESSION_ID`, `DATASYNC_ID` (`user||` own, `page||user` second channel), `IS_SUBSCRIBER`.
2. POST `account/account_menu` with the exact headers used for writes. No `activeAccountHeaderRenderer` = stop.
3. GET `/getAccountSwitcherEndpoint` (strip `)]}'`): email, handle, `hasChannel`, `isSelected`, other accounts. One live test got 0 accounts from `accounts_list`; use that only as fallback.
4. The two names must match, else stop.
5. `IS_SUBSCRIBER` false, or no playlists found = "probably the wrong account". (True seen on one Premium account, unrecorded, 2026-11-25.)
6. Save a hash of user id + page id. A different hash on resume = stop.
7. The first new playlist is the canary: create, read back, then continue. `channelCreationFormEndpoint`, 401, or `GFEEDBACK logged_in=0` = stop.
8. Send page id only if the page gave one. Never retry a failed write as another identity.

**Confirmation (once, after matching, before the first write)**
> **Is this the right YouTube Music account?**
> {photo} {name} · {handle}
> {email}
> {N} playlists here, including "{A}", "{B}" and "{C}"
>
> **What will happen**
> Add {x} missing songs to {m} of these playlists
> Create {k} new private playlists
> Nothing gets deleted, renamed or reordered.
>
> [Yes, use this account]  [Switch account or channel]

If check 5 fails, show this first: "This may be the wrong account. It has no {playlists / Music Premium}."
No channel: "YouTube needs a channel on this account before it can save playlists. In YouTube Music, tap New playlist and follow the prompt, then tap Try again."
Signed out: "You've been signed out. Sign in again to carry on. Songs already copied are safe."

## 5. Open
Playlist writes with full storage (never tested; canary covers it). Spotify account's email. Whether the user has a second channel. Workspace. Google sign-in on Firefox/Edge Android today.
