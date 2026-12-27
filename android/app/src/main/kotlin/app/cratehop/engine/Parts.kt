package app.cratehop.engine

import android.net.Uri
import android.os.SystemClock
import app.cratehop.contract.MoodGroup
import app.cratehop.contract.Settings
import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceList
import app.cratehop.contract.SourceTracks
import app.cratehop.contract.Swap
import app.cratehop.contract.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Sorts songs into groups; every song in exactly one. Group ids must mean the same mood every time: they find the playlist again. */
interface MoodSorter {
    suspend fun split(tracks: List<Track>): List<MoodGroup>
    /** Which of the saved groups each fresh song belongs to: uri to group id. tracks is the whole playlist, fresh songs included. */
    suspend fun place(groups: List<MoodGroup>, tracks: List<Track>, fresh: Set<String>): Map<String, String> = split(tracks).flatMap { g -> g.trackUris.filter { it in fresh }.map { it to g.id } }.toMap()
}
interface FileImport { suspend fun read(uris: List<Uri>): List<SourceTracks> }

/** One song Cratehop added (run, key and set say where that is written down) and the official version of it. */
@Serializable data class SwapRec(val id: String, val run: String, val key: String, val list: String, val playlist: String, val uri: String, val title: String, val set: String, val now: JHit, val better: JHit, val why: String = "", val state: State = State.TODO) {
    enum class State { TODO, DONE, FAILED, UNDONE } }
/** Finding better versions of songs. Exchanging them is a run like any other: approved swaps go through [Journaled.queue], so they survive everything and can be undone. */
interface Swaps {
    val found: StateFlow<List<Swap>?>
    /** Called once the database is open, and again after everything was deleted. */
    fun load(work: Journaled)
    /** Both return a short result for the person, or null. A SourceException's message is shown as the failure. */
    suspend fun look(work: Journaled): String?
    suspend fun swap(id: String, work: Journaled): String?
    /** Kept as it is, or already exchanged: never offer it again. */
    fun skip(id: String)
    interface Journaled {
        /** Runs of the account this phone transfers to. */
        val runs: List<app.cratehop.contract.Run>
        /** Records of a run, oldest first: "addDone".own holds [videoId, setVideoId] of the songs that are ours. */
        fun journal(run: String): List<String>
        /** Calls a function of mobile.js with the right account signed in. Stops when a transfer has to go on. */
        suspend fun script(name: String, args: JsonObject): JsonElement
        operator fun get(key: String): String?
        operator fun set(key: String, value: String?)
        /** The person approved this one. */
        fun queue(swap: SwapRec)
    }
    object None : Swaps {
        override val found = MutableStateFlow<List<Swap>?>(null)
        override fun load(work: Journaled) = Unit
        override suspend fun look(work: Journaled) = notYet()
        override suspend fun swap(id: String, work: Journaled) = notYet()
        private fun notYet(): Nothing = throw SourceException(SourceException.Kind.UNREADABLE, "This version cannot look for better versions yet.")
        override fun skip(id: String) = Unit
    }
}

interface Clock {
    fun now(): Long
    suspend fun sleep(ms: Long)
    /** Timers run late with the screen off and stop while the phone sleeps, so look at the clock instead of counting. */
    object Real : Clock {
        override fun now() = System.currentTimeMillis()
        override suspend fun sleep(ms: Long) { val end = SystemClock.elapsedRealtime() + ms; while (true) { val left = end - SystemClock.elapsedRealtime(); if (left <= 0) return; delay(minOf(left, 10_000)) } }
    }
}

/** How the app is kept alive and woken again. */
interface Background {
    /** Work is waiting: get RealCratehop.drive() called, now, with whatever protection this Android gives. */
    fun begin()
    /** Nothing to do before then. null = nothing planned at all. */
    fun wakeAt(time: Long?)
    fun sync(settings: Settings)
    fun syncNow()
    /** One quiet notification. */
    fun tell(news: String)
    /** Called often while working; keeps the processor on for a few more minutes. */
    fun stayAwake()
    fun mayRest()
}

