# Later

Nothing here is being built yet.

## Keep progress after an uninstall
- Android deletes an app's own data on uninstall, for every app. Updates keep it. SongMover also turns Android's backup off, so that login cookies are never copied.
- Idea: an export and import file with history, undo records and settings, without logins. Or allow Android's backup for that part only.

## Play Store
- Main obstacle: the app uses the private web interfaces of YouTube Music and Spotify, which their terms do not allow. Check Google Play's current policy before any work.
- Official route to study: YouTube Data API (small daily quota shared by all users, more only after an audit) and Spotify's Web API (limits for new apps).
- Also needed: privacy policy, data safety form, own name and artwork without the services' brands, developer account and its testing rules.

## First: find the right song by itself
- Reported on 2.0.3: in a library of about 500 songs, more than 100 had to be checked by hand. Not acceptable for other people either.
- **Target: at most 10 checks for a library of that size.** The owner's rule: no tricks. Songs must not be skipped or moved to "not found" to lower the number. They do exist on YouTube Music; the search has to find them.
- Two different faults, to be measured and fixed separately:
  1. **Right song, wrong channel.** It finds the exact song, but from a fan or other unofficial channel. It looks fake, and the sound can be worse. Wanted: the original from the official channel. An unofficial upload is fine only when no official one exists on YouTube Music.
  2. **Wrong song.** It does not find the song and offers a different one, a remix, another version or a cover. Wanted: the song itself.
- Study: official songs ("Topic" and artist channels) before uploads; the top result as well as the song shelf; searching by album and by artist page, not only by title; other spellings and scripts of titles; exact length as evidence.
- Measure before and after on a fixed set of real songs: found by itself, right version, asked, wrong. A lower number of questions only counts if the number of wrong songs does not rise.

### Causes found by reading the code (2.1.0, nothing fixed yet)
- `src/engine.js`, choosing after the open search: a doubtful "song" from the filtered search wins without comparing scores, so a cover can be shown while the official song sits under "other versions".
- `src/matcher.js`: an unknown length nearly always leads to a question. The length is read only when it stands alone in the row, and it is never fetched later.
- `src/ytm.js`: greyed-out rows, rows without a video id and unknown row shapes are dropped without being counted.
- At most three searches plus one open one. No album page, artist page or second page of results.
- "- Tribute to <artist>" counts as naming the artist, and "(With You. Remix)" is read as a guest list.
- Doubtful and missing answers are reused for 30 days: a fix needs a new key and one retry of doubtful, missing and rejected songs.
- "Not this one" also rejects every other version, even if the list was never opened.
- Checked by the owner on the phone: the official song was not under "other versions" either. So the wrong choice above is not the main cause; the official row never arrived or was dropped before the list.
- Open: why no official row with a length arrived for some famous songs. Needs an export of row shapes from a phone.
- Order: right artist first and search deeper; fetch lengths; read all row shapes.

## First: the app closes while songs are being checked
- Reported on 2.0.3: after about 6 or 7 answers on "Is this the same song?" the app closes by itself. Opening it again carries on where it was.
- Look at: the diagnostics line "Last error", memory with the player and the YouTube Music page open together, and whether the player survives when Android ends its browser process.

## Listen on both sides
- "Is this the same song?" should have a play button on the Spotify cover too, for a real comparison. Study Spotify's official embed player first: signed out or on a free account it may play only a 30-second preview.

## Known
- Later: YouTube Music to Spotify, and Apple Music. Not studied yet. Keep service names out of new code where it costs nothing.
- Remember songs the person skipped, also from the browser version.
- One mood group ("Upbeat pop") is too large and mixed.
