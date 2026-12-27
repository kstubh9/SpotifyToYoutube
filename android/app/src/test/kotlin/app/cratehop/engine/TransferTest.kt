package app.cratehop.engine

import app.cratehop.contract.*
import app.cratehop.engine.FakeSpotify.Companion.LIKED
import app.cratehop.engine.FakeSpotify.Companion.pl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], application = android.app.Application::class)
class TransferTest {
    private val phones = ArrayList<Phone>()
    private fun phone(mood: MoodSorter? = null) = Phone(mood).also { phones += it }
    @After fun close() { phones.forEach { assertEquals("removed outside undo", emptyList<String>(), it.music.violations); it.close() } }
    private val gym = pl('g'); private val road = pl('r')

    /** Gym exists with 6 songs, one of them another upload; Jazz has nothing to do with it; Road trip and Liked Songs are new. */
    private fun library(p: Phone, liked: IntRange = 80..90, trip: IntRange = 20..30) = p.apply {
        music.put("PLgym", "gym songs 💪", 1, 2, 3, 4, 5, 6); music.lists["PLgym"]!!.items[5] = music.item("v6alt", 6).copy(videoId = "v6alt"); music.put("PLjazz", "Sunday Jazz", 900, 901)
        spotify.put(LIKED, "Liked Songs", liked.toList()); spotify.put(gym, "Gym", (1..12).toList() + 3); spotify.put(road, "Road Trip", trip.toList() + 666)
    }
    private fun check(p: Phone, before: Map<String, List<Item>>, liked: IntRange = 80..90, trip: IntRange = 20..30) {
        val m = p.music
        for ((id, items) in before) assertEquals("$id changed", items, m.lists.getValue(id).items.take(items.size))
        assertEquals(before.getValue("PLjazz").size, m.lists.getValue("PLjazz").items.size)
        assertEquals(listOf("v1", "v2", "v3", "v4", "v5", "v6alt") + (7..12).map { "v$it" }, m.ids(m.lists.getValue("PLgym")))
        assertEquals("playlists " + m.lists.values.map { it.title to it.items.size }, 4, m.lists.size)
        assertEquals(trip.map { "v$it" }, m.ids(m.byTitle("Road Trip").single()))
        assertEquals(liked.map { "v$it" }, m.ids(m.byTitle("Liked Songs (Spotify)").single()))
    }

