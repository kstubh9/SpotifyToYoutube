package app.cratehop.ytm

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.cratehop.contract.Account
import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceException.Kind
import app.cratehop.contract.YtmPage
import app.cratehop.contract.YtmPage.Reply
import app.cratehop.web.Pages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * The signed-in music.youtube.com page. One instance per app.
 *
 * fetch() has two ways to fail, and the difference protects playlists: a SourceException means the request was certainly NOT sent; Reply.status 0 means
 * nobody knows. After a 0, or after cancelling the caller, the page is thrown away, so a request stuck in it cannot go out later.
 */
class WebYtmPage internal constructor(private val browser: Browser, private val scope: CoroutineScope, private val main: CoroutineDispatcher, private val now: () -> Long) : YtmPage {
    constructor(context: Context, scope: CoroutineScope) : this(AndroidBrowser(context), scope, Dispatchers.Main.immediate, SystemClock::elapsedRealtime)

    private val _account = MutableStateFlow<Account>(Account.Unknown)
    override val account: StateFlow<Account> = _account
    private val client by lazy { PageScripts.client(browser.script("ytm.js")) }

    // ---------- the hidden page ----------
    private sealed interface Stage {
        data object Loading : Stage
        /** n: a new document each time. */
        data class Music(val n: Int, val finished: Boolean) : Stage
        data class Elsewhere(val host: String) : Stage
        data class Failed(val status: Int?) : Stage
        data object Gone : Stage
    }
    private sealed interface Outcome {
        data class Done(val text: String) : Outcome
        data class Failed(val kind: String) : Outcome
        /** Certainly nothing was sent. */
        data class NotSent(val reason: String) : Outcome
        data class Answer(val reply: Reply, val times: List<Long>) : Outcome
        data object Lost : Outcome
    }
    private class Call { val outcome = CompletableDeferred<Outcome>(); var head: JsonObject? = null; val body = StringBuilder() }

    private inner class Live : PageEvents {
        val stage = MutableStateFlow<Stage>(Stage.Loading)
        val calls = HashMap<String, Call>()
        val page: Page = browser.open(this)
        var ready = false; var loadedAt = 0L; var cookie = ""; var documents = 0

        fun load(url: String) {
            loseCalls(); ready = false; stage.value = Stage.Loading; loadedAt = now(); cookie = signingCookie()
            page.load(url)
        }
        override fun started(url: String) {
            if (stage.value is Stage.Failed || stage.value is Stage.Gone) return      // Android also reports its own error page
            loseCalls(); ready = false; documents++
            stage.value = if (isMusic(url)) Stage.Music(documents, false) else Stage.Loading   // signing in again passes through other hosts
        }
        override fun finished(url: String) {
            val s = stage.value
            if (s is Stage.Music && isMusic(url)) stage.value = s.copy(finished = true)
            else if (s == Stage.Loading && url.startsWith("http") && !isMusic(url)) stage.value = Stage.Elsewhere(hostOf(url))
        }
        override fun failed(httpStatus: Int?) { if (stage.value !is Stage.Gone) { stage.value = Stage.Failed(httpStatus); ready = false; loseCalls() } }
        override fun refused(url: String) = finished(url)
        override fun gone() { stage.value = Stage.Gone; if (live === this) live = null; loseCalls(); page.destroy() }
        override fun message(text: String, origin: String, mainFrame: Boolean) {
            if (origin.trimEnd('/') != MUSIC || !mainFrame) return
            val line = text.substringBefore('\n'); val call = calls[line.substringBefore(' ')] ?: return; val rest = text.substringAfter('\n', "")
            when (line.substringAfter(' ')) {
                "done" -> call.outcome.complete(Outcome.Done(rest))
                "fail" -> call.outcome.complete(Outcome.Failed(rest))
                "head" -> call.head = runCatching { Json.parseToJsonElement(rest).jsonObject }.getOrNull()
                "part" -> call.body.append(rest)
                "end" -> call.outcome.complete(runCatching {
                    val h = call.head!!; check(call.body.length == h.getValue("length").jsonPrimitive.int)
                    Outcome.Answer(Reply(h.getValue("status").jsonPrimitive.int, h.getValue("headers").jsonObject.mapValues { it.value.jsonPrimitive.content }, call.body.toString()), listOf("t0", "t1", "t2").map { h.getValue(it).jsonPrimitive.long })
                }.getOrDefault(Outcome.Lost))
            }
        }
        fun loseCalls() = calls.values.toList().forEach { it.outcome.complete(Outcome.Lost) }
    }
    private var live: Live? = null
    private val gate = Mutex()
    private val busy = MutableStateFlow(0)
    private var idle: Job? = null
    /** Identity of the page at the last config(). Requests carry headers made from it, so they may only go out from the same one. */
    private var agreed: String? = null
    /** Account that check() last showed to the person. */
    private var shown: String? = null

