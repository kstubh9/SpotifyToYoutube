package app.cratehop.spotify

import android.app.Activity
import android.net.Uri
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import app.cratehop.contract.Account
import app.cratehop.web.Pages
import app.cratehop.contract.SourceException.Kind
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class WebSpotifyTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val cookies = CookieManager.getInstance()
    private var opened = 0
    /** Answers like a signed-in page, or like a guest's. */
    private inner class Answers(val guest: Boolean) : Page {
        init { opened++ }
        override val host = "open.spotify.com"; override val failure: Kind? = null; override var gone = false
        override suspend fun eval(expression: String) = when { "state()" in expression -> "{\"token\":true,\"anonymous\":$guest}"; "poll(" in expression -> "{\"state\":\"ok\",\"info\":{\"username\":\"someone\",\"name\":\"Some One\"}}"; else -> "true" }
        override fun close() { gone = true }
    }
    private var guest = false
    private val spotify = WebSpotify(activity, CoroutineScope(SupervisorJob() + Dispatchers.Default)) { Answers(guest) }
    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
    private fun login() = cookies.setCookie("https://open.spotify.com", "sp_dc=x; Path=/; Domain=.spotify.com")
    private fun blocked(w: WebView, url: String) = !Pages.spotifySignIn(Uri.parse(url))
    @Before fun clean() = cookies.removeAllCookies(null)

    @Test fun signInEndsByItselfOnce() {
        var done = 0; val w = spotify.signInView(activity) { done++ }
        assertTrue(shadowOf(w).lastLoadedUrl.startsWith("https://accounts.spotify.com/login")); assertNull(shadowOf(w).lastEvaluatedJavascript)
        pass(5); assertEquals(0, done)
        login(); pass(5); assertEquals("still on the login page", 0, done)
        w.loadUrl("https://open.spotify.com/"); pass(5); assertEquals(1, done)
        spotify.confirmSignedIn(); pass(5); assertEquals(1, done)
        val a = spotify.account.value as Account.SignedIn; assertEquals("Some One", a.name); assertEquals(24, a.key.length); assertFalse("someone" in a.key)
    }

    @Test fun theButtonWorksWhenDetectionDoesNot() {
        var done = 0; spotify.signInView(activity) { done++ }
        spotify.confirmSignedIn(); pass(1); assertEquals(0, done); assertTrue(spotify.account.value is Account.Problem)
        login(); spotify.confirmSignedIn(); pass(3); assertEquals(1, done); assertTrue(spotify.account.value is Account.SignedIn)
    }

    @Test fun anotherWaySwitchesTheIdentityOfTheSameView() {
        val w = spotify.signInView(activity) {}; val identity = Identity(activity)
        assertEquals(identity.phone, w.settings.userAgentString); w.loadUrl("https://accounts.spotify.com/broken")
        spotify.tryAnotherWay(); pass(1); assertEquals(identity.app, w.settings.userAgentString); assertTrue("login" in shadowOf(w).lastLoadedUrl)
        spotify.tryAnotherWay(); pass(1); assertEquals(identity.phone, w.settings.userAgentString)
        assertFalse(w.settings.allowFileAccess)
    }

    @Test fun staysOnTheWeb() {
        val w = spotify.signInView(activity) {}
        for (u in listOf("intent://x#Intent;scheme=spotify;end", "market://details?id=a", "spotify:home", "https://play.google.com/store", "http://open.spotify.com/", "javascript:1", "file:///a", "https://spotify.com.evil.example/", "https://notspotify.com/", "https://sites.google.com/x")) assertTrue(u, blocked(w, u))
        for (u in listOf("https://open.spotify.com/", "https://challenge.spotify.com/x", "https://accounts.google.com/x", "https://www.facebook.com/login", "https://appleid.apple.com/auth", "about:blank")) assertFalse(u, blocked(w, u))
        assertFalse("the hidden page has no reason to go there", Pages.spotify(Uri.parse("https://www.facebook.com/")))
    }

    @Test fun leftViewsAreDestroyed() {
        val w = spotify.signInView(activity) {}; activity.setContentView(w); pass(1)
        activity.setContentView(android.view.View(activity)); pass(10); assertFalse(shadowOf(w).wasDestroyCalled())
        pass(130); assertTrue(shadowOf(w).wasDestroyCalled())
    }

    @Test fun signOutKeepsOtherLogins() {
        login(); cookies.setCookie("https://music.youtube.com", "SAPISID=y")
        val s = CoroutineScope(Dispatchers.Main); s.launch { spotify.check() }; pass(3); assertTrue(spotify.account.value is Account.SignedIn)
        s.launch { spotify.signOut() }; pass(1)
        assertEquals(Account.SignedOut, spotify.account.value); assertFalse("sp_dc=x" in cookies.getCookie("https://open.spotify.com").orEmpty()); assertTrue("SAPISID=y" in cookies.getCookie("https://music.youtube.com"))
    }

    @Test fun withoutALoginNothingIsOpened() {
        val s = CoroutineScope(Dispatchers.Main); s.launch { spotify.check() }; pass(3); assertEquals(Account.SignedOut, spotify.account.value); assertEquals(0, opened)
        guest = true; login(); s.launch { spotify.check() }; pass(5); assertEquals(Account.SignedOut, spotify.account.value); assertEquals(1, opened)
    }

    @Test fun anOldWebViewIsExplained() {
        val real = WebSpotify(activity, CoroutineScope(SupervisorJob() + Dispatchers.Default)); login()   // Robolectric's WebView has no start scripts either
        CoroutineScope(Dispatchers.Main).launch { real.check() }; pass(3)
        assertTrue("Android System WebView" in (real.account.value as Account.Problem).message)
    }
}
