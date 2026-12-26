# Cratehop for Android: spec and build plan

Status: **planning, on hold: the person said not to start yet (2026-12-27). Build only after they say go.** Nothing below is built yet, except the sign-in test in `signin-test/`.
This file is the source of truth for the build. After any interruption, read it and `docs/PROGRESS.md`, then continue.

## 1. Goal

One Android app that moves a Spotify library into YouTube Music and keeps it up to date.
No computer, browser add-on, file export or Spotify Premium. It runs with the screen off.

| Today (browser script) | In the app |
|---|---|
| Install Firefox, Violentmonkey and a script | Install one app |
| Export files, then pick them | Sign in to Spotify; the app reads the playlists |
| Screen on, tab open | Runs in the background with a notification |
| Tap Continue after an interruption | Carries on by itself |
| Review every pairing in a long list | Only asks about the ones it is unsure of |

Success: from opening the app to a running transfer takes two sign-ins and at most three more taps.

## 2. Rules that never bend

1. A transfer only creates playlists and adds songs. It never removes, moves, renames or reorders anything.
2. Removing exists in two places only, both started by the person: **Undo**, and an approved swap in **Fix versions**.
   Both can only touch songs that Cratehop added and recorded.
3. A backup and a journal entry are saved on the phone before every change. If saving fails, the change is not made.
4. After an unclear answer, read again before writing again.
5. Doubtful matches are never added without approval.
6. Passwords are typed only on Spotify's and Google's own pages. Cookies and tokens never leave the phone, never appear in logs
   and are never shown. No analytics, no server, no remote code, no self-update.
7. The account is shown and confirmed before the first write. A different account on resume stops the job.
8. Pacing stays slow: songs in batches of 50, 15-30 s apart; new playlists 90-150 s apart, 20 per 24 h, always private.

## 3. Screens

1. **Welcome**: what it does, that it is unofficial and that automated tools are against YouTube's terms.
2. **Connect**: two cards, Spotify and YouTube Music, with the account shown on each. "Use an Exportify file instead" is a quiet link.
3. **Your playlists**: one list, everything preselected. Each row says what will happen: *Add 12 missing to Gym* or *New playlist*.
   Unsure pairings sit on top under "Check these". Search, select all, Liked Songs as its own row.
4. **Sort by mood?** Asked for Liked Songs and any playlist over 150 songs, never done unasked:
   *Keep as one playlist* / *Split by mood* / *Both*. A split shows 4-8 suggested playlists, movable songs and editable names.
   Every song lands in exactly one, and the totals are shown.
5. **Start**: what will be added, a time estimate, one button. The first run adds 5 songs, checks them, then goes on.
6. **Progress**: current playlist, songs done, time left, plain reason for any wait, Pause. The same in the notification.
7. **Check matches**: one song at a time. Spotify song above, suggestion below, play button, *Same song* / *Not it* / *Other versions* / *Never ask again*.
8. **Done**: added, already there, not found, waiting for you. Copy or share the missing list.
9. **Home, after the first transfer**: last sync, songs waiting for approval, sync switch, history.
10. **History**: every transfer, with undo for one playlist or the whole run, and restore from backup (adds back what is missing).
11. **Settings**: sync (off / daily / weekly, Wi-Fi only), battery help for this phone brand, sign out, export diagnostics (no private data), delete everything.

Design: its own look, not FreeYourMusic's. Material 3 with a custom theme, light and dark, one accent colour, large touch targets,
cover art where it helps. Plain English, sentence case. Works with TalkBack, 200% text, small phones and landscape.

## 4. Extras the person asked for

- **Keep in sync**: adds only songs saved on Spotify since the last run. Never removes. Sends one quiet notification with the result.
- **Sort by mood**: see screen 4; the app asks first.
- **Listen before approving**: plays the suggestion through their own signed-in YouTube Music, or opens it in the YouTube Music app.
- **Fix versions**: finds lyric videos, live versions and fan uploads that Cratehop added, and offers the official song. Each swap is
  approved by the person, adds the new one first, verifies it, then removes the old one, and can be reversed.

## 5. How it is built

| Part | Choice | Why |
|---|---|---|
| App | Kotlin, Jetpack Compose, Material 3, min Android 8 | Standard, builds in the cloud session |
| Transfer rules | The existing `src/*.js`, unchanged, inside QuickJS (`quickjs-kt`) | Already moved 500+ songs on a real account. Checked: same output as Node on a real 533-song list |
| Talking to YouTube Music | Requests from a hidden, signed-in music.youtube.com page | Keeps the session alive and matches what worked; plain HTTP clients lose the session within hours |
| Reading Spotify | Hidden open.spotify.com page, desktop layout, `src/spotify-reader.js` | Checked against the live public player on 2026-12-26: token seen, all request codes found |
| Timing | Native clock, not page timers | Hidden pages slow their timers |
| Storage | Room database: journal, backups, matches, settings | Survives a killed app; one transaction per step |
| Background | Android 14+: user-initiated transfer job. Older: foreground service. Sync: WorkManager | The normal service type is limited to 6 h a day |
| Mood data | Small bundled table, artist to genre and language, from Wikidata (CC0); richer data when an Exportify file is used | The player gives no genre. Nothing about the library is sent anywhere |

Modules: `core-js` (shared scripts), `engine` (QuickJS host, journal, scheduler), `spotify`, `ytm`, `mood`, `app` (interface).
Playlists made by the browser version are recognised by the marker in their description, so nothing is copied twice.

