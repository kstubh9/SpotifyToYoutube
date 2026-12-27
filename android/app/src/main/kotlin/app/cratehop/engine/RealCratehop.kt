package app.cratehop.engine

import android.content.Context
import android.net.Uri
import android.os.Build
import app.cratehop.contract.*
import app.cratehop.data.Db
import app.cratehop.data.RunRec
import app.cratehop.data.SongRec
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val MIN = 60_000L
private const val DAY = 24 * 60 * MIN
private val data = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/**
 * The engine behind the interface. The rules about playlists live in the shared scripts; this class decides what runs when, keeps it on disk
 * and turns the outcome into words. Everything it needs to go on is in the database, so the process may die at any point.
 */
class RealCratehop(context: Context, override val spotify: SpotifySource, private val ytm: YtmPage, private val mood: MoodSorter? = null, private val files: FileImport? = null,
    private val swapper: Swaps = Swaps.None, private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default), internal val db: Db = Db(context.applicationContext),
    private val clock: Clock = Clock.Real, private val random: () -> Double = Math::random, background: ((RealCratehop) -> Background)? = null,
    /** Clears everything the pages of both services stored. */ private val forgetPages: suspend () -> Unit = {}) : Cratehop {

    private val app = context.applicationContext
    private val scripts = Js.assets(app)
    private val background: Background = background?.invoke(this) ?: AndroidBackground(app)

    override val youTubeMusic: SignIn = ytm
    override val status = MutableStateFlow(Status(Phase.IDLE, ""))
    override val plan = MutableStateFlow<Plan?>(null)
    override val doubts = MutableStateFlow<List<Doubt>>(emptyList())
    override val missing = MutableStateFlow<List<Missing>>(emptyList())
    override val runs = MutableStateFlow<List<Run>>(emptyList())
    override val swaps: StateFlow<List<Swap>?> = swapper.found
    override val settings = MutableStateFlow(Settings())
    override val lastSync = MutableStateFlow<Long?>(null)
    override val loaded = MutableStateFlow(false)
    override val notice = MutableStateFlow<Notice?>(null)
    private val notices = AtomicLong()
    private fun say(text: String, about: String?, failed: Boolean = false) { notice.value = Notice(notices.incrementAndGet(), text, failed, about) }
    override fun seen(noticeId: Long) = notice.update { if (it?.id == noticeId) null else it }
    override suspend fun songs(sourceId: String) = sources.values.firstOrNull { it.list.id == sourceId }?.tracks.orEmpty()
    /** Does a side action and tells how it went. */
    private fun aside(about: String?, f: suspend () -> String?) { scope.launch {
        try { f()?.let { say(it, about) } } catch (e: CancellationException) { throw e }
        catch (e: SourceException) { say(e.message ?: trouble(e).headline, about, true) } catch (e: Exception) { say(trouble(e).headline, about, true) }
    } }

    /** Call when the app comes to the front: finds out who is signed in, and gives unfinished work its full protection back, which Android allows only from here. */
    fun appOpened() {
        for (s in listOf(spotify, ytm)) if (s.account.value == Account.Unknown) scope.launch { runCatching { s.check() } }
        scope.launch(Dispatchers.IO) { loaded.first { it }; delay(700); runCatching { if (next(clock.now()) != null) background.begin() } }
    }

    // ---------------------------------------------------------------- order
    /** Taps are handled one after the other, in the order they came. */
    private val taps = Mutex()
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val queued = MutableStateFlow(0)
    private fun act(f: suspend () -> Unit) { queued.update { it + 1 }; queue.trySend(f) }
    private suspend fun handleTaps() { for (f in queue) try { taps.withLock { f() } } catch (e: CancellationException) { currentCoroutineContext().ensureActive() } catch (e: Exception) { status.value = trouble(e) } finally { queued.update { it - 1 } } }
    /** For tests: waits until every tap so far has been dealt with. */
    internal suspend fun settle() { queued.first { it == 0 }; reading?.join(); queued.first { it == 0 } }

    private val signal = MutableStateFlow(0)
    @Volatile private var yielding = false
    @Volatile private var switching = false
    @Volatile private var reading: Job? = null
    private fun halted() = yielding || switching
    private fun poke() = signal.update { it + 1 }
    private fun halt() { switching = true; poke() }
    /** The system wants its time back. Everything is on disk, so stopping is always possible. */
    fun yieldNow() { yielding = true; poke() }

    private val RunRec.pending get() = undo != null || open
    private fun next(now: Long): RunRec? = if ((db["hold"]?.toLong() ?: 0) > now) null else
        db.runs().filter { it.pending && !it.paused && (it.need == null || it.need == Need.NETWORK.name) && it.resumeAt <= now }.minByOrNull { if (it.undo != null) 0 else 1 }

    /** [owner]: the account this work is for. Nothing leaves the phone for another one, even if somebody signs in between two steps. */
    private inner class Host(private val owner: String, private val stopped: () -> Boolean, private val onProgress: (JProgress) -> Unit = {}, private val onSettled: (JOutcome) -> Unit = {}) : JsHost {
        override fun now() = clock.now()
        override suspend fun sleep(ms: Long) = coroutineScope {
            background.stayAwake()
            val nap = launch { clock.sleep(ms) }; val watch = launch { signal.first { stopped() }; nap.cancel() }
            nap.join(); watch.cancel()
        }
        override fun random() = this@RealCratehop.random()
        override fun halted() = stopped()
        override suspend fun fetch(path: String, headers: Map<String, String>, body: String): Pair<Int, String> { background.stayAwake(); val r = ytm.fetch(path, headers, body); return r.status to r.body }
        override suspend fun config(): String {
            val c = ytm.config(); val a = ytm.account.first { it != Account.Checking }
            if ((a as? Account.SignedIn)?.key != owner) throw SourceException(SourceException.Kind.SIGNED_OUT, "another account"); return c
        }
        override fun cookie() = ytm.signingCookie()
        override fun append(job: String, type: String, at: Long, record: String) = db.tx { db.append(job, type, at, record); if (type == "created") made(job, record) }
        override fun journal(job: String) = db.journal(job)
        override fun creates() = db.creates(clock.now() - DAY)
        override fun writes(job: String) = db.writes(clock.now() - DAY, job)
        override fun notes() = db.notes()
        override fun note(key: String, json: String) = db.note(key, json, clock.now())
        override fun progress(json: String) = onProgress(data.decodeFromString(json))
        override fun settled(json: String) = onSettled(data.decodeFromString(json))
    }

    /** From its first moment on, a new playlist is known as the copy of its Spotify playlist: the list YouTube Music shows may be behind. */
    private fun made(job: String, record: String) {
        val o = data.parseToJsonElement(record).jsonObject; val key = o.getValue("key").jsonPrimitive.content; val id = o.getValue("id").jsonPrimitive.content
        if (db.run(job)?.kind != Run.Kind.RESTORE.name) { put("links", links() + (key to id)); return }
        val was = data.parseToJsonElement(db.plan(job)!!).jsonObject.getValue("playlists").jsonArray.map { it.jsonObject }.first { it["key"]?.jsonPrimitive?.content == key }["was"]?.jsonPrimitive?.content
        put("links", links().mapValues { if (it.value == was) id else it.value })
    }

    // ---------------------------------------------------------------- planning
    private var planner: Js? = null
    @Volatile private var sources = emptyMap<String, SourceTracks>()
    private var unread = emptyList<SourceList>()
    private var view: JView? = null
    private var rows = emptyMap<String, JRow>()
    private var splits = emptyMap<String, SplitRec>()
    private var warnings = emptyList<String>()
    private var plannedAt = 0L
    private var planFor: Account.SignedIn? = null
    /** Liked Songs has the same id in every Spotify account. */
    private var otherSpotify = false

    private fun picks(): Map<String, Pick> = db["picks"]?.let { data.decodeFromString(it) } ?: emptyMap()
    private fun links(): Map<String, String> = db["links"]?.let { data.decodeFromString(it) } ?: emptyMap()
    /** Playlists copied before, short id to name. */
    private fun names(): Map<String, String> = db["names"]?.let { data.decodeFromString(it) } ?: emptyMap()
    /** Short id to the id Spotify or the file gave it. */
    private fun ids(): Map<String, String> = db["ids"]?.let { data.decodeFromString(it) } ?: emptyMap()
    /** Row keys as the interface sees them start with the whole source id; it recognises copied playlists by that. */
    private fun outside(r: RunRec, row: RowRec, ids: Map<String, String>, links: Map<String, String>): String {
        val key = if (r.kind == Run.Kind.RESTORE.name) links.entries.firstOrNull { it.value == row.id }?.key ?: return row.key else row.key
        val sid = ids.keys.filter { key == it || key.startsWith(it + "x") }.maxByOrNull { it.length } ?: return row.key
        return ids.getValue(sid) + key.drop(sid.length) + if (key != row.key) "/" + row.key else ""
    }
    private fun savedSplits(): Map<String, SplitRec> = db["splits"]?.let { data.decodeFromString(it) } ?: emptyMap()
    private inline fun <reified T> put(k: String, v: T) = db.put(k, data.encodeToString(v))

    override fun prepare() = readFrom { progress ->
        val lists = spotify.lists()
        lists.mapIndexed { i, l ->
            progress(l.name, i, lists.size)
            try { spotify.tracks(l) { _, _ -> } } catch (e: SourceException) { if (e.kind != SourceException.Kind.UNREADABLE && e.kind != SourceException.Kind.CHANGED) throw e; null } to l
        }
    }
    override fun prepareFromFiles(files: List<Uri>) = readFrom { progress ->
        progress("your files", 0, 1); (this.files ?: throw SourceException(SourceException.Kind.UNREADABLE, "This version cannot read files.")).read(files).map { it to it.list }
    }

    /** What resume() repeats when reading was interrupted, for instance by a missing sign-in. */
    @Volatile private var lastRead: (() -> Unit)? = null
    private fun readFrom(read: suspend ((String, Int, Int) -> Unit) -> List<Pair<SourceTracks?, SourceList>>) {
        lastRead = { readFrom(read) }
        // At once: the plan screen starts a reading of its own if it finds none going on, and that would replace the chosen files.
        status.update { if (it.phase in setOf(Phase.IDLE, Phase.READY, Phase.DONE)) Status(Phase.READING, "Reading your music") else it }
        act {
            if (db.runs().any { it.pending }) { showResting(); return@act }       // finish or stop the transfer first
            reading?.cancelAndJoin(); dropPlan()
            status.value = Status(Phase.READING, "Reading your music")
            reading = scope.launch {
                try { gate.withLock {
                    background.stayAwake()
                    val got = read { name, i, n -> status.value = Status(Phase.READING, "Reading Spotify", current = name, done = i, total = n) }
                    status.value = Status(Phase.READING, "Reading YouTube Music")
                    ytm.check()
                    val who = ytm.account.value as? Account.SignedIn ?: throw signInProblem(ytm.account.value)
                    db.forgetOldMisses(clock.now() - 30 * DAY)
                    val js = Js.open(Host(who.key, { false }, { p -> if (p.reading != null) status.value = Status(Phase.READING, "Reading YouTube Music", current = p.reading, done = p.done, total = p.total) }), scripts)
                    try { taps.withLock { makePlan(js, got, who) } } catch (e: Throwable) { js.close(); throw e }
                } }
                catch (e: CancellationException) { status.value = Status(Phase.IDLE, "Stopped reading"); throw e }
                catch (e: Exception) { status.value = trouble(e) }
                finally { background.mayRest() }
            }
        }
    }

    private suspend fun makePlan(js: Js, got: List<Pair<SourceTracks?, SourceList>>, who: Account.SignedIn) {
        val all = got.mapNotNull { it.first }.distinctBy { sid(it.list) }
        sources = all.associateBy { sid(it.list) }; unread = got.filter { it.first == null }.map { it.second }
        splits = savedSplits().filterKeys { it in sources }.mapValues { (k, s) -> whole(s, sources.getValue(k).tracks) }
        val rejected = db.rejected(); val songs = db.songs(); val before = db["spotifyKey"]; val key = (spotify.account.value as? Account.SignedIn)?.key
        otherSpotify = before != null && key != null && key != "unknown" && key != before
        view = data.decodeFromJsonElement<JView>(js.call("prepare", buildJsonObject {
            putJsonArray("sources") { all.forEach { source(sid(it.list), it.list.name, it.tracks, it.skipped, it.list.liked) } }
            putJsonObject("picks") { picks().forEach { (k, p) -> putJsonObject(k) { p.on?.let { put("on", it) }; if (p.chosen) put("target", p.target) } } }
            put("links", data.encodeToJsonElement(links())); put("splits", data.encodeToJsonElement(splits))
            put("young", data.encodeToJsonElement(db.records("created", clock.now() - 60 * MIN).mapNotNull { data.parseToJsonElement(it).jsonObject["id"]?.jsonPrimitive?.content }))
            put("never", data.encodeToJsonElement(rejected.filter { it.third.isEmpty() }.map { it.first }))
            put("asked", data.encodeToJsonElement(songs.map { it.key + "|" + it.uri } + rejected.map { it.second + "|" + it.first }))
        }))
        rows = view!!.rows.associateBy { it.id }
        warnings = buildList {
            if (view!!.unread > 0) add("${some(view!!.unread, "playlist")} on YouTube Music could not be read. Check that nothing below would make a second copy.")
            all.filter { !it.complete }.forEach { add("Spotify did not show every song of “${it.list.name}”. What it showed can be added now, the rest later.") }
            unread.forEach { add("“${it.name}” could not be read from Spotify, so it is left alone.") }
        }
        planner = js; planFor = who; plannedAt = clock.now()
        showPlan()
        val p = plan.value!!
        status.value = Status(Phase.READY, if (p.songsToAdd > 0) "Ready to add ${some(p.songsToAdd, "song")}" else "Everything is already there", total = p.songsToAdd)
    }

    private fun JsonArrayBuilder.source(id: String, name: String, tracks: List<Track>, skipped: List<String> = emptyList(), liked: Boolean = false, target: String? = null) = addJsonObject {
        put("id", id); put("name", name); put("liked", liked); put("target", target); put("skipped", data.encodeToJsonElement(skipped))
        putJsonArray("tracks") { for (t in tracks) addJsonObject { put("uri", t.uri); put("title", t.title); put("artists", data.encodeToJsonElement(t.artists)); put("album", t.album); put("durationMs", t.durationMs); put("isrc", t.isrc); put("explicit", t.explicit) } }
    }

    private fun showPlan() {
        val lists = view!!.lists.associate { it.id to YtmList(it.id, it.name, it.count, it.editable) }; val editable = lists.values.filter { it.editable }
        val out = sources.values.map { s ->
            val r = rows.getValue(sid(s.list)); val stranger = otherSpotify && s.list.liked && r.target != null && picks()[r.id]?.target != r.target; val near = r.near.mapNotNull { lists[it] }; val sp = splits[r.id]
            PlanRow(s.list, r.target?.let { lists[it] }, near + (editable - near.toSet()), if (r.sure && !stranger) Certainty.SURE else Certainty.CHECK, if (stranger) "It holds the liked songs of another Spotify account" else r.reason, r.toAdd, r.there, r.leftOut, r.selected,
                sp?.let { MoodSplit(SplitMode.valueOf(it.mode), it.groups.map { g -> MoodGroup(g.id, g.name, g.uris) }) }, r.blocked)
        } + unread.map { PlanRow(it, null, emptyList(), Certainty.SURE, null, 0, 0, 0, false, blocked = "Spotify did not let us read this playlist. Try again later.") }
        val on = rows.values.filter { it.selected }; val creates = on.sumOf { it.creates }; val songs = on.sumOf { it.toAdd }; val today = db.creates(clock.now() - DAY).size
        plan.value = Plan(out, planFor!!, songs, creates, minutes(on.sumOf { it.searches }, on.filter { it.toAdd > 0 }.sumOf { ceil(it.toAdd / 50.0).toInt() }, creates, today),
            warnings + on.filter { it.full > 0 }.map { "${some(it.full, "song")} of “${sources.getValue(it.id).list.name}” will not fit. YouTube Music allows 5,000 in a playlist." } + if (creates + today > 20) listOf("YouTube limits new playlists, so SongMover makes 20 a day. The rest follow by themselves on the next days.") else emptyList())
    }
    private fun dropPlan() { planner?.close(); planner = null; plan.value = null; sources = emptyMap(); view = null; rows = emptyMap() }

    /** Changes the plan and shows the new numbers. */
    private fun edit(sourceId: String, call: String, args: (String) -> JsonObject, save: (String) -> Unit) { act {
        val js = planner ?: return@act; val id = sources.values.firstOrNull { it.list.id == sourceId }?.let { sid(it.list) } ?: return@act
        save(id)
        rows = rows + data.decodeFromJsonElement<List<JRow>>(js.call(call, args(id))).associateBy { it.id }
        showPlan()
    } }
    private fun pick(id: String, f: (Pick) -> Pick) { val p = picks(); put("picks", p + (id to f(p[id] ?: Pick()))) }
    override fun select(sourceId: String, on: Boolean) = edit(sourceId, "on", { buildJsonObject { put("id", it); put("on", on) } }) { id -> pick(id) { it.copy(on = on) } }
    override fun setTarget(sourceId: String, ytmId: String?) = edit(sourceId, "pick", { buildJsonObject { put("id", it); put("target", ytmId) } }) { id -> pick(id) { it.copy(target = ytmId, chosen = true) } }
    override fun setSplit(sourceId: String, split: MoodSplit?) = edit(sourceId, "split", { id -> buildJsonObject { put("id", id); put("split", splits[id]?.let { data.encodeToJsonElement(it) } ?: JsonNull) } }) { id ->
        splits = if (split == null) splits - id else splits + (id to whole(SplitRec(split.mode.name, split.groups.map { GroupRec(it.id, it.name.trim().ifEmpty { "Songs" }, it.trackUris) }), sources.getValue(id).tracks))
        put("splits", savedSplits() - id + splits.filterKeys { it == id })
    }
    override fun suggestSplit(sourceId: String) = aside(sourceId) {
        val tracks = songs(sourceId).ifEmpty { throw SourceException(SourceException.Kind.UNREADABLE, "There are no songs to sort. Read your playlists again.") }
        val groups = (mood ?: throw SourceException(SourceException.Kind.UNREADABLE, "This version cannot sort by mood yet.")).split(tracks).filter { it.trackUris.isNotEmpty() }
        if (groups.size < 2) throw SourceException(SourceException.Kind.UNREADABLE, "These songs are too alike to split by mood.")
        setSplit(sourceId, MoodSplit(SplitMode.SPLIT, groups)); "Sorted into ${groups.size} groups"
    }

    /** Whatever a person moved around: every song ends up in exactly one group. */
    private fun whole(s: SplitRec, tracks: List<Track>): SplitRec {
        if (s.groups.isEmpty()) return s.copy(mode = SplitMode.ONE.name)
        val left = tracks.mapTo(LinkedHashSet()) { it.uri }
        val groups = s.groups.map { g -> g.copy(uris = g.uris.filter { left.remove(it) }) }; val largest = groups.maxBy { it.uris.size }
        return s.copy(groups = groups.map { if (it === largest) it.copy(uris = it.uris + left) else it })
    }

    override fun start() { act {
        val js = planner ?: return@act; val who = planFor!!
        if (clock.now() - plannedAt > 12 * 60 * MIN) { (lastRead ?: ::prepare)(); return@act }     // the library may look different by now
        val id = newId()
        val job = js.call("job", buildJsonObject { put("id", id) }).jsonObject; val work = job.getValue("plan").jsonObject
        val chosen = rows.values.filter { it.selected && it.blocked == null }
        db.tx {
            for (r in chosen) { val s = sources.getValue(r.id); db.remember(r.id, s.tracks.map { it.uri }, s.complete) }
            put("links", links() + data.decodeFromJsonElement<Map<String, String>>(job.getValue("links")))
            put("ids", ids() + chosen.associate { it.id to sources.getValue(it.id).list.id })
            put("names", names() + chosen.associate { it.id to sources.getValue(it.id).list.name })
            db.put("account", who.key); (spotify.account.value as? Account.SignedIn)?.key?.takeIf { it != "unknown" }?.let { db.put("spotifyKey", it) }
            tooMany(id, job)
            if (work.getValue("playlists").jsonArray.isNotEmpty()) db.save(RunRec(id, Run.Kind.TRANSFER.name, clock.now(), who.key, canary = db["proved:" + who.key] == null), work.toString())
        }
        dropPlan(); show()
        if (work.getValue("playlists").jsonArray.isEmpty()) status.value = Status(Phase.DONE, "Nothing to add", job.getValue("notes").jsonArray.joinToString("\n") { it.jsonPrimitive.content }.ifEmpty { "Every song you chose is already in YouTube Music." })
        else { status.value = Status(Phase.RUNNING, "Starting"); background.begin() }
    } }
    /** Songs beyond the limit are not lost without a word: they go on the list of missing songs. */
    private fun tooMany(run: String, job: JsonObject) { for (f in data.decodeFromJsonElement<List<JFull>>(job.getValue("full"))) db.song(SongRec(songId(f.key, f.track.uri), "missing", run, f.key, f.track.uri, data.encodeToString(Asked(f.track, f.title, f.target, why = "“${f.title}” is full. YouTube Music allows 5,000 songs in a playlist")))) }
    private fun newId(): String { var t = clock.now(); val used = db.runs().map { it.id }.toSet(); while (t.toString(36) in used) t++; return t.toString(36) }

    // ---------------------------------------------------------------- running
    /** Works until there is nothing left to do now. Only one caller at a time does anything; [budget] is for callers with little time. */
    suspend fun drive(budget: Long? = null): Outcome {
        loaded.first { it }
        if (!gate.tryLock()) return Outcome.Busy
        yielding = false; full = false
        val timer = budget?.let { scope.launch { delay(it); yieldNow() } }
        var js: Js? = null; var renewed = false; var account = ""
        try {
            while (true) {
                switching = false; noFuture()
                if (yielding) return Outcome.Yielded
                val r = next(clock.now()) ?: break
                background.stayAwake()
                status.value = Status(if (r.undo != null) Phase.UNDOING else Phase.RUNNING, if (r.undo != null) "Taking songs back" else words(r.kind).first)
                val code: Pair<String, Long?> = try {
                    ytm.check()
                    val a = ytm.account.value
                    if (a !is Account.SignedIn) throw signInProblem(a)
                    if (a.key != r.account) "account" to null else {
                        if (account != r.account) { js?.close(); js = null; account = r.account }
                        val j = js ?: Js.open(Host(r.account, ::halted, { progress(it) }, { settled(it) }), scripts).also { js = it }
                        work(j, r)
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: JsStop) { e.code to e.resumeAt }
                catch (e: SourceException) { (when (e.kind) { SourceException.Kind.SIGNED_OUT -> "signedOut"; SourceException.Kind.CHANGED, SourceException.Kind.UNREADABLE -> "changed"; else -> "network" }) to null }
                catch (e: android.database.sqlite.SQLiteException) { "storage" to null }
                catch (e: JsError) { db.put("lastBug", e.message); "bug" to null }
                // The page can lose its session while the login itself is still good.
                if (code.first == "signedOut" && !renewed) { renewed = true; js?.close(); js = null; if (runCatching { ytm.renew() }.isSuccess) continue }
                if (code.first != "done") stopped(r.id, code.first, code.second)
                show()
            }
            return resting()
        } catch (e: android.database.sqlite.SQLiteException) {                // not even the reason could be written down
            full = true; return Outcome.Waiting(clock.now() + 15 * MIN)
        } finally { timer?.cancel(); js?.close(); withContext(NonCancellable) { runCatching { background.mayRest() }; gate.unlock() }; runCatching { showResting() } }
    }
    @Volatile private var active: String? = null
    /** The phone has no room left to write anything. */
    @Volatile private var full = false
    private fun noFuture() { val now = clock.now(); db.noFuture(now)
        if ((db["hold"]?.toLong() ?: 0) > now + 13 * 60 * MIN) db.put("hold", null)
        for (r in db.runs()) if (r.pending && r.resumeAt > now + 25 * 60 * MIN) db.change(r.id) { it.copy(resumeAt = 0) } }
    fun hasWork() = db.runs().any { it.pending }
    /** Only new songs from sync are left, and the person wants those over Wi-Fi. */
    fun onlyOverWifi() = settings.value.wifiOnly && db.runs().filter { it.pending }.let { l -> l.isNotEmpty() && l.all { it.undo == null && it.kind == Run.Kind.SYNC.name } }

    /** One run, or the undoing of one, as far as it gets. */
    private suspend fun work(js: Js, r: RunRec): Pair<String, Long?> {
        db.tx { active = r.id }
        if (r.kind == Run.Kind.SWAP.name) return swapping(js, r.id)
        if (r.undo != null) {
            val row = r.undo.takeIf { it != "*" }?.substringBefore(',')
            val a = data.decodeFromJsonElement<JAnswer>(js.call("undo", buildJsonObject { put("id", r.id); put("row", row) }))
            if (a.status != "complete") { note(r, a); return (a.code ?: "other") to a.resumeAt }
            db.tx {
                val list = db.run(r.id)!!.rowList(); val gone = list.filter { row == null || it.key == row }
                db.change(r.id) { x -> x.copy(undo = if (row == null) null else if (x.undo == "*") "*" else (x.undo.orEmpty().split(',') - row).joinToString(",").ifEmpty { null }, stop = null, rows = data.encodeToString(list.map { if (it in gone) it.copy(undone = true) else it })) }
                db.dropSongs(r.id, row)
                for (g in gone) if (g.created) put("links", links().filterValues { it != g.id })
                if (r.kind == Run.Kind.TRANSFER.name) {
                    // Sync must not see an undone playlist as copied before with every song still to add. That goes for the ones it never came to as well.
                    val keys = if (row != null) setOf(row) else gone.map { it.key }.toSet() + data.parseToJsonElement(db.plan(r.id) ?: "{\"playlists\":[]}").jsonObject.getValue("playlists").jsonArray.map { it.jsonObject.getValue("key").jsonPrimitive.content }
                    keys.forEach(db::forget); put("names", names() - keys)
                }
                // Taking a song back takes the version it was exchanged for with it.
                for (s in db.runs()) if (s.kind == Run.Kind.SWAP.name) { val mine = s.swapList().filter { x -> x.run == r.id && gone.any { it.key == x.key } }.map { it.id }.toSet()
                    if (mine.isNotEmpty()) db.change(s.id) { x -> x.copy(rows = data.encodeToString(x.rowList().map { if (it.key in mine) it.copy(undone = true) else it })) } }
            }
            last = Status(Phase.DONE, "Undone", listOfNotNull(if (a.left == 0) "SongMover took back what it had added." else "${some(a.left, "song")} stayed: you added them again yourself, or YouTube Music changed them so that SongMover cannot tell. Everything else was taken back.",
                if (r.stop == REST) "$REST. Read your playlists again to go on with it." else null).joinToString("\n")); return "done" to null
        }
        val plan = if (r.planned) data.parseToJsonElement(db.plan(r.id)!!).jsonObject else planFor(js, r)
        if (plan.getValue("playlists").jsonArray.isEmpty()) { finish(r, JAnswer("complete")); return "done" to null }
        val a = data.decodeFromJsonElement<JAnswer>(js.call("run", buildJsonObject { put("id", r.id); put("plan", plan); put("canary", r.canary) }))
        if (a.proved) db.put("proved:" + r.account, "1")
        a.rows.forEach(::settled)
        return when (a.status) {
            "complete" -> { finish(r, a); "done" to null }
            "failed" -> {
                db.change(r.id) { it.copy(open = false, finished = clock.now(), stop = "The first songs did not arrive") }
                last = Status(Phase.PAUSED, "The first songs did not arrive", "SongMover added a few songs as a test, and YouTube Music does not show them. Nothing else was changed. Try again later.")
                background.tell("The test with the first songs did not work, so nothing more was added."); "done" to null
            }
            else -> { note(r, a); (a.code ?: "other") to a.resumeAt }
        }
    }
    private fun RunRec.takesBack(row: String) = undo == "*" || row in undo.orEmpty().split(',')
    private fun RunRec.swapList() = data.decodeFromString<Prep>(prep ?: "{}").swaps
    private fun SwapRec.row(added: Int, undone: Boolean = false) = RowRec(id, "$title in $playlist", list, added = added, undone = undone)
    /** Swaps are settled one after the other, forwards or back. New ones may join as long as the run is open. */
    private suspend fun swapping(js: Js, id: String): Pair<String, Long?> {
        while (true) {
            val r = db.run(id) ?: return "done" to null; if (halted()) return "halt" to null
            val x = r.swapList().firstOrNull { if (r.undo != null) r.takesBack(it.id) && it.state != SwapRec.State.UNDONE else r.open && it.state == SwapRec.State.TODO }
            if (x == null) {
                if (r.undo != null) { db.change(id) { n -> n.copy(undo = n.undo.takeIf { n.swapList().any { s -> n.takesBack(s.id) && s.state != SwapRec.State.UNDONE } }, stop = null, open = n.open && n.swapList().any { it.state == SwapRec.State.TODO }) }; last = Status(Phase.DONE, "Undone", "The old versions are back."); return "done" to null }
                var over = false
                db.change(id) { n -> over = n.undo == null && n.swapList().none { it.state == SwapRec.State.TODO }; if (over) n.copy(open = false, finished = clock.now(), need = null, stop = null) else n }
                if (!over) continue
                val n = r.swapList().count { it.state == SwapRec.State.DONE }; last = Status(Phase.DONE, if (n > 0) "Swapped ${some(n, "song")}" else "Nothing was swapped", done = n, total = n); return "done" to null
            }
            val back = r.undo != null; val origin = db.run(x.run)
            // On the history page before the first request, so it can be undone however far it got.
            if (!back) db.change(id) { n -> if (n.rowList().any { it.key == x.id }) n else n.copy(rows = data.encodeToString(n.rowList() + x.row(1))) }
            show(); status.update { it.copy(current = x.playlist, detail = x.title) }
            val a = js.call("swap", buildJsonObject {
                put("id", id); put("swap", data.encodeToJsonElement(x)); put("back", back); put("dropped", origin == null || origin.rowList().any { it.key == x.key && it.undone })
                putJsonArray("runs") { db.runs().forEach { add(JsonPrimitive(it.id)) } }
            }).jsonObject.getValue("result").jsonPrimitive.content
            val ok = a == "done"; val state = if (back) (if (ok || a == "gone") SwapRec.State.UNDONE else null) else if (ok) SwapRec.State.DONE else SwapRec.State.FAILED
            if (ok || a in setOf("gone", "returned", "lost")) swapper.skip(x.id)
            if (a == "lost") db.song(SongRec(songId(x.key, x.uri), "missing", x.run, x.key, x.uri, data.encodeToString(Asked(Track(x.uri, x.title, x.now.song().artists), x.playlist, x.list, why = "YouTube Music kept neither version of it"))))
            db.change(id) { n ->
                val rows = n.rowList().mapNotNull { if (it.key != x.id) it else if (state == SwapRec.State.UNDONE) it.copy(undone = true) else if (state == SwapRec.State.FAILED) null else it }
                n.copy(fails = 0, undo = if (state == null) null else n.undo, rows = data.encodeToString(rows), prep = data.encodeToString(Prep(swaps = n.swapList().map { if (it.id == x.id && state != null) it.copy(state = state) else it })))
            }
            show()
            when {
                back -> if (state == null) { last = Status(Phase.DONE, "Not everything could be put back", if (a == "locked") "“${x.playlist}” can no longer be changed." else "YouTube Music did not take the old version, so the new one stays."); say(last!!.headline, x.id, true); return "done" to null }
                ok -> say("Swapped. You can undo it in Activity.", x.id)
                else -> say(when (a) { "gone" -> "That song is no longer in the playlist."; "locked" -> "This playlist can no longer be changed."; "returned" -> "YouTube Music did not keep the official version, so the old one is back."; "lost" -> "YouTube Music kept neither version. The song is on the list of missing songs."; else -> "YouTube Music did not take the official version, so the old one stays." }, x.id, true)
            }
        }
    }
    /** Progress since the last stop means that trying again makes sense. */
    private fun note(r: RunRec, a: JAnswer) = db.change(r.id) { if (a.moved > it.moved) it.copy(moved = a.moved, fails = 0) else it }

    private suspend fun planFor(js: Js, r: RunRec): JsonObject {
        val prep = data.decodeFromString<Prep>(db.run(r.id)?.prep ?: "{}")       // read again: a song approved while we were signing in is in there, and from now on none is added
        val o = (if (r.kind == Run.Kind.RESTORE.name) js.call("restore", buildJsonObject { put("id", r.id); put("from", prep.from) })
            else js.call("approved", buildJsonObject { put("id", r.id); put("songs", data.encodeToJsonElement(prep.songs)) })).jsonObject
        val gone = o["gone"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty().toSet(); val plan = o.getValue("plan").jsonObject
        db.tx {
            for (s in prep.songs) if (s.id in gone) db.song(SongRec(s.id, "missing", r.id, s.key, s.track.uri, data.encodeToString(Asked(s.track, s.title, why = "“${s.title}” is no longer on YouTube Music"))))
            db.change(r.id, plan.toString()) { it }
        }
        return plan
    }

    /** A playlist is finished: remember where it is and what is left to look at. */
    private fun settled(o: JOutcome) { val id = active ?: return; if (!o.done && o.added == 0 && !o.created) return
        db.tx {
            val r = db.run(id) ?: return@tx; val list = r.rowList(); val now = RowRec(o.key, o.title, o.id, o.created || list.any { it.key == o.key && it.created }, o.added, o.there, o.missing)
            db.change(id) { it.copy(rows = data.encodeToString(if (list.any { x -> x.key == o.key }) list.map { x -> if (x.key == o.key) now else x } else list + now)) }
            if (!o.done) return@tx
            if (r.kind != Run.Kind.RESTORE.name && o.id != null && links()[o.key] != o.id) put("links", links() + (o.key to o.id))
            for (u in o.got) db.dropSong(songId(o.key, u))
            val rejected = db.rejected(); val here = db.songs().filter { it.key == o.key }.associateBy { it.id }
            for (d in o.doubts) {
                val no = rejected.filter { it.first == d.track.uri }.map { it.third }; if ("" in no) continue
                val offers = (listOf(d.hit) + d.others).filter { it.videoId !in no }; val sid = songId(o.key, d.track.uri)
                if (here[sid]?.kind == "doubt") continue
                if (offers.isEmpty()) db.song(SongRec(sid, "missing", id, o.key, d.track.uri, data.encodeToString(Asked(d.track, o.title, why = "None of the suggestions was right"))))
                else db.song(SongRec(sid, "doubt", id, o.key, d.track.uri, data.encodeToString(Asked(d.track, o.title, o.id, o.description, offers[0], offers.drop(1), d.why))))
            }
            for (m in o.missingSongs) db.song(SongRec(songId(o.key, m.track.uri), "missing", id, o.key, m.track.uri, data.encodeToString(Asked(m.track, o.title, o.id, o.description, why = m.why))))
        }
        show()
    }

    private fun finish(r: RunRec, a: JAnswer) {
        db.change(r.id) { it.copy(open = false, finished = clock.now(), need = null, stop = null) }
        val rows = db.run(r.id)!!.rowList(); val added = rows.sumOf { it.added }; val look = db.songs().count { it.run == r.id && it.kind == "doubt" }; val lost = rows.sumOf { it.missing } - look
        val detail = listOfNotNull(if (look > 0) "${some(look, "song")} waiting for you" else null, if (lost > 0) "${some(lost, "song")} not found" else null).joinToString(", ").ifEmpty { null }
        last = Status(Phase.DONE, if (added > 0) words(r.kind).second.replace("#", some(added, "song")) else "Nothing new was added", (listOfNotNull(detail) + a.remarks).joinToString("\n").ifEmpty { null }, done = added, total = added)
        restoring(r)?.let { from -> if (added > 0) say(last!!.headline, from) else say("Nothing was missing", from) }
        if (added > 0 || look > 0) background.tell(last!!.headline + (detail?.let { ". $it" } ?: ""))
    }
    /** The run whose backup is being brought back. */
    private fun restoring(r: RunRec) = if (r.kind == Run.Kind.RESTORE.name) data.decodeFromString<Prep>(r.prep ?: "{}").from else null
    /** What to show once nothing is running: the latest result. */
    @Volatile private var last: Status? = null

    private fun stopped(id: String, code: String, until: Long?) {
        val now = clock.now()
        if (code == "halt") return                                         // pause() and undo() wrote down why
        if (code == "rate") { db.put("hold", (until ?: (now + 15 * MIN)).toString()); db.change(id) { it.copy(stop = "YouTube asked for a break") }; return }
        db.change(id) { r ->
            fun later(minutes: Int, why: String) = r.copy(resumeAt = now + minutes * MIN, stop = why, fails = r.fails + 1)
            when (code) {
                "creates" -> r.copy(resumeAt = until ?: (now + DAY), stop = "Enough new playlists for today")
                "writes" -> r.copy(resumeAt = until ?: (now + DAY), stop = "Enough changes for today")
                "signedOut" -> r.copy(need = Need.SIGN_IN_YTM.name, stop = "Sign in to YouTube Music again")
                "account" -> r.copy(need = Need.WRONG_ACCOUNT.name, stop = "A different YouTube Music account is signed in")
                "network" -> later(listOf(2, 5, 15, 30, 60)[r.fails.coerceAtMost(4)], "No answer from YouTube Music").copy(need = Need.NETWORK.name)
                "blocked" -> r.copy(paused = true, stop = "YouTube refused this account")
                "shrunk" -> r.copy(paused = true, stop = "Songs disappeared from one of your playlists")
                "storage" -> r.copy(paused = true, stop = NO_ROOM)
                else -> if (r.fails >= 5) r.copy(paused = true, fails = 0, stop = "YouTube Music does not answer as expected") else later(listOf(5, 15, 60, 180, 360)[r.fails], "YouTube Music does not answer as expected")
            }
        }
        val r = db.run(id)!!
        if (r.need == Need.SIGN_IN_YTM.name || r.need == Need.WRONG_ACCOUNT.name || r.paused) { restoring(r)?.let { say(r.stop!!, it, true) } }
        if (r.need == Need.SIGN_IN_YTM.name || r.need == Need.WRONG_ACCOUNT.name || r.paused) background.tell(r.stop + ". Open SongMover to carry on.")
    }

    private fun resting(): Outcome {
        val now = clock.now(); val todo = db.runs().filter { it.pending && !it.paused && (it.need == null || it.need == Need.NETWORK.name) }
        if (todo.isEmpty()) return if (db.runs().any { it.pending }) Outcome.NeedsPerson else Outcome.Idle
        return Outcome.Waiting(maxOf(db["hold"]?.toLong() ?: 0, todo.minOf { it.resumeAt }, now + 1000))
    }

    /** The state of things when nobody is working. */
    private fun showResting() {
        if (reading?.isActive == true) return
        val open = db.runs().filter { it.pending }; val p = shown
        if (full && open.isNotEmpty()) { status.value = Status(Phase.PAUSED, NO_ROOM, DETAILS[NO_ROOM], done = p.done, total = p.total); return }
        val r = open.firstOrNull { it.paused || it.need == Need.SIGN_IN_YTM.name || it.need == Need.WRONG_ACCOUNT.name } ?: open.firstOrNull()
        val now = clock.now(); val hold = db["hold"]?.toLong() ?: 0
        status.value = when {
            r == null -> plan.value?.let { Status(Phase.READY, "Ready to add ${some(it.songsToAdd, "song")}", total = it.songsToAdd) } ?: last ?: Status(Phase.IDLE, "")
            r.paused || (r.need != null && r.need != Need.NETWORK.name) -> Status(Phase.PAUSED, r.stop ?: "Paused", DETAILS[r.stop], done = p.done, total = p.total, needs = r.need?.let(Need::valueOf))
            maxOf(hold, r.resumeAt) > now -> Status(Phase.WAITING, if (hold > now) "YouTube asked for a break" else r.stop ?: "Waiting", "SongMover carries on by itself. You can close the app.", done = p.done, total = p.total,
                resumesAt = maxOf(hold, r.resumeAt), needs = if (r.need != null) Need.NETWORK else Need.NONE_WAITING_ON_YOUTUBE)
            // Android ends the transfer job itself when the connection is lost, before any request can fail.
            offline() -> Status(Phase.WAITING, "No internet connection", "SongMover carries on by itself. You can close the app.", done = p.done, total = p.total, needs = Need.NETWORK)
            else -> Status(Phase.RUNNING, "Carrying on in a moment", if (p.total > 0) "Added so far: ${p.done}" else null, done = p.done, total = p.total, looked = p.looked)
        }
    }

    private fun offline() = app.getSystemService(android.net.ConnectivityManager::class.java)?.let { it.activeNetwork == null } ?: false
    @Volatile private var shown = JProgress()
    private var speedAt = 0L; private var speedLooked = 0
    private fun progress(p: JProgress) {
        val now = clock.now()
        if (p.looked - speedLooked >= 25 && p.done == shown.done && speedAt > 0) { db.put("searchMs", ((searchMs() * 2 + (now - speedAt) / (p.looked - speedLooked)) / 3).coerceIn(1000, 20_000).toString()); speedAt = now; speedLooked = p.looked }
        else if (speedAt == 0L || p.done != shown.done || p.looked < speedLooked) { speedAt = now; speedLooked = p.looked }
        shown = p
        status.update { if (it.phase == Phase.UNDOING) it.copy(current = p.title) else it.copy(phase = Phase.RUNNING, current = p.title, done = p.done, total = p.total, looked = p.looked, song = p.song ?: it.song, cover = if (p.song == null) it.cover else p.video?.let(::songPicture),
            detail = if (p.until != null && p.until > now) "YouTube asked for a short break" else if (p.looked in p.done + 1 until p.total) "Added so far: ${p.done}" else null,
            minutesLeft = minutes(p.searches, p.writes, p.creates, db.creates(now - DAY).size)) }
    }
    private fun searchMs() = db["searchMs"]?.toLong() ?: 2200L
    /** From the pauses in runner.js and how fast searches really went on this phone. */
    private fun minutes(searches: Int, writes: Int, creates: Int, today: Int): Int {
        if (searches + writes + creates == 0) return 0
        val days = if (creates > 0) (today + creates - 1) / 20 else 0
        return ceil((searches * searchMs() + searches / 400 * 2 * MIN + writes * 24_000L + creates * 2 * MIN + days * DAY).toDouble() / MIN).toInt()
    }

    override fun pause() {
        if (reading?.isActive == true) { reading?.cancel(); return }
        act { db.runs().filter { it.pending }.forEach { r -> db.change(r.id) { it.copy(paused = true, stop = "Paused") } }; if (gate.isLocked) halt() else showResting(); background.wakeAt(null) }
    }
    override fun resume() { act {
        val open = db.runs().filter { it.pending }
        if (open.isEmpty()) { if (status.value.phase == Phase.PAUSED) (lastRead ?: ::prepare)(); return@act }
        open.forEach { r -> db.change(r.id) { it.copy(paused = false, need = null, resumeAt = if (it.stop?.startsWith("Enough") == true) it.resumeAt else 0, fails = 0) } }
        begin()
    } }
    private fun begin() { showResting(); background.begin() }
    override fun stopForGood() { act {
        db.tx { db.runs().filter { it.pending }.forEach { r -> db.change(r.id) { if (it.undo != null) it.copy(undo = null, paused = false) else it.copy(open = false, finished = clock.now(), paused = false, need = null, stop = "Stopped by you") } } }
        last = Status(Phase.DONE, "Stopped", "What was added so far stays. You can undo it in Activity.")
        if (gate.isLocked) halt() else showResting(); background.wakeAt(null); show()
    } }
    /** The system stopped our background work and will not let us start it again by ourselves. */
    fun restricted() { status.update { if (it.phase == Phase.RUNNING || it.phase == Phase.WAITING) it.copy(needs = Need.ALLOW_BACKGROUND) else it } }

    // ---------------------------------------------------------------- history
    override fun undo(runId: String, rowKey: String?) { act {
        val r = db.run(runId) ?: return@act; val ids = ids(); val links = links()
        val row = rowKey?.let { k -> (r.rowList().firstOrNull { outside(r, it, ids, links) == k } ?: return@act).key }
        db.change(runId) { it.copy(open = it.open && it.kind == Run.Kind.SWAP.name, finished = it.finished ?: clock.now(), undo = if (row == null || it.undo == "*") "*" else (it.undo?.split(',').orEmpty() + row).distinct().joinToString(","),
            stop = if (it.open && row != null && it.kind != Run.Kind.SWAP.name) REST else it.stop, paused = false, need = null, resumeAt = 0, fails = 0) }
        if (r.open || gate.isLocked) halt()
        show(); begin()
    } }
    override fun restore(runId: String) = act { if (db.run(runId) == null) say("There is no backup for this", runId, true) else { addRun(Run.Kind.RESTORE, Prep(from = runId)); show(); begin() } }
    /** Joins the swaps that are still being worked on, and is written down only once. */
    private fun queueSwap(x: SwapRec) = db.tx {
        val open = db.runs().filter { it.kind == Run.Kind.SWAP.name && it.open }
        if (open.any { r -> r.swapList().any { it.id == x.id && it.state == SwapRec.State.TODO } }) return@tx
        val r = open.firstOrNull { r -> r.undo == null && r.swapList().none { it.id == x.id } }
        if (r != null) db.change(r.id) { it.copy(prep = data.encodeToString(Prep(swaps = it.swapList() + x))) }
        else db.save(RunRec(newId(), Run.Kind.SWAP.name, clock.now(), db.run(x.run)?.account ?: db["account"] ?: return@tx, prep = data.encodeToString(Prep(swaps = listOf(x)))))
    }
    private fun addRun(kind: Run.Kind, prep: Prep) {
        val account = prep.from?.let { db.run(it)?.account } ?: db["account"] ?: return
        val waiting = if (prep.from == null) db.runs().firstOrNull { it.kind == kind.name && it.open && !it.planned && it.id != active } else null
        if (waiting != null) db.change(waiting.id) { r -> r.copy(prep = data.encodeToString(Prep(data.decodeFromString<Prep>(r.prep!!).songs + prep.songs))) }
        else db.save(RunRec(newId(), kind.name, clock.now(), account, prep = data.encodeToString(prep)))
    }

    override fun approve(doubtId: String, song: YtmSong) { act {
        val s = db.songs().firstOrNull { it.id == doubtId && it.kind == "doubt" } ?: return@act; val a = data.decodeFromString<Asked>(s.json)
        db.tx {
            db.dropSong(s.id)
            db.note("s2:" + s.uri, buildJsonObject { put("status", "match"); putJsonObject("hit") { put("videoId", song.videoId); put("title", song.title); putJsonArray("artists") { song.artists.forEach { addJsonObject { put("name", it) } } }; put("album", song.album?.let { buildJsonObject { put("name", it) } } ?: JsonNull); put("durationMs", song.durationMs) } }.toString(), clock.now())
            addRun(Run.Kind.APPROVED, Prep(listOf(Approved(s.id, s.key, a.title, a.target ?: links()[s.key], a.description, song.videoId, a.track))))
        }
        show(); begin()
    } }
    override fun reject(doubtId: String, forever: Boolean) { act {
        val s = db.songs().firstOrNull { it.id == doubtId && it.kind == "doubt" } ?: return@act; val a = data.decodeFromString<Asked>(s.json)
        db.tx {
            if (forever) { db.reject(s.uri, s.key, ""); db.songs().filter { it.uri == s.uri }.forEach { db.dropSong(it.id) } }
            else { (listOfNotNull(a.hit) + a.others).forEach { db.reject(s.uri, s.key, it.videoId) }; db.song(s.copy(kind = "missing", json = data.encodeToString(a.copy(why = "None of the suggestions was right")))) }
        }
        show()
    } }

    private fun RunRec.rowList(): List<RowRec> = data.decodeFromString(rows)
    /** Brings the lists on the screen in line with the database. */
    private fun show() {
        val ids = ids(); val links = links()
        runs.value = db.runs().asReversed().map { r ->
            val rows = runCatching { r.rowList() }.getOrDefault(emptyList()).map { RunRow(outside(r, it, ids, links), it.title, it.created, it.added, it.there, it.missing, it.undone) }
            Run(r.id, r.started, r.finished, Run.Kind.valueOf(r.kind), rows, r.undo == null && rows.any { !it.undone && (it.added > 0 || it.created) })
        }
        val songs = db.songs().mapNotNull { s -> runCatching { s to data.decodeFromString<Asked>(s.json) }.getOrNull() }     // a damaged row must not hide everything else
        doubts.value = songs.filter { it.first.kind == "doubt" && it.second.hit != null }.map { (s, a) -> Doubt(s.id, a.track, a.title, a.hit!!.song(), a.others.map { it.song() }, a.why.replaceFirstChar { it.lowercase() }.ifEmpty { "the best result may be a different song" }) }
        missing.value = songs.filter { it.first.kind == "missing" }.map { (_, a) -> Missing(a.track, a.title, a.why) }
    }

    // ---------------------------------------------------------------- sync
    override fun syncNow() = background.syncNow()
    override fun change(settings: Settings) { act { db.put("settings", writeSettings(settings)); this.settings.value = settings; background.sync(settings) } }

    /** Looks for songs saved on Spotify since the last time and adds them. Quiet unless there is something to say. */
    suspend fun sync(budget: Long? = null): Outcome {
        loaded.first { it }
        if (db.runs().any { it.pending }) return drive(budget)                 // finish that first; the next sync finds the new songs
        if (plan.value != null && clock.now() - plannedAt < 60 * MIN) return Outcome.Busy   // the person is looking at a plan
        if (!gate.tryLock()) return Outcome.Busy
        yielding = false                                                       // left over from the last time the system stopped us
        try {
            background.stayAwake()
            val ok = try { noFuture(); findNew() } finally { withContext(NonCancellable) { gate.unlock() } }
            db.put("told", null); if (!ok) { show(); return Outcome.Idle }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val t = trouble(e); val sign = t.needs?.takeIf { it != Need.NETWORK }
            if (sign != null && db["told"] != sign.name) { db.put("told", sign.name); background.tell(t.headline + ". Until then, new songs are not copied.") }
            return if (sign != null) Outcome.NeedsPerson else Outcome.Waiting(clock.now() + 30 * MIN)
        } finally { background.mayRest() }
        show(); return drive(budget)
    }

    private suspend fun findNew(): Boolean {
        val account = db["account"] ?: return false; val links = links(); val split = savedSplits()
        val lists = spotify.lists(); val mine = db["spotifyKey"]; if (spotify.account.value !is Account.SignedIn) spotify.check()
        val key = (spotify.account.value as? Account.SignedIn)?.key
        if (mine != null && key != null && key != "unknown" && key != mine) throw Told(Status(Phase.PAUSED, "A different Spotify account is signed in", needs = Need.SIGN_IN_SPOTIFY))
        val names = names()
        val want = settings.value.syncLists.map { id -> sid(SourceList(id, "", null, liked = lists.any { it.id == id && it.liked } || id.endsWith("collection:tracks"))) }.toSet().ifEmpty { names.keys }
        val work = ArrayList<Triple<String, String, List<Track>>>(); val seen = HashMap<String, SourceTracks>(); val owner = HashMap<String, String>(); val groups = HashMap(split)
        for (l in lists) {
            val id = sid(l); if (id !in want) continue
            val known = db.known(id)
            val got = try { spotify.tracks(l) } catch (e: SourceException) { if (e.kind == SourceException.Kind.UNREADABLE || e.kind == SourceException.Kind.CHANGED) continue; throw e }
            // Never copied before: from now on, new songs count.
            if (known.isEmpty() && id !in names) { if (got.complete) db.tx { db.remember(id, got.tracks.map { it.uri }, true); put("names", names() + (id to l.name)); put("ids", ids() + (id to l.id)) }; continue }
            seen[id] = got
            val fresh = got.tracks.filter { it.uri !in known }.distinctBy { it.uri }; if (fresh.isEmpty()) continue
            val sp = split[id]?.takeIf { it.mode != SplitMode.ONE.name && it.groups.isNotEmpty() }
            if (sp == null || sp.mode == SplitMode.BOTH.name) links[id]?.let { work += Triple(id, it, fresh); owner[id] = id }
            if (sp != null) {
                val sorted = whole(sorted(sp, got.tracks, fresh), got.tracks); groups[id] = sorted
                for (g in sorted.groups) { val gid = groupId(id, g.id); val now = fresh.filter { it.uri in g.uris }; if (now.isNotEmpty()) links[gid]?.let { work += Triple(gid, it, now); owner[gid] = id } }
            }
        }
        var left = emptySet<String>(); var run: RunRec? = null; var plan: JsonObject? = null; var all: JsonObject? = null
        if (work.isNotEmpty()) {
            ytm.check(); val a = ytm.account.value as? Account.SignedIn ?: throw signInProblem(ytm.account.value)
            if (a.key != account) throw Told(Status(Phase.PAUSED, "A different YouTube Music account is signed in", needs = Need.WRONG_ACCOUNT))
            val id = newId(); val rejected = db.rejected()
            val o = Js.open(Host(account, { yielding }), scripts).use { js -> js.call("sync", buildJsonObject {
                put("id", id); putJsonArray("lists") { work.forEach { (k, target, tracks) -> source(k, names[owner[k]] ?: "", tracks, target = target) } }
                put("never", data.encodeToJsonElement(rejected.filter { it.third.isEmpty() }.map { it.first })); put("asked", data.encodeToJsonElement(db.songs().map { it.key + "|" + it.uri } + rejected.map { it.second + "|" + it.first }))
            }).jsonObject }
            left = o.getValue("left").jsonArray.map { owner.getValue(it.jsonPrimitive.content) }.toSet(); plan = o.getValue("plan").jsonObject; all = o
            if (plan.getValue("playlists").jsonArray.isNotEmpty()) run = RunRec(id, Run.Kind.SYNC.name, clock.now(), account)
        }
        db.tx {                                                            // the songs count as seen only together with the work to add them
            run?.let { db.save(it, plan.toString()) }; all?.let { tooMany(run?.id ?: "", it) }
            for ((id, got) in seen) if (id !in left) db.remember(id, got.tracks.map { it.uri }, got.complete)
            put("splits", savedSplits() + groups); db.put("lastSync", clock.now().toString())
        }
        lastSync.value = clock.now()
        return run != null
    }
    /** Puts new songs into the groups that exist, each where it fits best. */
    private suspend fun sorted(sp: SplitRec, all: List<Track>, fresh: List<Track>): SplitRec {
        val news = fresh.map { it.uri }.toSet(); val at = mood?.place(sp.groups.map { MoodGroup(it.id, it.name, it.uris) }, all, news).orEmpty()
        return sp.copy(groups = sp.groups.map { g -> g.copy(uris = g.uris.filter { it !in news } + news.filter { at[it] == g.id }) })
    }
    /** The same as groupId() in mobile.js. */
    private fun groupId(sid: String, g: String) = sid + "x" + if (g.isNotEmpty() && g.all { it.code < 128 && it.isLetterOrDigit() }) g else g.codePoints().toArray().joinToString("z") { it.toString(36) }

    // ---------------------------------------------------------------- the rest
    private val journaled = object : Swaps.Journaled {
        override val runs: List<Run> get() { val mine = db.runs().filter { it.account == db["account"] && !it.pending }.map { it.id }.toSet(); return this@RealCratehop.runs.value.filter { it.id in mine } }
        override fun journal(run: String) = db.journal(run)
        override fun get(key: String) = db[key]
        override fun set(key: String, value: String?) = db.put(key, value)
        override fun queue(swap: SwapRec) { queueSwap(swap); show(); begin() }
        override suspend fun script(name: String, args: JsonObject): JsonElement {
            val rest = (db["hold"]?.toLong() ?: 0) - clock.now(); if (rest > 0) throw SourceException(SourceException.Kind.BUSY, "YouTube asked for a break. Try again in ${some(ceil(rest.toDouble() / MIN).toInt(), "minute")}.")
            ytm.check(); val a = ytm.account.value as? Account.SignedIn ?: throw signInProblem(ytm.account.value)
            if (a.key != db["account"]) throw Told(Status(Phase.PAUSED, "A different YouTube Music account is signed in", needs = Need.WRONG_ACCOUNT))
            return try { Js.open(Host(a.key, { yielding || next(clock.now()) != null }), scripts).use { it.call(name, args) } } catch (e: JsStop) {
                if (e.code == "rate") db.put("hold", (clock.now() + 15 * MIN).toString())
                throw if (e.code == "halt") SourceException(SourceException.Kind.BUSY, "Something else had to be done first. What was looked up is kept, so just look again.") else e
            }
        }
    }
    override fun findBetterVersions() = aside(null) { try { gate.withLock { yielding = false; swapper.look(journaled) } } finally { background.mayRest() } }
    override fun swap(swapId: String) = aside(swapId) { swapper.swap(swapId, journaled) }
    override fun skipSwap(swapId: String) = act { swapper.skip(swapId) }
    override fun playerView(context: Context, videoId: String) = ytm.playerView(context, videoId)

    override suspend fun diagnostics(): String = withContext(Dispatchers.IO) { buildString {
        appendLine("Android ${Build.VERSION.SDK_INT}, ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Now: ${status.value.phase}, needs ${status.value.needs}; signed in: Spotify ${spotify.account.value is Account.SignedIn}, YouTube Music ${ytm.account.value is Account.SignedIn}")
        appendLine("Sync ${settings.value.sync}, last ${lastSync.value}; one search takes ${searchMs()} ms; new playlists in 24 h: ${db.creates(clock.now() - DAY).size}")
        for (r in db.runs()) { val rows = r.rowList(); val types = db.journal(r.id).mapNotNull { data.parseToJsonElement(it).jsonObject["type"]?.jsonPrimitive?.content }.groupingBy { it }.eachCount()
            appendLine("${r.kind} ${r.started}-${r.finished}: ${rows.size} rows, added ${rows.sumOf { it.added }}, there ${rows.sumOf { it.there }}, missing ${rows.sumOf { it.missing }}, undone ${rows.count { it.undone }}, open ${r.open}, paused ${r.paused}, need ${r.need}, fails ${r.fails}; journal $types") }
        db["lastBug"]?.let { appendLine("Last error: $it") }
        (ytm as? app.cratehop.ytm.WebYtmPage)?.let { appendLine("Speed:"); appendLine(it.speed()) }
        appendLine("Background:"); appendLine(Trace.read(app))
    } }
    override suspend fun deleteEverything() {
        reading?.cancelAndJoin(); yieldNow(); background.wakeAt(null)
        gate.withLock { taps.withLock { dropPlan(); db.wipe(); last = null; lastRead = null; notice.value = null; shown = JProgress(); settings.value = Settings(); lastSync.value = null; background.sync(Settings()); swapper.load(journaled); show(); showResting() } }
        // One that fails must not keep the other login on the phone.
        try { spotify.signOut() } finally { try { ytm.signOut() } finally { forgetPages() } }
    }

    private class Told(val status: Status) : Exception(status.headline)
    private fun signInProblem(a: Account): Exception = if (a is Account.Problem) SourceException(SourceException.Kind.BUSY, a.message) else SourceException(SourceException.Kind.SIGNED_OUT, SIGN_IN_YTM)
    /** Why reading did not work, for the person. */
    private fun trouble(e: Exception): Status = when {
        e is Told -> e.status
        e is SourceException && e.kind == SourceException.Kind.SIGNED_OUT -> if (e.message == SIGN_IN_YTM) Status(Phase.PAUSED, SIGN_IN_YTM, needs = Need.SIGN_IN_YTM) else Status(Phase.PAUSED, "Sign in to Spotify again", needs = Need.SIGN_IN_SPOTIFY)
        e is android.database.sqlite.SQLiteException -> Status(Phase.PAUSED, NO_ROOM, DETAILS[NO_ROOM])
        e is SourceException && e.kind == SourceException.Kind.OFFLINE -> Status(Phase.PAUSED, "No internet connection", e.message, needs = Need.NETWORK)
        e is SourceException -> Status(Phase.PAUSED, "That didn’t work", e.message)
        e is JsStop && e.code == "signedOut" -> Status(Phase.PAUSED, SIGN_IN_YTM, needs = Need.SIGN_IN_YTM)
        e is JsStop && e.code == "account" -> Status(Phase.PAUSED, "A different YouTube Music account is signed in", needs = Need.WRONG_ACCOUNT)
        e is JsStop && e.code == "network" -> Status(Phase.PAUSED, "No answer from YouTube Music", "Check your connection and try again.", needs = Need.NETWORK)
        e is JsStop && e.code == "rate" -> Status(Phase.PAUSED, "YouTube asked for a break", "Try again in about 15 minutes.")
        else -> { if (e is JsError) db.put("lastBug", e.message); Status(Phase.PAUSED, "YouTube Music does not answer as expected", "Nothing was changed. Try again later.") }
    }

    // Last, because it uses everything above.
    init {
        current = this
        scope.launch(Dispatchers.IO) {
            try {
                settings.value = db["settings"]?.let { readSettings(it) } ?: Settings()
                lastSync.value = db["lastSync"]?.toLong()
                swapper.load(journaled); show(); if (status.value.phase == Phase.IDLE) showResting()
                if (next(clock.now()) != null) this@RealCratehop.background.begin()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { status.value = trouble(e) }
            loaded.value = true
            launch(Dispatchers.Default) { handleTaps() }
        }
        // Signing in again is all it took: carry on without another tap.
        scope.launch { ytm.account.collect { a -> if (a is Account.SignedIn) act {
            val stuck = db.runs().filter { it.pending && it.account == a.key && it.need in setOf(Need.SIGN_IN_YTM.name, Need.WRONG_ACCOUNT.name) }
            if (stuck.isNotEmpty()) { stuck.forEach { r -> db.change(r.id) { it.copy(need = null, resumeAt = 0) } }; begin() }
        } } }
    }

    companion object {
        /** One runner in the process, whoever calls. */
        private val gate = Mutex()
        /** For the services, which Android creates. Set by the constructor, so App.onCreate must build the engine. */
        @Volatile var current: RealCratehop? = null; private set
        private const val NO_ROOM = "Your phone could not save the backup"; private const val REST = "The rest of that transfer was stopped"
        private const val SIGN_IN_YTM = "Sign in to YouTube Music again"
        private val DETAILS = mapOf("Paused" to "Nothing is lost. It goes on where it stopped.", "A different YouTube Music account is signed in" to "Switch back to the account this was started with.",
            "Songs disappeared from one of your playlists" to "SongMover never removes songs when it copies. If you removed them, just try again.", NO_ROOM to "Without a backup nothing is changed. Free some space, then try again.",
            "YouTube refused this account" to "Open YouTube Music and check that your account works, then try again.")
        private fun words(kind: String) = when (Run.Kind.valueOf(kind)) { Run.Kind.SYNC -> "Adding new songs from Spotify" to "Added # from Spotify"; Run.Kind.APPROVED -> "Adding the songs you approved" to "Added # you approved"
            Run.Kind.RESTORE -> "Bringing songs back" to "Brought back #"; Run.Kind.SWAP -> "Putting in better versions" to "Swapped #"; else -> "Adding your songs" to "Added #" }
        private fun some(n: Int, what: String) = "%,d %s".format(n, if (n == 1) what else what + "s")
        private fun songId(key: String, uri: String) = MessageDigest.getInstance("SHA-1").digest("$key|$uri".toByteArray()).take(10).joinToString("") { "%02x".format(it) }
        private fun readSettings(s: String): Settings = data.parseToJsonElement(s).jsonObject.let { o -> Settings(SyncEvery.valueOf(o.getValue("sync").jsonPrimitive.content), o.getValue("wifiOnly") == JsonPrimitive(true), o.getValue("syncLists").jsonArray.map { it.jsonPrimitive.content }.toSet()) }
        private fun writeSettings(s: Settings) = buildJsonObject { put("sync", s.sync.name); put("wifiOnly", s.wifiOnly); put("syncLists", buildJsonArray { s.syncLists.forEach { add(JsonPrimitive(it)) } }) }.toString()
    }
}
