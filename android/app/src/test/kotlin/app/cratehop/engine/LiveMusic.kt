package app.cratehop.engine

import android.content.Context
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import app.cratehop.contract.*
import app.cratehop.matches.VersionSwaps
import app.cratehop.contract.YtmPage.Reply
import app.cratehop.data.Db
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

/** One row of a playlist. [ours]: it came in through a request of the app, not by the person's hand. */
data class Song(val video: String, val set: String, val ours: Boolean, val title: String, val artist: String)
class Shelf(val id: String, var title: String, var note: String, val born: Long, val ours: Boolean) {
    var songs = listOf<Song>()
    /** What it held before each change, for reads that are behind. */
    val past = ArrayList<Pair<Long, List<Song>>>()
}

/**
 * A second, less friendly YouTube Music, written from docs/research and ytm.js rather than from the engine: several accounts, answers in pages, reads and
 * lists that are behind, new playlists that refuse songs at first, whole batches refused for one repeat, a 5,000 song limit, and a person who edits meanwhile.
 */
class LiveMusic(private val clock: VClock) : YtmPage {
    val accounts = HashMap<String, LinkedHashMap<String, Shelf>>(); var who: String? = "anna"
    val shelves get() = accounts.getOrPut(who!!) { LinkedHashMap() }
    override val account = MutableStateFlow<Account>(Account.Unknown)
    var n = 0; private var seq = 0; private var ticket = 0; private val pages = HashMap<String, () -> Pair<List<String>, String?>>(); var killer = Killer()
    /** Before a request is served: name of a fault, or null. */
    var fault: (path: String, n: Int) -> String? = { _, _ -> null }
    /** How old an answer may be, asked for every read. */
    var lag: () -> Long = { 0 }; var listLag: () -> Long = { 0 }; var settle = 0L; var pageSize = 100
    /** Rows the header counts and the page does not show. */
    var hidden = 0
    var unknown = setOf<Int>(); var doubtful = setOf<Int>(); var limit = 5000
    /** Rule 2, checked on the server's side. */
    /** Uploads and official versions, by video id: title, artist, kind. */
    val kinds = HashMap<String, Triple<String, String, String>>(); var finds: (Int) -> List<String>? = { null }; var refused = setOf<String>()
    /** Called at certain moments, to do something in between. */
    var onCheck: () -> Unit = {}; var onConfig: () -> Unit = {}
    var undoing = false; val wrongs = ArrayList<String>(); val writes = ArrayList<Long>(); val touched = HashSet<String>(); val creates = ArrayList<Long>(); var searches = 0

    // ---------- the person's own hands ----------
    fun song(v: String, ours: Boolean = false) = kinds[v].let { k -> Song(v, "S${++seq}", ours, k?.first ?: "Tune Number ${v.filter(Char::isDigit)}", "Band ${(v.filter(Char::isDigit).toIntOrNull() ?: 0) % 7}".let { a -> k?.second ?: a }) }
    fun shelf(id: String, title: String, songs: Iterable<Int> = emptyList()) = Shelf(id, title, "", 0, false).also { s -> s.songs = songs.map { song("v$it") }; shelves[id] = s }
    fun edit(s: Shelf, f: (List<Song>) -> List<Song>) { s.past += clock.t to s.songs; s.songs = f(s.songs) }
    fun titled(t: String) = shelves.values.filter { it.title == t }
    fun videos(s: Shelf) = s.songs.map { it.video }

    // ---------- the page ----------
    override suspend fun check() { killer.tick(); onCheck(); account.value = who?.let { Account.SignedIn(it, "Person", null) } ?: Account.SignedOut }
    override suspend fun config(): String { onConfig(); val u = who ?: throw SourceException(SourceException.Kind.SIGNED_OUT, "out"); return JsTest.CONFIG.replace("u1||", "$u||") }
    override fun signingCookie() = "SAPISID=pretend"
    override suspend fun renew() = Unit
    override suspend fun signOut() { who = null; check() }
    override fun signInView(context: Context, onDone: () -> Unit) = WebView(context)
    override fun playerView(context: Context, videoId: String) = WebView(context)
    override fun confirmSignedIn() = Unit
    override fun tryAnotherWay() = Unit

