# 07 Android APK (two WebViews, runs on the phone) - 2026-12-26

## 1. Answer
1. Feasible, and today's best-evidenced phone-only design: Metrolist 14.2.1 (released today) ships both logins in plain WebViews. It is not zero-risk; both Google and Spotify WebView logins have open failure reports.
2. Installing a sideloaded APK is still ordinary in Dec 2026. Developer verification does not touch direct sideloads in any country until 2027.
3. We can build a signed APK in this container from allowed hosts only. `work/07-android-apk/hello.apk` is built and its signature verifies. **It has not been run on any phone or emulator, and no login was tested.**

## 2. Findings
**(a) Google login in a WebView**
- [VERIFIED: source, tag v14.2.1] Metrolist opens `accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com` with `WebSettings.getDefaultUserAgent()`, then reads `CookieManager.getCookie("https://music.youtube.com")` and `yt.config_`.
- [REPORTED: t3code #59446, 2026-12-18; ytm-rs #105, 2026-11] Faking a Chrome UA is what triggers "This browser or app may not be secure"; the engine's own UA passed. Those are desktop engines, but do not touch the UA on Google hosts.
- [REPORTED: mixmusic #1398, 2026-12-18] A JS bridge plus wrapped `fetch` made Google's page fail on Android. Inject nothing on accounts.google.com.
- `disallowed_useragent` is the OAuth endpoint's rule [DOCUMENTED: Google developers blog, 2021], so ServiceLogin is not covered by it. Google's help page reportedly still says webviews are unsupported for sign-in [REPORTED: search snippet; support.google.com blocked here]. It works by tolerance, not by promise.
- Recent Metrolist failures: page lands on Google Play instead of YTM (#5351, 2026-11-25, open, cause unproven); page-load callback never fires (#5221, fixed with a "Complete sign-in" button); locale bug (#4551). I found no Metrolist/SimpMusic issue where Google refused the Android WebView outright, by title/keyword search only.
- Passkeys: off in WebView unless enabled, and app mode needs a site association with google.com that we cannot have [DOCUMENTED: developer.android.com credential-manager-webview + INFERRED]. User picks "Try another way": password, then phone prompt. Not tested.

**(b) Spotify login in a WebView**
- [VERIFIED: source] Metrolist loads `accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F` and reads the `sp_dc` cookie. SimpMusic does likewise.
- "Continue with Google" fails: 403 `disallowed_useragent` (SimpMusic #1937, 2026-04; #961) or "may not be secure" (Orpheon #312, 2026-11-17) [REPORTED].
- Workaround: type the Google email into Spotify's email box and use the 6-digit code, or set a password [REPORTED: Orpheon #52, maintainer, 2026-11-10]. The code email will not arrive if it goes to the full Gmail (see report 10).
- Facebook: conflicting (worked in #52, dead button in #312). Email login also failed for some with "Oops! Something went wrong" (Orpheon #312; Metrolist #5568, 2026-12-01), cause unknown.

**(c) Running it**
- [DOCUMENTED: androidx reference] `WebViewCompat.addDocumentStartJavaScript(webview, script, Set<String> originRules)`, since webkit 1.9.0; stable is 1.18.0 (2026-10-21), minSdk 24. Runs before page scripts, per origin.
- [DOCUMENTED: developer.android.com] `dataSync` foreground service: 6 h per 24 h in background, reset when the app is opened. Simplest: `FLAG_KEEP_SCREEN_ON`, plus service, plus saved progress. Background JS throttling in a hidden WebView: not tested.

**(d) Installing**
- [DOCUMENTED: developer.android.com/developer-verification/guides/faq, entry updated 2026-07-15] Since 2026-09-30 only installs from seven named stores in Brazil, Indonesia, Singapore and Thailand are checked; "if users sideload your app directly, these new verification requirements won't apply to your app yet". Global in 2027, date not given.
- After that: advanced flow (Developer options, "Allow apps from unverified developers", one-time 24 h wait, "Install anyway") or a free limited-distribution account (50 devices, no ID). ADB exempt. [DOCUMENTED / label REPORTED]
- Taps: open link in Chrome > Download (> Download anyway) > Open > Settings > Allow from this source > back > Install > if Play Protect asks, Scan app > Open. [REPORTED/INFERRED: wording varies by phone]
- Samsung: Auto Blocker is on by default from One UI 6.1.1 and blocks this. Settings > Security and privacy > Auto Blocker > off. [REPORTED]

**(e) Building**
- [VERIFIED: ran it] `maven.google.com` redirects to blocked `dl.google.com`, so no AGP, androidx or R8 here. I did not work around that. Ubuntu's archive has its own AOSP builds of aapt2, zipalign, apksigner and dx; Maven Central has Robolectric's framework jars (API 36, 34). `fetch-tools.sh` lists the fetches (not re-run end to end); `build.sh` takes about 3 s. Result: 17 KB, v2+v3 signed, minSdk 26, targetSdk 36.
- [VERIFIED: runner-images README] GitHub's `ubuntu-24.04` has platform 36 and build-tools 36.0.0. Workflow: `apk.yml` + `build-sdk.sh` (**not run**).
- [DOCUMENTED: github/docs source] `GITHUB_TOKEN` is automatic, so no secrets. Artifacts need a signed-in user and are archives; so publish a Release. Public repo: direct link, no login. Private repo: phone browser must be signed in to GitHub. [INFERRED]

## 3. What would break this
- Google refusing WebView sign-in; Spotify changing token rules or query hashes.
- YTM redirecting the WebView to Google Play.
- Changing signing key: Android refuses the update and the user must uninstall, losing logins. Commit one key.
- YouTube search throttling: Metrolist pauses 30 s to 5 min on 403/429, 4 workers. [VERIFIED: source]

## 4. Details for the builder
- Keep default UA on Google and Spotify login pages.
- Signed-in test: `sp_dc` on open.spotify.com; `SAPISID` or `__Secure-3PAPISID` on music.youtube.com. Poll it, and add a "Done" button; do not rely on `onPageFinished`.
- To dodge the Play redirect: after cookies exist, `loadDataWithBaseURL("https://music.youtube.com/", "<html></html>", "text/html", "utf-8", null)` and `fetch("/youtubei/v1/...")` from there. [INFERRED, untested]
- Without androidx: `shouldInterceptRequest` exposes request headers (`authorization`, `client-token` on api-partner.spotify.com), not bodies. [INFERRED for this site]
- Metrolist's Spotify constants (TOTP v61, pathfinder v2 hashes): `shared/src/jvmSharedMain/kotlin/meow/nyx/spotlib/{Totp,Pathfinder,Auth}.kt`. GPL-3.0: use the facts, do not copy code.
- API 35+ draws edge to edge: pad by system bars and keyboard (done in the sample).

## 5. Open questions
- Does either login succeed on this user's phone (brand, Android version and Spotify sign-in method unknown)? Needs one real try.
- Whether Trackhop (report 13) or Metrolist makes our own APK unnecessary. Metrolist's batch import always creates new playlists and dedupes by exact videoId, so it does not pair similar names. [VERIFIED: source]
- Note: GitHub issue pages were read through a summarising fetcher, not verbatim.
