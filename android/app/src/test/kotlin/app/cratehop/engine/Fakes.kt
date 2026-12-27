package app.cratehop.engine

import android.content.Context
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import app.cratehop.contract.*
import app.cratehop.contract.YtmPage.Reply
import app.cratehop.data.Db
import app.cratehop.matches.VersionSwaps
import kotlin.random.Random
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*

/** Time passes only when somebody waits. */
class VClock(var t: Long = 1_800_000_000_000) : Clock {
    val due = ArrayList<Pair<Long, () -> Unit>>()
    var longest = 0L
    override fun now() = t
    override suspend fun sleep(ms: Long) { longest = maxOf(longest, ms); skip(ms) }
    fun skip(ms: Long) { t += ms; val now = due.filter { it.first <= t }; due.removeAll(now); now.forEach { it.second() } }
}
class Dead : Error("the process is gone")
/** Ends the process at step [at]: from then on nothing gets through any more. */
class Killer(var at: Int = -1) { var step = 0; @Volatile var dead = false
    @Synchronized fun tick() { if (dead) throw Dead(); if (++step == at) { dead = true; throw Dead() } } }

data class Item(val videoId: String, val title: String, val artist: String, val set: String)
class Listed(val id: String, var title: String, var description: String = "", val items: MutableList<Item> = mutableListOf(), var unreadable: Boolean = false, val born: Long = 0)

/** YouTube Music as test/e2e.js and test/fake-ytm.js pretend it: real request paths, real answer shapes, invented songs. "Song Number n" by "Artist n%7". */
class FakeMusic(private val clock: VClock) : YtmPage {
    val lists = LinkedHashMap<String, Listed>(); var seq = 0
    val calls = HashMap<String, Int>(); var n = 0
    /** What goes wrong with request number n: 429, 500, 401, "lost before", "lost after", "twice", "not sent", "late". */
    @Volatile var fault: (path: String, n: Int) -> String? = { _, _ -> null }
    var killer = Killer()
    /** Rule 2: removing is allowed only while this is true. */
    @Volatile var mayRemove = false
    val violations = ArrayList<String>(); val creates = ArrayList<Long>()
    var signedIn: String? = "me"; override val account = MutableStateFlow<Account>(Account.Unknown)
    /** Songs whose best result is doubtful, and songs nobody knows. */
    var doubtful = setOf<Int>(); var unknown = setOf(666); var refused = setOf<String>()
    /** Songs that are something special: a video id with its title, artist, kind (ATV, OMV, UGC), length and explicit mark. finds: what a search for song n shows then. */
    class Known(val title: String, val artist: String, val type: String, val time: String = "3:20", val explicit: Boolean = false)
    val known = HashMap<String, Known>(); var finds: (n: Int) -> List<String>? = { null }
    /** Called after every change of a playlist, with what was taken out. */
    var changed: (Listed, gone: List<Item>) -> Unit = { _, _ -> }
    var ignoreAdds = false; var renewals = 0

    fun put(id: String, title: String, vararg songs: Int) = Listed(id, title).also { l -> songs.forEach { l.items += item("v$it", it) }; lists[id] = l }
    fun item(video: String, n: Int) = Item(video, known[video]?.title ?: "Song Number $n", known[video]?.artist ?: "Artist ${n % 7}", "S${++seq}")
    fun byTitle(t: String) = lists.values.filter { it.title == t }
    fun ids(l: Listed) = l.items.map { it.videoId }
    fun snapshot() = lists.values.associate { it.id to it.items.toList() }

    /** Called while the account is being checked. */
    var checking: suspend () -> Unit = {}
    override suspend fun check() { checking(); account.value = signedIn?.let { Account.SignedIn(it, "Test Person", null) } ?: Account.SignedOut }
    override suspend fun config(): String { val u = signedIn ?: throw SourceException(SourceException.Kind.SIGNED_OUT, "out"); return JsTest.CONFIG.replace("u1||", "$u||") }
    override fun signingCookie() = "SAPISID=fake"
    override suspend fun renew() { renewals++ }
    override suspend fun signOut() { signedIn = null; check() }
    override fun signInView(context: Context, onDone: () -> Unit) = WebView(context)
    override fun playerView(context: Context, videoId: String) = WebView(context)
    override fun confirmSignedIn() = Unit
    override fun tryAnotherWay() = Unit