    @Test fun fromPlanToDone() = runBlocking {
        val p = library(phone()); val before = p.music.snapshot()
        val plan = p.prepare(); val rows = plan.rows.associateBy { it.source.id }
        assertEquals("PLgym", rows.getValue(gym).target!!.id); assertEquals(6 to 6, rows.getValue(gym).run { toAdd to alreadyThere }); assertEquals("a repeat is not left out", 0, rows.getValue(gym).leftOut)
        assertNull(rows.getValue(road).target); assertEquals(12, rows.getValue(road).toAdd); assertEquals(29, plan.songsToAdd); assertEquals(2, plan.newPlaylists); assertTrue(plan.estimateMinutes in 3..20)
        assertEquals(before, p.music.snapshot()); assertEquals(0, p.music.calls["browse/edit_playlist"] ?: 0)
        p.start(); assertEquals(1, p.background.begins)
        val s = p.finish()
        assertEquals(s.toString(), Phase.DONE, s.phase); assertEquals("Added 28 songs", s.headline); check(p, before)
        assertEquals("spotify:track:t666", p.app.missing.value.single().track.uri); assertEquals(1, p.app.runs.value.size); assertTrue(p.app.runs.value[0].undoable)
        assertEquals(28, p.app.runs.value[0].rows.sumOf { it.added }); assertEquals(setOf(LIKED, gym, road), p.app.runs.value[0].rows.map { it.key }.toSet()); assertFalse(p.background.awake); assertNotNull(p.app.db["proved:me"])
    }
    @Test fun theFirstFiveSongsAreATest() = runBlocking {
        val p = library(phone()); p.music.ignoreAdds = true
        val s = p.transfer()
        assertEquals("The first songs did not arrive", s.headline); assertEquals(Phase.PAUSED, s.phase); assertNull(p.app.db["proved:me"])
        assertEquals(1, p.music.creates.size); assertEquals(Outcome.Idle, p.app.drive()); assertEquals(1, p.background.news.size)
    }
    @Test fun theTestAddsFiveBeforeTheRest() = runBlocking {
        val p = library(phone()); val sizes = ArrayList<Int>(); p.prepare(); p.start(); p.finish()
        for (r in p.app.db.journal(p.app.runs.value[0].id)) Regex("\"type\":\"add\".*\"vids\":\\[([^]]*)]").find(r)?.let { sizes += it.groupValues[1].split(',').size }
        assertEquals(5, sizes[0]); assertTrue(sizes.toString(), sizes.drop(1).any { it > 5 })
    }
    @Test fun aSecondRunFindsThePlaylistsOfTheFirst() = runBlocking {
        val p = library(phone()); p.transfer(); val after = p.music.snapshot()
        fun links() = p.app.plan.value!!.rows.associate { it.source.id to it.target?.name }
        p.prepare(); assertEquals(mapOf(LIKED to "Liked Songs (Spotify)", gym to "gym songs 💪", road to "Road Trip"), links()); assertEquals(0, p.app.plan.value!!.songsToAdd)
        p.app.db.wipe(); p.boot(); p.prepare()                                   // only the markers on YouTube Music are left
        assertEquals("Road Trip", links()[road]); assertEquals("Liked Songs (Spotify)", links()[LIKED]); assertEquals(0, p.app.plan.value!!.songsToAdd - 1)   // the unknown song is looked for again
        p.start(); p.finish(); assertEquals(after, p.music.snapshot())
    }
    @Test fun markersOfTheBrowserVersionCount() = runBlocking {
        val p = phone(); val hash = app.cratehop.spotify.ExportifyReader.hash("csv:Liked_Songs"); val named = app.cratehop.spotify.ExportifyReader.hash("csv:90s_Rock_Pop")
        p.music.put("PLa", "Renamed by hand", 1).description = "Imported from spotify:playlist:$hash ref:abc:$hash"; p.music.put("PLb", "Something else", 50).description = "Imported from spotify:playlist:$named"
        p.spotify.put(LIKED, "Liked Songs", listOf(1, 2)); p.spotify.put(road, "90s: Rock/Pop", listOf(50, 51))
        val rows = p.prepare().rows; assertEquals(listOf("PLa", "PLb"), rows.map { it.target?.id }); assertTrue(rows.all { it.certainty == Certainty.SURE })
    }
    @Test fun withoutAMarkerNameAndSongsFindTheOldCopy() = runBlocking {
        val p = phone(); p.music.put("PLa", "Liked Songs (Spotify)", *(1..20).toList().toIntArray()); p.spotify.put(LIKED, "Liked Songs", (1..25).toList())
        val r = p.prepare().rows.single(); assertEquals("PLa", r.target?.id); assertEquals(5, r.toAdd)
    }
    @Test fun anUnreadablePlaylistIsNeverCopiedSilently() = runBlocking {
        val p = library(phone()); p.music.lists["PLgym"]!!.unreadable = true
        val plan = p.prepare(); val r = plan.rows.first { it.source.id == gym }
        assertNotNull(r.blocked); assertFalse(r.selected); assertTrue(plan.warnings.any { "could not be read" in it })
        p.start(); p.finish(); assertEquals(0, p.music.byTitle("Gym").size); assertEquals(1, p.music.byTitle("Road Trip").size)
    }
    @Test fun choicesArePutIntoEffectAndKept() = runBlocking {
        val p = library(phone()); p.prepare(); p.app.select(road, false); p.app.setTarget(LIKED, "PLjazz"); p.app.settle()
        val plan = p.app.plan.value!!; assertEquals(17, plan.songsToAdd); assertEquals(0, plan.newPlaylists)
        p.boot(); val rows = p.prepare().rows.associateBy { it.source.id }; assertFalse(rows.getValue(road).selected); assertEquals("PLjazz", rows.getValue(LIKED).target?.id)
        p.app.select(road, true); p.app.setTarget(LIKED, null); p.app.settle(); assertEquals(2, p.app.plan.value!!.newPlaylists)
    }

