package app.cratehop.matches

import app.cratehop.contract.*
import app.cratehop.engine.*
import app.cratehop.engine.FakeSpotify.Companion.pl
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], application = android.app.Application::class)
class VersionSwapsTest {
    private val phones = ArrayList<Phone>()
    @After fun close() { phones.forEach { it.close() } }
    private val road = pl('r'); private val gym = pl('g')
    private val bad = mapOf(3 to "u3", 4 to "l4", 5 to "w5"); private val good = mapOf(3 to "o3", 4 to "o4")

    /**
     * Road Trip has songs 1..5. At the time of the transfer YouTube only had an upload of 3, a lyric video of 4 and a video of 5; the official 3 and 4 came later, 5 only as a remix.
     * The person has an upload of 3 of their own in Jazz and in Gym, where Cratehop adds song 4 next to it.
     */
    private fun phone(gymToo: Boolean = false, look: Boolean = true) = Phone().also { p -> phones += p; val m = p.music
        for ((n, v) in bad) m.known[v] = FakeMusic.Known("Song Number $n" + if (n == 4) " (Lyric Video)" else "", "Artist $n", "OMV")
        for ((n, v) in good) m.known[v] = FakeMusic.Known("Song Number $n", "Artist $n", "ATV"); m.known["r5"] = FakeMusic.Known("Song Number 5 (Night Remix)", "Artist 5", "ATV")
        m.finds = { n -> bad[n]?.let { listOf(it) } }
        m.put("PLjazz", "Sunday Jazz", 900); m.lists["PLjazz"]!!.items += m.item("u3", 3); m.put("PLgym", "Gym", 7, 8, 9); m.lists["PLgym"]!!.items += m.item("u3", 3)
        p.spotify.put(road, "Road Trip", (1..5).toList()); if (gymToo) p.spotify.put(gym, "Gym", listOf(7, 8, 9, 3, 4))
        runBlocking { assertEquals(Phase.DONE, p.transfer().phase); m.known["u3"] = FakeMusic.Known("Song Number 3", "Artist 3", "UGC"); m.finds = { n -> when (n) { 3 -> listOf("u3", "o3"); 4 -> listOf("l4", "o4"); 5 -> listOf("w5", "r5"); else -> null } }; if (look) p.look(); guard(p) }
    }
    private val Phone.trip get() = music.byTitle("Road Trip").single()
    private fun Phone.vids(l: Listed = trip) = music.ids(l)
    private suspend fun Phone.look(): List<Swap> { app.findBetterVersions(); return withTimeout(20_000) { app.swaps.first { it != null }!!.also { while (background.awake) delay(1) } } }
    private suspend fun Phone.swap(id: String) { val n = background.begins; app.swap(id); withTimeout(20_000) { while (background.begins == n) delay(2) } }
    private fun Phone.id(n: Int) = app.swaps.value!!.single { it.now.videoId == bad[n] }.id
    private val Phone.swapRun get() = app.runs.value.first { it.kind == Run.Kind.SWAP }
    /** Every set id our journals ever claimed. */
    private fun Phone.owned() = app.db.runs().flatMap { r -> app.db.journal(r.id).map { Json.parseToJsonElement(it).jsonObject }.filter { it["type"]!!.jsonPrimitive.content in setOf("addDone", "claim", "swapIn", "swapAnswer") }
        .flatMap { o -> o["own"]?.jsonArray?.map { it.jsonArray[1].jsonPrimitive.content } ?: listOfNotNull(o["set"]?.jsonPrimitive?.contentOrNull) } }.toSet()

