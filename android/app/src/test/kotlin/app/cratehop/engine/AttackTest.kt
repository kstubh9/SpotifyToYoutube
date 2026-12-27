package app.cratehop.engine

import android.database.sqlite.SQLiteFullException
import app.cratehop.contract.*
import app.cratehop.engine.FakeSpotify.Companion.LIKED
import app.cratehop.engine.FakeSpotify.Companion.pl
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One test for each way in which songs were, or could have been, lost, doubled, misplaced or wrongly removed. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], application = android.app.Application::class)
class AttackTest {
    private val sets = ArrayList<Handset>(); private val gym = pl('g'); private val road = pl('r'); private val min = 60_000L
    private fun handset(mood: MoodSorter? = null) = Handset(mood).also { sets += it }
    @After fun close() { sets.forEach { val w = it.music.wrongs.toList(); it.close(); assertEquals(emptyList<String>(), w) } }
    private fun Handset.trip() = music.titled("Road Trip").single()
    private fun v(r: Iterable<Int>) = r.map { "v$it" }

    // ---------- whose song is it ----------
    @Test fun aSongThePersonAddsWhileWeSendTheSameOneStaysTheirs() = runBlocking {
        for (fault in listOf(null, "lost before")) { val h = handset(); val m = h.music; val s = m.shelf("PLgym", "Gym", 1..8); h.list(gym, "Gym", 1..20); h.plan(); h.go(); var done = false
            m.fault = { ep, _ -> if (ep == "browse/edit_playlist" && !done) { done = true; m.edit(s) { it + m.song("v9") }; fault } else null }
            h.finish(); assertEquals(v(1..20).toSet(), m.videos(s).toSet()); h.undo(); assertEquals("$fault", v(1..9), m.videos(s)) }
    }
    @Test fun oneSongWithoutAnAnswerMayBeThePersonsAndUndoSaysSo() = runBlocking {
        val h = handset(); val m = h.music; val s = m.shelf("PLgym", "Gym", 1..8); h.list(gym, "Gym", 1..8); h.transfer(); h.list(gym, "Gym", 1..9); var done = false
        m.fault = { ep, _ -> if (ep == "browse/edit_playlist" && !done) { done = true; m.edit(s) { it + m.song("v9") }; "lost before" } else null }
        h.app.sync(); h.finish(); assertEquals(v(1..9), m.videos(s)); val r = h.app.runs.value[0]
        if (r.undoable) h.undo(r.id); assertEquals(v(1..9), m.videos(s))
    }
    @Test fun songsThatShowUpLateAreStillOurs() = runBlocking {
        val h = handset(); val m = h.music; val s = m.shelf("PLgym", "Gym", 1..8); h.list(gym, "Gym", 1..20); h.plan(); h.go(); var from = 0L
        m.fault = { ep, _ -> if (ep == "browse/edit_playlist" && from == 0L) from = h.clock.t; null }; m.lag = { if (from > 0 && h.clock.t - from < 3 * min) 4 * min else 0 }
        h.finish(); assertEquals(v(1..20), m.videos(s)); assertEquals(12, h.app.runs.value[0].rows.sumOf { it.added }); h.undo(); assertEquals(v(1..8), m.videos(s))
    }
    @Test fun undoSaysWhatItCannotRecogniseAnyMore() = runBlocking {
        val h = handset(); val m = h.music; val s = m.shelf("PLgym", "Gym", 1..3); h.list(gym, "Gym", 1..8); h.transfer()
        m.edit(s) { l -> l.map { if (it.video in setOf("v5", "v6")) m.song(it.video) else it } }                                    // taken out and put back in by hand, or renumbered by YouTube
        val st = h.undo(); assertEquals(listOf("v1", "v2", "v3", "v5", "v6"), m.videos(s)); assertTrue(st.toString(), st.detail!!.startsWith("2 songs stayed"))
    }
    @Test fun aPlaylistThatShowsLessThanItHasIsNotDeleted() = runBlocking {
        val h = handset(); h.list(road, "Road Trip", 1..8); h.transfer(); val m = h.music; val s = h.trip(); m.edit(s) { it + m.song("v99") }; m.hidden = 1
        h.undo(); assertEquals(listOf("v99"), m.videos(h.trip()))
    }
    @Test fun aSongAddedRightBeforeThePlaylistWouldBeDeletedSavesIt() = runBlocking {
        val h = handset(); h.list(road, "Road Trip", 1..8); h.transfer(); val m = h.music; val s = h.trip(); var at = 0L
        m.fault = { ep, _ -> if (ep == "browse/edit_playlist") at = h.clock.t; if (at > 0 && h.clock.t - at > 8_000) { at = -1; m.edit(s) { it + m.song("v99") } }; null }; m.lag = { if (at == -1L && h.clock.t % 2 == 0L) 9_000 else 0 }
        h.undo(); assertEquals(listOf("v99"), m.videos(h.trip()))
    }

