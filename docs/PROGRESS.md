# Build progress

Read `docs/APP_PLAN.md` first. Times are UTC (the person is at UTC+5:30).

- Build started: 2026-12-26 21:54

## Done
- Step 0: research and prototype tests moved into `docs/research` and `test/`.
- Step 1: `android/` skeleton builds; scripts run in QuickJS on a simulated phone. Contract: `contract/Contract.kt`.

- 22:04 Virtual phones work on GitHub: the skeleton opens on Android 8, 10, 13, 14 and 16. Android 17 still to add.

- 22:08 Agent 1 (Spotify) merged: 30 app tests, 19 script tests. Its hidden page still needs a run on a virtual phone.

- 22:09 Agent 2 (YouTube Music) merged: 34 app tests, 27 script tests. Not yet run in a real Android WebView.

- 22:24 Agent 4 (Interface) merged: every screen, 25 tests, 310 rendered images. 2-3 taps after sign-in. Runs on sample data until the engine is in.

- 22:27 Release script works: signed, minified, 4.8 MB, not debuggable. The key is outside the repo.

- 22:31 Interface follow-up merged (agent reports 96 of 96 app tests).

## Next
- Last virtual phone run (undo, minified build), then the final report. Everything else is for later.

## Decisions
- One Gradle module with a package per part, not six modules: simpler, faster builds.
- SQLite directly instead of Room: the journal is an append-only list and a key-value table.
- Google's mirror of Maven Central comes first, because Central limits downloads from this machine's shared address.
- Never re-download Robolectric's Android jars here; use `/opt/robolectric` (Android 14 and 16).

- 22:39 Agent 3 (Engine) merged and wired to the real parts and screens: 143 of 143 app tests on the merged code. Not yet run on a virtual phone.

- 23:19 Agent 6 (Matches) merged: listening, approvals, version swaps. 165 of 165 app tests on the merged code. Data-loss agent is reviewing the swap code.

- 01:59 Agent 5 (Mood) merged. Wikidata was down (1 request a minute), so genres come from a hand-written list of about 4,900 artists, not Wikidata. On a real library of several hundred songs: 7 groups, every song once, 69% agreement with a sorting done by hand (73% when genres and energy are given). Weak: one large pop group mixes slow and fast songs; being improved.

- 02:09 Agent 10 (Privacy) merged: pages limited to official hosts with the address shown, no phone-to-phone copy of cookies, sign-in hidden from recent apps, full clean-up on delete, licences page. Lock screen can hide playlist names. 182 of 182 app tests. The owner's phone model and library counts were taken out of the public docs (still in the history).

- 02:26 Mood follow-up merged: 70% agreement on the real library without energy (was 69%), 73% with. Slow songs are now mostly apart (53 of 82 in the slow group), but one pop group is still large and mixed. 186 of 186 app tests.
- The person asked to wrap up now; agents 7, 8 and 9 were told to finish what they have.

- 02:34 Agent 9 (Design) merged: honest stop reasons, no dead ends, one tap fewer (4 to 5 from first open to copying), checks for cut text and small buttons. 203 of 203 app tests.
- Virtual Android 14: sign-ins, plan, start, home, screen off, rotation and kill -9 passed on debug and minified builds. A whole transfer to the end is being run.

- 02:55 Agent 7 (Data loss) merged: 25 of its 35 new tests failed on the old code. Fixed: undo could take songs the person added by hand, a swap could lose a song, account change mid-run, second copies on restore, and more. Known and left: see the final report.

- 03:39 Agent 8 (Phones) done. Virtual Android 14, final version: whole copy finished with the expected 62 songs, with screen off, kill, rotation and lost network on the way. Its script missed the undo button, so undo is being rerun, also on the minified build.
- Signed app: `android/release/cratehop-2.0.3.apk`.

- 04:11 Last run on 2.0.0, normal build: everything passed, undo included.
- 2.0.1: Spotify's sign-in page did not show on the owner's phone (Google's did). Likely cause: the page was told the screen is 0 high. Fixed; the message about a page that is not allowed now names it. Waiting for the owner to confirm.

- 05:38 2.0.2: on the owner's phone the copy stopped in the background, without a notification. Opening the app now asks for the protected job again, with the foreground service as fallback; short slices show the notification too; diagnostics say why Android stopped the work. 241 app tests.

- 07:31 2.0.3 being tested: service and job together (the job alone was slow on the owner's phone), looked-up songs shown in the notification and the app, speed per state in the diagnostics. 242 app tests.

- 07:50 2.0.3 released: minified build passed all 12 steps on virtual Android 14. The second job (crash, restart) stopped at the pretend Spotify page and was not repeated. Background speed is still unproven: the screen-off numbers mix searching with the planned pauses between writes. Wait for the owner's diagnostics.

- 16:52 2.1.0 SongMover: new interface, 243 app tests passed, first phone run of the release build passed all steps. Final code (message pill, song and video switch) is being run again.

- 17:20 2.1.0 final code on virtual Android 14: kill, crash and restart job passed. Release job passed all steps but "no network": the copy was already finished when the network was cut, so no request could follow. The same step passed in the run before. Make the pretend library larger for that step.

## Notes for the lead
- Agents used so far: 1 Spotify, 2 YouTube Music, 3 Engine, 4 Interface, 5 Mood, 8 Phones. Still to start: 6 Matches (after Engine), then 7 Data loss, 9 Design, 10 Privacy.
- Each agent works in `.claude/worktrees/agent-*`, branch `worktree-agent-*`. New worktrees start from an old commit: tell the agent to merge this branch first.
- Agent 8 pushes to this branch itself, so fetch and merge before pushing.
- Signing key and password are in the session's scratchpad under `keep/`. Send both to the person with the final app. Build with `android/release.sh`.
- Delivery: commit the APK, give the raw.githubusercontent.com link pinned to that commit, and attach it in the chat. No GitHub release.
- Final app: raise versionCode, check that no debug wiring or sample data is in the release build.

## Credit limits and resumes
- 22:35 Hourly wake-up arrived as planned. No credit limit so far, no paid extra usage.
- Credit limit 1: reached some time after 23:19, reset at 00:40, work resumed at 01:35 by the hourly wake-up (the container had restarted; nothing was lost). Four agents were cut off and continued: Mood, Phones, Data loss, Privacy. Next reset 06:30. No paid extra usage.
