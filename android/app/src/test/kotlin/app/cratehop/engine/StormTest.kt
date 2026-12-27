package app.cratehop.engine

import app.cratehop.contract.*
import app.cratehop.engine.FakeSpotify.Companion.LIKED
import app.cratehop.engine.FakeSpotify.Companion.pl
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Everything goes wrong at once, at random but repeatably: faults, answers that are behind, several kills in a row, and a person who edits the same playlists. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], application = android.app.Application::class)
class StormTest {
    private val storms = (System.getenv("STORMS") ?: "80").toInt(); private val from = (System.getenv("STORM") ?: "1").toInt()
    private val faults = listOf("lost before", "lost after", "500 after", "late", "twice", "not sent", "500", "429")

    @Test fun nothingIsLostDoubledOrTakenAway() = storm(false)
    @Test fun theSameWithAPersonEditing() = storm(true)

    private fun storm(person: Boolean) = runBlocking {
        val bad = ArrayList<String>(); var kills = 0
        for (seed in from until from + storms) {
            val r = Random(seed); val h = Handset(); val m = h.music
            try {
                val gym = m.shelf("PLgym", "Gym", 1..8); m.shelf("PLjazz", "Sunday Jazz", listOf(900, 901))
                val lists = mapOf(pl('g') to (3..20).toList(), pl('r') to (30..44).toList(), LIKED to (5..12) + (60..68)); val names = mapOf(pl('g') to "Gym", pl('r') to "Road Trip", LIKED to "Liked Songs")
                for ((id, songs) in lists) h.list(id, names.getValue(id), songs); m.settle = 15_000
                h.plan(); h.go()
                val stale = r.nextInt(3) == 0; m.lag = { if (stale && r.nextInt(4) == 0) r.nextLong(20_000) else 0 }; m.listLag = { if (stale) r.nextLong(60_000) else 0 }
                val own = HashSet<String>(); val out = HashSet<String>()                      // songs the person put in and took out, "list|video"
                m.fault = { ep, _ ->
                    if (person && ep != "playlist/delete" && r.nextInt(12) == 0) { val s = m.shelves.values.random(r)
                        when (r.nextInt(3)) {
                            0 -> { val v = "v" + if (r.nextBoolean()) r.nextInt(1, 70) else r.nextInt(500, 520); if (s.songs.none { it.video == v }) { m.edit(s) { it + m.song(v) }; own += s.id + "|" + v; out -= s.id + "|" + v } }
                            1 -> s.songs.filter { !it.ours }.randomOrNull(r)?.let { x -> m.edit(s) { it - x }; own -= s.id + "|" + x.video; out += s.id + "|" + x.video }
                            else -> s.songs.randomOrNull(r)?.let { x -> m.edit(s) { l -> (l - x).toMutableList().also { it.add(r.nextInt(l.size), x) } } }
                        } }
                    if (r.nextInt(8) == 0) faults.random(r).takeIf { !(it == "twice" && ep == "playlist/create") } else null
                }
                suspend fun through() { repeat(60) {
                    h.boot(if (r.nextInt(3) > 0) 1 + r.nextInt(150) else -1)
                    try { h.app.resume(); h.app.settle(); repeat(30) { when (val o = h.app.drive()) { is Outcome.Waiting -> h.clock.skip((o.until - h.clock.t).coerceAtLeast(0) + 1); is Outcome.Idle -> return; else -> { h.app.resume(); h.app.settle() } } } }
                    catch (e: Dead) { kills++; h.clock.skip(3000) }
                }; error("never finished ${h.app.status.value}") }
                through(); h.boot()
                val run = h.app.runs.value.single(); assertNotNull(run.finishedAt); assertEquals(h.app.status.value.toString(), 3, run.rows.size)
                val made = m.shelves.values.filter { it.ours }; assertEquals(setOf("Road Trip", "Liked Songs (Spotify)"), made.map { it.title }.toSet()); assertEquals("copies " + made.map { it.title to it.songs.size }, 2, made.filter { it.songs.isNotEmpty() }.size)
                for ((id, songs) in lists) { val s = if (id == pl('g')) gym else made.single { it.songs.isNotEmpty() && it.title.startsWith(names.getValue(id)) }; val v = m.videos(s)
                    assertEquals("doubles in ${s.title}", v.distinct(), v)
                    val miss = songs.map { "v$it" }.filter { it !in v && s.id + "|" + it !in out }; assertEquals("lost in ${s.title}", emptyList<String>(), miss) }
                val theirs = m.shelves.mapValues { (_, s) -> s.songs.filter { !it.ours } }
                h.app.undo(run.id, null); h.app.settle(); m.undoing = true; through(); h.boot(); assertTrue(h.app.runs.value.single().rows.all { it.undone })
                for ((id, songs) in theirs) if (!person) assertEquals("after undo", songs, m.shelves[id]?.songs.orEmpty()) else assertEquals("ours left in $id", emptyList<Song>(), m.shelves[id]?.songs.orEmpty().filter { it.ours })
                assertEquals("empty copies", emptyList<String>(), m.shelves.values.filter { it.ours && it.songs.isEmpty() && it.past.none { (_, l) -> l.any { s -> !s.ours } } }.map { it.title })
                for (x in own) { val (id, v) = x.split("|"); assertTrue("$v of the person is gone from $id", m.shelves[id]?.songs.orEmpty().any { it.video == v }) }
                assertEquals(emptyList<String>(), m.wrongs)
                for ((a, b) in m.writes.zipWithNext()) assertTrue("writes ${b - a} ms apart", b - a >= 14_000)
            } catch (e: Throwable) { if (storms == 1) h.app.db.runs().forEach { x -> println(x.copy(rows = "")); h.app.db.journal(x.id).takeLast(60).forEach { println(it.take(330)) } }; bad += "storm $seed: ${e.message?.take(400) ?: e.stackTraceToString().take(600)}" } finally { h.close() }
        }
        println("$storms storms, $kills kills"); if (bad.isNotEmpty()) fail("${bad.size} of $storms\n" + bad.take(25).joinToString("\n"))
    }
}
