package app.cratehop.spotify

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import app.cratehop.contract.Account
import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceList
import app.cratehop.contract.SourceTracks
import app.cratehop.contract.SpotifySource
import app.cratehop.web.Pages
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext

/**
 * Spotify through its own web pages. One instance for the whole app; [scope] should live as long as the process.
 * Sign-in happens in a WebView with none of our code in it. Reading happens in a second, hidden one.
 */
class WebSpotify internal constructor(context: Context, scope: CoroutineScope, openPage: (() -> Page)?) : SpotifySource {
    constructor(context: Context, scope: CoroutineScope) : this(context, scope, null)

    private val app = context.applicationContext
    private val main = scope + Dispatchers.Main.immediate
    private val identity by lazy { Identity(app) }
    private val script by lazy { app.assets.open("js/spotify-reader.js").bufferedReader().use { it.readText() } }
    private val reading = SpotifyReading(main, { login() != false }, ::online, SystemClock::uptimeMillis, openPage ?: { WebViewPage(app, identity, script) })
    private val state = MutableStateFlow<Account>(Account.Unknown)
    override val account: StateFlow<Account> = state

    /** One visit to the sign-in page. */
    private inner class Visit(val view: WebView, val original: UserAgentMetadata?, val onDone: () -> Unit) { var watch: Job? = null; var leaving: Job? = null; var appIdentity = false; var done = false }
    private var visit: Visit? = null

    // ---------- sign-in ----------
    /** Main thread. The caller shows the view and removes it again; this class destroys it. */
    override fun signInView(context: Context, onDone: () -> Unit): WebView {
        visit?.let(::drop)
        if (state.value == Account.SignedOut) forgetLogin()      // an expired login would look like a new one
        val w = newWebView(context)
        val v = Visit(w, identity.metadata(w), onDone); visit = v
        w.webViewClient = object : StayHere(Pages::spotifySignIn, { Pages.say(context) }) {
            override fun onRenderProcessGone(view: WebView, d: RenderProcessGoneDetail): Boolean {
                drop(v); if (!v.done) state.value = Account.Problem("The sign-in page was closed by the phone. Open it again."); return true
            }
        }
        w.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { v.leaving?.cancel() }
            // Taken off the screen: destroy it, but not when it only moves, as in a rotation.
            override fun onViewDetachedFromWindow(view: View) { v.leaving = main.launch { delay(if (v.done) 1_000 else 120_000); drop(v) } }
        })
        identity.apply(w, identity.phone)
        w.loadUrl(LOGIN)
        v.watch = main.launch { while (!v.done) { delay(1_000); if (login() == true && Uri.parse(w.url ?: "").host in ARRIVED) finish(v) } }
        return w
    }

    override fun confirmSignedIn() { main.launch {
        val v = visit
        if (login() != true) state.value = Account.Problem("You are not signed in yet. Finish on Spotify's page first.")
        else if (v != null && !v.done) finish(v) else check()
    } }

    override fun tryAnotherWay() { main.launch {
        val v = visit?.takeIf { !it.done } ?: return@launch
        v.appIdentity = !v.appIdentity
        v.view.stopLoading(); identity.apply(v.view, if (v.appIdentity) identity.app else identity.phone, v.original); v.view.loadUrl(LOGIN)
    } }

    private fun finish(v: Visit) {
        v.done = true; v.watch?.cancel()
        CookieManager.getInstance().flush()
        state.value = Account.Checking
        main.launch { check() }
        v.onDone()
    }
    private fun drop(v: Visit) { v.watch?.cancel(); v.leaving?.cancel(); if (visit === v) { visit = null; v.view.stopLoading(); v.view.destroy() } }

    // ---------- account ----------
    override suspend fun check() = withContext(Dispatchers.Main.immediate) {
        if (login() == false) { state.value = Account.SignedOut; return@withContext }
        state.value = Account.Checking
        try {
            val p = reading.profile(); val name = p.name ?: p.username ?: "Spotify"
            // Without a user name the key says so, instead of looking like some account.
            state.value = Account.SignedIn(p.username?.let(::keyOf) ?: "unknown", name, null)
        } catch (e: SourceException) { state.value = if (e.kind == SourceException.Kind.SIGNED_OUT) Account.SignedOut else Account.Problem(e.message!!) }
        finally { if (state.value == Account.Checking) state.value = Account.Unknown }   // cancelled
    }

    override suspend fun signOut() = withContext(Dispatchers.Main.immediate) {
        visit?.let(::drop); forgetLogin(); reading.close()
        ORIGINS.forEach { WebStorage.getInstance().deleteOrigin(it) }
        state.value = Account.SignedOut
    }

    // ---------- reading ----------
    override suspend fun lists(): List<SourceList> = read { reading.lists() }
    override suspend fun tracks(list: SourceList, onProgress: (read: Int, total: Int?) -> Unit): SourceTracks = read { reading.tracks(list, onProgress) }

    private suspend fun <T> read(what: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        try { what() } catch (e: SourceException) { if (e.kind == SourceException.Kind.SIGNED_OUT) state.value = Account.SignedOut; throw e }
    }

    // ---------- helpers ----------
    private fun names(url: String) = CookieManager.getInstance().getCookie(url).orEmpty().split(";").map { it.substringBefore("=").trim() }.filter { it.isNotEmpty() }
    /** null = cannot tell: the store is unavailable while the WebView itself is being updated. */
    private fun login(): Boolean? = runCatching { "sp_dc" in names(PLAYER) }.getOrNull()
    private fun online() = app.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
    /** Only Spotify's cookies: the YouTube Music login lives in the same store. */
    private fun forgetLogin() { val c = CookieManager.getInstance()
        for (url in ORIGINS) for (n in names(url)) for (domain in listOf("", "; Domain=.spotify.com", "; Domain=" + Uri.parse(url).host)) c.setCookie(url, "$n=; Max-Age=0; Path=/; Secure$domain")
        c.flush()
    }
    private fun keyOf(user: String) = MessageDigest.getInstance("SHA-256").digest("spotify:$user".toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    private companion object {
        const val LOGIN = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
        val ARRIVED = setOf("open.spotify.com", "www.spotify.com")
        val ORIGINS = listOf(PLAYER, "https://accounts.spotify.com", "https://www.spotify.com")
    }
}
