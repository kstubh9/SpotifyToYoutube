# Later

Nothing here is being built yet.

## Keep progress after an uninstall
- Android deletes an app's own data on uninstall, for every app. Updates keep it. Cratehop also turns Android's backup off, so that login cookies are never copied.
- Idea: an export and import file with history, undo records and settings, without logins. Or allow Android's backup for that part only.

## Play Store
- Main obstacle: the app uses the private web interfaces of YouTube Music and Spotify, which their terms do not allow. Check Google Play's current policy before any work.
- Official route to study: YouTube Data API (small daily quota shared by all users, more only after an audit) and Spotify's Web API (limits for new apps).
- Also needed: privacy policy, data safety form, own name and artwork without the services' brands, developer account and its testing rules.

## Interface
- The owner does not like the current design. Collect what is wrong, screen by screen, and examples they like, before redesigning.

## Known
- Later: YouTube Music to Spotify, and Apple Music. Not studied yet. Keep service names out of new code where it costs nothing.
- "Sort by mood" is only offered while a playlist has songs left to add. Add it to the home screen.
- "0 of N songs" during the look-up looks like nothing happens. Show the look-up as progress.
- Remember songs the person skipped, also from the browser version.
- One mood group ("Upbeat pop") is too large and mixed.
