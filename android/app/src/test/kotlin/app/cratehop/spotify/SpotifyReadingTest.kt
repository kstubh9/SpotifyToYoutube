package app.cratehop.spotify

import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceException.Kind
import app.cratehop.contract.SourceList
import app.cratehop.contract.Track
import com.dokar.quickjs.QuickJs
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/** The real spotify-reader.js in QuickJS, against the pretend player of test/spotify/fake-player.js. Time is virtual. */
@OptIn(ExperimentalCoroutinesApi::class)
class SpotifyReadingTest {
    private val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/spotify-reader.js").exists() }
    private val reader = File(repo, "src/spotify-reader.js").readText()
    private val player = File(repo, "test/spotify/fake-player.js").readText()
    private val pages = ArrayList<FakePage>()
    private var online = true
    private var login = true
    @After fun free() = pages.forEach { it.js.close() }

    private inner class FakePage(options: String) : Page {
        val js = QuickJs.create(Dispatchers.Unconfined)
        private val setup = "$player\n;$reader\n;globalThis.window=fakePlayer($options);window.__cratehop=SpotifyReader.createPageApi(window);window.boot();0"
        private var ready = false; var evals = 0; var largest = 0
        var dieAt = -1
        override var host: String? = "open.spotify.com"; override var failure: Kind? = null; override var gone = false
        init { pages += this }
        override suspend fun eval(expression: String): String {
            if (gone) throw PageGone()
            if (++evals == dieAt) { gone = true; throw PageGone() }
            if (!ready) { js.evaluate<Any?>(setup); ready = true }
            return js.evaluate<String>("JSON.stringify(($expression)??null)").also { largest = maxOf(largest, it.length) }
        }
        override fun close() { gone = true }
    }
    private fun TestScope.reading(vararg options: String, prepare: (FakePage) -> Unit = {}): SpotifyReading {
        var n = 0
        return SpotifyReading(CoroutineScope(backgroundScope.coroutineContext), { login }, { online }, { testScheduler.currentTime }) { FakePage(options[minOf(n++, options.size - 1)]).also(prepare) }
    }
    private suspend fun fails(kind: Kind, what: suspend () -> Unit): String { try { what() } catch (e: SourceException) { assertEquals(e.message, kind, e.kind); return e.message!! }; fail("should fail with $kind"); return "" }
    private val liked = SourceList(LIKED, "Liked Songs", null, liked = true)
    private fun list(n: Int, name: String = "Gym") = SourceList("spotify:playlist:" + "p$n".padStart(22, '0'), name, null)

    @Test fun fiveThousandSongsWithReplacedRequestCodes() = runTest(timeout = 5.minutes) {
        val seen = ArrayList<Pair<Int, Int?>>()
        val r = reading("{liked:5000}").tracks(liked.copy(count = 5000)) { a, b -> seen += a to b }
        assertEquals(5000, r.tracks.size); assertEquals(5000, r.tracks.map { it.uri }.toSet().size); assertTrue(r.complete); assertEquals(5000, r.list.count)
        assertEquals(Track("spotify:track:" + "t9".padStart(22, '0'), "Söng \"9\"", listOf("Artist 9"), "Album 9", 180009, explicit = true, addedAt = "2026-01-01T00:00:00Z", artistIds = listOf("a9".padStart(22, '0'))), r.tracks[9])
        assertEquals(5000 to 5000, seen.last()); assertEquals(seen.sortedBy { it.first }, seen); assertTrue(seen.size > 50)
        assertTrue("largest reply ${pages[0].largest}", pages[0].largest < 80_000); assertEquals(1, pages.size)
        println("5,000 songs: ${testScheduler.currentTime / 1000} s of waiting, ${pages[0].evals} calls, largest reply ${pages[0].largest} characters")
    }

    @Test fun listsPutLikedSongsFirst() = runTest {
        val l = reading("{liked:7,playlists:[{n:1,size:12,name:'Gym'},{n:2,size:3,name:'Theirs',owner:'x'},{n:3,size:4,name:'In a folder',hidden:true},{n:4,size:0,name:' '}]}").lists()
        assertEquals(listOf("Liked Songs", "Gym", "Theirs", "Untitled playlist", "In a folder"), l.map { it.name }); assertEquals(listOf(7, 12, 3, 0, 4), l.map { it.count })
        assertEquals(listOf(true, true, false, true, true), l.map { it.ownedByMe }); assertEquals(listOf(true, false, false, false, false), l.map { it.liked })
    }

    @Test fun countsAreOptional() = runTest { assertEquals(listOf(7, null), reading("{liked:7,noRootlist:true,playlists:[{n:1,size:12,name:'Gym'}]}").lists().map { it.count }) }

    @Test fun podcastsLocalAndRemovedSongsAreNamed() = runTest {
        val r = reading("{playlists:[{n:1,size:150,name:'Gym',odd:true}]}").tracks(list(1)) { _, _ -> }
        assertEquals(150, r.tracks.size); assertEquals(listOf("My tape - Me (file on a device)", "A podcast (podcast)", "(removed song)"), r.skipped); assertTrue(r.complete)
    }

    @Test fun fewerRowsThanAnnouncedIsIncomplete() = runTest {
        val short = "{liked:100,on:(op,v)=>op==='fetchLibraryTracks'&&v.offset>=50?fakeReply(200,{data:{me:{library:{tracks:{totalCount:100,items:[]}}}}}):undefined}"
        reading(short).tracks(liked) { _, _ -> }.let { assertEquals(50, it.tracks.size); assertFalse(it.complete) }
        assertFalse(reading("{liked:90}").tracks(liked.copy(count = 100)) { _, _ -> }.complete)
        assertTrue(reading("{liked:0}").tracks(liked.copy(count = 0)) { _, _ -> }.complete)
    }

