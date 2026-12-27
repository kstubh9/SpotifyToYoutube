package app.cratehop.engine

import app.cratehop.contract.*
import app.cratehop.engine.FakeSpotify.Companion.pl
import app.cratehop.matches.VersionSwaps
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exchanging versions is the only other place that removes something. Songs 3, 4 and 5 went in as uploads u3, u4, u5; o3, o4 and o5 are official. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], application = android.app.Application::class)
class SwapStormTest {
    private val storms = (System.getenv("STORMS") ?: "120").toInt(); private val from = (System.getenv("STORM") ?: "1").toInt()
    private val faults = listOf("lost before", "lost after", "500 after", "late", "twice", "not sent", "500", "429")
    private suspend fun ready() = Handset(swaps = true).also { h -> val m = h.music
        m.finds = { n -> if (n in 3..5) listOf("u$n") else null }; h.list(pl('r'), "Road Trip", 1..6); h.transfer()
        for (n in 3..5) { m.kinds["u$n"] = Triple("Tune Number $n", "Band $n", "UGC"); m.kinds["o$n"] = Triple("Tune Number $n", "Band $n", "ATV") }
        m.finds = { n -> if (n in 3..5) listOf("u$n", "o$n") else null }
        h.app.findBetterVersions(); while (h.app.swaps.value == null || h.background.awake) delay(1); assertEquals(h.app.swaps.value.toString(), 3, h.app.swaps.value!!.size); m.undoing = true }
    private fun Handset.trip() = music.titled("Road Trip").single()
    private suspend fun Handset.swap(n: Int) { val b = background.begins; app.swap(app.swaps.value!!.single { it.now.videoId == "u$n" }.id); while (background.begins == b) delay(1); app.settle() }
    private val swapped = listOf("v1", "v2", "v6", "u4", "u5", "o3").sorted(); private val before = listOf("v1", "v2", "u3", "u4", "u5", "v6").sorted()

    @Test fun theOfficialSongAddedByHandAfterALostAnswerStays() = runBlocking {
        for (order in 0..2) { val h = ready(); val m = h.music; val s = h.trip(); var done = false
            m.fault = { ep, _ -> if (ep == "browse/edit_playlist" && !done) { done = true; m.edit(s) { it + m.song("o3") }; "lost before" } else null }
            h.swap(3); h.finish(); assertEquals(swapped, m.videos(s).sorted()); val swap = h.app.runs.value.single { it.kind == Run.Kind.SWAP }.id; val first = h.app.runs.value.last().id
            when (order) { 0 -> { h.undo(swap); assertEquals((before + "o3").sorted(), m.videos(s).sorted()) }; 1 -> { h.undo(first); assertEquals(listOf("o3"), m.videos(s)); assertTrue(h.app.status.value.toString(), h.app.status.value.detail!!.startsWith("1 song stayed")) }
                2 -> { h.undo(swap); m.undoing = true; h.undo(first); assertEquals(listOf("o3"), m.videos(s)) } }
            assertEquals(emptyList<String>(), m.wrongs); h.close() }
    }
    @Test fun whenTheNewVersionDoesNotStayTheOldOneComesBack() = runBlocking {
        for (kill in listOf(-1) + (1..90 step 4)) { val h = ready(); val m = h.music; val s = h.trip(); h.swap(3); var out = 0
            m.fault = { ep, _ -> if (s.songs.none { it.video == "u3" } && s.songs.any { it.video == "o3" }) { m.edit(s) { l -> l.filter { it.video != "o3" } }; out++ }; null }     // YouTube drops it as soon as the old one is gone
            if (kill > 0) { h.boot(kill); try { h.finish() } catch (e: Dead) { }; h.boot() }
            h.finish(); assertEquals("killed at $kill", before, m.videos(s).sorted()); assertTrue(out > 0); assertTrue(h.app.swaps.value!!.none { it.now.videoId == "u3" }); assertFalse(h.app.runs.value.any { it.kind == Run.Kind.SWAP && it.undoable })
            h.undo(h.app.runs.value.last().id); assertEquals(0, m.shelves.size); assertEquals(emptyList<String>(), m.wrongs); h.close() }
    }
    @Test fun whenNeitherStaysItIsOnTheMissingList() = runBlocking {
        val h = ready(); val m = h.music; val s = h.trip(); h.swap(3); m.fault = { _, _ -> if (s.songs.none { it.video == "u3" }) { m.edit(s) { l -> l.filter { it.video != "o3" } }; m.refused = setOf("u3") }; null }
        h.finish(); assertEquals(before - "u3", m.videos(s).sorted()); assertEquals("Tune Number 3", h.app.missing.value.single().track.title); assertFalse(h.app.hasWork()); h.close()
    }
    @Test fun undoingOnlySomeSwaps() = runBlocking {
        val h = ready(); val m = h.music; val s = h.trip(); for (n in 3..5) h.swap(n); h.finish(); assertEquals(listOf("o3", "o4", "o5", "v1", "v2", "v6"), m.videos(s).sorted()); val r = h.app.runs.value.single { it.kind == Run.Kind.SWAP }
        h.app.undo(r.id, r.rows[0].key); h.app.undo(r.id, r.rows[2].key); h.app.settle(); m.undoing = true; h.finish(); assertEquals(listOf("o4", "u3", "u5", "v1", "v2", "v6"), m.videos(s).sorted()); assertEquals(emptyList<String>(), m.wrongs); h.close()
    }