    private fun close() { val l = live ?: return; live = null; l.stage.value = Stage.Gone; l.loseCalls(); l.page.destroy(); browser.saveCookies() }

    /** Loads the page if needed and waits until YouTube's settings are there. Call with the gate held. */
    private suspend fun ready(): Live {
        var l = live ?: Live().also { live = it; it.load("$MUSIC/") }
        // Another sign-in leaves this page showing the old account; an old page has old session cookies.
        if (busy.value == 0 && l.stage.value != Stage.Loading && (now() - l.loadedAt > RENEW_MS || l.cookie != signingCookie())) l.load("$MUSIC/")
        else if (l.stage.value.let { it is Stage.Failed || it is Stage.Elsewhere }) l.load("$MUSIC/")   // it wandered off since the last use
        if (l.ready) return l
        val problem = browser.stayAwake(LOAD_MS + 5_000).use { withTimeoutOrNull(LOAD_MS) {
            while (true) when (val s = l.stage.value) {
                Stage.Loading -> l.stage.first { it != s }
                is Stage.Music -> {
                    if (send(l, PageScripts.PROBE, ANSWER_MS) {} is Outcome.Done) { l.ready = true; return@withTimeoutOrNull null }
                    withTimeoutOrNull(1_000) { l.stage.first { it != s } }
                }
                is Stage.Elsewhere -> withTimeoutOrNull(5_000) { l.stage.first { it != s } } ?: return@withTimeoutOrNull elsewhere(s.host)   // it may still move on by itself
                is Stage.Failed -> return@withTimeoutOrNull when (s.status) {
                    null -> SourceException(Kind.OFFLINE, "YouTube Music could not be reached. Check your internet connection.")
                    403, 429 -> SourceException(Kind.BUSY, "YouTube Music is refusing visits from this phone for now. Try again later.")
                    else -> SourceException(Kind.BUSY, "YouTube Music is having problems (${s.status}). Try again later.")
                }
                Stage.Gone -> return@withTimeoutOrNull SourceException(Kind.BUSY, "Android closed the YouTube Music page. Try again.")
            }
            @Suppress("UNREACHABLE_CODE") null
        } }
        if (l.ready && problem == null) return l
        if (live === l) close()
        throw problem ?: SourceException(Kind.OFFLINE, "YouTube Music took too long to open. Check your internet connection.")
    }
    private fun elsewhere(host: String) = when {
        host.startsWith("consent.") -> SourceException(Kind.UNREADABLE, "YouTube is asking about cookies first. Open the YouTube Music sign-in here and answer it.")
        host.startsWith("accounts.") -> SourceException(Kind.SIGNED_OUT, "You've been signed out of YouTube Music. Sign in again to carry on.")
        else -> SourceException(Kind.UNREADABLE, "YouTube Music opened a different page. Open the YouTube Music sign-in here to see what it wants.")
    }

    /** Runs a script in the page and waits for its messages. */
    private suspend fun send(l: Live, body: String, ms: Long, args: JsonObjectBuilder.() -> Unit): Outcome {
        val id = UUID.randomUUID().toString(); val call = Call(); l.calls[id] = call
        val script = PageScripts.call(body, buildJsonObject { put("bridge", browser.bridge); put("id", id); put("origin", MUSIC); args() })
        try {
            return browser.stayAwake(ms + 5_000).use {
                l.page.run(script) { r -> if (r != null && r.startsWith("no ")) call.outcome.complete(Outcome.NotSent(r.drop(3))) }
                withTimeoutOrNull(ms) { call.outcome.await() } ?: Outcome.Lost
            }
        } finally { l.calls -= id }
    }

    /** Uses the page. Only the wait for it is behind the gate, so reads can overlap. */
    private suspend fun <T> withPage(use: suspend (Live) -> T): T = withContext(main) {
        idle?.cancel()
        val l = gate.withLock { ready().also { busy.value++ } }
        try { use(l) } finally {
            busy.value--
            idle?.cancel(); idle = scope.launch(main) { delay(IDLE_MS); if (busy.value == 0) close() }
        }
    }

