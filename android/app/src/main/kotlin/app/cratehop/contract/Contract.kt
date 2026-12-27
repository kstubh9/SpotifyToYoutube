package app.cratehop.contract

import android.webkit.WebView
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/*
 * The agreement between the parts. The interface knows only this file. Change it only together with the lead.
 * Safety rules: docs/APP_PLAN.md section 2.
 */

// ---------- songs and playlists ----------
@Serializable data class Track(val uri: String, val title: String, val artists: List<String>, val album: String? = null, val durationMs: Long? = null,
    val isrc: String? = null, val explicit: Boolean = false, val addedAt: String? = null, val genres: List<String> = emptyList(), val energy: Double? = null, val artistIds: List<String> = emptyList(), val cover: String? = null)
@Serializable data class SourceList(val id: String, val name: String, val count: Int?, val liked: Boolean = false, val ownedByMe: Boolean = true, val cover: String? = null)
@Serializable data class SourceTracks(val list: SourceList, val tracks: List<Track>, val skipped: List<String> = emptyList(), val complete: Boolean = true)
@Serializable data class YtmSong(val videoId: String, val title: String, val artists: List<String>, val album: String? = null, val durationMs: Long? = null, val official: Boolean = false)
@Serializable data class YtmList(val id: String, val name: String, val count: Int?, val editable: Boolean)

/** The picture of a song on YouTube. For official songs, the album cover in the middle. */
fun songPicture(videoId: String) = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

// ---------- accounts ----------
sealed interface Account {
    data object Unknown : Account
    data object SignedOut : Account
    data object Checking : Account
    /** key: stable hash of the account and channel, never shown. */
    data class SignedIn(val key: String, val name: String, val detail: String?, val premium: Boolean? = null) : Account
    data class Problem(val message: String) : Account
}
/** Sign-in happens in a WebView that the interface shows. The page belongs to Spotify or Google and is never read or changed by us. */
interface SignIn {
    val account: StateFlow<Account>
    /** A WebView with the service's sign-in page loading. onDone runs once when the person is in. */
    fun signInView(context: android.content.Context, onDone: () -> Unit): WebView
    /** For the "I'm signed in" button. */
    fun confirmSignedIn()
    /** Spotify only: switch the browser identity when the page does not work. */
    fun tryAnotherWay()
    suspend fun check()
    suspend fun signOut()
}
class SourceException(val kind: Kind, message: String) : Exception(message) { enum class Kind { SIGNED_OUT, OFFLINE, BUSY, CHANGED, UNREADABLE } }
interface SpotifySource : SignIn {
    suspend fun lists(): List<SourceList>
    suspend fun tracks(list: SourceList, onProgress: (read: Int, total: Int?) -> Unit = { _, _ -> }): SourceTracks
}
/** Runs requests inside the signed-in music.youtube.com page. Used by the engine only. */
interface YtmPage : SignIn {
    data class Reply(val status: Int, val headers: Map<String, String>, val body: String)
    /** ytm.js readPageConfig() of the live page, as JSON. */
    suspend fun config(): String
    /** Only the SAPISID cookies ytm.js needs to sign requests. Stays in this process, never logged. */
    fun signingCookie(): String
    /** path starts with /youtubei/v1/. status 0 = no clear answer. Never retries. */
    suspend fun fetch(path: String, headers: Map<String, String>, body: String): Reply
    /** Reloads the page so the session's cookies are renewed. */
    suspend fun renew()
    /** A WebView that plays a song with the person's own account. */
    fun playerView(context: android.content.Context, videoId: String): WebView
}

// ---------- planning ----------
enum class Certainty { SURE, CHECK }
/** What will happen to one Spotify playlist. target null = new playlist. leftOut = podcasts, local files and removed songs, which cannot be copied. */
data class PlanRow(val source: SourceList, val target: YtmList?, val choices: List<YtmList>, val certainty: Certainty, val reason: String?,
    val toAdd: Int, val alreadyThere: Int, val leftOut: Int, val selected: Boolean, val split: MoodSplit? = null, val blocked: String? = null)
enum class SplitMode { ONE, SPLIT, BOTH }
data class MoodSplit(val mode: SplitMode, val groups: List<MoodGroup>)
/** Every song of the playlist is in exactly one group. */
data class MoodGroup(val id: String, val name: String, val trackUris: List<String>)
data class Plan(val rows: List<PlanRow>, val account: Account.SignedIn, val songsToAdd: Int, val newPlaylists: Int, val estimateMinutes: Int, val warnings: List<String>)