    override suspend fun fetch(path: String, headers: Map<String, String>, body: String): Reply {
        killer.tick(); val ep = path.removePrefix("/youtubei/v1/").substringBefore('?'); val b = Json.parseToJsonElement(body).jsonObject
        clock.skip(400); val f = fault(ep, n++); fun go() = try { serve(ep, b) } catch (e: Refused) { Reply(e.status, emptyMap(), e.body) }
        val lost = Reply(0, emptyMap(), ""); if (f != "not sent" && (ep == "browse/edit_playlist" || ep == "playlist/delete")) writes += clock.t
        val r = when (f) {
            null -> go(); "lost before" -> lost; "lost after" -> { go(); lost }; "500 after" -> { go(); Reply(500, emptyMap(), "{}") }
            "late" -> { clock.due += (clock.t + 40_000) to { go(); Unit }; lost }
            "twice" -> { go(); go() }; "not sent" -> throw SourceException(SourceException.Kind.BUSY, "not sent")
            else -> Reply(f.toInt(), emptyMap(), """{"error":{"code":$f}}""")
        }
        killer.tick(); return r
    }

    // ---------- the server ----------
    private class Refused(val status: Int, val body: String) : Exception()
    private fun q(s: String) = JsonPrimitive(s).toString()
    private fun reply(s: String) = Reply(200, emptyMap(), s)
    private fun runs(s: String) = """{"runs":[{"text":${q(s)}}]}"""
    private fun col(s: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":${runs(s)}}}"""
    private fun row(s: Song, search: Boolean = false) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":${q(s.video)}${if (search) "" else ""","playlistSetVideoId":${q(s.set)}"""}},"flexColumns":[${col(s.title)},${col(s.artist)}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":${runs("3:20")}}}]${kinds[s.video]?.let { ""","overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":{"watchEndpoint":{"videoId":${q(s.video)},"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_${it.third}"}}}}}}}}""" } ?: ""}}}"""
    private fun cut(rows: List<String>, size: Int): Pair<List<String>, String?> = if (rows.size <= size) rows to null else { val t = "T${++ticket}"; pages[t] = { cut(rows.drop(size), size) }; rows.take(size) to t }
    private fun items(p: Pair<List<String>, String?>) = (p.first + listOfNotNull(p.second?.let { """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$it"}}}}""" })).joinToString(",")
    private fun seen(s: Shelf): List<Song> { val at = clock.t - lag(); return s.past.firstOrNull { it.first > at }?.second ?: s.songs }

    @Synchronized private fun serve(ep: String, b: JsonObject): Reply {
        fun s(k: String) = b.getValue(k).jsonPrimitive.content
        val lib = shelves; val token = b["continuation"]?.jsonPrimitive?.content; val browse = b["browseId"]?.jsonPrimitive?.content
        if (token != null) return reply("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[${items(pages.getValue(token)())}]}}]}""")
        return when (ep) {
            "account/account_menu" -> reply("""{"x":{"activeAccountHeaderRenderer":{"accountName":{"simpleText":"Person"}}}}""")
            "browse" -> if (browse == "FEmusic_liked_playlists") { val at = clock.t - listLag()
                reply("""{"contents":{"gridRenderer":{"items":[${items(cut(lib.values.filter { it.born <= at }.map { """{"musicTwoRowItemRenderer":{"title":${runs(it.title)},"navigationEndpoint":{"browseEndpoint":{"browseId":"VL${it.id}"}},"menu":{"x":{"playlistEditorEndpoint":{"playlistId":"${it.id}"}}}}}""" }, 25))}]}}}""")
            } else { val l = lib[browse!!.drop(2)] ?: throw Refused(404, "{}"); val now = seen(l)
                reply("""{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"musicEditablePlaylistDetailHeaderRenderer":{"playlistId":"${l.id}","header":{"musicResponsiveHeaderRenderer":{"title":${runs(l.title)},"description":{"musicDescriptionShelfRenderer":{"description":${runs(l.note)}}},"secondSubtitle":${runs("%,d songs".format(now.size))}}}}}],"secondaryContents":{"sectionListRenderer":{"contents":[{"musicPlaylistShelfRenderer":{"playlistId":"${l.id}","contents":[${items(cut(now.dropLast(hidden).map { row(it) }, pageSize))}]}}]}}}}}""") }
            "search" -> { searches++; val k = Regex("Tune Number (\\d+)").find(s("query"))?.groupValues?.get(1)?.toInt(); val hit = k?.let { song("v$it") }
                reply("""{"contents":{"musicShelfRenderer":{"contents":[${k?.let(finds)?.joinToString(",") { row(song(it), true) } ?: when (k) { null, in unknown -> ""; in doubtful -> row(hit!!.copy(video = "w$k", artist = "Cover Crew"), true); else -> row(hit!!, true) }}]}}}""") }
            "playlist/create" -> { check(s("privacyStatus") == "PRIVATE"); creates += clock.t; touched += who!!; val id = "PLn${++seq}"; lib[id] = Shelf(id, s("title"), s("description"), clock.t, true); reply("""{"playlistId":"$id"}""") }
            "playlist/delete" -> { touched += who!!; val l = lib[s("playlistId")] ?: throw Refused(404, "{}"); if (!undoing || !l.ours || l.songs.isNotEmpty()) wrongs += "deleted ${l.title} with ${l.songs.size} songs"; lib -= l.id; reply("{}") }
            "browse/edit_playlist" -> { touched += who!!; val l = lib[s("playlistId")] ?: throw Refused(404, "{}"); val acts = b.getValue("actions").jsonArray.map { it.jsonObject }; fun v(o: JsonObject, k: String) = o[k]?.jsonPrimitive?.content
                if (l.ours && clock.t - l.born < settle) throw Refused(409, """{"error":{"code":409}}""")
                check(acts.size <= 50) { "batch of ${acts.size}" }
                if (acts.all { v(it, "action") == "ACTION_REMOVE_VIDEO" }) {
                    val out = acts.map { v(it, "setVideoId") }.toSet(); val gone = l.songs.filter { it.set in out }; gone.filter { !undoing || !it.ours }.forEach { wrongs += "removed ${it.video} from ${l.title}" }
                    edit(l) { it - gone.toSet() }; reply("""{"status":"STATUS_SUCCEEDED"}""")
                } else { val new = acts.map { check(v(it, "action") == "ACTION_ADD_VIDEO" && "dedupeOption" !in it); v(it, "addedVideoId")!! }
                    if (new.any { a -> l.songs.any { it.video == a } } || new.toSet().size < new.size) return reply("""{"status":"STATUS_FAILED","actions":[{"x":{"dedupeOption":"DEDUPE_OPTION_SKIP"}}]}""")
                    if (new.any { it in refused }) throw Refused(400, """{"error":{"code":400}}""")
                    if (l.songs.size + new.size > limit) throw Refused(400, """{"error":{"code":400}}""")
                    val rows = new.map { song(it, true) }; edit(l) { it + rows }
                    reply("""{"status":"STATUS_SUCCEEDED","playlistEditResults":[${rows.joinToString(",") { """{"playlistEditVideoAddedResultData":{"videoId":"${it.video}","setVideoId":"${it.set}"}}""" }}]}""") } }
            else -> error("unexpected call $ep")
        }
    }
}