    // ---------- no second copies ----------
    @Test fun aPlaylistIsKnownFromTheMomentItWasMade() = runBlocking {
        val h = handset(); val m = h.music; h.list(road, "Road Trip", 1..8); h.plan(); h.go(); m.listLag = { 30 * min }; m.fault = { ep, _ -> if (ep == "browse/edit_playlist") h.app.stopForGood(); null }
        h.app.drive(); h.app.settle(); assertEquals(1, m.creates.size); m.fault = { _, _ -> null }; h.boot(); assertNotNull(h.plan().rows.single().target); h.go(); h.finish(); assertEquals(1, m.creates.size); assertEquals(v(1..8).toSet(), m.videos(h.trip()).toSet())
    }
    @Test fun aStaleListDoesNotMakeRestoreCopyAPlaylist() = runBlocking {
        val h = handset(); val m = h.music; h.list(road, "Road Trip", 1..8); h.transfer(); h.list(road, "Road Trip", 1..12); h.app.sync(); h.finish(); val sync = h.app.runs.value[0].id
        m.edit(h.trip()) { l -> l.filter { it.video != "v3" }.map { if (it.video == "v4") it.copy(video = "alt4") else it } }; m.listLag = { h.clock.t }    // our playlist is not in the list; song 3 is gone, YouTube plays another version of 4
        h.app.restore(sync); h.app.settle(); h.finish(); assertEquals(1, m.shelves.size); assertEquals((v(1..12) - "v4" + "alt4").toSet(), m.videos(h.trip()).toSet()); assertEquals(12, h.trip().songs.size)
    }
    @Test fun aRestoredPlaylistTakesThePlaceOfTheLostOne() = runBlocking {
        val h = handset(); val m = h.music; m.shelf("PLgym", "Gym", 1..8); h.list(gym, "Gym", 1..10); h.transfer(); val run = h.app.runs.value[0].id; m.shelves.remove("PLgym")
        h.app.restore(run); h.app.settle(); h.finish(); assertEquals(v(1..8).toSet(), m.videos(m.titled("Gym").single()).toSet()); h.list(gym, "Gym", 1..11); h.app.sync(); h.finish(); assertTrue("v11" in m.videos(m.titled("Gym").single())); assertEquals(1, h.plan().rows.single().let { m.titled("Gym").size })
    }
    @Test fun anApprovalForAPlaylistThatIsNotListedYet() = runBlocking {
        val h = handset(); val m = h.music; m.doubtful = setOf(5); h.list(road, "Road Trip", 1..8); h.transfer(); m.listLag = { h.clock.t }; val d = h.app.doubts.value.single()
        h.app.approve(d.id, d.suggestion); h.app.settle(); h.finish(); assertEquals(8, h.trip().songs.size); assertTrue(h.app.missing.value.isEmpty()); assertEquals(1, m.shelves.size)
    }
    private val halves = object : MoodSorter { override suspend fun split(tracks: List<Track>) = tracks.groupBy { it.uri.last().digitToInt() < 5 }.map { (low, t) -> MoodGroup(if (low) "calm" else "loud", if (low) "Calm" else "Loud", t.map { it.uri }) } }
    @Test fun afterAFreshInstallSortedPlaylistsAreMentioned() = runBlocking {
        val h = handset(halves); h.list(LIKED, "Liked Songs", 10..29); h.plan(); h.app.suggestSplit(LIKED); while (h.app.plan.value!!.rows[0].split == null) delay(5); h.app.settle(); h.go(); h.finish(); assertEquals(2, h.music.shelves.size)
        h.forget(); val r = h.plan().rows.single(); assertEquals(Certainty.CHECK, r.certainty); assertTrue(r.reason, r.reason!!.contains("Calm")); assertTrue(r.reason!!.contains("Loud"))
        h.app.suggestSplit(LIKED); while (h.app.plan.value!!.rows[0].split == null) delay(5); h.app.settle(); assertEquals("the same split finds them again", 0, h.app.plan.value!!.songsToAdd)
    }
    @Test fun anotherSpotifyAccountsLikedSongsAreAskedAbout() = runBlocking {
        val h = handset(); h.list(LIKED, "Liked Songs", 1..9); h.transfer(); h.spotify.key = "partner"; h.list(LIKED, "Liked Songs", 40..49)
        val r = h.plan().rows.single(); assertEquals(Certainty.CHECK, r.certainty); assertTrue(r.reason!!.contains("another Spotify account")); h.app.setTarget(LIKED, r.target!!.id); h.app.settle(); assertEquals(Certainty.SURE, h.app.plan.value!!.rows.single().certainty)
    }
    @Test fun oddNamesTwinsAndEmptyPlaylists() = runBlocking {
        val h = handset(); val m = h.music; val names = listOf("🎧🔥", "قائمة الطريق", "שירים", "Mix", "Mix", "<b>Tom & \"Jerry\"</b>\n", "é".repeat(400), "", "🙂".repeat(200))
        names.forEachIndexed { i, n -> h.list(pl('a' + i), n, 10 * i + 1..10 * i + 4) }; h.list(pl('z'), "Nothing in it", emptyList()); h.transfer(); assertEquals(names.size, m.shelves.size); val before = m.shelves.values.map { it.title to m.videos(it) }
        for (s in m.shelves.values) assertEquals(4, s.songs.size)
        h.forget(); assertEquals(0, h.plan().songsToAdd); h.go(); h.finish(); assertEquals(before, m.shelves.values.map { it.title to m.videos(it) })
    }
    @Test fun twoListsIntoOnePlaylistAndRepeats() = runBlocking {
        val h = handset(); val m = h.music; val s = m.shelf("PLgym", "Gym", 1..5); h.list(gym, "Gym", (1..12) + (1..12)); h.list(road, "Road Trip", 8..20); h.plan(); h.app.setTarget(road, "PLgym"); h.app.settle(); h.go(); h.finish()
        assertEquals(v(1..20), m.videos(s)); h.list(gym, "Gym", 1..21); h.list(road, "Road Trip", (8..22)); h.app.sync(); h.finish(); assertEquals(v(1..22), m.videos(s))
    }

