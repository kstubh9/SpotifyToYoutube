package app.cratehop.spotify

import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceException.Kind
import app.cratehop.contract.SourceList
import app.cratehop.contract.SourceTracks
import app.cratehop.contract.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

internal const val LIKED = "spotify:collection:tracks"
internal data class Profile(val username: String?, val name: String?)

/** Songs in [tracks] that were not there last time, each once, in the order given. [old] holds the uris seen before. */
fun newSince(old: Set<String>, tracks: List<Track>): List<Track> = tracks.filter { it.uri !in old }.distinctBy { it.uri }

/**
 * Reads through a [Page] running src/spotify-reader.js. The page does the requests; this side starts a job, polls it (which also
 * drives its waits) and collects the rows in chunks. Everything must be called on one thread, the page's.
 */
internal class SpotifyReading(private val scope: CoroutineScope, private val signedIn: () -> Boolean, private val online: () -> Boolean,
    private val now: () -> Long, private val openPage: () -> Page) {
    private val lock = Mutex()
    private var page: Page? = null
    private var idle: Job? = null
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable private data class State(val token: Boolean, val anonymous: Boolean? = null)
    @Serializable private data class Info(val username: String? = null, val name: String? = null, val liked: Int? = null, val raw: Int = 0, val total: Int? = null, val complete: Boolean = false)
    @Serializable private data class Poll(val state: String, val code: String? = null, val read: Int = 0, val total: Int? = null, val info: Info? = null, val size: Int = 0, val beat: Int = 0, val waiting: Boolean = false)
    @Serializable private data class ListRow(val u: String, val n: String, val c: Int? = null, val o: Boolean = true, val p: String? = null)
    @Serializable private data class SongRow(val k: String, val u: String? = null, val t: String? = null, val a: List<String> = emptyList(), val i: List<String> = emptyList(),
        val l: String? = null, val d: Double? = null, val e: Boolean = false, val w: String? = null, val p: String? = null)
    private class Failed(val code: String) : Exception(code)

    /** Empty when Spotify changed only its profile request: the login still works then. */
    suspend fun profile(): Profile = use { p ->
        try { job(p, "profile", null).let { Profile(it.info?.username, it.info?.name) } }
        catch (e: Failed) { if (e.code in setOf("auth", "network", "server", "rate-limited")) throw e; Profile(null, null) }
    }

    suspend fun lists(): List<SourceList> = use { p ->
        val done = job(p, "lists", null)
        listOf(SourceList(LIKED, "Liked Songs", done.info?.liked, liked = true)) +
            rows<ListRow>(p, done.size).map { SourceList(it.u, it.n.trim().ifEmpty { "Untitled playlist" }, it.c, ownedByMe = it.o, cover = it.p) }
    }

    suspend fun tracks(list: SourceList, onProgress: (Int, Int?) -> Unit): SourceTracks {
        if (list.id != LIKED && !Regex("spotify:playlist:[0-9A-Za-z]{22}").matches(list.id)) throw SourceException(Kind.UNREADABLE, "\"${list.name}\" is not a playlist in your Spotify account.")
        return use { p ->
            val done = job(p, "tracks", list.id, onProgress); val info = done.info ?: Info()
            val tracks = ArrayList<Track>(done.size); val skipped = ArrayList<String>()
            for (r in rows<SongRow>(p, done.size)) {
                if (r.k == "track" && r.u != null && r.t != null)
                    tracks += Track(r.u, r.t, r.a, r.l, r.d?.toLong(), explicit = r.e, addedAt = r.w, artistIds = r.i, cover = r.p)
                else skipped += when (r.k) {
                    "local" -> (listOfNotNull(r.t) + r.a).joinToString(" - ").ifEmpty { "Unnamed song" } + " (file on a device)"
                    "episode" -> (r.t ?: "Unnamed episode") + " (podcast)"
                    else -> r.t?.takeIf { it.isNotBlank() } ?: "(removed song)"
                }
            }
            // Liked Songs has no version number: a song saved or removed while reading shifts the pages. The repeat is dropped, the gap reported.
            val once = if (list.liked) tracks.distinctBy { it.uri } else tracks
            val announced = maxOf(info.total ?: 0, if (list.id == LIKED) list.count ?: 0 else 0)
            SourceTracks(list.copy(count = info.total ?: info.raw), once, skipped, info.complete && info.raw - (tracks.size - once.size) >= announced)
        }
    }

    /** Ends the page at once. A read that is still running sees it, and stops because the login is gone too. */
    fun close() { idle?.cancel(); page?.close(); page = null }

    private suspend fun <T> use(read: suspend (Page) -> T): T = lock.withLock {
        idle?.cancel()
        var clean = false
        try {
            var result: Result<T>? = null
            for (last in listOf(false, true)) {
                try { result = Result.success(read(ready())); break }
                catch (e: PageGone) { if (last) throw SourceException(Kind.BUSY, "The phone closed Spotify's page to free memory. Close some apps and try again.") }
                catch (e: Failed) { if (last || e.code != "auth") { clean = e.code == "playlist-unavailable"; throw explain(e.code) } }   // an expired token is replaced by loading the page again
                catch (e: SerializationException) { throw explain("reply") }
                close()
            }
            clean = true
            result!!.getOrThrow()
        } finally {
            // After an error or a cancelled read the page may still be busy with it.
            if (clean) idle = scope.launch { delay(IDLE); lock.withLock { page?.close(); page = null } } else close()
        }
    }

    private suspend fun ready(): Page {
        if (!signedIn()) throw signedOut()
        page?.let { if (!it.gone) return it }
        if (!online()) throw explain("network")
        val p = try { openPage() } catch (e: SourceException) { throw e }
            catch (e: RuntimeException) { throw SourceException(Kind.BUSY, "Android's web component is missing or being updated. Try again in a minute.") }
        page = p
        val end = now() + LOADING; var doubt = 0
        while (true) {
            delay(STEP)
            when (p.failure) { null -> {}; Kind.OFFLINE -> throw explain("network"); else -> throw explain("server") }
            val s = json.decodeFromString<State?>(p.eval("window.__cratehop?window.__cratehop.state():null"))
            if (s?.token == true && s.anonymous != true) return p
            // The page can start as a guest for a moment.
            if (s?.token == true && ++doubt * STEP >= 2_000) throw signedOut()
            if (now() > end) throw if (p.host == "accounts.spotify.com") signedOut() else explain(if (online()) "slow" else "network")
        }
    }

    private suspend fun job(p: Page, what: String, arg: String?, onProgress: (Int, Int?) -> Unit = { _, _ -> }): Poll {
        p.eval("window.__cratehop?window.__cratehop.start(${JsonPrimitive(what)},${arg?.let(::JsonPrimitive)}):null")
        var beat = -1; var read = 0; var since = now()
        while (true) {
            val s = json.decodeFromString<Poll?>(p.eval("window.__cratehop?window.__cratehop.poll(${now()}):null")) ?: run { p.close(); throw PageGone() }  // the page reloaded itself
            if (s.read != read) { read = s.read; onProgress(read, s.total) }
            if (s.state == "ok") return s
            if (s.state == "error") throw Failed(s.code ?: "error")
            if (s.beat != beat || s.waiting) { beat = s.beat; since = now() } else if (now() - since > STALLED) throw explain(if (online()) "slow" else "network")
            delay(STEP)
        }
    }

    private suspend inline fun <reified R> rows(p: Page, size: Int): List<R> = ArrayList<R>(size).also { all ->
        while (all.size < size) {
            val part = json.decodeFromString<List<R>?>(p.eval("window.__cratehop?window.__cratehop.take(${all.size},$CHUNK):null"))
            if (part.isNullOrEmpty()) { p.close(); throw PageGone() }
            all += part
        }
    }

    private fun signedOut() = SourceException(Kind.SIGNED_OUT, "You are signed out of Spotify. Sign in again to go on.")
    private fun explain(code: String) = when (code) {
        "auth" -> signedOut()
        "network" -> SourceException(Kind.OFFLINE, "Spotify cannot be reached. Check your internet connection.")
        "rate-limited" -> SourceException(Kind.BUSY, "Spotify asked for a break. Try again in a few minutes.")
        "server", "slow" -> SourceException(Kind.BUSY, "Spotify is not answering right now. Try again in a few minutes.")
        "changed" -> SourceException(Kind.BUSY, "This playlist was being edited while it was read. Try again.")
        "playlist-unavailable" -> SourceException(Kind.UNREADABLE, "Spotify no longer shows this playlist. It may be deleted or private.")
        else -> SourceException(Kind.CHANGED, "Spotify changed how its player works, so SongMover cannot read it for now. An Exportify file still works. (Code: $code)")
    }

    private companion object { const val STEP = 250L; const val LOADING = 45_000L; const val STALLED = 90_000L; const val IDLE = 60_000L; const val CHUNK = 200 }
}
