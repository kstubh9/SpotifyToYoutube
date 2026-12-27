package app.cratehop.ytm

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import app.cratehop.contract.Account
import app.cratehop.web.Pages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.time.Duration

/** The real WebView wiring, as far as simulated Android goes. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class SeenPagesTest {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val b = FakeBrowser().apply { jar = "" }
    private val y = WebYtmPage(b, scope, Dispatchers.Main.immediate) { 0 }
    private var done = 0
    private fun WebView.at(url: String) = shadowOf(this).webViewClient.onPageStarted(this, url, null)
    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
    @After fun end() = scope.cancel()

    @Test fun signInIsNoticedOnceAndGooglesPageIsLeftAlone() {
        val v = y.signInView(app) { done++ }
        assertTrue(shadowOf(v).lastLoadedUrl.startsWith("https://accounts.google.com/ServiceLogin?continue="))
        v.at("https://accounts.google.com/v3/signin"); pass(3); assertEquals(0, done)
        b.jar = "SAPISID=x"; pass(3); v.at("https://consent.youtube.com/m"); pass(3); assertEquals(0, done)
        v.at("https://music.youtube.com/"); pass(3); v.at("https://music.youtube.com/"); assertEquals(1, done)
        assertNull(shadowOf(v).lastEvaluatedJavascript); assertTrue(b.saved > 0); assertTrue(y.account.value is Account.SignedIn)
        v.destroy()
    }
    @Test fun lateCookiesAndTheButton() {
        val v = y.signInView(app) { done++ }; v.at("https://music.youtube.com/"); pass(2); assertEquals(0, done)
        y.confirmSignedIn(); assertTrue(y.account.value is Account.Problem); assertEquals(0, done)
        b.jar = "SAPISID=x"; pass(2); assertEquals(1, done); v.destroy()
        val w = y.signInView(app) { done++ }; y.confirmSignedIn(); assertEquals(2, done); w.destroy()
    }
    @Test fun closedSignInStaysQuiet() { val v = y.signInView(app) { done++ }; v.at("https://music.youtube.com/"); v.destroy(); b.jar = "SAPISID=x"; pass(5); assertEquals(0, done) }

    @Test fun neverLeavesTheWeb() {
        for (u in listOf("intent://x#Intent;end", "market://details?id=x", "https://play.google.com/store", "vnd.youtube:x", "http://music.youtube.com/", "https://sites.google.com/view/x", "https://accounts.google.com.evil.example/", "https://evilgoogle.com/", "https://accounts.google.evil.in/", "https://accounts.google.com@evil.example/", "data:text/html,x", "file:///a", "content://x", "javascript:1")) assertFalse(u, Pages.google(Uri.parse(u)))
        for (u in listOf("https://accounts.google.com/x", "https://gds.google.com/web/chip", "https://accounts.youtube.com/accounts/SetSID", "https://accounts.google.co.in/accounts/SetSID", "https://accounts.google.de/", "https://music.youtube.com/", "about:blank")) assertTrue(u, Pages.google(Uri.parse(u)))
    }
    private fun ask(url: String, main: Boolean) = object : WebResourceRequest { override fun getUrl() = Uri.parse(url); override fun isForMainFrame() = main; override fun isRedirect() = true; override fun hasGesture() = false; override fun getMethod() = "GET"; override fun getRequestHeaders() = emptyMap<String, String>() }
    @Test fun otherSitesAreStoppedAndSaid() {
        val v = y.signInView(app) { done++ }; val c = shadowOf(v).webViewClient
        assertFalse(c.shouldOverrideUrlLoading(v, ask("https://accounts.google.com/next", true))); assertNull(ShadowToast.getLatestToast())
        assertTrue(c.shouldOverrideUrlLoading(v, ask("https://evil.example/login", true))); assertTrue(ShadowToast.getTextOfLatestToast().contains("official"))
        assertFalse("a robot check inside the page", c.shouldOverrideUrlLoading(v, ask("https://check.example/", false))); assertTrue(c.shouldOverrideUrlLoading(v, ask("intent://x#Intent;end", false)))
        v.at("https://evil.example/after-a-form"); assertEquals("about:blank", shadowOf(v).lastLoadedUrl); b.jar = "SAPISID=x"; pass(3); assertEquals(0, done); v.destroy()
    }
    @Test fun playerOpensOnlyRealIds() {
        val v = y.playerView(app, "dQw4w9WgXcQ"); assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", shadowOf(v).lastLoadedUrl); assertFalse(v.settings.mediaPlaybackRequiresUserGesture)
        v.destroy(); assertTrue(shadowOf(v).wasDestroyCalled())
        assertTrue(runCatching { y.playerView(app, "x&list=y") }.exceptionOrNull() is IllegalArgumentException)
    }
    @Test fun aSecondPlayerSilencesTheFirstAndFailuresAreSaid() {
        val a = y.playerView(app, "dQw4w9WgXcQ"); val b = y.playerView(app, "aaaaaaaaaaa"); assertTrue(shadowOf(a).lastEvaluatedJavascript.contains("pause()"))
        fun said(v: WebView) = shadowOf(v).lastLoadDataWithBaseURL?.data.orEmpty()
        shadowOf(b).webViewClient.onPageStarted(b, "https://accounts.google.com/ServiceLogin", null); assertEquals("", said(b)); b.loadUrl("https://accounts.google.com/ServiceLogin"); pass(6); assertTrue(said(b), said(b).contains("Open in YouTube Music")); assertEquals("", said(a))
        b.destroy(); a.destroy(); pass(60); assertEquals("a closed player says nothing", "", said(a))
    }
    /** The pretend cookie store ignores expired cookies, so the real deletion is only checked by what is asked for. */
    @Test fun forgettingGoogleKeepsSpotify() = runBlocking {
        val jar = CookieManager.getInstance(); jar.setCookie("https://music.youtube.com", "SAPISID=x"); jar.setCookie("https://open.spotify.com", "sp_dc=keep")
        AndroidBrowser(app).forgetGoogle()
        assertEquals("sp_dc=keep", jar.getCookie("https://open.spotify.com"))
        val e = expired("accounts.google.com", "SID"); assertEquals(3, e.size); assertTrue(e.all { it.startsWith("SID=; Max-Age=0;") }); assertFalse("Domain" in e[0]); assertTrue(e[1].endsWith("Domain=accounts.google.com")); assertTrue(e[2].endsWith("Domain=google.com"))
    }
    @Test fun clientScriptIsBundled() = assertTrue("readPageConfig" in AndroidBrowser(app).script("ytm.js"))
    @Test fun oldWebViewIsExplained() { b.jar = "SAPISID=x"; val real = WebYtmPage(app, scope); CookieManager.getInstance().setCookie(MUSIC, "SAPISID=x"); runBlocking { real.check() }; assertTrue("too old" in (real.account.value as Account.Problem).message) }
}