    // ---------- limits ----------
    @Test fun songsBeyondTheLimitAreListed() = runBlocking {
        val h = handset(); val m = h.music; val s = m.shelf("PLbig", "Big", 1..4990); h.list(gym, "Big", 1..5010); val p = h.plan(); assertEquals(10, p.songsToAdd); assertTrue(p.warnings.toString(), p.warnings.any { "10 songs" in it && "5,000" in it })
        h.go(); h.finish(); assertEquals(5000, s.songs.size); assertEquals(10, h.app.missing.value.size); assertTrue(h.app.missing.value[0].why.contains("5,000")); h.list(gym, "Big", 1..5012); h.app.sync(); h.finish(); assertEquals(12, h.app.missing.value.size)
    }
    @Test fun changesOfDifferentRunsKeepTheirDistance() = runBlocking {
        val h = handset(); h.music.shelf("PLgym", "Gym", 1..8); h.list(gym, "Gym", 1..9); h.transfer(); h.undo(); assertEquals(2, h.music.writes.size); assertTrue(h.music.writes[1] - h.music.writes[0] >= 15_000)
    }

    // ---------- clock, storage, order ----------
    @Test fun aClockThatWasAheadDoesNotBlockForever() = runBlocking {
        val h = handset(); for (i in 0..23) h.list(pl('a' + i), "Winter drive no $i", listOf(100 + i)); val now = h.clock.t; h.clock.t += 400 * 24 * 60 * min; h.plan(); h.go(); var o = h.app.drive(); assertTrue("$o", o is Outcome.Waiting); assertEquals(20, h.music.creates.size)
        h.clock.t = now; h.boot(); h.app.resume(); h.app.settle(); o = h.app.drive(); assertEquals("still 20 a day", 20, h.music.creates.size); assertEquals(Phase.DONE, h.finish().phase); assertEquals(24, h.music.shelves.size); assertTrue(h.clock.t - now < 3 * 24 * 60 * min)
    }
    @Test fun noRoomAtAllIsSaidAndNothingChanges() = runBlocking {
        val probe = handset(); probe.music.shelf("PLgym", "Gym", 1..5); probe.list(gym, "Gym", 1..12); probe.plan(); probe.go(); probe.boot(1_000_000); probe.finish(); val steps = probe.killer.step
        for (at in 1..steps step 3) { val h = handset(); val m = h.music; val s = m.shelf("PLgym", "Gym", 1..5); h.list(gym, "Gym", 1..12); h.plan(); h.go(); var n = 0; h.app.db.step = { if (++n >= at) throw SQLiteFullException("full") }
            val o = h.app.drive(); val w = m.writes.size; if (n >= at) { assertTrue("$at $o", o is Outcome.Waiting || o == Outcome.NeedsPerson || o == Outcome.Idle); if (o is Outcome.Waiting && h.app.hasWork()) assertEquals("Your phone could not save the backup", h.app.status.value.headline) }
            h.clock.skip(20 * min); h.app.drive(); assertEquals("nothing is sent that cannot be written down", w, m.writes.size); h.app.db.step = {}; h.app.resume(); h.app.settle(); val end = h.finish(); assertEquals(v(1..12), m.videos(s))
            // Full right after the run was written down as finished: only its last message is lost.
            val run = h.app.db.runs().single(); assertTrue("$at $end $run", end.phase == Phase.DONE || (end.phase == Phase.IDLE && run.finished != null && !run.open)); h.undo(); assertEquals(v(1..5), m.videos(s)) }
    }
    @Test fun aRuinedDatabaseOnlyCostsTheHistory() = runBlocking {
        val h = handset(); h.list(road, "Road Trip", 1..8); h.transfer(); h.app.db.close(); val f = h.context.getDatabasePath(h.file); File(f.path + "-wal").delete(); f.writeBytes(ByteArray(8192) { 7 }); h.boot()
        assertEquals(0, h.plan().songsToAdd); assertEquals(1, h.music.shelves.size)
    }
    @Test fun aDamagedRowDoesNotHideTheRest() = runBlocking {
        val h = handset(); h.music.unknown = setOf(5, 6); h.list(road, "Road Trip", 1..8); h.transfer(); val s = h.app.db.songs()[0]; h.app.db.song(s.copy(json = s.json.take(20))); h.boot(); assertEquals(1, h.app.missing.value.size); assertEquals(1, h.app.runs.value.size)
    }
    @Test fun severalRowsTakenBackAtOnce() = runBlocking {
        val h = handset(); val m = h.music; h.list(road, "Road Trip", 1..8); h.list(gym, "Gym", 20..28); h.list(LIKED, "Liked Songs", 40..45); h.transfer(); val r = h.app.runs.value[0]
        h.app.undo(r.id, road); h.app.undo(r.id, gym); h.app.settle(); m.undoing = true; h.finish(); assertEquals(listOf("Liked Songs (Spotify)"), m.shelves.values.map { it.title }); assertEquals(2, h.app.runs.value[0].rows.count { it.undone })
    }
    @Test fun undoOfEverythingIsNotForgottenDuringUndoOfOneRow() = runBlocking {
        val h = handset(); val m = h.music; h.list(road, "Road Trip", 1..8); h.list(gym, "Gym", 20..28); h.transfer(); val r = h.app.runs.value[0].id; h.app.undo(r, road); h.app.settle(); m.undoing = true; var once = false
        m.fault = { ep, _ -> if (ep == "playlist/delete" && !once) { once = true; h.app.undo(r, null); runBlocking { h.app.settle() } }; null }; h.finish(); assertEquals(0, m.shelves.size)
    }
    @Test fun undoOneRunAfterAnotherInAnyOrder() = runBlocking {
        for (order in listOf(listOf(0, 1), listOf(1, 0))) { val h = handset(); val m = h.music; val s = m.shelf("PLgym", "Gym", 1..5); h.list(gym, "Gym", 1..9); h.transfer(); h.list(gym, "Gym", 1..12); h.app.sync(); h.finish(); val runs = h.app.runs.value.map { it.id }; assertEquals(v(1..12), m.videos(s))
            for (i in order) h.undo(runs[i]); assertEquals("$order", v(1..5), m.videos(s)); h.app.sync(); h.finish(); assertEquals(v(1..5), m.videos(s)) }
    }
    @Test fun anUndoneTransferIsNotKeptInSyncEvenWhereItNeverCame() = runBlocking {
        val h = handset(); val m = h.music; val s = m.shelf("PLgym", "Gym", 1..5); val t = m.shelf("PLroad", "Road Trip", 20..25); h.list(gym, "Gym", 1..9); h.list(road, "Road Trip", 20..29); h.plan(); h.go(); var n = 0
        m.fault = { ep, _ -> if (ep == "browse/edit_playlist" && ++n == 1) h.app.pause(); null }; h.app.drive(); h.app.settle(); h.undo(); h.list(gym, "Gym", 1..10); h.list(road, "Road Trip", 20..30); h.app.sync(); h.finish(); assertEquals(v(1..5), m.videos(s)); assertEquals(v(20..25), m.videos(t))
    }
    @Test fun approvalsThatComeWhileOneIsBeginning() = runBlocking {
        val h = handset(); val m = h.music; m.doubtful = setOf(3, 4); h.list(road, "Road Trip", 1..8); h.transfer(); val (a, b) = h.app.doubts.value; h.app.approve(a.id, a.suggestion); h.app.settle(); var once = false
        m.onCheck = { if (!once) { once = true; h.app.approve(b.id, b.suggestion); runBlocking { h.app.settle() } } }; h.finish(); assertEquals(8, h.trip().songs.size)
    }
    @Test fun syncWorksAfterAndroidStoppedUs() = runBlocking {
        val h = handset(); h.list(road, "Road Trip", 1..8); h.transfer(); h.app.yieldNow(); h.list(road, "Road Trip", 1..9); h.app.sync(); h.finish(); assertEquals(9, h.trip().songs.size)
    }
    @Test fun syncAndTransferAtTheSameTime() = runBlocking {
        val h = handset(); val m = h.music; h.list(road, "Road Trip", 1..8); h.plan(); h.go(); val n = m.n + 9; val seen = ArrayList<Outcome>()
        m.fault = { _, k -> if (k == n) runBlocking { seen += h.app.sync(); seen += h.app.drive(); h.app.start(); h.app.prepare(); h.app.settle() }; null }; h.finish(); assertEquals(listOf(Outcome.Busy, Outcome.Busy), seen); assertEquals(v(1..8), m.videos(h.trip())); assertEquals(1, h.app.db.runs().size)
    }