    @Test fun expiredTokenReloadsThePageOnce() = runTest {
        val expired = "{liked:300,on:(op,v)=>v.offset>=100?fakeReply(401,{}):undefined}"
        assertEquals(300, reading(expired, "{liked:300}").tracks(liked) { _, _ -> }.tracks.size); assertEquals(2, pages.size)
        fails(Kind.SIGNED_OUT) { reading(expired).tracks(liked) { _, _ -> } }
    }

    @Test fun aKilledPageIsReplacedOnce() = runTest {
        assertEquals(300, reading("{liked:300}") { if (pages.size == 1) it.dieAt = 6 }.tracks(liked) { _, _ -> }.tracks.size)
        fails(Kind.BUSY) { reading("{liked:300}") { it.dieAt = 6 }.tracks(liked) { _, _ -> } }
    }

    @Test fun guestsAndMissingLoginsAreSignedOut() = runTest {
        fails(Kind.SIGNED_OUT) { reading("{anonymous:true}").lists() }
        fails(Kind.SIGNED_OUT) { reading("{noToken:true}") { it.host = "accounts.spotify.com" }.lists() }
        val before = pages.size; login = false; fails(Kind.SIGNED_OUT) { reading("{}").lists() }; assertEquals(before, pages.size)
    }

    @Test fun troubleIsExplained() = runTest {
        assertTrue("break" in fails(Kind.BUSY) { reading("{on:()=>fakeReply(429,'',{'retry-after':'3600'})}").lists() })
        fails(Kind.BUSY) { reading("{on:()=>fakeReply(503,'')}").lists() }
        fails(Kind.BUSY) { reading("{noToken:true}").lists() }                                   // page there, no token
        fails(Kind.BUSY) { reading("{on:()=>new Promise(()=>{})}").lists() }                     // a request that never ends
        assertTrue("Exportify" in fails(Kind.CHANGED) { reading("{on:()=>fakeReply(200,{errors:[{message:'PersistedQueryNotFound'}]})}").lists() })
        fails(Kind.CHANGED) { reading("{on:()=>fakeReply(200,{data:{something:'else'}})}").tracks(liked) { _, _ -> } }
        fails(Kind.UNREADABLE) { reading("{}").tracks(list(9)) { _, _ -> } }
        fails(Kind.OFFLINE) { reading("{on:()=>Promise.reject(new Error('Failed to fetch'))}").lists() }
        fails(Kind.OFFLINE) { reading("{}") { it.failure = Kind.OFFLINE }.lists() }
        fails(Kind.UNREADABLE) { reading("{}").tracks(SourceList("elsewhere", "File", 1)) { _, _ -> } }
        online = false; val before = pages.size; fails(Kind.OFFLINE) { reading("{}").lists() }; assertEquals(before, pages.size)
    }

    @Test fun shortRateLimitsAreWaitedOut() = runTest {
        assertEquals(60, reading("{liked:60,on:(op,v,n)=>n===3?fakeReply(429,'',{'retry-after':'20'}):undefined}").tracks(liked) { _, _ -> }.tracks.size); assertTrue(testScheduler.currentTime >= 20_000)
    }

    @Test fun aChangedProfileRequestDoesNotLockAnyoneOut() = runTest {
        assertEquals(Profile("me", "Test Person"), reading("{}").profile())
        assertEquals(Profile(null, null), reading("{on:(op)=>op==='profileAttributes'?fakeReply(400,''):undefined}").profile())
    }

    @Test fun oneUnavailablePlaylistKeepsThePageAndIdleClosesIt() = runTest {
        val r = reading("{playlists:[{n:1,size:5,name:'Gym'}]}")
        fails(Kind.UNREADABLE) { r.tracks(list(9)) { _, _ -> } }
        assertEquals(5, r.tracks(list(1)) { _, _ -> }.tracks.size); assertEquals(1, pages.size)
        assertFalse(pages[0].gone); advanceTimeBy(61_000); assertTrue(pages[0].gone)
        assertEquals(5, r.tracks(list(1)) { _, _ -> }.tracks.size); assertEquals(2, pages.size)
    }

    @Test fun cancellingClosesThePage() = runTest {
        val r = reading("{liked:5000}"); val job = async { r.tracks(liked) { _, _ -> } }
        delay(3_000); job.cancel(); try { job.await(); fail() } catch (_: CancellationException) {}
        assertTrue(pages[0].gone); assertEquals(5000, r.tracks(liked) { _, _ -> }.tracks.size)
    }

    @Test fun signingOutStopsARunningRead() = runTest {
        val r = reading("{liked:5000}"); val job = async { runCatching { r.tracks(liked) { _, _ -> } } }
        delay(3_000); login = false; r.close()
        assertEquals(Kind.SIGNED_OUT, (job.await().exceptionOrNull() as SourceException).kind); assertEquals(1, pages.size)
    }

    @Test fun newSongsSinceLastTime() {
        val t = listOf("a", "b", "c", "b", "d").map { Track(it, it, emptyList()) }
        assertEquals(listOf("b", "d"), newSince(setOf("a", "c"), t).map { it.uri }); assertEquals(emptyList<Track>(), newSince(setOf("a", "b", "c", "d"), t))
    }
}
