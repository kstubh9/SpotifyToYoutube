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
- Still running: Engine, Mood, Phones. Then Matches (needs Engine), integration, wave 3.

## Decisions
- One Gradle module with a package per part, not six modules: simpler, faster builds.
- SQLite directly instead of Room: the journal is an append-only list and a key-value table.
- Google's mirror of Maven Central comes first, because Central limits downloads from this machine's shared address.
- Never re-download Robolectric's Android jars here; use `/opt/robolectric` (Android 14 and 16).

## Credit limits and resumes
