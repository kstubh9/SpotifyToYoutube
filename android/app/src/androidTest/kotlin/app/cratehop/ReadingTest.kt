package app.cratehop

import app.cratehop.Rig.onPhone
import app.cratehop.Rig.say
import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceList
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spotify through the hidden page. No screen of the app is open while it reads. */
class ReadingTest {
    private val liked = SourceList("spotify:collection:tracks", "Liked Songs", null, liked = true)
    private suspend fun <T> timed(what: String, f: suspend () -> T): T { val t = System.currentTimeMillis(); return f().also { say("$what ${System.currentTimeMillis() - t} ms") } }

    @Test fun listsAndSongs() = onPhone {
        Rig.ready()
        val all = timed("lists, page opened for it") { Rig.spotify.lists() }
        assertEquals(listOf("Liked Songs" to 20, "Gym" to 12, "Road trip" to 30, "Shared mix" to 5), all.map { it.name to it.count }); assertEquals(listOf(true, true, true, false), all.map { it.ownedByMe })
        val gym = timed("15 rows") { Rig.spotify.tracks(all[1]) }
        assertEquals(12, gym.tracks.size); assertEquals(3, gym.skipped.size); assertTrue(gym.complete); assertEquals("Söng \"0\"", gym.tracks[0].title)
    }
    @Test fun fiveThousandSongs() = onPhone(300) {
        Rig.ready("liked=5000"); var last = 0
        val r = timed("5,000 liked songs") { Rig.spotify.tracks(liked) { n, _ -> assertTrue(n >= last); last = n } }
        assertEquals(5000, r.tracks.size); assertEquals(5000, r.tracks.map { it.uri }.toSet().size); assertTrue(r.complete)
    }
    @Test fun aRefusalIsWaitedOut() = onPhone {
        Rig.ready("liked=120"); Rig.spotify.lists(); Rig.fault("pathfinder", "429", 2)
        assertEquals(120, timed("120 songs with two refusals") { Rig.spotify.tracks(liked) }.tracks.size)
    }
    @Test fun aKilledPageIsOpenedAgain() = onPhone(180) { coroutineScope {
        Rig.ready("liked=2000"); var read = 0
        val r = async { Rig.spotify.tracks(liked) { n, _ -> read = n } }
        while (read < 200) delay(50); Rig.killRenderer()
        assertEquals(2000, timed("2,000 songs after the page was killed at $read") { r.await() }.tracks.size)
    } }
    @Test fun signedOutIsSaid() = onPhone {
        Rig.ready(); Rig.spotify.signOut(); val e = runCatching { Rig.spotify.lists() }.exceptionOrNull()
        assertEquals(SourceException.Kind.SIGNED_OUT, (e as SourceException).kind)
        Rig.ready(); Rig.fake("/session?spotify=out"); val x = runCatching { Rig.spotify.lists() }.exceptionOrNull()
        assertEquals(SourceException.Kind.SIGNED_OUT, (x as SourceException).kind)
    }
}