Sign-in: Google's page is left untouched (default identity, no scripts). Spotify's page uses the phone-browser identity, and
phone number + texted code is the main path. A "Done" button backs up automatic detection.

## 6. Checks

| Level | What | Where |
|---|---|---|
| Rules | Existing suites, plus every new rule; same cases through Node and QuickJS, results must be identical | Cloud session |
| Transfer | Fake YouTube Music and fake Spotify: killed at every step, dropped answers, rate limits, signed out, wrong account, full playlist | Cloud session |
| Safety | A test that fails if any request other than Undo or an approved swap removes something | Cloud session |
| Screens | Rendered images of every screen: light, dark, small phone, 200% text | Cloud session |
| Real Android | Emulators (Android 8, 10, 13, 14, 16, 17): install, screen off, killed app, reboot, rotation, no network, update over an older version | GitHub Actions |
| Live, signed out | Spotify's public player still matches the reader | Cloud session |
| Live, signed in | **Only possible on the person's phone** | Morning test |

Known: GitHub's machine offers hardware acceleration (`/dev/kvm`) and its logs are readable from here, but the first try did not start
the emulator. Fixing that is step 1. Fallback: simulated Android (Robolectric), which works here.

### Sign-in test on a real phone (OnePlus, Android 17, WebView 159), 2026-12-27

- Both sign-ins work inside an app. Spotify: phone-browser identity, first try.
- Spotify reading is complete: 541 of 541 liked songs, 9 playlists, 58 of 58 songs in the first one.
- YouTube Music reading works in the phone and desktop layouts, with equal results (12 playlists, 68 songs in the first one).
- Screen off: all 8 reads worked, but only 3 ran with the screen off. The run took 306 s where about 135 s was expected, and the
  slowest read took 12.2 s. So work continues in the background but is slowed down, cause unknown.
  To do: measure where the time goes, never rely on timers being punctual, and test 30+ minutes locked on this phone.
- Not tested: writing, long runs, session renewal after hours. Add Android 17 to the emulator list.

## 7. Agents

10 in total, at most 4 at once. More at once would use credits faster without finishing sooner, because they would edit the same files.
The lead does the architecture, merges, final decisions and release. Each agent gets its own folder, written contract and exit test.

| Wave | Agent | Job | Done when |
|---|---|---|---|
| 1 Build | 1 Spotify | Sign-in, reading, finding new songs, Exportify import | Reads a fake 5,000-song library and survives changed request codes |
| 1 Build | 2 YouTube Music | Sign-in, account check, hidden page requests, session renewal | Existing client tests pass through the app's bridge |
| 1 Build | 3 Engine | QuickJS host, journal, background job, resume, sync, undo | Killed at every step, nothing lost or doubled |
| 1 Build | 4 Interface | Design system and all screens on sample data | Every screen rendered in all variants |
| 2 Extras | 5 Mood | Genre table, sorting, split preview | Splits a 525-song library with every song used once |
| 2 Extras | 6 Matches | Listening, approving, Fix versions | A swap interrupted at any step never loses a song |
| 3 Attack | 7 Data loss | Tries to make it delete, double or misplace songs | All findings fixed and covered by tests |
| 3 Attack | 8 Phones | Emulator runs, brand battery limits, updates | All listed Android versions pass, or the failure is reported |
| 3 Attack | 9 Design | Judges every screen for clarity, effort and accessibility | No step without a reason, no unexplained wait |
| 3 Attack | 10 Privacy | Looks for leaked logins, unsafe pages, exposed app parts | No private data in logs, files, backups or the repo |

## 8. Order of work

0. Move reusable prototypes into the repo. Create `docs/PROGRESS.md`.
1. Project skeleton, module contracts, build script, emulator workflow.
2. Wave 1, then one full fake transfer from sign-in to done.
3. Wave 2.
4. Wave 3, fixes, wave 3 checks again on the fixed app.
5. Release build, signing key, install and update test, README, morning test list. This session may not create GitHub releases, and that
   is not to be worked around: deliver the APK as a direct download from this branch and in the chat. The person can publish a release later.

If time or credits run short, cut in this order: Fix versions, Restore, landscape polish. Never cut the checks in section 6.

## 9. Working overnight

- Commit and push after every finished step, and update `docs/PROGRESS.md` with what is done, what is next and the time.
- An hourly scheduled task wakes this session. It is switched off until the person says go; switch it on then. It continues if work remains and deletes itself when finished.
- When included credits run out: stop, wait for the reset, continue. Stop if usage ever switches to paid extra usage.
- The person approved the permissions this work needs, so routine ones need no question. That does not cover the "Never" list below.
- No questions overnight. Take the safest option and write it under "Decisions" in the progress file.
- Never: sign in anywhere, touch other branches, open a pull request, change the browser script's release link, or commit personal data.
- Signing key: made for the release, never committed, sent to the person to keep. Without it, updates cannot install over the app.

## 10. What cannot be promised

- Real sign-ins and real transfers cannot be tested without the person. The sign-in test in `signin-test/` covers the riskiest part first.
- Google or Spotify can change their pages at any time.
- Automated tools are against YouTube's terms. Slow pacing lowers the risk and does not remove it.
- Some phone brands stop background apps whatever the app does. The app then resumes and says why it paused.

## 11. Final report

What was built and what was cut, test results including failures, decisions made alone, start and end time, how often credits ran out
and when work resumed, agents used, and the list of things to try on the phone.