// ---------- running ----------
enum class Phase { IDLE, READING, READY, RUNNING, WAITING, PAUSED, UNDOING, DONE }
data class Status(val phase: Phase, val headline: String, val detail: String? = null, val current: String? = null, val done: Int = 0, val total: Int = 0,
    val minutesLeft: Int? = null, val resumesAt: Long? = null, val needs: Need? = null,
    /** Songs already searched for, of [total]. They are added after that. */ val looked: Int = 0,
    /** The song it looked up last: "Title, Artist", and its picture. */ val song: String? = null, val cover: String? = null) {
    /** Most of the work right now is searching, so that is the number to show. */
    val finding get() = looked in done + 1 until total
}
/** The one thing the person can do to get it moving again. */
enum class Need { SIGN_IN_SPOTIFY, SIGN_IN_YTM, WRONG_ACCOUNT, NETWORK, ALLOW_BACKGROUND, NONE_WAITING_ON_YOUTUBE }
data class Doubt(val id: String, val track: Track, val playlist: String, val suggestion: YtmSong, val others: List<YtmSong>, val why: String)
data class Missing(val track: Track, val playlist: String, val why: String)
data class RunRow(val key: String, val title: String, val created: Boolean, val added: Int, val alreadyThere: Int, val missing: Int, val undone: Boolean)
data class Run(val id: String, val startedAt: Long, val finishedAt: Long?, val kind: Kind, val rows: List<RunRow>, val undoable: Boolean) { enum class Kind { TRANSFER, SYNC, APPROVED, SWAP, RESTORE } }
data class Swap(val id: String, val playlist: String, val now: YtmSong, val better: YtmSong, val why: String)
enum class SyncEvery { OFF, DAILY, WEEKLY }
data class Notice(val id: Long, val text: String, val failed: Boolean, val about: String? = null)
/** syncLists: source ids. Empty = every playlist that was transferred before. */
data class Settings(val sync: SyncEvery = SyncEvery.OFF, val wifiOnly: Boolean = false, val syncLists: Set<String> = emptySet())

/** Everything the interface can see and ask for. Actions return at once; results arrive in the flows. */
interface Cratehop {
    val spotify: SpotifySource
    val youTubeMusic: SignIn
    val status: StateFlow<Status>
    val plan: StateFlow<Plan?>
    val doubts: StateFlow<List<Doubt>>
    val missing: StateFlow<List<Missing>>
    val runs: StateFlow<List<Run>>
    val swaps: StateFlow<List<Swap>?>          // null = not looked yet
    val settings: StateFlow<Settings>
    val lastSync: StateFlow<Long?>
    /** False until saved runs and settings have been read from disk. */
    val loaded: StateFlow<Boolean>
    /** Short results and failures of side actions (restore, swap, split, looking for versions). The newest one; call seen(id) after showing it. */
    val notice: StateFlow<Notice?>

    /** Songs of a playlist in the current plan, from what was already read. Works for files too. */
    suspend fun songs(sourceId: String): List<Track>
    fun seen(noticeId: Long)

    fun prepare()                              // read both libraries and make a plan
    fun prepareFromFiles(files: List<android.net.Uri>)
    fun select(sourceId: String, on: Boolean)
    fun setTarget(sourceId: String, ytmId: String?)
    fun suggestSplit(sourceId: String)         // fills PlanRow.split, asked for by the person
    fun setSplit(sourceId: String, split: MoodSplit?)
    fun start()                                // the person confirmed the account and the plan
    fun pause(); fun resume(); fun stopForGood()
    fun undo(runId: String, rowKey: String? = null)
    fun restore(runId: String)                 // adds back songs from that run's backup that are missing now
    fun approve(doubtId: String, song: YtmSong); fun reject(doubtId: String, forever: Boolean)
    fun findBetterVersions(); fun swap(swapId: String); fun skipSwap(swapId: String)
    fun change(settings: Settings); fun syncNow()
    fun playerView(context: android.content.Context, videoId: String): WebView
    suspend fun diagnostics(): String          // no names, songs, cookies or tokens
    suspend fun deleteEverything()
}