    @Test fun killedAtEveryStepNothingIsLostOrDoubled() = runBlocking {
        val probe = library(phone(), 80..86, 20..26); probe.prepare(); probe.start(); probe.boot(1_000_000); probe.finish(); val steps = probe.killer.step
        assertTrue("$steps steps", steps > 150)
        for (at in 1..steps) {
            val p = library(phone(), 80..86, 20..26); val before = p.music.snapshot(); p.prepare(); p.start(); p.boot(at)
            try { p.finish(); fail("not killed at $at") } catch (e: Dead) { /* as planned */ }
            p.clock.skip(5000); p.boot()
            try { p.finish(); assertTrue(p.app.db.runs().single().run { !open && finished != null }); check(p, before, 80..86, 20..26); assertEquals(1, p.app.missing.value.size) } catch (e: Throwable) { throw AssertionError("killed at step $at of $steps: ${e.message}", e) }
            phones.remove(p); assertEquals(emptyList<String>(), p.music.violations); p.close()
        }
        println("killed at $steps steps")
    }
    @Test fun everyFaultOnEveryRequest() = runBlocking {
        val probe = library(phone(), 80..84, 20..24); probe.prepare(); probe.start(); val first = probe.music.n; probe.finish(); val last = probe.music.n; var cases = 0
        for (f in listOf("lost before", "lost after", "late", "twice", "not sent", "500", "429", "401")) for (at in first until last) {
            val p = library(phone(), 80..84, 20..24); val before = p.music.snapshot(); p.prepare(); p.start()
            var twins = 0; p.music.fault = { ep, n -> if (n == at) f.also { if (f == "twice" && ep == "playlist/create") twins++ } else null }
            try {
                val s = p.finish(); assertEquals(s.toString(), Phase.DONE, s.phase)
                if (twins > 0) { val extra = p.music.lists.values.single { it.items.isEmpty() }; assertTrue("not reported", s.detail.orEmpty().contains("empty extra copy")); p.music.lists.remove(extra.id) }
                check(p, before, 80..84, 20..24); cases++
            } catch (e: Throwable) { throw AssertionError("$f on request $at (${first}-$last): ${e.message}", e) }
            phones.remove(p); assertEquals(emptyList<String>(), p.music.violations); p.close()
        }
        println("$cases faults")
    }
    @Test fun aDoubledAddStaysOursAndADoubledListGoesWithUndo() = runBlocking {
        val p = library(phone()); val before = p.music.snapshot(); p.prepare(); p.start(); p.music.fault = { ep, _ -> if (ep == "browse/edit_playlist" || ep == "playlist/create") "twice" else null }
        val s = p.finish(); assertTrue(s.detail!!.contains("2 empty extra copies")); assertEquals(28, p.app.runs.value[0].rows.sumOf { it.added })
        p.music.fault = { _, _ -> null }; assertEquals("Undone", p.undo(p.app.runs.value[0].id).headline); assertEquals(before, p.music.snapshot())
    }