    /** After every single change: nothing leaves that is not in our journal, nothing the person had is touched, and song 3 and 4 are always there in some version. */
    private fun guard(p: Phone) { val m = p.music; val mine = m.lists.filterKeys { it == "PLjazz" || it == "PLgym" }.mapValues { (_, l) -> l.items.filter { it.videoId in setOf("v900", "u3", "v7", "v8", "v9") } }; m.mayRemove = true; val problems = m.violations
        m.changed = { l, gone ->
            if (p.killer.dead) problems += "a change after the end"
            val own = Db(p); for (g in gone) if (g.set !in own) problems += "removed ${g.videoId} ${g.set} which is not ours"
            if (gone.size > 1 && !undoing) problems += "removed several at once"
            for ((id, items) in mine) if (!m.lists[id]!!.items.containsAll(items)) problems += "a song of the person is gone from $id"
            if (l.title == "Road Trip" && !undoing) for (n in 3..4) if (m.ids(l).none { it == bad[n] || it == good[n] }) problems += "song $n is in no version there"
            for (v in good.values) if (m.ids(l).count { it == v } > 1) problems += "$v is there twice"
        } }
    private var undoing = false
    /** The app died before YouTube's answer: the new song may just as well be the person's own, so undo leaves it alone. */
    private fun Phone.sure() = trip.items.filter { it.videoId != "o3" || it.set in owned() }.map { it.videoId }
    private fun Db(p: Phone) = p.app.db.step.let { s -> p.app.db.step = {}; try { p.owned() } finally { p.app.db.step = s } }
    private fun fine(p: Phone, what: String = "") = assertEquals(what, emptyList<String>(), p.music.violations.toList())
    private val swapped = setOf("v1", "v2", "o3", "l4", "w5"); private val before = listOf("v1", "v2", "u3", "l4", "w5")