/** A phone whose process can die; the database file, Spotify and YouTube Music stay. */
class Handset(private val mood: MoodSorter? = null, private val swaps: Boolean = false) {
    val context: Context = ApplicationProvider.getApplicationContext(); val file = "h${System.nanoTime()}.db"
    val clock = VClock(); val music = LiveMusic(clock); val spotify = FakeSpotify(); val background = FakeBackground(); var killer = Killer()
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); private var seed = 1
    lateinit var app: RealCratehop
    init { boot() }
    fun boot(at: Int = -1): RealCratehop {
        if (::app.isInitialized) stop()
        killer = Killer(); music.killer = killer; scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); val rnd = Random(seed++); val k = killer
        app = RealCratehop(context, spotify, music, mood, swapper = if (swaps) VersionSwaps() else Swaps.None, scope = scope, db = Db(context, file), clock = clock, random = rnd::nextDouble, background = { background })
        runBlocking { app.loaded.first { it } }; k.at = at; app.db.step = { k.tick() }
        return app
    }
    private fun stop() { scope.cancel(); app.db.step = {}; app.db.close() }
    fun forget() { stop(); context.deleteDatabase(file); boot() }
    fun close() { stop(); context.deleteDatabase(file) }
    fun list(id: String, name: String, songs: Iterable<Int>, complete: Boolean = true) { val l = songs.toList(); spotify.lists[id] = SourceTracks(SourceList(id, name, l.size, liked = id == FakeSpotify.LIKED), l.map(::tune), complete = complete) }
    suspend fun plan(): Plan { app.prepare(); app.settle(); return app.plan.value ?: error("no plan: ${app.status.value}") }
    suspend fun go() { app.start(); app.settle() }
    suspend fun finish(): Status { repeat(400) { when (val o = app.drive()) { is Outcome.Waiting -> clock.skip((o.until - clock.t).coerceAtLeast(0) + 1); Outcome.Yielded -> {}; else -> return app.status.value } }; error("never finished: ${app.status.value}") }
    suspend fun transfer(): Status { plan(); go(); return finish() }
    suspend fun undo(run: String = app.runs.value[0].id, row: String? = null): Status { app.undo(run, row); app.settle(); music.undoing = true; return finish().also { music.undoing = false } }
    companion object { fun tune(n: Int) = Track("spotify:track:t$n", "Tune Number $n", listOf("Band ${n % 7}"), "Record", 200_000) }
}