    @Test fun longPausesAreSavedNotSatThrough() = runBlocking {
        val p = library(phone()); p.prepare(); p.start(); var left = 6; p.music.fault = { ep, _ -> if (ep == "search" && left-- > 0) "429" else null }
        val o = p.app.drive(); assertTrue(o.toString(), o is Outcome.Waiting)
        val s = p.app.status.value; assertEquals(Phase.WAITING, s.phase); assertEquals(Need.NONE_WAITING_ON_YOUTUBE, s.needs); assertTrue(s.resumesAt!! > p.clock.t); assertFalse(p.background.awake)
        val n = p.music.n; assertTrue(p.app.drive() is Outcome.Waiting); assertEquals("asks nothing before the time", n, p.music.n)
        p.boot(); assertEquals(Phase.WAITING, p.app.status.value.phase); assertEquals(Phase.DONE, p.finish().phase); assertTrue("slept ${p.clock.longest}", p.clock.longest <= 6 * 60_000)
    }
    @Test fun twentyNewPlaylistsADayAcrossRuns() = runBlocking {
        val p = phone(); fun fill(from: Char, n: Int) { p.spotify.lists.clear(); for (i in 0 until n) p.spotify.put(pl(from + i), (if (from == 'a') "Morning coffee " else "Winter drive ") + i, listOf(from.code * 100 + i)) }
        fill('a', 12); p.transfer(); assertEquals(12, p.music.creates.size)
        fill('A', 12); p.prepare(); assertTrue(p.app.plan.value!!.warnings.any { "20 a day" in it }); assertTrue(p.app.plan.value!!.estimateMinutes > 1440); p.start()
        val o = p.app.drive(); assertTrue("$o ${p.app.status.value} ${p.app.db.journal(p.app.db.runs().last().id).takeLast(3)}", o is Outcome.Waiting); assertEquals(20, p.music.creates.size); assertEquals("Enough new playlists for today", p.app.status.value.headline)
        assertEquals(Phase.DONE, p.finish().phase); assertEquals(24, p.music.creates.size)
        for (c in p.music.creates) assertTrue(p.music.creates.count { it in c until c + 86_400_000 } <= 20)
        for ((a, b) in p.music.creates.zipWithNext()) assertTrue("only ${b - a} ms apart", b - a >= 90_000)
    }
    @Test fun signedOutAndBackIn() = runBlocking {
        val p = library(phone()); val before = p.music.snapshot(); p.prepare(); p.start(); val at = p.music.n + 9
        p.music.fault = { _, n -> if (n == at) { p.music.signedIn = null; "401" } else null }
        assertEquals(Outcome.NeedsPerson, p.app.drive()); assertEquals(Need.SIGN_IN_YTM, p.app.status.value.needs); assertEquals(1, p.background.news.size)
        p.boot(); assertEquals(Need.SIGN_IN_YTM, p.app.status.value.needs); assertEquals(Outcome.NeedsPerson, p.app.drive())
        val begins = p.background.begins; p.music.signedIn = "me"; p.music.check(); while (p.background.begins == begins) kotlinx.coroutines.delay(5); p.app.settle()
        assertEquals(Phase.DONE, p.finish().phase); check(p, before)
    }
    @Test fun anotherAccountStopsTheRun() = runBlocking {
        val p = library(phone()); p.prepare(); p.start(); val before = p.music.snapshot(); p.music.signedIn = "somebody else"
        assertEquals(Outcome.NeedsPerson, p.app.drive()); assertEquals(Need.WRONG_ACCOUNT, p.app.status.value.needs); assertEquals(before, p.music.snapshot())
        p.app.resume(); p.app.settle(); p.app.drive(); assertEquals(Need.WRONG_ACCOUNT, p.app.status.value.needs); assertEquals(before, p.music.snapshot())
        p.music.signedIn = "me"; p.app.resume(); p.app.settle(); assertEquals(Phase.DONE, p.finish().phase)
    }
    @Test fun theAccountChangesInTheMiddle() = runBlocking {
        val p = library(phone()); p.prepare(); p.start(); val at = p.music.n + 15; p.music.fault = { _, n -> if (n == at) p.music.signedIn = "somebody else"; null }
        assertEquals(Outcome.NeedsPerson, p.app.drive()); assertEquals(Need.WRONG_ACCOUNT, p.app.status.value.needs)
    }
    @Test fun pauseResumeAndStop() = runBlocking {
        val p = library(phone()); val before = p.music.snapshot(); p.prepare(); p.start(); val at = p.music.n + 12; p.music.fault = { _, n -> if (n == at) p.app.pause(); null }
        val o = p.app.drive(); p.app.settle(); assertEquals(Outcome.NeedsPerson, o); assertEquals(Phase.PAUSED, p.app.status.value.phase); assertNull(p.app.status.value.needs)
        p.boot(); assertEquals(Phase.PAUSED, p.app.status.value.phase); assertEquals(Outcome.NeedsPerson, p.app.drive()); p.app.resume(); p.app.settle(); p.finish(); check(p, before)
        p.spotify.put(pl('n'), "New one", listOf(300, 301)); p.prepare(); p.start(); p.app.stopForGood(); p.app.settle(); assertEquals(Outcome.Idle, p.app.drive()); assertEquals(0, p.music.byTitle("New one").size)
    }

