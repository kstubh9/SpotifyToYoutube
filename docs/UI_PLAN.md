# New interface: plan

Status: **waiting for the owner's choices. Nothing is built.**

## What is wrong now
- The look was designed as "a crate of records from the fifties": petrol and mustard, Barlow Semi Condensed, corners of 3 to 12 dp.
- Drawn sleeves stand in for covers. A music app without real covers looks unfinished.
- Home is one long list in which everything has the same weight. No navigation bar.
- Old icon set (Material Icons, no longer updated), small and in mixed weights.
- Too much explaining text. Little motion.

## Findings
- YouTube Music: full-screen covers on Now Playing, cover sets the player's colours (Android Authority, Ubergizmo, 2026). Its look is what the person sees right after using Cratehop.
- Android 16 and 17: Material 3 Expressive, with bigger type, rounder shapes, springy motion, more blur in the system itself. Google's own study: key elements found up to 4 times faster, and seen as more modern; a strong minority prefers calmer versions.
- material3 1.5.0, which the app already uses, contains WavyProgressIndicator, ButtonGroup, LoadingIndicator, MotionScheme and MaterialShapes. Some are marked experimental, so keep each behind one function of ours.
- Google Sans Flex, Figtree and Geist are free to ship (SIL OFL). Hindi, Arabic and others fall back to the phone's font: check line heights.
- Other transfer apps get complaints about wrong matches and unclear results. The "Same song?" screen is where Cratehop can be better.

## Directions (same three screens drawn for each)
- A, cover glow: covers large, their colour lights the screen, white buttons, dark. Figtree.
- B, Material You: colours from the wallpaper, big soft shapes, wavy progress, light and dark. Google Sans Flex.
- C, big type: black, white, one loud colour, huge numbers. Geist.
- Proposal: A as the base, with B's motion, wavy progress and button shapes.

## The same in every direction
1. Three tabs: Home (what is happening, what needs you), Playlists, Activity (past copies, undo, not found). Settings behind the gear.
2. Real covers for playlists and songs, kept in a small cache. No cover: a plain colour from the name.
3. Copying screen like a player: cover, song, progress, one big pause button.
4. "Same song?" with both covers side by side, play in place, reasons as short labels, next song slides in.
5. First start: two sign-ins on one screen; the risk note stays, shorter.
6. Material Symbols Rounded, one weight, filled when selected.
7. "Sort by mood" on each long playlist, so it can also be used after copying.
8. New app icon and notification icon in the same style.
9. Texts cut by about half. Warnings about risk and undo keep their meaning.

## Engine work this needs
- Read cover addresses in ytm.js and the Spotify reader, add them to Track, SourceList, YtmList and YtmSong as optional, so saved data still loads.
- Load pictures from Spotify's and YouTube's image servers only, without cookies. Update the privacy text.
- Tell the interface which song is being added now. Status has only the playlist.

## Must not break
Copying, matching, journal, undo and their tests stay as they are. Text at 200%, TalkBack labels, contrast 4.5:1 on top of any cover, animations off when the phone asks, small phones, light and dark. An update keeps history and running copies.

## Steps
1. The chosen direction as real screens with made-up data (Home, Copying, Same song?), as pictures. **The owner approves.**
2. Covers and the current song from the engine.
3. Theme, icons, shared parts, then all screens. New pictures of every screen, light and dark, large text.
4. App tests, a full copy on a virtual phone, then version 2.1.0 as an update.

One worker, no swarm: the screens share the same parts.
