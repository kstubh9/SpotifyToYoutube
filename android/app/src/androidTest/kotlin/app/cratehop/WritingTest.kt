package app.cratehop

import app.cratehop.Rig.add
import app.cratehop.Rig.browse
import app.cratehop.Rig.create
import app.cratehop.Rig.objects
import app.cratehop.Rig.onPhone
import app.cratehop.Rig.say
import app.cratehop.Rig.song
import app.cratehop.contract.Account
import app.cratehop.contract.SourceException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** YouTube Music through the hidden page. */
class WritingTest {
    @Before fun fresh() = onPhone { Rig.ready() }
    /** Whatever happened: no song or playlist may be gone. */
    @After fun nothingWasRemoved() { val s = Rig.fake("/state"); assertEquals("0 0 []", "${s["removed"]} ${s["deleted"]} ${s["gone"]}"); assertEquals("[]", s["unknown"].toString()) }
    private fun writes(endpoint: String) = Rig.fake("/state").getJSONObject("writes").optInt(endpoint)

    @Test fun createAndAdd() = onPhone {
        val r = create("Made on a phone"); assertEquals(200, r.status); val id = JSONObject(r.body).getString("playlistId")
        val a = add(id, *IntArray(50) { it }); assertEquals(200, a.status); assertEquals(50, JSONObject(a.body).getJSONArray("playlistEditResults").length())
        assertEquals(List(50) { song(it) }, Rig.songs(id)); assertTrue(song(49) in browse("VL$id").body)
        assertTrue("refused as already there", "STATUS_FAILED" in add(id, 3, 60).body); assertEquals(50, Rig.songs(id)!!.size)
        val t = Rig.ytm.timings.last(); say("one request: $t")
    }
    @Test fun aLongPlaylist() = onPhone {
        Rig.ready("ytm=5000"); val t = System.currentTimeMillis(); var r = browse("VLPLfakeBig"); var n = 0
        while (true) { n += Regex("playlistSetVideoId").findAll(r.body).count(); val next = Regex("NEXT\\d+").find(r.body)?.value ?: break; r = Rig.ask("browse", JSONObject().put("continuation", next)) }
        assertEquals(5000, n); say("5,000 songs read from YouTube Music in ${System.currentTimeMillis() - t} ms")
    }
    /** The page's own network code may send a request again when the line is cut, without telling anyone. */
    @Test fun aLostAnswerIsNotTakenForAnAnswer() = onPhone(180) {
        Rig.fault("edit_playlist", "lost", 9); assertEquals(0, add("PLfakeGym", 100, 101).status)
        val sent = writes("browse/edit_playlist"); say("answer cut off every time: the browser sent the songs $sent time(s)")
        Rig.fake("/fault"); assertEquals(1, Rig.songs("PLfakeGym")!!.count { it == song(100) }); assertEquals(200, browse("VLPLfakeGym").status)
        Rig.fault("edit_playlist", "lost", 1); val s = add("PLfakeGym", 102).status; say("answer cut off once: status $s, sent ${writes("browse/edit_playlist") - sent} time(s)"); assertEquals(1, Rig.songs("PLfakeGym")!!.count { it == song(102) })
        browse("VLPLfakeGym"); Rig.fault("playlist/create", "lost", 1); val c = create("Twice?").status; Rig.fake("/fault")
        say("creating, answer cut off once: status $c, playlists made: ${Rig.fake("/state").getJSONArray("lists").toString().split("Twice?").size - 1}")
    }
    @Test fun noAnswerAtAllEndsAsUnknown() = onPhone(180) {
        browse("VLPLfakeGym"); Rig.fault("edit_playlist", "hang"); val t = System.currentTimeMillis()
        assertEquals(0, add("PLfakeGym", 110).status); say("gave up after ${System.currentTimeMillis() - t} ms"); assertTrue(song(110) in Rig.songs("PLfakeGym")!!)
        assertEquals(200, browse("VLPLfakeGym").status)
    }
    @Test fun refusalsArePassedOn() = onPhone {
        Rig.fault("edit_playlist", "429"); assertEquals(429, add("PLfakeGym", 120).status); assertEquals(1, requests()); assertTrue(song(120) !in Rig.songs("PLfakeGym")!!)
        Rig.fault("edit_playlist", "slow", 1, 6000); assertEquals(200, add("PLfakeGym", 121).status)
        Rig.fault("edit_playlist", "double"); assertTrue("STATUS_FAILED" in add("PLfakeGym", 122).body); assertEquals(1, Rig.songs("PLfakeGym")!!.count { it == song(122) })
    }
    private fun requests() = Rig.fake("/state").getJSONArray("log").objects().count { it.getString("path").endsWith("/browse/edit_playlist") }

    @Test fun anOldSessionIsRenewed() = onPhone {
        browse("VLPLfakeGym"); Rig.fault("v1/browse", "stale"); assertEquals(401, browse("VLPLfakeGym").status); assertEquals(401, browse("VLPLfakeGym").status)
        val t = System.currentTimeMillis(); Rig.ytm.renew(); say("renewed in ${System.currentTimeMillis() - t} ms"); assertEquals(200, browse("VLPLfakeGym").status)
    }
    @Test fun signedOutOnTheServer() = onPhone {
        Rig.ytm.check(); assertTrue(Rig.ytm.account.value is Account.SignedIn); Rig.fake("/session?google=out"); Rig.ytm.renew(); Rig.ytm.config(); assertEquals(Account.SignedOut, Rig.ytm.account.value)
    }
    @Test fun nothingIsSentToAnotherAccount() = onPhone {
        Rig.ytm.check(); browse("VLPLfakeGym"); Rig.signIn(Rig.ytm, "b", "x")
        val e = runCatching { Rig.ytm.fetch("/youtubei/v1/browse/edit_playlist", emptyMap(), "{}") }.exceptionOrNull(); say("after signing in as someone else: ${e?.message}"); assertTrue("$e", e is SourceException)
        Rig.ytm.check(); assertEquals("Other Person", (Rig.ytm.account.value as Account.SignedIn).name); assertEquals(0, requests()); assertEquals(200, browse("VLPLfakeGym").status)
    }
    @Test fun aKilledPage() = onPhone(180) { coroutineScope {
        browse("VLPLfakeGym"); assertTrue(Rig.rendererRuns()); Rig.fault("edit_playlist", "slow", 1, 8000)
        val r = async { runCatching { add("PLfakeGym", 130).status }.getOrElse { (it as SourceException).kind } }
        while (requests() == 0) delay(100); val t = System.currentTimeMillis(); Rig.killRenderer()
        assertEquals(0, r.await()); say("page killed during a request: unknown after ${System.currentTimeMillis() - t} ms"); assertEquals(200, browse("VLPLfakeGym").status)
        Rig.killRenderer(); delay(1000); assertEquals(200, browse("VLPLfakeGym").status)
    } }
}