    // ---------- requests ----------
    override suspend fun config(): String = withPage { l ->
        val r = send(l, client + PageScripts.CONFIG, ANSWER_MS) {}
        val o = (r as? Outcome.Done)?.let { parse(it.text) } ?: throw SourceException(Kind.UNREADABLE, "YouTube Music did not open properly. Try again.")
        val config = o.getValue("config").jsonObject; val key = keyOf(config)
        if (shown != null && key != null && key != shown) {
            agreed = null
            _account.value = Account.Problem("YouTube Music is now on a different account. Check the account before carrying on.")
            throw SourceException(Kind.SIGNED_OUT, "YouTube Music is now on a different account.")
        }
        if (config.text("loggedIn") == "false" && _account.value is Account.SignedIn) _account.value = Account.SignedOut
        agreed = o.text("who")
        config.toString()
    }

    override fun signingCookie(): String = browser.cookies().split(';').map { it.trim() }.filter { it.substringBefore('=') in SIGNING }.joinToString("; ")

    override suspend fun fetch(path: String, headers: Map<String, String>, body: String): Reply {
        require(path.startsWith("/youtubei/v1/") && ".." !in path && '\\' !in path) { "not a YouTube Music request" }
        return withPage { l ->
            val who = agreed ?: throw SourceException(Kind.UNREADABLE, "Not sent: read the page's settings first.")
            // Someone signed in elsewhere in the app while this page was busy: its settings are the old account's, its cookies the new one's.
            if (l.cookie != signingCookie()) throw SourceException(Kind.BUSY, "Not sent: the YouTube Music sign-in just changed.")
            val started = System.currentTimeMillis(); val awake = SystemClock.uptimeMillis(); val clock = SystemClock.elapsedRealtime()
            var known = false
            try {
                val r = send(l, PageScripts.FETCH, FETCH_MS) {
                    put("path", path); put("headers", JsonObject(headers.mapValues { JsonPrimitive(it.value) })); put("body", body); put("who", who); put("until", started + START_MS); put("chunk", CHUNK)
                }
                known = r !is Outcome.Lost
                when (r) {
                    is Outcome.Answer -> r.reply.also {
                        val asleep = (SystemClock.elapsedRealtime() - clock) - (SystemClock.uptimeMillis() - awake)
                        _timings.addLast(Timing(r.times[0] - started, r.times[1] - r.times[0], r.times[2] - r.times[1], System.currentTimeMillis() - r.times[2], asleep, importance(), started)); if (_timings.size > 200) _timings.removeFirst()
                    }
                    is Outcome.NotSent -> throw if (r.reason == "account") SourceException(Kind.SIGNED_OUT, "Not sent: the YouTube Music account changed.") else { l.ready = false; SourceException(Kind.BUSY, "Not sent: the YouTube Music page was not ready.") }
                    else -> Reply(0, emptyMap(), "")
                }
            } finally { if (!known && live === l) close() }
        }
    }

    /** Where the time of a request went, in ms. For diagnostics; holds nothing about the person. */
    data class Timing(val untilSent: Long, val untilAnswer: Long, val download: Long, val handOver: Long, val phoneAsleep: Long, val importance: Int = 0, val at: Long = 0)
    /** 100 = on the screen, 125 = service in front, higher = less of the processor. */
    private fun importance() = android.app.ActivityManager.RunningAppProcessInfo().also { android.app.ActivityManager.getMyMemoryState(it) }.importance
    fun speed() = timings.groupBy { it.importance }.entries.joinToString("\n") { (i, l) -> fun mid(f: (Timing) -> Long) = l.map(f).sorted()[l.size / 2]
        val gaps = l.zipWithNext { a, b -> b.at - a.at }.filter { it < 60_000 }.sorted()
        "importance $i: ${l.size} requests, middle ms until sent ${mid(Timing::untilSent)}, answer ${mid(Timing::untilAnswer)}, download ${mid(Timing::download)}, hand over ${mid(Timing::handOver)}, asleep ${mid(Timing::phoneAsleep)}, between ${gaps.getOrNull(gaps.size / 2)}" }
    private val _timings = ConcurrentLinkedDeque<Timing>()
    val timings: List<Timing> get() = _timings.toList()

    override suspend fun renew() = withContext(main) {
        idle?.cancel()
        gate.withLock { busy.first { it == 0 }; live?.load("$MUSIC/"); ready() }
        browser.saveCookies()
    }