    // ---------- accounts ----------
    @Test fun anotherAccountBetweenTheCheckAndTheFirstRequest() = runBlocking {
        val h = handset(); val m = h.music; m.shelf("PLgym", "Gym", 1..5); h.list(gym, "Gym", 1..9); h.list(road, "Road Trip", 20..25); h.plan(); h.go()
        m.onConfig = { m.who = "ben"; m.account.value = Account.SignedIn("ben", "Person", null); m.shelves.getOrPut("PLgym") { Shelf("PLgym", "Gym", "", 0, false) } }
        assertEquals(Outcome.NeedsPerson, h.app.drive()); assertEquals(Need.WRONG_ACCOUNT, h.app.status.value.needs); assertEquals(emptySet<String>(), m.touched)
        m.onConfig = {}; m.who = "anna"; h.app.resume(); h.app.settle(); h.finish(); assertEquals(setOf("anna"), m.touched)
    }
    @Test fun runsOfTwoAccountsStayApart() = runBlocking {
        val h = handset(); val m = h.music; m.shelf("PLgym", "Gym", 1..5); h.list(gym, "Gym", 1..9); h.transfer(); val a = h.app.runs.value[0].id; m.who = "ben"; h.transfer(); assertEquals(v(1..9), m.videos(m.titled("Gym").single())); val b = h.app.runs.value[0].id
        h.app.undo(a, null); h.app.settle(); m.undoing = true; h.app.drive(); assertEquals(Need.WRONG_ACCOUNT, h.app.status.value.needs); assertEquals(9, m.titled("Gym").single().songs.size); m.who = "anna"; h.app.resume(); h.app.settle(); h.finish(); assertEquals(v(1..5), m.videos(m.titled("Gym").single()))
        m.who = null; h.app.undo(b, null); h.app.settle(); h.app.drive(); assertEquals(Need.SIGN_IN_YTM, h.app.status.value.needs); assertEquals(9, m.accounts.getValue("ben").values.single().songs.size)
    }

