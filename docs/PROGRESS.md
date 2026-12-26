# Build progress

Read `docs/APP_PLAN.md` first. Times are UTC (the person is at UTC+5:30).

- Build started: 2026-12-26 21:54

## Done
- Step 0: research and prototype tests moved into `docs/research` and `test/`.
- Step 1: `android/` skeleton builds; scripts run in QuickJS on a simulated phone. Contract: `contract/Contract.kt`.

- 22:04 Virtual phones work on GitHub: the skeleton opens on Android 8, 10, 13, 14 and 16. Android 17 still to add.

## Next
- Wave 1: four agents (Spotify, YouTube Music, Engine, Interface), each in its own worktree. Lead merges.

## Decisions
- One Gradle module with a package per part, not six modules: simpler, faster builds.
- SQLite directly instead of Room: the journal is an append-only list and a key-value table.
- Google's mirror of Maven Central comes first, because Central limits downloads from this machine's shared address.
- Never re-download Robolectric's Android jars here; use `/opt/robolectric` (Android 14 and 16).

## Credit limits and resumes
