package app.cratehop.ytm

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.PowerManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.cratehop.contract.SourceException
import app.cratehop.web.Pages
import app.cratehop.web.QuietChrome
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

internal const val MUSIC = "https://music.youtube.com"

/** What the logic needs from Android's browser, so that it can be tested without one. Main thread only, except cookies(). */
internal interface Browser {
    /** Name of the message channel inside the page. */
    val bridge: String
    fun script(name: String): String
    /** A page nobody sees. It starts empty. */
    fun open(events: PageEvents): Page
    /** Cookies sent to music.youtube.com. */
    fun cookies(): String
    fun saveCookies()
    suspend fun forgetGoogle()
    /** Keeps the processor on until closed. */
    fun stayAwake(ms: Long): AutoCloseable
}
internal interface Page {
    fun load(url: String)
    /** answer gets the script's return value, or null when it is unknown. */
    fun run(script: String, answer: (String?) -> Unit)
    fun destroy()
}
internal interface PageEvents {
    /** A new document replaced the old one. */
    fun started(url: String)
    fun finished(url: String)
    fun failed(httpStatus: Int?)
    fun gone()
    /** The page wanted to go to a host that is not Google's. It was not opened. */
    fun refused(url: String) {}
    fun message(text: String, origin: String, mainFrame: Boolean)
}

internal open class WatchingClient(private val events: PageEvents) : WebViewClient() {
    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = Pages.refuses(r, Pages::google).also { if (it && r.isForMainFrame) events.refused(r.url.toString()) }
    override fun onPageStarted(v: WebView, url: String?, icon: Bitmap?) = if (Pages.leaves(v, url, Pages::google)) events.refused(url.orEmpty()) else events.started(url.orEmpty())
    override fun onPageFinished(v: WebView, url: String?) = events.finished(url.orEmpty())
    override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) { if (r.isForMainFrame) events.failed(null) }
    override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) { if (r.isForMainFrame) events.failed(e.statusCode) }
    /** true, or Android closes the whole app. */
    override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { events.gone(); return true }
}

/** Android does not say which domain a cookie was set for, so every possible one is tried. */
internal fun expired(host: String, name: String) = (listOf("") + generateSequence(host) { it.substringAfter('.', "").takeIf { d -> '.' in d } }.map { "; Domain=$it" })
    .map { "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Secure$it" }

/** Default browser identity on purpose: this is what Google accepted on a real phone. */
@SuppressLint("SetJavaScriptEnabled")
internal fun WebView.prepare() {
    settings.apply { javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false; setGeolocationEnabled(false) }
    webChromeClient = QuietChrome()
    CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(this@prepare, true) }
}

internal class AndroidBrowser(context: Context) : Browser {
    private val app = context.applicationContext
    override val bridge = "m" + UUID.randomUUID().toString().take(8)
    override fun script(name: String) = app.assets.open("js/$name").bufferedReader().use { it.readText() }

    override fun open(events: PageEvents): Page {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
            throw SourceException(SourceException.Kind.UNREADABLE, "Android System WebView on this phone is too old. Update it in the Play Store, then try again.")
        val w = WebView(app)
        w.prepare()
        // "Not waived" matters: nobody ever sees this page, and Android would otherwise treat it as disposable.
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        w.layout(0, 0, 412, 915)
        w.webViewClient = WatchingClient(events)
        WebViewCompat.addWebMessageListener(w, bridge, setOf(MUSIC)) { _, m, origin, mainFrame, _ -> events.message(m.data.orEmpty(), origin.toString(), mainFrame) }
        w.onResume(); w.resumeTimers()                   // timers are shared by all WebViews of the app, and another screen may have paused them
        return object : Page {
            override fun load(url: String) = w.loadUrl(url)
            override fun run(script: String, answer: (String?) -> Unit) = w.evaluateJavascript(script) { r -> answer(r?.takeIf { it.startsWith('"') }?.trim('"')) }
            override fun destroy() { w.stopLoading(); w.destroy() }
        }
    }

    override fun cookies(): String = CookieManager.getInstance().getCookie(MUSIC).orEmpty()
    override fun saveCookies() = CookieManager.getInstance().flush()

    /** Android cannot delete cookies per site on every version, so each one is also overwritten with an expired one. Other sites are not touched. */
    override suspend fun forgetGoogle() {
        val storage = WebStorage.getInstance()
        for (site in SITES) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) withTimeoutOrNull(5_000) {
                suspendCancellableCoroutine { c -> runCatching { WebStorageCompat.deleteBrowsingDataForSite(storage, site) { if (c.isActive) c.resume(Unit) } }.onFailure { if (c.isActive) c.resume(Unit) } }
            }
        }
        val land = Locale.getDefault().country.lowercase(Locale.ROOT)  // Google also signs in on its site for the country
        val hosts = HOSTS + if (land.isEmpty()) emptyList() else listOf("google.$land", "google.co.$land", "google.com.$land").flatMap { listOf("accounts.$it", "www.$it") }
        val jar = CookieManager.getInstance()
        for (host in hosts) {
            storage.deleteOrigin("https://$host")
            val names = jar.getCookie("https://$host")?.split(";")?.map { it.substringBefore('=').trim() }?.filter { it.isNotEmpty() } ?: continue
            for (n in names) expired(host, n).forEach { jar.setCookie("https://$host", it) }
        }
        jar.flush()
    }

    override fun stayAwake(ms: Long): AutoCloseable {
        val lock = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cratehop:ytm").apply { setReferenceCounted(false); acquire(ms) }
        return AutoCloseable { if (lock.isHeld) lock.release() }
    }

    private companion object {
        val SITES = listOf("youtube.com", "google.com")
        val HOSTS = listOf("music", "www", "m", "accounts", "consent").map { "$it.youtube.com" } + listOf("accounts", "myaccount", "www", "consent", "ogs").map { "$it.google.com" }
    }
}

/** A WebView the person sees. onClosed runs once, when the interface throws it away. */
internal class SeenWebView(context: Context, private var onClosed: (() -> Unit)?) : WebView(context) {
    var onHidden: () -> Unit = {}
    /** Not in a page of Google's: nothing of ours runs there. */
    fun quiet() { if (url.orEmpty().startsWith("$MUSIC/")) evaluateJavascript("document.querySelectorAll('video,audio').forEach(m=>m.pause())", null) }
    override fun onDetachedFromWindow() { onHidden(); super.onDetachedFromWindow() }
    override fun destroy() { onClosed?.invoke(); onClosed = null; stopLoading(); super.destroy() }
}
