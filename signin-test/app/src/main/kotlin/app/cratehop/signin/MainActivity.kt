package app.cratehop.signin

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * One question: can an app on this phone sign in to both services, read both libraries, and keep going with the screen off?
 * It only reads. Sign-ins stay in this app's private storage; the screen shows counts, never names, cookies or tokens.
 */
@SuppressLint("SetJavaScriptEnabled", "SetTextI18n")
class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var home: LinearLayout
    private lateinit var webBox: LinearLayout
    private lateinit var pages: FrameLayout
    private lateinit var hint: TextView
    private lateinit var swap: Button
    private lateinit var results: TextView
    private lateinit var spButton: Button
    private lateinit var ytButton: Button
    private lateinit var lockButton: Button
    private var spotify: WebView? = null
    private var ytm: WebView? = null
    private val lines = linkedMapOf<String, String>()
    private var spIdentity = 0
    private var waitingFor = ""

    private val defaultUa by lazy { WebSettings.getDefaultUserAgent(this) }
    private val chrome by lazy { Regex("Chrome/(\\d+)").find(defaultUa)?.groupValues?.get(1) ?: "140" }
    private val phoneUa get() = defaultUa.replace("; wv", "").replace("Version/4.0 ", "")
    private val desktopUa get() = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome.0.0.0 Safari/537.36"

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = BG; window.navigationBarColor = BG
        val root = FrameLayout(this).apply { setBackgroundColor(BG) }
        root.setOnApplyWindowInsetsListener { v, i ->
            if (Build.VERSION.SDK_INT >= 30) { val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout()); v.setPadding(s.left, s.top, s.right, s.bottom); WindowInsets.CONSUMED }
            else v.onApplyWindowInsets(i)
        }
        home = column().apply { setPadding(dp(22), dp(28), dp(22), dp(28)) }
        home.addView(text("Sign-in test", 28f, INK, true))
        home.addView(text("This only reads. It changes nothing in Spotify or YouTube Music, and your sign-ins stay on this phone.", 15f, DIM).apply { setPadding(0, dp(8), 0, dp(20)) })
        spButton = button("1.  Sign in to Spotify") { openSpotify() }
        ytButton = button("2.  Sign in to YouTube Music") { openGoogle() }
        lockButton = button("3.  Test with the screen off") { lockTest() }
        listOf(spButton, ytButton, lockButton).forEach { home.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)).apply { bottomMargin = dp(12) }) }
        results = text("", 15f, INK).apply { setPadding(dp(16), dp(16), dp(16), dp(16)); background = round(CARD); setTextIsSelectable(true); setLineSpacing(0f, 1.25f) }
        home.addView(results, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        root.addView(ScrollView(this).apply { addView(home) }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        webBox = column().apply { setBackgroundColor(BG); visibility = View.GONE; isClickable = true }
        hint = text("", 14f, INK).apply { setPadding(dp(16), dp(10), dp(16), dp(6)) }
        webBox.addView(hint)
        val bar = LinearLayout(this).apply { setPadding(dp(10), 0, dp(10), dp(6)) }
        bar.addView(button("Back") { closeWeb() }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
        swap = button("Not working? Try another way") { spIdentity++; openSpotify() }
        bar.addView(swap, LinearLayout.LayoutParams(0, dp(44), 2f).apply { rightMargin = dp(8) })
        bar.addView(button("I'm signed in") { finishSignIn() }, LinearLayout.LayoutParams(0, dp(44), 1.4f))
        webBox.addView(bar)
        pages = FrameLayout(this)
        webBox.addView(pages, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(webBox, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        lines["Phone"] = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, WebView ${WebViewCompat.getCurrentWebViewPackage(this)?.versionName ?: "?"}"
        lines["Spotify"] = "not tested yet"; lines["YouTube Music"] = "not tested yet"; lines["Screen off"] = "not tested yet"
        render()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        if (has(SPOTIFY, "sp_dc")) checkSpotify()
        if (signedInToGoogle()) checkYtm()
        ui.post(object : Runnable { override fun run() { poll(); ui.postDelayed(this, 1000) } })
    }

    // ---- sign in ----
    private fun openSpotify() {
        spotify?.let { pages.removeView(it); it.destroy() }
        val ua = if (spIdentity % 2 == 0) phoneUa else defaultUa
        lines["Spotify sign-in page"] = if (spIdentity % 2 == 0) "phone browser" else "app browser"
        spotify = web(ua)
        waitingFor = "spotify"; swap.visibility = View.VISIBLE
        show(spotify!!, "Sign in to Spotify with your phone number and the texted code. This closes by itself when you're in.")
        spotify!!.loadUrl("https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F")
    }

    private fun openGoogle() {
        ytm?.let { pages.removeView(it); it.destroy() }
        ytm = web(null)                                   // Google's page is left exactly as it is: own identity, no scripts of ours
        waitingFor = "google"; swap.visibility = View.GONE
        show(ytm!!, "Use the Google account that has your YouTube Music. This closes by itself when you're in.")
        ytm!!.loadUrl("https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com")
    }

    private fun poll() {
        val host = { w: WebView? -> w?.url?.let { android.net.Uri.parse(it).host } ?: "" }
        if (waitingFor == "spotify" && has(SPOTIFY, "sp_dc") && host(spotify) != "accounts.spotify.com") finishSignIn()
        if (waitingFor == "google" && signedInToGoogle() && host(ytm).endsWith("youtube.com")) finishSignIn()
    }

    private fun finishSignIn() {
        val what = waitingFor
        closeWeb()
        CookieManager.getInstance().flush()
        if (what == "spotify") { if (has(SPOTIFY, "sp_dc")) checkSpotify() else set("Spotify", "✗ not signed in yet") }
        if (what == "google") { if (signedInToGoogle()) checkYtm() else set("YouTube Music", "✗ not signed in yet") }
    }

    private fun closeWeb() {
        waitingFor = ""
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(webBox.windowToken, 0)
        webBox.visibility = View.GONE
    }

    // ---- checks ----
    private fun checkSpotify() {
        set("Spotify", "signed in, reading your library…")
        spotify?.let { pages.removeView(it); it.destroy() }
        val w = web(desktopUa, desktop = true).also { spotify = it }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) { set("Spotify", "✗ this phone's WebView is too old"); return }
        WebViewCompat.addDocumentStartJavaScript(w, asset("spotify-reader.js") + "\nif(window===top)window.__ch=SpotifyReader.installHook(window);", setOf("https://open.spotify.com"))
        w.loadUrl("https://open.spotify.com/")
        ui.postDelayed({
            ask(w, """
                const s=window.__ch; if(!s) throw Error('page not ready at '+location.host);
                await s.ready(40000);
                if(s.anonymous===true) throw Error('the page is not signed in');
                const r=SpotifyReader.createReader({fetch:s.fetch,session:s,discover:()=>SpotifyReader.discoverHashes({fetch:s.fetch,urls:SpotifyReader.pageScriptUrls(window)})});
                const lib=await r.library(), liked=await r.liked(); let first='';
                if(lib.playlists[0]){const p=await r.playlist(lib.playlists[0].uri); first=', first playlist read: '+p.rows.length+' of '+p.total}
                return lib.playlists.length+' playlists, '+liked.rows.length+' liked songs'+(lib.liked&&lib.liked.count!=null?' (Spotify says '+lib.liked.count+')':'')+first;
            """, 120) { ok, v -> set("Spotify", (if (ok) "✓ " else "✗ signed in, but reading failed: ") + v) }
        }, 4000)
    }

    /** The phone and the desktop layout of YouTube Music differ, so both are tried and reported. */
    private fun checkYtm(desktop: Boolean = false, before: String = "") {
        set("YouTube Music", "$before signed in, reading your library…".trim())
        ytm?.let { pages.removeView(it); it.destroy() }
        val w = web(if (desktop) desktopUa else null, desktop).also { ytm = it }
        w.loadUrl("https://music.youtube.com/")
        ui.postDelayed({
            ask(w, asset("ytm.js") + """
                ;const Y=globalThis.YTM||window.YTM; if(!Y) throw Error('client missing');
                for(let i=0;i<20&&!(window.ytcfg&&ytcfg.get&&ytcfg.get('INNERTUBE_CONTEXT'));i++) await new Promise(r=>setTimeout(r,1000));
                const y=Y.fromPage(window); const l=await y.library(); const own=l.filter(p=>p.owned!==false)[0]; let n='';
                if(own){const p=await y.playlist(own.id); n=', first playlist read: '+p.tracks.length+' songs'}
                window.__y=y; return l.length+' playlists'+n;
            """, 90) { ok, v ->
                val line = (before + "\n" + (if (ok) "✓ " else "✗ ") + (if (desktop) "desktop layout: " else "phone layout: ") + v).trim()
                if (desktop) set("YouTube Music", line) else checkYtm(true, line)
            }
        }, 4000)
    }

    /** Eight small reads, 15 s apart, while the phone is locked. */
    private fun lockTest() {
        val w = ytm
        if (w == null || !signedInToGoogle()) { set("Screen off", "do step 2 first"); return }
        startForegroundService(Intent(this, KeepAlive::class.java))
        val start = SystemClock.elapsedRealtime(); var ok = 0; var off = 0; var n = 0; var slowest = 0L; var error = ""
        set("Screen off", "running. Lock your phone now and come back in 2 minutes.")
        lockButton.isEnabled = false
        ui.postDelayed(object : Runnable {
            override fun run() {
                n++
                val on = getSystemService(PowerManager::class.java).isInteractive; if (!on) off++
                val t = SystemClock.elapsedRealtime(); val again = this
                ask(w, "const a=await window.__y.account(); return a?'ok':'no account'", 40) { good, v ->
                    if (good) ok++ else error = v
                    slowest = maxOf(slowest, SystemClock.elapsedRealtime() - t)
                    val s = "$ok of $n checks worked, $off with the screen off, slowest ${slowest / 1000.0} s, ${(SystemClock.elapsedRealtime() - start) / 1000} s in total" + if (error.isEmpty()) "" else "\n$error"
                    if (n < 8) { set("Screen off", "running, keep it locked… $s"); ui.postDelayed(again, 15_000) }
                    else { set("Screen off", (if (ok == n && off > 3) "✓ " else if (ok == n) "all worked, but the screen was mostly on: " else "✗ ") + s); stopService(Intent(this@MainActivity, KeepAlive::class.java)); lockButton.isEnabled = true }
                }
            }
        }, 15_000)
    }

    /** Runs async code in the page and collects its answer by looking for it, so no bridge object is exposed to the site. */
    private fun ask(w: WebView, code: String, seconds: Int, done: (Boolean, String) -> Unit) {
        val key = "__a" + SystemClock.elapsedRealtimeNanos()
        w.evaluateJavascript("window.$key=null;(async()=>{$code\n})().then(v=>window.$key={ok:1,v:String(v)},e=>window.$key={ok:0,v:String((e&&(e.code||e.kind)?(e.code||e.kind)+': ':'')+(e&&e.message||e)).slice(0,220)});0", null)
        val end = SystemClock.elapsedRealtime() + seconds * 1000L
        ui.postDelayed(object : Runnable {
            override fun run() {
                w.evaluateJavascript("window.$key") { r ->
                    if (r != null && r != "null") { val o = JSONObject(r); done(o.getInt("ok") == 1, o.getString("v")) }
                    else if (SystemClock.elapsedRealtime() > end) done(false, "no answer in $seconds s at " + (w.url ?: "?").substringBefore('?').take(60))
                    else ui.postDelayed(this, 500)
                }
            }
        }, 500)
    }

    // ---- helpers ----
    private fun web(ua: String?, desktop: Boolean = false): WebView = WebView(this).also { w ->
        w.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; if (ua != null) userAgentString = ua; if (desktop) { useWideViewPort = true; loadWithOverviewMode = true } }
        if (ua != null && WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) runCatching {
            val brand = { n: String -> UserAgentMetadata.BrandVersion.Builder().setBrand(n).setMajorVersion(chrome).setFullVersion("$chrome.0.0.0").build() }
            WebSettingsCompat.setUserAgentMetadata(w.settings, UserAgentMetadata.Builder().setBrandVersionList(listOf(brand("Chromium"), brand("Google Chrome"))).setMobile(!desktop).setPlatform(if (desktop) "Linux" else "Android").setFullVersion("$chrome.0.0.0").build())
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(w, true) }
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        w.webChromeClient = WebChromeClient()
        w.webViewClient = object : WebViewClient() {
            // Stay on the site: no jumping to the Play Store or into another app.
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean = r.url.scheme !in setOf("https", "http", "about") || r.url.host == "play.google.com"
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { set("Problem", "the phone closed the hidden page"); return true }
        }
        pages.addView(w, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    private fun show(w: WebView, message: String) { hint.text = message; w.bringToFront(); webBox.visibility = View.VISIBLE; w.requestFocus() }
    private fun signedInToGoogle() = has(YTM, "SAPISID") || has(YTM, "__Secure-3PAPISID")
    private fun has(url: String, name: String) = CookieManager.getInstance().getCookie(url)?.split(";")?.any { it.trim().startsWith("$name=") } == true
    private fun asset(n: String) = assets.open(n).bufferedReader().readText()
    private fun set(k: String, v: String) { lines[k] = v; render() }
    private fun render() { results.text = lines.entries.joinToString("\n\n") { "${it.key}\n${it.value}" } }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun round(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(14).toFloat() }
    private fun text(s: String, size: Float, c: Int, bold: Boolean = false) = TextView(this).apply { text = s; textSize = size; setTextColor(c); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD) }
    private fun button(s: String, f: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; textSize = 15f; setTextColor(BG); background = round(ACCENT); stateListAnimator = null; gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), 0); setOnClickListener { f() } }

    @Deprecated("Deprecated in Java") override fun onBackPressed() { if (webBox.visibility == View.VISIBLE) closeWeb() else moveTaskToBack(true) }

    private companion object {
        const val SPOTIFY = "https://open.spotify.com"; const val YTM = "https://music.youtube.com"
        val BG = Color.rgb(16, 22, 20); val CARD = Color.rgb(27, 36, 33); val INK = Color.rgb(236, 242, 239); val DIM = Color.rgb(160, 174, 168); val ACCENT = Color.rgb(91, 228, 155)
    }
}