    @Test fun undoBringsBackExactlyWhatWasThere() = runBlocking {
        val p = library(phone()); val before = p.music.snapshot(); p.transfer(); val run = p.app.runs.value[0].id
        assertEquals("Undone", p.undo(run).headline); assertEquals(before, p.music.snapshot()); assertFalse(p.app.runs.value[0].undoable); assertTrue(p.app.missing.value.isEmpty())
    }
    @Test fun undoOfOneRow() = runBlocking {
        val p = library(phone()); val before = p.music.snapshot(); p.transfer(); val r = p.app.runs.value[0]; val after = p.music.snapshot()
        p.undo(r.id, r.rows.first { it.title.startsWith("gym") }.key); assertEquals(before["PLgym"], p.music.lists["PLgym"]!!.items); assertEquals(after - "PLgym", p.music.snapshot() - "PLgym")
        assertEquals(1, p.app.runs.value[0].rows.count { it.undone }); assertTrue(p.app.runs.value[0].undoable); p.undo(r.id); assertEquals(before, p.music.snapshot())
    }
    @Test fun undoLeavesWhatThePersonAdded() = runBlocking {
        val p = library(phone()); p.transfer(); val trip = p.music.byTitle("Road Trip").single(); trip.items += p.music.item("v999", 999); p.music.lists["PLgym"]!!.items.removeAt(0)
        p.undo(p.app.runs.value[0].id); assertEquals(listOf("v999"), p.music.ids(p.music.byTitle("Road Trip").single())); assertEquals(listOf("v2", "v3", "v4", "v5", "v6alt"), p.music.ids(p.music.lists["PLgym"]!!))
    }
    @Test fun undoKilledAtEveryStep() = runBlocking {
        val probe = library(phone(), 80..83, 20..23); probe.transfer(); probe.app.undo(probe.app.runs.value[0].id, null); probe.app.settle(); probe.boot(1_000_000); probe.music.mayRemove = true; probe.finish(); val steps = probe.killer.step
        for (at in 1..steps) {
            val p = library(phone(), 80..83, 20..23); val before = p.music.snapshot(); p.transfer(); p.app.undo(p.app.runs.value[0].id, null); p.app.settle(); p.boot(at); p.music.mayRemove = true
            try { p.finish(); fail("not killed at $at") } catch (e: Dead) { /* as planned */ }
            p.boot(); val s = p.finish(); assertEquals("killed at $at, $s, ${p.app.db.runs()} ${p.app.db.journal(p.app.runs.value[0].id).takeLast(12)}", before, p.music.snapshot()); phones.remove(p); p.close()
        }
        println("undo killed at $steps steps")
    }
    @Test fun restoreAddsBackWhatIsMissing() = runBlocking {
        val p = library(phone()); p.transfer(); val run = p.app.runs.value[0].id; val l = p.music.lists["PLgym"]!!; l.items.removeAll { it.videoId in setOf("v2", "v4", "v8") }; val left = l.items.toList()
        p.app.restore(run); p.app.settle(); val s = p.finish(); assertEquals("Brought back 2 songs", s.headline); assertTrue(p.app.runs.value[0].rows.single { it.added > 0 }.key.startsWith(gym)); assertEquals(left, l.items.take(left.size)); assertEquals(setOf("v2", "v4"), p.music.ids(l).drop(left.size).toSet())
        p.music.lists.remove("PLgym"); p.app.restore(run); p.app.settle(); p.finish(); assertEquals(6, p.music.byTitle("gym songs 💪").single().items.size)
    }

    @Test fun doubtsWaitForThePerson() = runBlocking {
        val p = phone(); p.spotify.put(road, "Road Trip", (1..8).toList()); p.music.doubtful = setOf(3, 4, 5)
        val s = p.transfer(); assertEquals("3 songs waiting for you", s.detail); val l = p.music.byTitle("Road Trip").single(); assertEquals(5, l.items.size)
        val d = p.app.doubts.value.associateBy { it.track.title }; assertEquals(setOf("Song Number 3", "Song Number 4", "Song Number 5"), d.keys); assertTrue(d.getValue("Song Number 3").others.isNotEmpty()); assertTrue(d.values.all { it.why.isNotEmpty() && it.why[0].isLowerCase() })
        p.app.approve(d.getValue("Song Number 3").id, d.getValue("Song Number 3").others[0]); p.app.reject(d.getValue("Song Number 4").id, false); p.app.reject(d.getValue("Song Number 5").id, true); p.app.settle()
        assertTrue(p.app.doubts.value.isEmpty()); assertEquals(1, p.app.missing.value.size); assertEquals(1, p.app.db.runs().count { it.open })
        p.boot(); p.finish(); assertEquals(6, l.items.size); assertEquals(d.getValue("Song Number 3").others[0].videoId, l.items.last().videoId)
        val searches = p.music.calls["search"]; assertEquals(0, p.prepare().songsToAdd); p.start(); p.finish(); assertEquals(6, l.items.size); assertEquals(searches, p.music.calls["search"]); assertTrue(p.app.doubts.value.isEmpty())
        p.undo(p.app.runs.value.first { it.kind == Run.Kind.APPROVED }.id); assertEquals(5, l.items.size)
    }

