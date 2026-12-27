package app.cratehop.web

import android.content.Context
import android.net.Uri
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Toast
import app.cratehop.BuildConfig
import app.cratehop.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Which pages may fill a WebView of the app. Passwords are typed there, so it is a list of official hosts and never "any https page". */
internal object Pages {
    /** Also Google's sign-in on its site for the country, such as accounts.google.co.in. Not the Google hosts where anybody can publish a page. */
    fun google(u: Uri) = page(u) { h -> (h.under("google.com") && h !in OPEN_TO_ALL) || h.under("youtube.com") || COUNTRY.matches(h) }
    fun spotify(u: Uri) = page(u) { it.under("spotify.com") }
    /** Spotify offers these three ways to sign in on its own page. */
    fun spotifySignIn(u: Uri) = spotify(u) || google(u) || page(u) { it.under("facebook.com") || it == "appleid.apple.com" }

    private fun page(u: Uri, known: (String) -> Boolean) = when (u.scheme?.lowercase()) { "https" -> known(u.host.orEmpty().lowercase()); "about" -> true; else -> false }
    private fun String.under(site: String) = this == site || endsWith(".$site")
    private val COUNTRY = Regex("(accounts|www|consent)\\.google\\.(com?\\.)?[a-z]{2}")
    private val OPEN_TO_ALL = listOf("play", "sites", "script", "docs", "drive", "groups").map { "$it.google.com" }

    /** For shouldOverrideUrlLoading: true = do not go there. A frame inside an official page, such as a robot check, may be on any https host. */
    fun refuses(r: WebResourceRequest, known: (Uri) -> Boolean) = (!known(r.url) && (r.isForMainFrame || r.url.scheme?.lowercase() != "https")).also { if (it) last = r.url.host ?: r.url.scheme.orEmpty() }
    /** Named in the message, so the person can tell us which page is missing from the list. */
    private var last = ""
    /** Android does not ask before a form is sent, so the page that follows is checked again. true = it was stopped. */
    fun leaves(v: WebView, url: String?, known: (Uri) -> Boolean): Boolean {
        if (url == null || !url.startsWith("http") || known(Uri.parse(url))) return false
        last = Uri.parse(url).host.orEmpty(); v.stopLoading(); v.loadUrl("about:blank"); return true
    }
    fun say(c: Context) = Toast.makeText(c, c.getString(R.string.not_official, last), Toast.LENGTH_LONG).show()

    /**
     * For a WebView shown in Compose. Its default is WRAP_CONTENT, and then WebView tells the page that the screen is 0 high:
     * a page that fills the screen, as Spotify's sign-in does, stays blank.
     */
    fun fill(v: WebView) = v.also { it.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) }

    /** Both logins and whatever else the pages left behind. */
    suspend fun forgetAll(context: Context) = withContext(Dispatchers.Main.immediate) {
        val jar = CookieManager.getInstance()
        withTimeoutOrNull(5_000) { suspendCancellableCoroutine { c -> jar.removeAllCookies { if (c.isActive) c.resume(Unit) } } }
        jar.flush(); WebStorage.getInstance().deleteAllData()
        WebView(context).run { clearCache(true); destroy() }
    }
}

/** What pages write to their console would end up in the phone's log, with addresses and perhaps names in it. */
internal class QuietChrome : WebChromeClient() { override fun onConsoleMessage(m: ConsoleMessage) = !BuildConfig.DEBUG }
