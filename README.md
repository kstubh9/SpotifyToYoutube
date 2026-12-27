# SongMover

Copies your own Spotify playlists into your YouTube Music. There are two versions:

- **Android app** (below): sign in to both, check the plan, start. It works in the background.
- **Browser script** (further down): the first version, still called Cratehop, for Firefox with Violentmonkey.

## Android app

Needs Android 8 or newer. The code is in `android/`, the plan in `docs/APP_PLAN.md`, the build log in `docs/PROGRESS.md`.

- Pairs playlists that exist on both sides and adds only the missing songs. New playlists are private.
- Can sort a big playlist by mood, also one that was copied before. It asks first.
- Asks about doubtful matches, and lets you listen before you decide.
- Can keep playlists in sync, undo a transfer, and offer official versions for uploads it added.
- Only Undo and version swaps you approve remove anything, and only songs that SongMover added.
- Your logins stay on your phone. There is no server and no tracking.

Unofficial: not connected to Spotify, YouTube or Google. YouTube's terms do not allow automated tools, and it could limit your account.
SongMover works slowly to lower that risk, but cannot remove it.

**Build it:** `cd android && . ./env.sh && ./gradlew :app:assembleDebug`. A signed release: `android/release.sh`.
**Tests:** `./gradlew :app:testDebugUnitTest`, `node --test test/`, and `.github/workflows/phone.yml` for virtual phones with pretend services.

## Browser script

Brings your Spotify playlists into YouTube Music, on an Android phone. It pairs playlists you have on both, adds only the songs that are missing, and makes new private playlists for the rest. It never removes or moves songs you already had (Undo removes only what Cratehop added).

## Set up
1. Install **Firefox** from the Play Store.
2. In Firefox, open `https://addons.mozilla.org/android/addon/violentmonkey/` and tap **Add to Firefox**.
3. In Firefox, open the install link below and tap **Install**.
   `https://raw.githubusercontent.com/kstubh9/SpotifyToYoutube/claude/lucid-ritchie-4jfcxe/cratehop.user.js`

## Use
1. In Firefox, open `https://exportify.net`, sign in to Spotify, tap **Export All**. You get one ZIP file.
2. In Firefox, open `https://music.youtube.com` and sign in with the Google account that has your YouTube Music. If Firefox offers to open the app, tap Cancel.
3. Tap the green **Cratehop** button, pick the ZIP, confirm the account, check the plan.
4. Tap **Try it with 5 songs first**. If the result looks right, tap **Do the rest**.
5. Keep the tab open and the screen on. If it is interrupted, open Cratehop again and tap **Continue**.

Undo is on the results screen. After you tap Finish or Do the rest, that transfer can no longer be undone from Cratehop.

At most 20 new playlists are created per day, because YouTube blocks accounts that create many quickly.

## Know before you use it
- It uses YouTube Music's own web page interface, not an official API. YouTube's terms do not allow automated access. A few people have reported account trouble after using similar tools, so Cratehop works slowly on purpose.
- It has been tested against a simulated YouTube Music, not the real site. That is what the 5-song trial is for.
- Your sign-in and songs stay in the browser. Cratehop only contacts music.youtube.com.

## Develop
`node build.js` builds `cratehop.user.js` from `src/`. Tests: `node --test test/runner.test.js test/pairing.test.js` and `node test/e2e.js` (needs Playwright).
