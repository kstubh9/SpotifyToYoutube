package app.cratehop.spotify

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceException.Kind
import app.cratehop.web.Pages
import app.cratehop.web.QuietChrome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** The hidden player page as the reader sees it. Main thread only. A small interface, so the reader can be tested without a WebView. */
internal interface Page {
    val host: String?
    /** Set when the page itself could not be loaded. */
    val failure: Kind?
    val gone: Boolean
    /** The value of a script expression as JSON ("null" when there is none). Throws [PageGone]. */
    suspend fun eval(expression: String): String
    fun close()
}
internal class PageGone : Exception("the hidden page is gone")

internal const val PLAYER = "https://open.spotify.com"

/** How a WebView presents itself. The user agent and its client hints must tell the same story. */
internal class Identity(context: Context) {
    val app: String = WebSettings.getDefaultUserAgent(context)
    private val chrome = Regex("Chrome/(\\d+)").find(app)?.groupValues?.get(1) ?: "140"
    val phone = app.replace("; wv", "").replace("Version/4.0 ", "")
    val desktop = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome.0.0.0 Safari/537.36"

    fun apply(w: WebView, agent: String, original: UserAgentMetadata? = null) {
        w.settings.userAgentString = agent
        if (!supports(WebViewFeature.USER_AGENT_METADATA)) return
        runCatching {
            if (agent == app) { original?.let { WebSettingsCompat.setUserAgentMetadata(w.settings, it) }; return }
            val brand = { n: String -> UserAgentMetadata.BrandVersion.Builder().setBrand(n).setMajorVersion(chrome).setFullVersion("$chrome.0.0.0").build() }
            WebSettingsCompat.setUserAgentMetadata(w.settings, UserAgentMetadata.Builder().setBrandVersionList(listOf(brand("Chromium"), brand("Google Chrome")))
                .setMobile(agent != desktop).setPlatform(if (agent == desktop) "Linux" else "Android").setFullVersion("$chrome.0.0.0").build())
        }
    }
    fun metadata(w: WebView) = if (supports(WebViewFeature.USER_AGENT_METADATA)) runCatching { WebSettingsCompat.getUserAgentMetadata(w.settings) }.getOrNull() else null
}
internal fun supports(feature: String) = runCatching { WebViewFeature.isFeatureSupported(feature) }.getOrDefault(false)

@SuppressLint("SetJavaScriptEnabled")
internal fun newWebView(context: Context) = WebView(context).also { w ->
    w.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false; setGeolocationEnabled(false) }
    CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(w, true) }
    w.webChromeClient = QuietChrome()
}

/** Stays on the pages it is for: no other site, no jump into the Play Store or another app. */
internal open class StayHere(private val known: (Uri) -> Boolean = Pages::spotify, private val refused: () -> Unit = {}) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = Pages.refuses(request, known).also { if (it && request.isForMainFrame) refused() }
    override fun onPageStarted(view: WebView, url: String?, icon: Bitmap?) { if (Pages.leaves(view, url, known)) refused() }
}

/** The desktop player in a WebView nobody sees. Built from the application context, so it also works with no screen open. */
internal class WebViewPage(context: Context, identity: Identity, reader: String) : Page {
    private val ended = CompletableDeferred<Unit>()
    private val view: WebView
    override var failure: Kind? = null; private set
    override val gone get() = ended.isCompleted
    override val host get() = if (gone) null else view.url?.let { Uri.parse(it).host }

    init {
        if (!supports(WebViewFeature.DOCUMENT_START_SCRIPT))
            throw SourceException(Kind.UNREADABLE, "This phone's web component is too old to read Spotify. Update \"Android System WebView\" and Chrome in the Play Store, or use an Exportify file.")
        view = newWebView(context.applicationContext)
        identity.apply(view, identity.desktop)
        view.settings.apply { useWideViewPort = true; loadWithOverviewMode = true; blockNetworkImage = true }
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        view.webViewClient = object : StayHere() {
            override fun onPageStarted(v: WebView, url: String?, icon: Bitmap?) { failure = null; super.onPageStarted(v, url, icon) }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) { if (r.isForMainFrame) failure = Kind.OFFLINE }
            override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) { if (r.isForMainFrame && e.statusCode >= 400) failure = Kind.BUSY }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { close(); return true }
        }
        // Never laid out on a screen, so it needs a size of its own; the player picks its layout by width.
        view.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1280, 900)
        WebViewCompat.addDocumentStartJavaScript(view, "$reader\nif(window===top)window.__cratehop=SpotifyReader.createPageApi(window);", setOf(PLAYER))
        view.onResume(); view.resumeTimers()
        view.loadUrl("$PLAYER/")
    }

    override suspend fun eval(expression: String): String {
        if (gone) throw PageGone()
        val answer = CompletableDeferred<String>()
        view.evaluateJavascript(expression) { answer.complete(it ?: "null") }
        // A frozen or killed page never answers.
        return withTimeoutOrNull(30_000) { select { ended.onAwait { throw PageGone() }; answer.onAwait { it } } } ?: run { close(); throw PageGone() }
    }

    override fun close() { if (ended.complete(Unit)) { view.stopLoading(); view.destroy() } }
}