    // ---------- size ----------
    @Test fun twentyThousandSongs() = runBlocking {
        val h = handset(); val m = h.music; for (i in 0 until 300) { val l = i * 70 until i * 70 + 67; val id = "spotify:playlist:" + "%022d".format(i); if (i >= 40) m.shelf("PL$i", "Station ${'a' + i % 26}${'a' + i / 26} tapes $i", l.take(20)); h.list(id, "Station ${'a' + i % 26}${'a' + i / 26} tapes $i", l) }
        val t0 = System.nanoTime(); h.plan(); val t1 = System.nanoTime(); h.go(); h.finish(); val t2 = System.nanoTime(); assertEquals(Phase.DONE, h.app.status.value.phase); assertEquals(300, m.shelves.size); for (s in m.shelves.values) { assertEquals(67, s.songs.size); assertEquals(67, m.videos(s).toSet().size) }
        System.gc(); val size = h.context.getDatabasePath(h.file).length() shr 20; val heap = Runtime.getRuntime().run { totalMemory() - freeMemory() } shr 20; println("300 playlists: plan ${(t1 - t0) / 1_000_000} ms, run ${(t2 - t1) / 1_000_000_000} s, ${m.searches} searches, database $size MB, heap $heap MB"); assertTrue("$size MB", size < 60)
        assertEquals(0, h.plan().songsToAdd)
    }
}
