package app.cratehop.ui

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import app.cratehop.contract.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Sample data and pretend behaviour, debug builds only. All names are invented. live: things take time by themselves; otherwise tests move it along. */
open class FakeCratehop(private val live: Boolean = false, signedIn: Boolean = false) : Cratehop {
    val log = mutableListOf<String>(); private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main); private var job: Job? = null
    private fun later(ms: Long, f: () -> Unit) { if (live) scope.launch { delay(ms); f() } else f() }

    open inner class FakeSignIn(private val who: Account.SignedIn, start: Account) : SignIn { override val account = MutableStateFlow(start); private var done: (() -> Unit)? = null
        override fun signInView(context: Context, onDone: () -> Unit): WebView { done = onDone; return page(context, "<h2>Pretend sign-in page</h2><p>The real page of the service appears here.</p><p><a href='https://sample.invalid/in'>Sign in</a></p>") { finish() } }
        fun finish() { account.value = who; done?.also { done = null }?.invoke() }
        override fun confirmSignedIn() { log += "confirm"; if (live) finish() }
        override fun tryAnotherWay() { log += "another way" }
        override suspend fun check() { if (account.value !is Account.SignedIn) account.value = Account.SignedOut }
        override suspend fun signOut() { log += "signOut"; account.value = Account.SignedOut } }
    inner class FakeSpotify(start: Account) : FakeSignIn(fromAccount, start), SpotifySource {
        override suspend fun lists() = sampleRows.map { it.source }
        override suspend fun tracks(list: SourceList, onProgress: (Int, Int?) -> Unit): SourceTracks { log += "tracks"; return SourceTracks(list, songs(list.count ?: 0)) } }
    override val spotify = FakeSpotify(if (signedIn) fromAccount else Account.SignedOut); override val youTubeMusic = FakeSignIn(intoAccount, if (signedIn) intoAccount else Account.SignedOut)

    override val status = MutableStateFlow(Status(Phase.IDLE, "")); override val plan = MutableStateFlow<Plan?>(null); override val doubts = MutableStateFlow(emptyList<Doubt>()); override val missing = MutableStateFlow(emptyList<Missing>())
    override val runs = MutableStateFlow(emptyList<Run>()); override val swaps = MutableStateFlow<List<Swap>?>(null); override val settings = MutableStateFlow(Settings()); override val lastSync = MutableStateFlow<Long?>(null)
    override val loaded = MutableStateFlow(true); override val notice = MutableStateFlow<Notice?>(null); /** The next side action fails. */ var failing = false; private var notices = 0L
    fun tell(text: String, failed: Boolean = false, about: String? = null) { notice.value = Notice(++notices, text, failed, about) }
    private fun fails(text: String, about: String?) = failing.also { if (it) { failing = false; tell(text, true, about) } }
    override fun seen(noticeId: Long) { notice.update { if (it?.id == noticeId) null else it } }
    override suspend fun songs(sourceId: String): List<Track> { log += "songs $sourceId"; if (live) delay(300); return songs(plan.value?.rows?.find { it.source.id == sourceId }?.source?.count ?: 0) }

    override fun prepare() { log += "prepare"; plan.value = null; status.value = Status(Phase.READING, "Reading your playlists", null, "Slow Sunday", 4, 14); later(2500) { ready() } }
    fun ready(rows: List<PlanRow> = sampleRows) { plan.value = planOf(rows); status.value = Status(Phase.READY, "Ready") }
    override fun prepareFromFiles(files: List<Uri>) { log += "files"; prepare() }
    private fun row(id: String, f: (PlanRow) -> PlanRow) = plan.update { p -> p?.let { planOf(it.rows.map { r -> if (r.source.id == id) f(r) else r }) } }
    override fun select(sourceId: String, on: Boolean) = row(sourceId) { it.copy(selected = on) }
    override fun setTarget(sourceId: String, ytmId: String?) = row(sourceId) { it.copy(target = it.choices.find { c -> c.id == ytmId }, certainty = Certainty.SURE, reason = null) }
    override fun suggestSplit(sourceId: String) { log += "suggest $sourceId"; later(1800) { if (!fails("SongMover couldn’t read the songs of this playlist.", sourceId)) row(sourceId) { it.copy(split = splitOf(it.source.count ?: 0)) } } }
    override fun setSplit(sourceId: String, split: MoodSplit?) = row(sourceId) { it.copy(split = split) }
    override fun start() { log += "start"; status.value = Status(Phase.RUNNING, "Adding the first 5 songs", "Then they are checked.", "Gym", 0, plan.value?.songsToAdd ?: 436, 52); if (live) run() }
    private fun run() { job?.cancel(); job = scope.launch { while (status.value.done < status.value.total) { delay(900); val s = status.value; val n = minOf(s.total, s.done + if (s.done == 0) 5 else 31); status.value = s.copy(phase = Phase.RUNNING, headline = "Adding songs", detail = null, current = listOf("Gym", "Road trip", "Kitchen", "Slow Sunday")[n / 50 % 4], done = n, minutesLeft = (s.total - n) / 9) }; finish() } }
    fun finish() { val now = System.currentTimeMillis(); runs.update { listOf(sampleRun("now", now - 3_100_000, now)) + it }; doubts.value = sampleDoubts; missing.value = sampleMissing; status.value = Status(Phase.DONE, "Done"); lastSync.value = now }
    override fun pause() { log += "pause"; job?.cancel(); status.update { it.copy(phase = Phase.PAUSED, headline = "Paused", detail = null) } }
    override fun resume() { log += "resume"; status.update { it.copy(phase = Phase.RUNNING, needs = null, headline = "Adding songs", detail = null) }; if (live) run() }
    override fun stopForGood() { log += "stop"; job?.cancel(); status.value = Status(Phase.IDLE, "") }
    override fun undo(runId: String, rowKey: String?) { log += "undo $runId $rowKey"; status.value = Status(Phase.UNDOING, "", null, "Gym", 0, 12); later(2500) { runs.update { l -> l.map { r -> if (r.id != runId) r else r.copy(rows = r.rows.map { if (rowKey == null || it.key == rowKey) it.copy(undone = true) else it }) } }; status.value = Status(Phase.DONE, "Done") } }
    override fun restore(runId: String) { log += "restore $runId"; later(1500) { if (!fails("YouTube Music didn’t answer, so nothing was added.", runId)) tell("2 missing songs are back", about = runId) } }
    override fun approve(doubtId: String, song: YtmSong) { log += "approve $doubtId ${song.videoId}"; doubts.update { l -> l.filter { it.id != doubtId } } }
    override fun reject(doubtId: String, forever: Boolean) { log += "reject $doubtId $forever"; doubts.update { l -> l.filter { it.id != doubtId } } }
    override fun findBetterVersions() { log += "find"; swaps.value = null; later(2500) { if (!fails("YouTube Music didn’t answer.", null)) swaps.value = sampleSwaps } }
    override fun swap(swapId: String) { log += "swap $swapId"; later(1500) { if (!fails("The old version is still in the playlist.", swapId)) { swaps.update { l -> l?.filter { it.id != swapId } }; tell("Swapped. You can undo it in Activity.", about = swapId) } } }
    override fun skipSwap(swapId: String) { log += "skip $swapId"; swaps.update { l -> l?.filter { it.id != swapId } } }
    override fun change(settings: Settings) { this.settings.value = settings }
    override fun syncNow() { log += "sync"; prepare(); later(4000) { lastSync.value = System.currentTimeMillis(); status.value = Status(Phase.DONE, "Done") } }
    override fun playerView(context: Context, videoId: String) = page(context, "<h2>Pretend player</h2>") {}
    override suspend fun diagnostics() = "SongMover 2.0.0 (1)\nAndroid 14, sample phone\nSpotify: signed in, 14 playlists\nYouTube Music: signed in\nLast run: 436 added, 6 to check, 7 not found\nRequests: 61 ok, 1 slow, 0 refused\nLongest pause: 31 s"
    override suspend fun deleteEverything() { log += "delete"; job?.cancel(); plan.value = null; runs.value = emptyList(); doubts.value = emptyList(); missing.value = emptyList(); swaps.value = null; lastSync.value = null; settings.value = Settings(); status.value = Status(Phase.IDLE, ""); spotify.account.value = Account.SignedOut; youTubeMusic.account.value = Account.SignedOut }
    /** As if a first transfer had finished a few days ago. */
    fun used() = apply { runs.value = listOf(Run("sync", day(1), day(1) + 90_000, Run.Kind.SYNC, listOf(RunRow("gym", "Gym", false, 3, 0, 0, false)), true), sampleRun("first", day(4), day(4) + 3_100_000)); doubts.value = sampleDoubts; missing.value = sampleMissing; lastSync.value = day(1); status.value = Status(Phase.DONE, "Done"); settings.value = Settings(SyncEvery.DAILY) }

    private fun page(context: Context, body: String, onIn: () -> Unit) = WebView(context).apply { webViewClient = object : WebViewClient() { override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { onIn(); return true } }
        loadDataWithBaseURL(null, "<body style='font-family:sans-serif;padding:24px'>$body</body>", "text/html", "utf-8", null) }

    companion object {
        private fun day(ago: Int) = 1_792_000_000_000 - ago * 86_400_000L
        val fromAccount = Account.SignedIn("s", "Sam Rivers", "Free account"); val intoAccount = Account.SignedIn("y", "Sam Rivers", "@samrivers")
        private val ytm = listOf("Gym" to 96, "Kitchen" to 41, "Roadtrip 2019" to 58, "Focus" to 120, "Dinner with friends" to 33, "Running" to 27, "Old favourites" to 210, "Rainy day" to 18, "Party" to 64).mapIndexed { i, (n, c) -> YtmList("y$i", n, c, true) } + YtmList("y9", "Shared by Alex", 80, false)
        private fun row(name: String, count: Int, target: String?, add: Int, left: Int = 0, check: String? = null, blocked: String? = null, liked: Boolean = false) = PlanRow(SourceList(name.lowercase().replace(' ', '-'), name, count, liked), ytm.find { it.name == target }, ytm,
            if (check != null) Certainty.CHECK else Certainty.SURE, check, add, count - add - left, left, blocked == null && add > 0, null, blocked)
        val sampleRows = listOf(row("Road trip", 61, "Roadtrip 2019", 9, 1, "44 of 61 songs are the same"), row("Dinner", 38, "Dinner with friends", 12, 0, "The names are close, but only 26 songs are the same"),
            row("Liked Songs", 312, null, 305, 7, liked = true), row("Gym", 104, "Gym", 12), row("Kitchen", 44, "Kitchen", 3), row("Slow Sunday", 58, null, 57, 1), row("Late night drive", 32, null, 32),
            row("Songs my neighbour keeps recommending to me on the stairs", 6, null, 6), row("Focus", 118, "Focus", 0), row("Running", 27, "Running", 0), row("Rainy day", 18, "Rainy day", 0), row("Party", 64, "Party", 0),
            row("Summer mix", 50, null, 0, blocked = "Spotify made this playlist and doesn’t let apps read it"))
        fun planOf(rows: List<PlanRow>): Plan { val on = rows.filter { it.selected && it.blocked == null && it.toAdd > 0 }; val songs = on.sumOf { it.toAdd * if (it.split?.mode == SplitMode.BOTH) 2 else 1 }
            val fresh = on.sumOf { (if (it.target == null && it.split?.mode != SplitMode.SPLIT) 1 else 0) + (it.split?.groups?.size ?: 0) }
            return Plan(rows, intoAccount, songs, fresh, 2 + songs / 9 + fresh * 2, if (fresh > 20) listOf("YouTube Music allows about 20 new playlists a day, so this continues tomorrow.") else emptyList()) }
        private val titles = listOf("Paper Lanterns", "Second Hand Sun", "Harbour Lights", "Blue Bicycle", "Ten Past Four", "Glass Mountain", "Leave the Porch Light On", "Northbound", "Copper Wire", "Small Weather", "The Long Way Home Again", "Tidal")
        private val artists = listOf("Mira Holm", "The Lowlands", "Otis Varga", "June & the Tapes", "Kestrel", "Ada Quist"); private val words = listOf("", " (Remastered)", " II", " at Dawn", " in Reverse")
        fun songs(n: Int) = List(n) { Track("t$it", titles[it % 12] + words[it / 12 % 5], listOf(artists[(it * 5 + it / 7) % 6]), durationMs = 180_000L + it * 731 % 90_000) }
        fun splitOf(n: Int): MoodSplit { val names = listOf("Calm", "Upbeat", "Late night", "Melancholy", "High energy"); return MoodSplit(SplitMode.SPLIT, List(n) { "t$it" }.groupBy { it.drop(1).toInt() * 7 % 11 % 5 }.toSortedMap().map { (k, v) -> MoodGroup("g$k", names[k], v) }) }
        private fun song(id: String, title: String, by: String, album: String?, ms: Long, official: Boolean = false) = YtmSong(id, title, listOf(by), album, ms, official)
        val sampleDoubts = listOf(Doubt("d1", Track("t1", "Second Hand Sun", listOf("The Lowlands"), "Field Notes", 214_000), "Slow Sunday", song("v1", "Second Hand Sun (Live at the Boathouse)", "The Lowlands", "Boathouse Sessions", 251_000), listOf(song("v2", "Second Hand Sun", "The Lowlands", "Field Notes (Deluxe)", 215_000, true), song("v3", "Second Hand Sun", "Kestrel", null, 198_000)), "it looks like a live version, and it’s 37 seconds longer"),
            Doubt("d2", Track("t2", "Harbour Lights", listOf("Otis Varga"), "Harbour", 187_000), "Gym", song("v4", "Harbor Lights", "Otis Varga", "Harbour", 187_000), emptyList(), "the title is spelled differently"), Doubt("d3", Track("t3", "Tidal", listOf("Ada Quist"), "Tidal", 240_000), "Liked Songs", song("v5", "Tidal (Radio Edit)", "Ada Quist", "Tidal", 201_000), listOf(song("v6", "Tidal", "Ada Quist", "Tidal", 241_000)), "this one is shorter"))
        val sampleMissing = listOf(Missing(Track("m1", "Copper Wire (Demo)", listOf("Kestrel")), "Slow Sunday", "No song with this name by this artist"), Missing(Track("m2", "Small Weather", listOf("June & the Tapes", "Mira Holm")), "Liked Songs", "Only covers by other artists were found"), Missing(Track("m3", "Voice memo 12", listOf("Unknown artist")), "Liked Songs", "A file from your own device"))
        fun sampleRun(id: String, from: Long, to: Long) = Run(id, from, to, Run.Kind.TRANSFER, listOf(RunRow("gym", "Gym", false, 12, 92, 0, false), RunRow("kitchen", "Kitchen", false, 3, 41, 0, false), RunRow("liked-songs", "Liked Songs", true, 302, 0, 2, false), RunRow("slow-sunday", "Slow Sunday", true, 56, 0, 1, false), RunRow("late-night-drive", "Late night drive", true, 32, 0, 0, false)), true)
        val sampleSwaps = listOf(Swap("s1", "Late night drive", song("a1", "Northbound (Lyric Video)", "Kestrel Fans", null, 232_000), song("a2", "Northbound", "Kestrel", "Compass", 229_000, true), "The current one is a fan upload with lyrics."), Swap("s2", "Gym", song("a3", "Glass Mountain (Live)", "Mira Holm", null, 301_000), song("a4", "Glass Mountain", "Mira Holm", "Glass Mountain", 224_000, true), "The current one is a live take."))
    }
}
