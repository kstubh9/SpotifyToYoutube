package app.cratehop.matches

import app.cratehop.contract.*
import app.cratehop.engine.*
import app.cratehop.engine.FakeSpotify.Companion.pl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], application = android.app.Application::class)
class ApprovalTest {
    private val phones = ArrayList<Phone>(); private val road = pl('r'); private val all = setOf("v1", "v2", "v3", "d4", "e5")
    @After fun close() { phones.forEach { assertEquals(emptyList<String>(), it.music.violations); it.close() } }
    /** Song 4 and 5 wait for the person: d4 and d5 are suggested, e4 and e5 are the others. */
    private fun phone() = Phone().also { p -> phones += p; p.music.doubtful = setOf(4, 5); p.spotify.put(road, "Road Trip", (1..5).toList()); runBlocking { p.transfer() }; assertEquals(2, p.app.doubts.value.size) }
    private val Phone.vids get() = music.ids(music.byTitle("Road Trip").single())
    private suspend fun Phone.approveAll() { for (d in app.doubts.value) app.approve(d.id, if (d.track.title.endsWith("4")) d.suggestion else d.others[0])
        val s = CoroutineScope(Dispatchers.Default).launch { app.settle() }; while (s.isActive) { if (killer.dead) { s.cancel(); throw Dead() }; delay(1) } }

    @Test fun killedAnywhereBetweenChoiceAndAdd() = runBlocking {
        val probe = phone(); probe.boot(1_000_000); probe.approveAll(); probe.finish(); val steps = probe.killer.step; assertEquals(all, probe.vids.toSet())
        for (at in 1..steps) { val p = phone(); p.boot(at); try { p.approveAll(); p.finish() } catch (e: Dead) { /* as planned */ }
            p.boot(); val waiting = p.app.doubts.value.size; p.finish(); assertEquals("killed at $at: chosen or still asked, never lost", 5, p.vids.size + waiting)
            p.approveAll(); p.finish(); assertEquals("killed at $at", all, p.vids.toSet()); assertEquals("killed at $at", 5, p.vids.size); assertTrue(p.app.doubts.value.isEmpty()); phones.remove(p); assertEquals(emptyList<String>(), p.music.violations); p.close() }
        println("approval killed at $steps steps")
    }
    @Test fun everyFaultWhileAdding() = runBlocking {
        val probe = phone(); probe.approveAll(); val first = probe.music.n; probe.finish(); val last = probe.music.n
        for (f in listOf("lost before", "lost after", "late", "twice", "not sent", "500", "429", "401", "409")) for (at in first until last) { val p = phone(); p.approveAll(); p.music.fault = { _, n -> if (n == at) f else null }; p.finish(); p.clock.skip(120_000)
            assertEquals("$f at $at", all, p.vids.toSet()); assertEquals("$f at $at", 5, p.vids.size); phones.remove(p); assertEquals(emptyList<String>(), p.music.violations); p.close() }
    }
    @Test fun aChoiceMadeWhileTheLastOneIsStarting() = runBlocking {
        val p = phone(); val (a, b) = p.app.doubts.value; p.app.approve(a.id, a.suggestion); p.app.settle(); var once = true
        p.music.checking = { if (once) { once = false; p.app.approve(b.id, b.suggestion); while (p.app.doubts.value.isNotEmpty()) delay(2) } }
        p.finish(); assertEquals(setOf("v1", "v2", "v3", "d4", "d5"), p.vids.toSet()); assertEquals(5, p.vids.size)
    }
    @Test fun approvedTwiceIsAddedOnce() = runBlocking {
        val p = phone(); val d = p.app.doubts.value[0]; repeat(2) { p.app.approve(d.id, d.suggestion) }; p.app.settle(); p.finish(); p.app.approve(d.id, d.suggestion); p.app.settle(); p.finish(); assertEquals(1, p.vids.count { it == d.suggestion.videoId }); assertEquals(4, p.vids.size)
    }
    @Test fun aDeclinedSongIsNotAskedAgain() = runBlocking {
        val p = phone(); val (a, b) = p.app.doubts.value; p.app.reject(a.id, true); p.app.reject(b.id, false); p.app.settle(); assertTrue(p.app.doubts.value.isEmpty())
        repeat(3) { p.clock.skip(40L * 86_400_000); p.boot(); p.transfer(); p.app.sync(); p.finish(); assertEquals("round $it", emptyList<Doubt>(), p.app.doubts.value); assertEquals(3, p.vids.size) }
        p.spotify.put(pl('n'), "Night", (3..5).toList()); p.transfer(); assertEquals("the same suggestion is not repeated for another playlist", emptyList<Doubt>(), p.app.doubts.value); assertTrue(p.app.missing.value.any { it.track.title == b.track.title })
    }
}