    @Test fun offersOnlyTheSameRecordingForSongsWeAdded() = runBlocking {
        val p = phone(gymToo = true, look = false); val n = p.music.n; val lists = p.music.snapshot(); assertNull(p.app.swaps.value)
        val s = p.look(); assertEquals(lists, p.music.snapshot()); assertEquals(s.toString(), setOf("u3" to "o3", "l4" to "o4"), s.map { it.now.videoId to it.better.videoId }.toSet())
        assertEquals("the upload in Gym is the person's own", listOf("Gym" to "l4", "Road Trip" to "l4", "Road Trip" to "u3"), s.map { it.playlist to it.now.videoId }.sortedBy { it.first + it.second })
        assertTrue(s.all { it.better.official }); assertTrue(s.single { it.now.videoId == "u3" }.why.contains("upload")); assertTrue(s.first { it.now.videoId == "l4" }.why.contains("lyric video"))
        assertTrue("${p.music.n - n} requests", p.music.n - n <= 2 + 3 * 2 + 1)
        p.boot(); assertEquals("kept over a restart", s, p.app.swaps.value); val m = p.music.calls["search"]; p.app.skipSwap(s[0].id); p.app.settle(); p.boot(); assertEquals(2, p.app.swaps.value!!.size)
        p.app.findBetterVersions(); val reads = p.music.n; withTimeout(20_000) { while (p.music.n < reads + 2) delay(5) }; delay(300); assertEquals(2, p.app.swaps.value!!.size); assertEquals("nothing is searched twice", m, p.music.calls["search"]); assertEquals(lists, p.music.snapshot())
    }
    @Test fun swapsAddsFirstAndCanBeReversed() = runBlocking {
        val p = phone(); val order = ArrayList<String>(); val old = p.music.changed; p.music.changed = { l, g -> old(l, g); order += if (g.isEmpty()) "add" else "remove" }
        p.swap(p.id(3)); p.app.db.runs().last().let { assertEquals("SWAP", it.kind) }; assertEquals("Swapped 1 song", p.finish().headline)
        assertEquals(swapped, p.vids().toSet()); assertEquals(5, p.vids().size); assertEquals(listOf("add", "remove"), order); assertEquals(listOf("l4"), p.app.swaps.value!!.map { it.now.videoId }); assertFalse(p.app.notice.value!!.failed)
        val r = p.swapRun; assertTrue(r.undoable); assertEquals("Song Number 3 in Road Trip", r.rows.single().title); assertEquals(1, r.rows.single().added)
        assertEquals("the next transfer knows it", 0, p.prepare().songsToAdd); p.app.stopForGood(); p.app.settle()
        p.undo(r.id, r.rows.single().key); p.music.mayRemove = true; assertEquals(before.toSet(), p.vids().toSet()); assertEquals(5, p.vids().size); assertTrue(p.swapRun.rows.single().undone); assertEquals(listOf("add", "remove", "add", "remove"), order)
        assertEquals(0, p.prepare().songsToAdd); undoing = true; p.undo(p.app.runs.value.last().id); assertEquals("undoing the transfer still takes everything", 0, p.music.byTitle("Road Trip").size); fine(p)
    }
    @Test fun severalSwapsShareARunAndUndoOfTheTransferTakesThemAlong() = runBlocking {
        val p = phone(); val a = p.id(3); val b = p.id(4); p.swap(a); p.swap(b); p.app.swap(b); delay(100); p.finish(); assertEquals(1, p.app.runs.value.count { it.kind == Run.Kind.SWAP }); assertEquals(2, p.swapRun.rows.size); assertEquals(listOf("v1", "v2", "w5", "o3", "o4"), p.vids()); assertEquals(emptyList<Swap>(), p.app.swaps.value)
        undoing = true; p.undo(p.app.runs.value.last().id); p.music.mayRemove = true; assertEquals(0, p.music.byTitle("Road Trip").size); assertFalse("nothing left to reverse", p.swapRun.undoable); assertEquals(2, p.music.lists.size); fine(p)
    }
    @Test fun theOfficialVersionIsAlreadyThere() = runBlocking {
        val p = phone(look = false); val own = p.music.item("o3", 3); p.trip.items += own; p.look(); assertTrue(p.app.swaps.value!!.first { it.now.videoId == "u3" }.why.contains("already in this playlist"))
        p.swap(p.id(3)); p.finish(); assertEquals(1, p.vids().count { it == "o3" }); assertFalse("u3" in p.vids())
        p.undo(p.swapRun.id); p.music.mayRemove = true; assertTrue("the person's own copy stays", own in p.trip.items); assertTrue("u3" in p.vids()); fine(p)
    }
    @Test fun whatThePersonDidMeanwhileCounts() = runBlocking {
        val p = phone(); p.swap(p.id(3)); p.music.changed = { _, _ -> }; p.trip.items.removeAll { it.videoId == "u3" }; val n = p.trip.items.toList(); assertEquals("Nothing was swapped", p.finish().headline); assertEquals(n, p.trip.items); assertTrue(p.app.notice.value!!.failed)
        p.swap(p.id(4)); p.music.lists.remove(p.trip.id); assertEquals(Phase.DONE, p.finish().phase); assertEquals(0, p.music.byTitle("Road Trip").size); assertTrue(p.app.swaps.value!!.isEmpty())
        val q = phone(); q.swap(q.id(3)); q.finish(); q.music.changed = { _, _ -> }; q.trip.items.removeAll { it.videoId == "o3" }; q.undo(q.swapRun.id); assertEquals("a song taken out by hand does not come back", listOf("v1", "v2", "l4", "w5"), q.vids())
    }
    @Test fun aRefusedSongLeavesTheOldOne() = runBlocking {
        val p = phone(); p.music.refused = setOf("o3"); p.swap(p.id(3)); p.finish(); assertEquals(before, p.vids()); assertTrue(p.app.notice.value!!.failed); assertEquals(2, p.app.swaps.value!!.size); assertTrue(p.swapRun.rows.isEmpty())
        p.music.refused = emptySet(); p.swap(p.id(3)); p.finish(); assertEquals(swapped, p.vids().toSet()); fine(p)
    }
    @Test fun anotherAccountIsNeverTouched() = runBlocking {
        val p = phone(); p.swap(p.id(3)); p.music.signedIn = "somebody else"; val n = p.music.snapshot(); assertEquals(Outcome.NeedsPerson, p.app.drive()); assertEquals(Need.WRONG_ACCOUNT, p.app.status.value.needs); assertEquals(n, p.music.snapshot())
        p.music.signedIn = "me"; p.app.resume(); p.app.settle(); p.finish(); assertEquals(swapped, p.vids().toSet())
    }
    @Test fun restoreBringsTheBetterVersion() = runBlocking {
        val p = phone(); p.spotify.put(road, "Road Trip", (1..6).toList()); p.app.sync(); p.finish(); val later = p.app.runs.value.first { it.kind == Run.Kind.SYNC }.id
        p.swap(p.id(3)); p.finish(); p.app.restore(later); p.app.settle(); p.finish(); assertEquals("nothing is missing, only exchanged", swapped + "v6", p.vids().toSet()); assertEquals(6, p.vids().size)
        val s = p.undo(later); assertEquals("Undone", s.headline); p.music.mayRemove = true; assertEquals(swapped, p.vids().toSet())
        p.music.changed = { _, _ -> }; p.trip.items.removeAll { it.videoId == "o3" }; p.app.restore(later); p.app.settle(); p.finish(); assertTrue("o3" in p.vids()); assertFalse("u3" in p.vids())
        p.app.findBetterVersions(); delay(500); assertTrue("restored songs were the person's", p.app.swaps.value!!.none { it.now.videoId == "o3" })
    }