    private val byHalf = object : MoodSorter { override suspend fun split(tracks: List<Track>) = tracks.groupBy { it.uri.last().digitToInt() < 5 }.map { (low, t) -> MoodGroup(if (low) "calm" else "loud-1", if (low) "Calm" else "Loud", t.map { it.uri }) } }
    @Test fun splitGoesIntoItsOwnPlaylistsAndIsFoundAgain() = runBlocking {
        val p = phone(byHalf); p.spotify.put(LIKED, "Liked Songs", (10..29).toList()); p.prepare(); p.app.suggestSplit(LIKED); while (p.app.plan.value!!.rows[0].split == null) kotlinx.coroutines.delay(5); p.app.settle()
        assertEquals(2, p.app.plan.value!!.newPlaylists); assertEquals(20, p.app.plan.value!!.songsToAdd); p.start(); p.finish()
        assertTrue(p.app.runs.value[0].rows.run { size == 2 && all { it.key.startsWith(LIKED) && it.key != LIKED } }); assertEquals(mapOf("Calm" to 10, "Loud" to 10), p.music.lists.values.associate { it.title to it.items.size }); val after = p.music.snapshot()
        assertEquals(0, p.prepare().songsToAdd); val split = p.app.plan.value!!.rows[0].split!!
        p.app.setSplit(LIKED, split.copy(mode = SplitMode.BOTH)); p.app.settle(); assertEquals(1, p.app.plan.value!!.newPlaylists); p.start(); p.finish()
        assertEquals(3, p.music.lists.size); assertEquals(20, p.music.byTitle("Liked Songs (Spotify)").single().items.size); for ((id, items) in after) assertEquals(items, p.music.lists[id]!!.items)
        // Sync puts a new song into the whole list and into its group, once.
        p.spotify.put(LIKED, "Liked Songs", listOf(37) + (10..29)); p.app.sync(); p.finish(); p.app.sync(); p.finish(); assertEquals(mapOf("Calm" to 10, "Loud" to 11, "Liked Songs (Spotify)" to 21), p.music.lists.values.associate { it.title to it.items.size })
    }

    @Test fun syncPutsNewSongsWhereTheSorterSaysAndNotInTheLargest() = runBlocking {
        val asked = mutableListOf<Set<String>>()
        val p = phone(object : MoodSorter by byHalf {                      // a new split would give other ids
            override suspend fun split(tracks: List<Track>) = byHalf.split(tracks).map { it.copy(id = it.id + tracks.size) }
            override suspend fun place(groups: List<MoodGroup>, tracks: List<Track>, fresh: Set<String>): Map<String, String> { asked += fresh; val small = groups.minBy { it.trackUris.size }; return fresh.associateWith { small.id } } })
        p.spotify.put(LIKED, "Liked Songs", (10..14) + (20..24) + 15); p.prepare(); p.app.suggestSplit(LIKED); while (p.app.plan.value!!.rows[0].split == null) kotlinx.coroutines.delay(5); p.app.settle(); p.start(); p.finish()
        p.spotify.put(LIKED, "Liked Songs", listOf(31, 32) + (10..14) + (20..24) + 15); p.app.sync(); p.finish()
        assertEquals(mapOf("Calm" to 10, "Loud" to 3), p.music.lists.values.associate { it.title to it.items.size }); assertEquals(listOf(2), asked.map { it.size })
    }

