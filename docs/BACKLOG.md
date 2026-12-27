# Later

Nothing here is being built yet.

## Keep progress after an uninstall
- Android deletes an app's own data on uninstall, for every app. Updates keep it. SongMover also turns Android's backup off, so that login cookies are never copied.
- Idea: an export and import file with history, undo records and settings, without logins. Or allow Android's backup for that part only.

## Play Store
- Main obstacle: the app uses the private web interfaces of YouTube Music and Spotify, which their terms do not allow. Check Google Play's current policy before any work.
- Official route to study: YouTube Data API (small daily quota shared by all users, more only after an audit) and Spotify's Web API (limits for new apps).
- Also needed: privacy policy, data safety form, own name and artwork without the services' brands, developer account and its testing rules.

## First: the right songs
- Reported on 2.0.3: it often adds uploads from random channels instead of the song from the artist's official channel. The result looks fake, and the sound can be worse.
- Study: how the song shelf, the top result and videos are ranked; prefer official songs ("Topic" and artist channels) strongly; never add an upload by itself when an official song may exist; search again by album before giving up.

## First: the app closes while songs are being checked
- Reported on 2.0.3: after about 6 or 7 answers on "Is this the same song?" the app closes by itself. Opening it again carries on where it was.
- Look at: the diagnostics line "Last error", memory with the player and the YouTube Music page open together, and whether the player survives when Android ends its browser process.

## Known
- Later: YouTube Music to Spotify, and Apple Music. Not studied yet. Keep service names out of new code where it costs nothing.
- Remember songs the person skipped, also from the browser version.
- One mood group ("Upbeat pop") is too large and mixed.