    @Test fun lookKilledAtEveryStep() = runBlocking {
        val probe = phone(look = false); probe.boot(1_000_000); probe.look(); delay(100); val steps = probe.killer.step; assertTrue("$steps steps", steps > 12)
        val p = phone(look = false); val n = p.music.snapshot()
        for (at in 1..steps) { val q = if (at % 6 == 0) phone(look = false) else p; q.boot(at); q.app.findBetterVersions(); withTimeout(20_000) { while (!q.killer.dead && q.app.swaps.value == null) delay(2) }; q.boot(); assertTrue(q.app.swaps.value.let { it == null || it.size == 2 }) }
        p.look(); assertEquals(2, p.app.swaps.value!!.size); assertEquals(n, p.music.snapshot()); println("look killed at $steps steps")
    }
    @Test fun lookWithEveryFault() = runBlocking {
        val probe = phone(look = false); val first = probe.music.n; probe.look(); val last = probe.music.n
        for (f in FAULTS) { val p = phone(look = false); val lists = p.music.snapshot(); for (k in first until last) { val at = p.music.n + k - first; p.music.fault = { _, n -> if (n == at) f else null }; p.app.notice.value?.let { p.app.seen(it.id) }
            p.app.findBetterVersions(); withTimeout(20_000) { while (p.app.swaps.value == null && p.app.notice.value == null) delay(2) }; if (p.app.swaps.value != null) break; p.clock.skip(16 * 60_000) }
            p.music.fault = { _, _ -> null }; if (p.app.swaps.value == null) p.look(); assertTrue("$f ${p.app.swaps.value}", p.app.swaps.value!!.size <= 2); assertEquals(lists, p.music.snapshot()) }
    }