    // ---------- account ----------
    override suspend fun check() = withContext(main) {
        if (signingCookie().isEmpty()) { _account.value = Account.SignedOut; return@withContext }
        _account.value = Account.Checking
        var result: Account = Account.Problem(UNREADABLE)
        try { result = try { look() ?: run { renew(); look() ?: Account.SignedOut } } catch (e: SourceException) { if (e.kind == Kind.SIGNED_OUT) Account.SignedOut else Account.Problem(e.message!!) } }
        finally { _account.value = result }
        (result as? Account.SignedIn)?.let { if (it.key != shown) agreed = null; shown = it.key }
        Unit
    }

    /** null = YouTube says signed out, which a fresh page may fix. */
    private suspend fun look(): Account? = withPage { l ->
        when (val r = send(l, client + PageScripts.ACCOUNT, FETCH_MS) {}) {
            is Outcome.Done -> {
                val o = parse(r.text) ?: return@withPage Account.Problem(UNREADABLE)
                val name = o.text("name").orEmpty(); val detail = o.text("handle") ?: o.text("email")
                val key = keyOf(o["config"]?.jsonObject) ?: o.text("email")?.let { hash("mail|$it|${o.text("handle").orEmpty()}") }
                when {
                    o["noChannel"]?.jsonPrimitive?.booleanOrNull == true -> Account.Problem("YouTube needs a channel on this account before it can save playlists. In YouTube Music, tap New playlist and follow the steps, then try again.")
                    key == null -> Account.Problem("YouTube Music did not say which account this is. Try again later.")
                    else -> Account.SignedIn(key, name.ifEmpty { "YouTube Music" }, detail, o["premium"]?.jsonPrimitive?.booleanOrNull)
                }
            }
            is Outcome.Failed -> when (r.kind) {
                "signed-out" -> null
                "rate-limited" -> Account.Problem("YouTube Music asks to slow down. Try again in a few minutes.")
                "uncertain" -> Account.Problem("YouTube Music did not answer. Check your internet connection and try again.")
                else -> Account.Problem(UNREADABLE)
            }
            else -> Account.Problem("YouTube Music did not answer. Try again.")
        }
    }

    /** From the user and channel numbers in the page's settings. AuthUser is a position, not an identity, so it is not used. */
    private fun keyOf(config: JsonObject?): String? {
        val (first, second) = config?.text("datasyncId").orEmpty().split("||").let { it[0] to it.getOrElse(1) { "" } }    // "user||" or "channel||user"
        val user = second.ifEmpty { first }; val page = config?.text("pageId").orEmpty().ifEmpty { if (second.isEmpty()) "" else first }
        return if (user.isEmpty() && page.isEmpty()) null else hash("id|$user|$page")
    }
    private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest("cratehop|$s".toByteArray()).joinToString("") { "%02x".format(it) }

    override suspend fun signOut() = withContext(main) {
        endSignIn()
        gate.withLock {
            close()
            // Clearing cookies alone leaves the session open at Google. No script of ours runs on this page.
            runCatching { Live() }.getOrNull()?.let { l ->
                l.load("https://accounts.google.com/Logout")
                withTimeoutOrNull(LOGOUT_MS) { l.stage.first { it != Stage.Loading } }
                l.gone()
            }
            browser.forgetGoogle()
        }
        agreed = null; shown = null; _account.value = Account.SignedOut
    }

    // ---------- what the person sees ----------
    private var signIn: (() -> Unit)? = null
    private var watch: Job? = null
    private fun endSignIn() { signIn = null; watch?.cancel(); watch = null }

    override fun signInView(context: Context, onDone: () -> Unit): WebView {
        endSignIn()
        var host = ""
        lateinit var done: () -> Unit
        done = { if (signIn === done) { endSignIn(); browser.saveCookies(); scope.launch(main) { gate.withLock { busy.first { it == 0 }; close() }; check() }; onDone() } }
        // The question about cookies and Google's own hop through accounts.youtube.com are not the end of the sign-in.
        val look = { if (signingCookie().isNotEmpty() && isYouTube(host)) done() }
        val view = SeenWebView(context) { if (signIn === done) endSignIn() }
        view.prepare()
        view.webViewClient = object : WatchingClient(object : PageEvents {
            override fun started(url: String) { host = hostOf(url); look() }
            override fun finished(url: String) { host = hostOf(url); look() }
            override fun failed(httpStatus: Int?) {}
            override fun refused(url: String) = Pages.say(context)
            override fun gone() { if (signIn === done) { endSignIn(); _account.value = Account.Problem("The sign-in page closed. Open it again.") } }
            override fun message(text: String, origin: String, mainFrame: Boolean) {}
        }) {}
        signIn = done
        watch = scope.launch(main) { while (true) { delay(1_000); look() } }
        view.loadUrl(SIGN_IN)
        return view
    }

