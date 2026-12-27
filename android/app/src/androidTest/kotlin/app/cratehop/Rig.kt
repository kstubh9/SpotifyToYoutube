package app.cratehop

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import app.cratehop.contract.Account
import app.cratehop.contract.SignIn
import app.cratehop.contract.YtmPage.Reply
import app.cratehop.spotify.WebSpotify
import app.cratehop.ui.HasCratehop
import app.cratehop.ytm.WebYtmPage
import java.net.Socket
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/** The app's real Spotify and YouTube Music parts on a phone whose browser only reaches test/phone/fake-services.js. */
internal object Rig {
    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val app: Context get() = instrumentation.targetContext.applicationContext
    /** The app's own instances: there must be only one of each. */
    val spotify by lazy { (app as HasCratehop).cratehop.spotify as WebSpotify }
    val ytm by lazy { (app as HasCratehop).cratehop.youTubeMusic as WebYtmPage }

    fun say(text: String) { Log.i("RIG", text) }
    fun onPhone(seconds: Long = 120, what: suspend () -> Unit) = runBlocking { withTimeout(seconds * 1000) { what() } }

    // ---------- the pretend services ----------
    /** A bare socket: the app's own rules forbid unencrypted requests, and that must stay so. */
    fun fake(path: String): JSONObject = Socket("10.0.2.2", 8444).use { s ->
        s.soTimeout = 20_000; s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".toByteArray())
        val all = s.getInputStream().readBytes().toString(Charsets.UTF_8); JSONObject(all.substring(all.indexOf('{'), all.lastIndexOf('}') + 1))
    }
    fun fault(on: String, kind: String, times: Int = 1, ms: Int = 0) = fake("/fault?on=$on&kind=$kind&times=$times&ms=$ms")
    fun songs(id: String): List<String>? = fake("/state").getJSONArray("lists").objects().firstOrNull { it.getString("id") == id }?.getJSONArray("songs")?.let { a -> List(a.length()) { a.getString(it) } }
    fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    // ---------- the phone ----------
    fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().toString(Charsets.UTF_8).trim() }
    /** As when Android is short of memory. The virtual phone allows this, a real one does not. */
    fun killRenderer() { shell("su 0 pkill -9 -f [s]andboxed_process") }
    fun rendererRuns() = "sandboxed_process" in shell("ps -A")

    // ---------- signing in ----------
    suspend fun signIn(service: SignIn, vararg answers: String) = withContext(Dispatchers.Main) {
        val activity = withContext(Dispatchers.Default) { instrumentation.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        val done = CompletableDeferred<Unit>(); val view = service.signInView(activity) { done.complete(Unit) }
        try {
            activity.addContentView(view, ViewGroup.LayoutParams(-1, -1))
            for (a in answers) while (view.eval("(()=>{const i=document.querySelector('input:not([type=hidden])'),b=document.getElementById('go');if(!i||!b||i.value)return 0;i.value='$a';b.click();return 1})()") != "1") delay(200)
            withTimeout(30_000) { done.await() }
        } finally { (view.parent as? ViewGroup)?.removeView(view); view.stopLoading(); view.destroy(); activity.finish() }
    }
    private suspend fun WebView.eval(s: String): String = suspendCancellableCoroutine { c -> evaluateJavascript(s) { c.resume(it ?: "null") } }

    /** A known state before each test: fresh library, both signed in, no faults. */
    suspend fun ready(options: String = "") {
        fake("/session?google=a&spotify=in"); fake("/reset?$options")
        if ("sp_dc" !in cookies("https://open.spotify.com")) signIn(spotify, "5550100", "000000")
        if ("fakeA" !in cookies("https://music.youtube.com")) { ytm.signOut(); signIn(ytm, "a", "x"); ytm.account.first { it is Account.SignedIn } }
        fake("/session?google=a&spotify=in"); fake("/fault")
    }
    fun cookies(url: String) = CookieManager.getInstance().getCookie(url).orEmpty()

    // ---------- YouTube Music requests, signed as src/ytm.js signs them ----------
    suspend fun ask(endpoint: String, body: JSONObject): Reply {
        val c = JSONObject(ytm.config()); val now = System.currentTimeMillis() / 1000
        val id = ytm.signingCookie().split("; ").first { it.startsWith("SAPISID=") }.substringAfter('=')
        val hash = MessageDigest.getInstance("SHA-1").digest("$now $id https://music.youtube.com".toByteArray()).joinToString("") { "%02x".format(it) }
        return ytm.fetch("/youtubei/v1/$endpoint?prettyPrint=false", mapOf("Content-Type" to "application/json", "X-Origin" to "https://music.youtube.com",
            "Authorization" to "SAPISIDHASH ${now}_$hash", "X-Goog-AuthUser" to c.getString("sessionIndex")), body.put("context", c.getJSONObject("context")).toString())
    }
    suspend fun create(title: String): Reply = ask("playlist/create", JSONObject().put("title", title).put("privacyStatus", "PRIVATE"))
    suspend fun add(list: String, vararg numbers: Int): Reply = ask("browse/edit_playlist", JSONObject().put("playlistId", list)
        .put("actions", JSONArray(numbers.map { JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", song(it)) })))
    suspend fun browse(id: String): Reply = ask("browse", JSONObject().put("browseId", id))
    fun song(n: Int) = "s" + n.toString().padStart(10, '0')
}