    @Test fun syncAddsOnlyWhatIsNewAndOnlyOnce() = runBlocking {
        val p = library(phone()); p.transfer(); val trip = p.music.byTitle("Road Trip").single(); trip.items.removeAll { it.videoId == "v21" }; p.background.news.clear()
        p.app.sync(); assertEquals(10, trip.items.size); assertEquals("nothing new, nothing to say", 0, p.background.news.size); assertNotNull(p.app.lastSync.value)
        p.music.doubtful = setOf(41); p.spotify.put(road, "Road Trip", listOf(40, 41) + (20..30)); p.spotify.put(pl('z'), "Never copied", listOf(500))
        p.app.sync(); p.finish(); assertEquals(11, trip.items.size); assertEquals("v40", trip.items.last().videoId); assertEquals(1, p.app.doubts.value.size); assertEquals(1, p.background.news.size); assertEquals(Run.Kind.SYNC, p.app.runs.value[0].kind)
        val n = p.music.calls["browse/edit_playlist"]; p.app.sync(); p.finish(); p.app.sync(); p.finish(); assertEquals(n, p.music.calls["browse/edit_playlist"]); assertEquals(0, p.music.byTitle("Never copied").size)
        p.music.lists.remove(trip.id); p.spotify.put(road, "Road Trip", listOf(42, 40, 41) + (20..30)); p.app.sync(); p.finish(); assertEquals("a deleted playlist stays deleted", 0, p.music.byTitle("Road Trip").size)
    }
    @Test fun syncKilledAtEveryStep() = runBlocking {
        fun setUp(p: Phone) = runBlocking { p.spotify.put(road, "Road Trip", (20..24).toList()); p.transfer(); p.spotify.put(road, "Road Trip", (18..24).toList()) }
        val probe = phone(); setUp(probe); probe.boot(1_000_000); probe.app.sync(); probe.finish(); val steps = probe.killer.step
        for (at in 1..steps) { val p = phone(); setUp(p); p.boot(at); try { p.app.sync(); p.finish() } catch (e: Dead) { /* as planned */ }
            p.boot(); p.app.sync(); p.finish(); p.app.sync(); p.finish(); assertEquals("killed at $at", (20..24).map { "v$it" } + listOf("v18", "v19"), p.music.ids(p.music.byTitle("Road Trip").single())); phones.remove(p); p.close() }
        println("sync killed at $steps steps")
    }
    @Test fun syncAfterAnUndoDoesNotBringItBack() = runBlocking {
        val p = library(phone()); val before = p.music.snapshot(); p.transfer(); p.undo(p.app.runs.value[0].id); p.spotify.put(gym, "Gym", listOf(70) + (1..12)); p.app.sync(); p.finish(); assertEquals(before, p.music.snapshot())
    }
    @Test fun anIncompleteReadIsNoBaseline() = runBlocking {
        val p = phone(); p.spotify.put(road, "Road Trip", (1..10).toList()); p.transfer(); val l = p.music.byTitle("Road Trip").single(); l.items.removeAll { it.videoId == "v9" }
        p.spotify.put(road, "Road Trip", (1..5).toList(), complete = false); p.app.sync(); p.finish(); p.spotify.put(road, "Road Trip", (1..11).toList()); p.app.sync(); p.finish()
        assertEquals("v9 was taken out by the person and stays out", (1..8).map { "v$it" } + "v10" + "v11", p.music.ids(l))
    }
    @Test fun syncSaysOnceThatASignInIsNeeded() = runBlocking {
        val p = library(phone()); p.transfer(); p.background.news.clear(); p.spotify.key = null; repeat(3) { assertEquals(Outcome.NeedsPerson, p.app.sync()) }; assertEquals(1, p.background.news.size)
        p.spotify.key = "other person"; p.spotify.check(); p.spotify.put(LIKED, "Liked Songs", (400..420).toList()); val before = p.music.snapshot(); p.app.sync(); assertEquals(before, p.music.snapshot())
        p.spotify.key = "unknown"; p.app.sync(); p.finish(); assertEquals(32, p.music.byTitle("Liked Songs (Spotify)").single().items.size)
    }
    @Test fun aSongListedTwiceAndAFullDisk() = runBlocking {
        val p = library(phone()); p.prepare(); p.start(); val before = p.music.snapshot(); val k = p.killer; p.app.db.step = { if (p.music.calls["search"] ?: 0 > 3) throw android.database.sqlite.SQLiteFullException("full"); k.tick() }
        runCatching { p.app.drive() }; assertEquals("nothing changes when nothing can be written down", before, p.music.snapshot()); p.app.db.step = {}; p.boot(); p.app.resume(); p.app.settle(); assertEquals(Phase.DONE, p.finish().phase)
    }
    @Test fun aSongYouTubeRefusesIsReported() = runBlocking {
        val p = phone(); p.spotify.put(road, "Road Trip", (1..12).toList()); p.music.refused = setOf("v9"); p.transfer(); assertEquals(11, p.music.byTitle("Road Trip").single().items.size); assertEquals("Song Number 9", p.app.missing.value.single().track.title)
    }
    @Test fun resultsOfSideActionsAreTold() = runBlocking {
        val p = library(phone(byHalf)); suspend fun told(): Notice { val n = p.app.notice.first { it != null }!!; p.app.seen(n.id); assertNull(p.app.notice.value); return n }
        p.app.restore("nothing"); told().run { assertTrue(failed); assertEquals("nothing", about) }
        p.app.suggestSplit(LIKED); told().run { assertTrue(failed); assertEquals(LIKED, about) }
        p.prepare(); assertEquals((80..90).map { "Song Number $it" }, p.app.songs(LIKED).map { it.title }); assertTrue(p.app.songs("strange").isEmpty())
        p.app.suggestSplit(LIKED); told().run { assertFalse(failed); assertEquals(LIKED, about); assertEquals("Sorted into 2 groups", text) }; p.app.setSplit(LIKED, null); p.app.settle()
        p.app.findBetterVersions(); assertEquals("a playlist is needed first", emptyList<Swap>(), p.app.swaps.first { it != null })
        p.start(); p.finish(); assertNull(p.app.notice.value); val run = p.app.runs.value[0].id
        p.app.restore(run); p.app.settle(); p.finish(); told().run { assertEquals("Nothing was missing", text); assertEquals(run, about) }
        p.app.restore(run); p.app.settle(); p.music.signedIn = "somebody else"; p.app.drive(); told().run { assertTrue(failed); assertEquals(run, about) }
    }
    @Test fun theSameTargetAgainMeansYes() = runBlocking {
        val p = phone(); p.music.put("PLa", "Road", *(20..23).toList().toIntArray(), 70, 71, 72, 73); p.spotify.put(road, "Road Trip", (20..30).toList())
        val r = p.prepare().rows.single(); assertEquals(r.toString(), Certainty.CHECK, r.certainty); p.app.setTarget(road, r.target?.id); p.app.settle()
        val now = p.app.plan.value!!.rows.single(); assertEquals(Certainty.SURE, now.certainty); assertEquals(r.target, now.target)
    }
    @Test fun aSignInDuringReadingGoesOnWithTheSameFiles() = runBlocking {
        var reads = 0; val files = object : FileImport { override suspend fun read(uris: List<android.net.Uri>): List<SourceTracks> { reads++; return listOf(SourceTracks(SourceList("spotify:playlist:csv1", "From a file", 2), listOf(FakeSpotify.track(1), FakeSpotify.track(2)))) } }
        val p = Phone(files = files).also { phones += it }; p.music.signedIn = null
        p.app.prepareFromFiles(emptyList()); assertEquals(Phase.READING, p.app.status.value.phase); p.app.settle(); assertEquals(Need.SIGN_IN_YTM, p.app.status.value.needs)
        p.music.signedIn = "me"; p.app.resume(); p.app.settle(); assertEquals(2, reads); assertEquals("From a file", p.app.plan.value!!.rows.single().source.name); assertEquals(2, p.app.songs("spotify:playlist:csv1").size)
        p.start(); p.finish(); assertEquals(2, p.music.byTitle("From a file").single().items.size); assertEquals("spotify:playlist:csv1", p.app.runs.value[0].rows.single().key)
    }
    @Test fun oneAtATime() = runBlocking {
        val p = library(phone()); p.prepare(); p.start(); var second: Outcome? = null; val at = p.music.n + 5; p.music.fault = { _, n -> if (n == at) second = runBlocking { p.app.drive() }; null }
        p.finish(); assertEquals(Outcome.Busy, second)
    }
    @Test fun diagnosticsAndDeleting() = runBlocking {
        val p = library(phone()); p.music.doubtful = setOf(85); p.transfer(); val d = p.app.diagnostics()
        for (secret in listOf("Song", "Road", "Gym", "gym", "Test Person", "Artist", "fake", "PLnew", "v2")) assertFalse(secret, d.contains(secret)); assertTrue(d.contains("TRANSFER"))
        p.app.deleteEverything(); assertTrue(p.app.runs.value.isEmpty()); assertTrue(p.app.doubts.value.isEmpty()); assertEquals(Phase.IDLE, p.app.status.value.phase); assertTrue(p.app.db.notes().isEmpty())
    }
    @Test fun deletingForgetsBothLoginsEvenIfOneFails() = runBlocking {
        val gone = ArrayList<String>(); val p = phone(); val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val bad = object : app.cratehop.contract.SpotifySource by p.spotify { override suspend fun signOut() { gone += "spotify"; error("no page") } }; val ytm = object : app.cratehop.contract.YtmPage by p.music { override suspend fun signOut() { gone += "ytm" } }
        val a = RealCratehop(ctx, bad, ytm, db = p.app.db, background = { p.background }, forgetPages = { gone += "pages" })
        assertTrue(runCatching { a.deleteEverything() }.isFailure); assertEquals(listOf("spotify", "ytm", "pages"), gone)
    }
    @Test fun aLargePlanFits() = runBlocking {
        val p = phone(); val db = p.app.db; val big = "x".repeat(4_000_000) + "end"; db.append("j", "plan", 1, big); db.append("j", "b", 1, "{}"); assertEquals(listOf(big, "{}"), db.journal("j")); assertEquals("2", db.pragma("synchronous")); assertEquals("wal", db.pragma("journal_mode"))
    }
}