    override fun confirmSignedIn() {
        if (signingCookie().isEmpty()) _account.value = Account.Problem("You're not signed in yet. Finish signing in, then tap the button again.")
        else signIn?.invoke() ?: scope.launch(main) { check() }
    }
    override fun tryAnotherWay() {}

    /** The player the person last opened. A new one silences it, whatever the screen does. */
    private var player: SeenWebView? = null
    override fun playerView(context: Context, videoId: String): WebView {
        require(VIDEO.matches(videoId)) { "not a video id" }
        player?.quiet()
        lateinit var view: SeenWebView; var settled = false; val hands = Handler(Looper.getMainLooper())
        view = SeenWebView(context) { settled = true; hands.removeCallbacksAndMessages(null); if (player === view) player = null }
        player = view
        view.prepare()
        view.settings.mediaPlaybackRequiresUserGesture = false       // the person already tapped play in the app
        fun cannot(why: String) { if (settled) return; settled = true; hands.removeCallbacksAndMessages(null); view.loadDataWithBaseURL(null, PageScripts.sorry(why), "text/html", "utf-8", null) }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(view, browser.bridge, setOf(MUSIC)) { _, m, _, mainFrame, _ -> if (mainFrame) when (m.data) { "media" -> { settled = true; hands.removeCallbacksAndMessages(null) }; "cannot" -> cannot(NO_PLAY) } }
            hands.postDelayed({ cannot(NO_START) }, PLAYER_MS)
        }
        val guard = PageScripts.player(videoId, browser.bridge)
        val early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (early) WebViewCompat.addDocumentStartJavaScript(view, guard, setOf(MUSIC))
        view.onHidden = { view.quiet() }
        view.webViewClient = object : WatchingClient(object : PageEvents {
            /** Signed out, or a question about cookies: nothing to type in here. Renewing a session also passes by there, so wait a little. */
            override fun started(url: String) { if (url.startsWith("http") && !isMusic(url)) hands.postDelayed({ if (!isMusic(view.url.orEmpty())) cannot(NO_PAGE) }, 5_000) }
            override fun finished(url: String) { if (!early && isMusic(url)) view.evaluateJavascript(guard, null) }
            override fun failed(httpStatus: Int?) = cannot(if (httpStatus == null) "YouTube Music could not be reached. Check your internet connection, then tap Stop and Listen again." else NO_PAGE)
            override fun gone() { settled = true; hands.removeCallbacksAndMessages(null) }
            override fun message(text: String, origin: String, mainFrame: Boolean) {}
        }) {}
        view.loadUrl("$MUSIC/watch?v=$videoId")
        return view
    }

    private companion object {
        const val SIGN_IN = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com"
        const val UNREADABLE = "YouTube Music answered in a way this app does not understand. Try again later."
        /** Upper limits only. With the screen off even these fire late, so nothing depends on them being punctual. */
        const val LOAD_MS = 60_000L; const val ANSWER_MS = 15_000L; const val FETCH_MS = 60_000L; const val LOGOUT_MS = 15_000L
        const val START_MS = 20_000L; const val RENEW_MS = 30 * 60_000L; const val IDLE_MS = 10 * 60_000L
        const val CHUNK = 128 * 1024
        const val PLAYER_MS = 30_000L
        private const val INSTEAD = " Try “Open in YouTube Music” below."
        const val NO_PLAY = "This video cannot be played here.$INSTEAD"; const val NO_START = "This song does not start here.$INSTEAD"; const val NO_PAGE = "YouTube Music did not open its player.$INSTEAD"
        val SIGNING = setOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID"); val VIDEO = Regex("[A-Za-z0-9_-]{6,20}")
        fun hostOf(url: String) = Uri.parse(url).host.orEmpty()
        fun isMusic(url: String) = url == MUSIC || url.startsWith("$MUSIC/")
        fun isYouTube(host: String) = (host == "youtube.com" || host.endsWith(".youtube.com")) && !host.startsWith("consent.") && !host.startsWith("accounts.")
        fun parse(s: String) = runCatching { Json.parseToJsonElement(s).jsonObject }.getOrNull()
        fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}