/** How a call of drive() ended. */
sealed interface Outcome {
    data object Idle : Outcome
    /** Another caller is already at it. */
    data object Busy : Outcome
    data object Yielded : Outcome
    data class Waiting(val until: Long) : Outcome
    data object NeedsPerson : Outcome
}

// ---------- what mobile.js sends and gets ----------
@Serializable internal data class JList(val id: String, val name: String, val count: Int, val editable: Boolean)
@Serializable internal data class JRow(val id: String, val target: String? = null, val near: List<String> = emptyList(), val sure: Boolean = true, val reason: String? = null, val blocked: String? = null, val selected: Boolean = false,
    val toAdd: Int = 0, val there: Int = 0, val leftOut: Int = 0, val full: Int = 0, val searches: Int = 0, val creates: Int = 0)
@Serializable internal data class JView(val lists: List<JList>, val unread: Int, val rows: List<JRow>)
@Serializable data class JHit(val videoId: String, val title: String = "", val artists: List<JsonElement> = emptyList(), val album: JsonElement = JsonNull, val durationMs: Double? = null, val videoType: String? = null) {
    fun song() = app.cratehop.contract.YtmSong(videoId, title, artists.mapNotNull(::named), named(album), durationMs?.toLong(), videoType.orEmpty().let { it.endsWith("_ATV") || it.endsWith("_OMV") || it.endsWith("_OFFICIAL_SOURCE_MUSIC") })
}
private fun named(e: JsonElement): String? = ((e as? JsonObject)?.get("name") ?: e).let { (it as? JsonPrimitive)?.contentOrNull }
@Serializable internal data class JDoubt(val track: Track, val hit: JHit, val others: List<JHit> = emptyList(), val why: String = "")
/** A song that does not fit: the playlist has as many as YouTube Music allows. */
@Serializable internal data class JFull(val key: String, val title: String, val target: String? = null, val track: Track)
@Serializable internal data class JMissing(val track: Track, val why: String)
@Serializable internal data class JOutcome(val key: String, val id: String? = null, val title: String = "", val description: String = "", val created: Boolean = false, val done: Boolean = false, val added: Int = 0, val there: Int = 0, val missing: Int = 0,
    val got: List<String> = emptyList(), val doubts: List<JDoubt> = emptyList(), val missingSongs: List<JMissing> = emptyList(), val deleted: Boolean = false)
@Serializable internal data class JAnswer(val status: String, val code: String? = null, val resumeAt: Long? = null, val moved: Int = 0, val rows: List<JOutcome> = emptyList(), val left: Int = 0, val remarks: List<String> = emptyList(), val proved: Boolean = false)
@Serializable internal data class JProgress(val reading: String? = null, val title: String? = null, val looked: Int = 0, val done: Int = 0, val total: Int = 0, val searches: Int = 0, val writes: Int = 0, val creates: Int = 0, val until: Double? = null, val song: String? = null, val video: String? = null)

// ---------- kept in the database ----------
@Serializable internal data class Pick(val on: Boolean? = null, val target: String? = null, val chosen: Boolean = false)
@Serializable internal data class SplitRec(val mode: String, val groups: List<GroupRec>)
@Serializable internal data class GroupRec(val id: String, val name: String, val uris: List<String>)
@Serializable internal data class RowRec(val key: String, val title: String, val id: String? = null, val created: Boolean = false, val added: Int = 0, val there: Int = 0, val missing: Int = 0, val undone: Boolean = false)
@Serializable internal data class Asked(val track: Track, val title: String, val target: String? = null, val description: String = "", val hit: JHit? = null, val others: List<JHit> = emptyList(), val why: String = "")
@Serializable internal data class Approved(val id: String, val key: String, val title: String, val target: String? = null, val description: String = "", val video: String, val track: Track)
@Serializable internal data class Prep(val songs: List<Approved> = emptyList(), val from: String? = null, val swaps: List<SwapRec> = emptyList())

/** The short id used in markers and the database: "spotify:playlist:abc" -> "abc". */
internal fun sid(l: SourceList) = if (l.liked) "liked" else l.id.substringAfterLast(':').filter { it.isLetterOrDigit() && it.code < 128 }
