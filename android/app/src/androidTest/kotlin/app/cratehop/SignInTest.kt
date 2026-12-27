package app.cratehop

import android.os.Build
import android.webkit.WebView
import androidx.webkit.WebViewFeature
import app.cratehop.Rig.onPhone
import app.cratehop.Rig.say
import app.cratehop.contract.Account
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters

@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SignInTest {
    @Test fun a_theBrowserIsNewEnough() {
        val p = WebView.getCurrentWebViewPackage()
        say("Android ${Build.VERSION.SDK_INT}, ${p?.packageName} ${p?.versionName}")
        assertTrue("message channel", WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)); assertTrue("early script", WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
    }
    @Test fun b_spotify() = onPhone {
        Rig.fake("/reset"); Rig.spotify.signOut(); Rig.spotify.check(); assertEquals(Account.SignedOut, Rig.spotify.account.value)
        val t = System.currentTimeMillis(); Rig.signIn(Rig.spotify, "5550100", "000000"); Rig.spotify.check()
        val a = Rig.spotify.account.value; say("Spotify sign-in ${System.currentTimeMillis() - t} ms"); assertEquals("Test Person", (a as Account.SignedIn).name)
    }
    @Test fun c_youTubeMusic() = onPhone {
        Rig.ytm.signOut(); Rig.ytm.check(); assertEquals(Account.SignedOut, Rig.ytm.account.value)
        val t = System.currentTimeMillis(); Rig.signIn(Rig.ytm, "a", "x"); Rig.ytm.check()
        val a = Rig.ytm.account.value; say("YouTube Music sign-in ${System.currentTimeMillis() - t} ms"); assertEquals("@testperson", (a as Account.SignedIn).detail)
    }
    @Test fun d_anotherAccountIsNoticed() = onPhone {
        Rig.ready(); Rig.ytm.check(); val first = Rig.ytm.account.value as Account.SignedIn
        Rig.signIn(Rig.ytm, "b", "x"); Rig.ytm.check(); val second = Rig.ytm.account.value as Account.SignedIn
        assertNotEquals(first.key, second.key); assertEquals("Other Person", second.name)
    }
    @Test fun e_signingOutOfOneKeepsTheOther() = onPhone {
        Rig.ready(); Rig.ytm.signOut()
        assertFalse("fakeA" in Rig.cookies("https://music.youtube.com") || "fakeA" in Rig.cookies("https://accounts.google.com")); assertTrue("sp_dc" in Rig.cookies("https://open.spotify.com"))
        Rig.ready(); Rig.spotify.signOut()
        assertFalse("sp_dc" in Rig.cookies("https://open.spotify.com")); assertTrue("fakeA" in Rig.cookies("https://music.youtube.com"))
    }
    @Test fun f_unencryptedAndOwnCertificatesStayForbidden() {
        val plain = runCatching { java.net.URL("http://10.0.2.2:8444/state").readText() }.exceptionOrNull(); assertTrue("$plain", plain is java.io.IOException)
        val own = runCatching { java.net.URL("https://10.0.2.2:8443/").readText() }.exceptionOrNull(); assertTrue("$own", own is java.io.IOException)
    }
}