    override suspend fun fetch(path: String, headers: Map<String, String>, body: String): Reply {
        killer.tick(); val r = answer(path, headers, body); killer.tick(); return r
    }
    @Synchronized private fun answer(path: String, headers: Map<String, String>, body: String): Reply {
        check(headers["Authorization"].orEmpty().startsWith("SAPISIDHASH ")) { "unsigned" }
        val ep = path.removePrefix("/youtubei/v1/").substringBefore('?'); val b = Json.parseToJsonElement(body).jsonObject
        calls.merge(ep, 1, Int::plus); clock.skip(300)
        fun go(): Reply = serve(ep, b)
        return when (val f = fault(ep, n++)) {
            null -> go()
            "lost before" -> Reply(0, emptyMap(), ""); "lost after" -> { go(); Reply(0, emptyMap(), "") }
            "late" -> { clock.due += (clock.t + 45_000) to { go(); Unit }; Reply(0, emptyMap(), "") }
            "twice" -> { go(); go() }
            "not sent" -> throw SourceException(SourceException.Kind.BUSY, "not sent")
            else -> Reply(f.toInt(), emptyMap(), """{"error":{"code":$f}}""")
        }
    }
    private fun ok(o: JsonObject) = Reply(200, emptyMap(), o.toString())
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun q(s: String) = JsonPrimitive(s).toString()
    private fun row(v: String, title: String, artist: String, set: String?, time: String = known[v]?.time ?: "3:20") = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":${q(v)}${if (set != null) ""","playlistSetVideoId":${q(set)}""" else ""}},${kind(v)}"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":${q(title)}}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":${q(artist)},"navigationEndpoint":{"browseEndpoint":{"browseId":"UC1","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"$time"}]}}}]}}"""
    private fun kind(v: String) = known[v]?.let { """"overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":{"watchEndpoint":{"videoId":"$v","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_${it.type}"}}}}}}}},"badges":[${if (it.explicit) """{"musicInlineBadgeRenderer":{"icon":{"iconType":"MUSIC_EXPLICIT_BADGE"}}}""" else ""}],""" }.orEmpty()
    private fun tile(l: Listed) = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":${q(l.title)}}]},"subtitle":{"runs":[{"text":"${l.items.size} tracks"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"VL${l.id}"}},"menu":{"menuRenderer":{"items":[{"menuNavigationItemRenderer":{"navigationEndpoint":{"playlistEditorEndpoint":{"playlistId":"${l.id}"}}}}]}}}}"""
    private fun page(l: Listed) = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"musicEditablePlaylistDetailHeaderRenderer":{"playlistId":"${l.id}","header":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":${q(l.title)}}]},"description":{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":${q(l.description)}}]}}},"secondSubtitle":{"runs":[{"text":"${l.items.size} tracks"}]}}}}}]}}}}],"secondaryContents":{"sectionListRenderer":{"contents":[{"musicPlaylistShelfRenderer":{"playlistId":"${l.id}","contents":[${l.items.joinToString(",") { row(it.videoId, it.title, it.artist, it.set) }}]}}]}}}}}"""

    private fun serve(ep: String, b: JsonObject): Reply {
        fun s(k: String) = b[k]!!.jsonPrimitive.content
        val browse = b["browseId"]?.jsonPrimitive?.content
        return when {
            ep == "account/account_menu" -> ok(obj("""{"x":{"activeAccountHeaderRenderer":{"accountName":{"simpleText":"Test Person"}}}}"""))
            browse == "FEmusic_liked_playlists" -> ok(obj("""{"contents":{"gridRenderer":{"items":[${lists.values.joinToString(",") { tile(it) }}]}}}"""))
            ep == "browse" -> lists[browse!!.drop(2)].let { l -> if (l == null) Reply(404, emptyMap(), """{"error":{"code":404}}""") else if (l.unreadable) ok(obj("""{"contents":{"strange":1}}""")) else ok(obj(page(l))) }
            ep == "search" -> { val n = Regex("Song Number (\\d+)").find(s("query"))?.groupValues?.get(1)?.toInt()
                val special = n?.let(finds)?.map { row(it, known.getValue(it).title, known.getValue(it).artist, null) }
                val hits = special ?: when (n) { null, in unknown -> emptyList(); in doubtful -> listOf(row("d$n", "Song Number $n", "Somebody Else", null), row("e$n", "Song Number $n", "Another One", null)); else -> listOf(row("v$n", "Song Number $n", "Artist ${n!! % 7}", null), row("x$n", "Song Number $n (Live)", "Artist ${n % 7}", null)) }
                ok(obj("""{"contents":{"musicShelfRenderer":{"contents":[${hits.joinToString(",")}]}}}""")) }
            ep == "playlist/create" -> { check(s("privacyStatus") == "PRIVATE"); val id = "PLnew${++seq}"; creates += clock.t; lists[id] = Listed(id, s("title"), s("description"), born = clock.t); ok(obj("""{"playlistId":"$id"}""")) }
            ep == "playlist/delete" -> { if (!mayRemove) violations += "delete"; lists.remove(s("playlistId")); ok(obj("{}")) }
            ep == "browse/edit_playlist" -> { val l = lists[s("playlistId")] ?: return Reply(404, emptyMap(), "{}"); val acts = b["actions"]!!.jsonArray.map { it.jsonObject }; fun v(o: JsonObject, k: String) = o[k]?.jsonPrimitive?.content
                if (acts.any { v(it, "action") != "ACTION_ADD_VIDEO" }) {
                    if (!mayRemove) violations += "remove"; val sets = acts.map { v(it, "setVideoId") }; val gone = l.items.filter { it.set in sets }; l.items.removeAll(gone); changed(l, gone); ok(obj("""{"status":"STATUS_SUCCEEDED"}"""))
                } else { val add = acts.map { v(it, "addedVideoId")!! }
                    if (add.any { it in refused }) return Reply(400, emptyMap(), """{"error":{"code":400}}""")
                    if (add.any { a -> l.items.any { it.videoId == a } }) return ok(obj("""{"status":"STATUS_FAILED"}"""))
                    val new = add.map { item(it, it.filter(Char::isDigit).toInt()) }; if (!ignoreAdds) { l.items += new; changed(l, emptyList()) }
                    ok(obj("""{"status":"STATUS_SUCCEEDED","playlistEditResults":[${new.joinToString(",") { """{"playlistEditVideoAddedResultData":{"videoId":"${it.videoId}","setVideoId":"${it.set}"}}""" }}]}""")) } }
            else -> error("unexpected call $ep")
        }
    }
}

class FakeSpotify : SpotifySource {
    val lists = LinkedHashMap<String, SourceTracks>(); var key: String? = "sp"; var fails: SourceException.Kind? = null; val unreadable = HashSet<String>()
    override val account = MutableStateFlow<Account>(Account.Unknown)
    fun put(id: String, name: String, songs: List<Int>, complete: Boolean = true) { val l = SourceList(id, name, songs.size, liked = id == LIKED); lists[id] = SourceTracks(l, songs.map(::track), complete = complete) }
    override suspend fun lists(): List<SourceList> { fails?.let { throw SourceException(it, "spotify $it") }; if (key == null) throw SourceException(SourceException.Kind.SIGNED_OUT, "Sign in to Spotify"); check(); return lists.values.map { it.list } }
    override suspend fun tracks(list: SourceList, onProgress: (Int, Int?) -> Unit) = if (list.id in unreadable) throw SourceException(SourceException.Kind.UNREADABLE, "no") else lists.getValue(list.id)
    override suspend fun check() { account.value = key?.let { Account.SignedIn(it, "Spotify Person", null) } ?: Account.SignedOut }
    override suspend fun signOut() { key = null; check() }
    override fun signInView(context: Context, onDone: () -> Unit) = WebView(context)
    override fun confirmSignedIn() = Unit
    override fun tryAnotherWay() = Unit
    companion object { const val LIKED = "spotify:collection:tracks"; fun pl(c: Char) = "spotify:playlist:" + c.toString().repeat(22)
        fun track(n: Int) = Track("spotify:track:t$n", "Song Number $n", listOf("Artist ${n % 7}"), "Album", 200_000) }
}

class FakeBackground : Background { val news = ArrayList<String>(); var begins = 0; var wake: Long? = null; var awake = false; var syncs = 0; val settings = ArrayList<Settings>()
    override fun begin() { begins++ }
    override fun wakeAt(time: Long?) { wake = time }
    override fun sync(settings: Settings) { this.settings += settings }
    override fun syncNow() { syncs++ }
    override fun tell(news: String) { this.news += news }
    override fun stayAwake() { awake = true }
    override fun mayRest() { awake = false } }

/** A killed process takes its coroutines with it. Without this their ends would be blamed on whatever test comes next. */
private val quiet = CoroutineExceptionHandler { _, e -> if (e !is Dead) throw e }

/** One phone: the database file stays when the process dies. */
class Phone(private val mood: MoodSorter? = null, private val files: FileImport? = null, private val file: String = "t${System.nanoTime()}.db") {
    val context: Context = ApplicationProvider.getApplicationContext()
    val clock = VClock(); val music = FakeMusic(clock); val spotify = FakeSpotify(); val background = FakeBackground()
    var killer = Killer(); private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + quiet); private var seed = 1
    lateinit var app: RealCratehop
    init { boot() }
    fun boot(at: Int = -1): RealCratehop {
        if (::app.isInitialized) { scope.cancel(); app.db.step = {}; app.db.close() }
        killer = Killer(at); music.killer = killer; scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + quiet); val rnd = Random(seed++)
        val db = Db(context, file)
        app = RealCratehop(context, spotify, music, mood, files, swapper = VersionSwaps(), scope = scope, db = db, clock = clock, random = rnd::nextDouble, background = { background })
        runBlocking { app.loaded.first { it } }
        val k = killer; db.step = { k.tick() }
        return app
    }
    suspend fun prepare(): Plan { app.prepare(); app.settle(); return app.plan.value ?: error("no plan: ${app.status.value}") }
    suspend fun start() { app.start(); app.settle() }
    /** Goes on like Android would, waiting out the pauses. */
    suspend fun finish(): Status {
        repeat(80) { when (val o = app.drive()) { is Outcome.Waiting -> clock.skip((o.until - clock.t).coerceAtLeast(0) + 1); else -> return app.status.value } }
        error("never finished: ${app.status.value}")
    }
    suspend fun transfer(): Status { prepare(); start(); return finish() }
    /** Undo is the only place where the pretend server accepts a removal. */
    suspend fun undo(run: String, row: String? = null): Status { app.undo(run, row); app.settle(); music.mayRemove = true; return finish().also { music.mayRemove = false } }
    fun close() { scope.cancel(); app.db.step = {}; app.db.close(); context.deleteDatabase(file) }
}