    @Test fun swapKilledAtEveryStep() = runBlocking {
        val probe = phone(); probe.swap(probe.id(3)); probe.boot(1_000_000); probe.finish(); val steps = probe.killer.step; assertTrue("$steps steps", steps > 40)
        for (at in 1..steps) { val p = phone(); p.swap(p.id(3)); p.boot(at); dies(p, at)
            p.clock.skip(5000); p.boot(); try { p.finish() } catch (e: Throwable) { throw AssertionError("killed at $at: $e", e) }
            assertEquals("killed at $at", swapped, p.vids().toSet()); assertEquals("killed at $at", 5, p.vids().size); fine(p, "killed at $at"); assertEquals(1, p.app.swaps.value!!.size); assertEquals(1, p.swapRun.rows.single().added)
            if (at % 5 == 0) { p.undo(p.swapRun.id); p.music.mayRemove = true; assertEquals("undone after $at", before.toSet(), p.vids().toSet()); assertEquals(5, p.vids().size); undoing = true; p.undo(p.app.runs.value.last().id); assertEquals("transfer undone after $at", 0, p.music.byTitle("Road Trip").size); undoing = false; fine(p, "undo after $at") }
            phones.remove(p); p.close() }
        println("swap killed at $steps steps")
    }
    /** Cut off anywhere, then the person changes their mind: undo of the swap, undo of the transfer, or stop. */
    @Test fun halfASwapCanBeUndoneOrStopped() = runBlocking {
        val probe = phone(); probe.swap(probe.id(3)); probe.boot(1_000_000); probe.finish(); val steps = probe.killer.step
        for (at in 1..steps step 2) for (how in 0..2) { val p = phone(); p.swap(p.id(3)); p.boot(at); dies(p, at); p.boot(); val what = "killed at $at, then $how"
            when (how) {
                0 -> { p.swapRun.let { p.undo(it.id) }; p.music.mayRemove = true; assertEquals(what, before.toSet(), p.sure().toSet()); assertEquals(what, 5, p.sure().size) }
                1 -> { undoing = true; p.undo(p.app.runs.value.last().id); p.music.mayRemove = true; p.finish(); assertEquals("$what ${p.music.lists.values.map { p.vids(it) }}", 0, if (p.music.byTitle("Road Trip").isEmpty()) 0 else p.sure().size); undoing = false }
                2 -> { p.app.stopForGood(); p.app.settle(); p.finish(); assertTrue(what, "u3" in p.vids() || "o3" in p.vids()); p.swapRun.takeIf { it.undoable }?.let { p.undo(it.id); p.music.mayRemove = true; assertEquals(what, before.toSet(), p.sure().toSet()); assertEquals(what, 5, p.sure().size) } }
            }
            fine(p, what); phones.remove(p); p.close() }
    }
    @Test fun undoOfASwapKilledAtEveryStep() = runBlocking {
        suspend fun ready() = phone().also { p -> p.swap(p.id(3)); p.finish(); p.app.undo(p.swapRun.id, null); p.app.settle() }
        val probe = ready(); probe.boot(1_000_000); probe.finish(); val steps = probe.killer.step
        for (at in 1..steps) { val p = ready(); p.boot(at); dies(p, at); p.boot(); p.finish(); assertEquals("killed at $at", before.toSet(), p.vids().toSet()); assertEquals("killed at $at", 5, p.vids().size); assertTrue(p.swapRun.rows.single().undone); fine(p, "killed at $at"); phones.remove(p); p.close() }
        println("undo of a swap killed at $steps steps")
    }
    @Test fun everyFaultOnEveryRequestOfASwap() = runBlocking {
        val probe = phone(); probe.swap(probe.id(3)); val first = probe.music.n; probe.finish(); val mid = probe.music.n; probe.app.undo(probe.swapRun.id, null); probe.app.settle(); probe.finish(); val last = probe.music.n; var cases = 0
        for (f in FAULTS + "409") for (at in first until last) { val p = phone(); p.swap(p.id(3)); p.music.fault = { _, n -> if (n == at) f else null }; val what = "$f on request $at ($first-$mid-$last)"
            try { p.finish(); assertEquals(what, swapped, p.vids().toSet()); assertEquals(what, 5, p.vids().size)
                if (at >= mid) { p.undo(p.swapRun.id); p.music.mayRemove = true; assertEquals(what, before.toSet(), p.vids().toSet()); assertEquals(what, 5, p.vids().size) }
                p.clock.skip(120_000); assertEquals(what, 5, p.vids().size); fine(p, what); cases++ } catch (e: Throwable) { throw AssertionError("$what: ${e.message} ${p.vids()}", e) }
            phones.remove(p); p.close() }
        println("$cases swap faults")
    }
    /** The same fault again and again, for instance a dead network: it waits or pauses, and goes on well afterwards. */
    @Test fun lastingFaults() = runBlocking {
        for (f in FAULTS + "409") { val p = phone(); p.swap(p.id(3)); p.music.fault = { ep, _ -> if (ep == "browse/edit_playlist") f else null }; repeat(3) { p.app.drive(); p.clock.skip(20 * 60_000) }
            assertTrue(f, "u3" in p.vids() || "o3" in p.vids()); p.music.fault = { _, _ -> null }; p.app.resume(); p.app.settle(); p.finish(); if (p.app.swaps.value!!.any { it.now.videoId == "u3" }) { assertEquals(f, "409", f); assertEquals(before, p.vids()) } else assertEquals(f, swapped, p.vids().toSet()); assertEquals(f, 5, p.vids().size); fine(p, f) }
    }

    private suspend fun dies(p: Phone, at: Int) { try { p.finish(); fail("not killed at $at") } catch (e: Dead) { /* as planned */ } }
    private companion object { val FAULTS = listOf("lost before", "lost after", "late", "twice", "not sent", "500", "429", "401") }
}