    @Test fun swapsInAStorm() = runBlocking {
        val bad = ArrayList<String>(); var kills = 0
        for (seed in from until from + storms) { val r = Random(seed); val h = ready(); val m = h.music; val s = h.trip(); var step = "swap"
            try {
                val stale = r.nextInt(2) == 0; m.lag = { if (stale && r.nextInt(3) == 0) r.nextLong(20_000) else 0 }; val hand = HashSet<String>(); var renumbered = false; val person = r.nextInt(3) > 0
                m.fault = { ep, _ ->
                    // Between our last read and the delete itself nobody can look any more, so the person rests in that moment.
                    if (person && ep != "playlist/delete" && s.id in m.shelves && r.nextInt(10) == 0) when (r.nextInt(5)) {
                        0 -> "o${r.nextInt(3, 6)}".let { v -> if (s.songs.none { it.video == v }) { m.edit(s) { it + m.song(v) }; hand += v } }
                        1 -> "v${r.nextInt(500, 520)}".let { v -> if (s.songs.none { it.video == v }) { m.edit(s) { it + m.song(v) }; hand += v } }
                        2 -> if (r.nextInt(4) == 0) { m.edit(s) { l -> l.map { it.copy(set = "R" + it.set) } }; renumbered = true }
                        else -> s.songs.randomOrNull(r)?.let { x -> m.edit(s) { l -> (l - x).toMutableList().also { it.add(r.nextInt(l.size), x) } } }
                    }
                    if (r.nextInt(8) == 0) faults.random(r) else null
                }
                suspend fun through() { repeat(60) { h.boot(if (r.nextInt(3) > 0) 1 + r.nextInt(80) else -1)
                    try { h.app.resume(); h.app.settle(); repeat(30) { when (val o = h.app.drive()) { is Outcome.Waiting -> h.clock.skip((o.until - h.clock.t).coerceAtLeast(0) + 1); is Outcome.Idle -> return; else -> { h.app.resume(); h.app.settle() } } } } catch (e: Dead) { kills++; h.clock.skip(3000) } }; error("never finished ${h.app.status.value}") }
                fun look(what: String) { step = what; val v = m.videos(s); assertEquals("$v", v.distinct(), v); for (n in 3..5) assertTrue("$n is in no version: $v", v.any { it == "u$n" || it == "o$n" }); assertTrue("$v", v.containsAll(listOf("v1", "v2", "v6") + hand)); assertEquals(emptyList<String>(), m.wrongs) }
                for (n in 3..5) h.swap(n); through(); h.boot(); look("swap"); if (!person) assertEquals(listOf("o3", "o4", "o5", "v1", "v2", "v6"), m.videos(s).sorted())
                val runs = h.app.runs.value; val swap = runs.firstOrNull { it.kind == Run.Kind.SWAP && it.undoable }; val transfer = runs.last()
                if (r.nextBoolean() && swap != null) { h.app.undo(swap.id, null); h.app.settle(); through(); h.boot(); look("undo of the swap") }
                step = "undo of the transfer"; h.app.undo(transfer.id, null); h.app.settle(); through(); h.boot(); val left = m.shelves[s.id]?.songs.orEmpty(); assertTrue("$hand $left ${m.wrongs}", hand.all { v -> left.any { it.video == v } }); assertEquals(emptyList<String>(), m.wrongs)
                // What stays is the person's, or could be: a single song whose answer got lost.
                if (!renumbered) assertTrue("ours stayed: $left", left.filter { it.ours }.all { it.video.first() in "uo" })
            } catch (e: Throwable) { if (storms == 1) h.app.db.runs().forEach { x -> println("$x"); h.app.db.journal(x.id).takeLast(70).forEach { println(it.take(300)) } }; bad += "storm $seed, $step: ${e.message?.take(400) ?: e.stackTraceToString().take(600)}" } finally { h.close() }
        }
        println("$storms swap storms, $kills kills"); if (bad.isNotEmpty()) fail("${bad.size} of $storms\n" + bad.take(25).joinToString("\n"))
    }
}
