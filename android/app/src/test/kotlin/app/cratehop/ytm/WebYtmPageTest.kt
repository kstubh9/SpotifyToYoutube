package app.cratehop.ytm

import app.cratehop.contract.Account
import app.cratehop.contract.SourceException
import app.cratehop.contract.SourceException.Kind
import app.cratehop.contract.YtmPage.Reply
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class WebYtmPageTest {
    private val b = FakeBrowser()
    private fun TestScope.page() = WebYtmPage(b, backgroundScope, StandardTestDispatcher(testScheduler)) { currentTime }
    private suspend fun WebYtmPage.post(body: String = "{}") = fetch("/youtubei/v1/browse?prettyPrint=false", mapOf("X-Test" to "1"), body)
    private suspend fun refused(kind: Kind, block: suspend () -> Unit) { try { block() } catch (e: SourceException) { assertEquals(kind, e.kind); return }; fail("should have been refused") }
    private val lost = Reply(0, emptyMap(), "")

    @Test fun sendsAndReads() = runTest {
        val y = page(); y.config()
        b.server = { p, id, a -> p.reply(id, 429, "é😀" + a.getValue("body").jsonPrimitive.content) }
        val r = y.post("""{"q":"</script> \" \u2028 })("}""")
        assertEquals(429, r.status); assertEquals("""é😀{"q":"</script> \" \u2028 })("}""", r.body); assertEquals("application/json", r.headers["content-type"])
        assertEquals("1", b.sent.single().getValue("headers").let { (it as kotlinx.serialization.json.JsonObject).getValue("X-Test").jsonPrimitive.content })
        assertEquals(1, b.pages.size); assertEquals(0, b.awake); assertEquals(1, y.timings.size)
    }
    @Test fun hugeReplyArrivesWhole() = runTest {
        val y = page(); y.config(); val big = "0123456789abcdef".repeat(512 * 1024)
        b.server = { p, id, _ -> p.reply(id, 200, big) }
        assertTrue(y.post().body == big)
    }
    @Test fun incompleteReplyIsUnclear() = runTest {
        val y = page(); y.config(); b.server = { p, id, _ -> p.reply(id, 200, "half", announced = 8) }
        assertEquals(lost, y.post())
    }
    @Test fun lostReplyIsUnclearIsNotRepeatedAndThePageIsThrownAway() = runTest {
        val y = page(); y.config(); b.server = { _, _, _ -> }
        assertEquals(lost, y.post()); assertEquals(1, b.sent.size); assertTrue(b.pages.single().destroyed); assertTrue(currentTime >= 60_000)
        b.server = { p, id, _ -> p.reply(id, 200, "ok") }
        assertEquals("ok", y.post().body); assertEquals(2, b.pages.size)
    }
    @Test fun networkFailureInThePageIsUnclear() = runTest {
        val y = page(); y.config(); b.server = { p, id, _ -> p.say(id, "fail", "lost") }
        assertEquals(lost, y.post()); assertEquals(1, b.sent.size)
    }
    @Test fun frozenPageIsUnclearAndCannotSendLater() = runTest {
        val y = page(); y.config(); b.pages[0].frozen = true
        assertEquals(lost, y.post()); assertTrue(b.pages[0].destroyed)
        assertTrue("\"until\":" in b.pages[0].scripts.last())
    }
    @Test fun rendererDeathDuringARequestIsUnclear() = runTest {
        val y = page(); y.config(); b.server = { p, _, _ -> p.events.gone() }
        assertEquals(lost, y.post()); assertTrue(b.pages[0].destroyed)
        b.server = { p, id, _ -> p.reply(id, 200, "ok") }; assertEquals("ok", y.post().body)
    }
    @Test fun rendererDeathWhileIdleOpensANewPage() = runTest {
        val y = page(); y.config(); b.pages[0].events.gone(); assertEquals("{}", y.post().body); assertEquals(2, b.pages.size)
    }
    @Test fun wrongOriginAndFramesAreIgnored() = runTest {
        val y = page(); y.config()
        b.server = { p, id, _ -> p.reply(id, 200, "evil", origin = "https://evil.example"); p.reply(id, 200, "evil", origin = "https://music.youtube.com.evil.example"); p.reply(id, 200, "evil", mainFrame = false); p.reply("other", 200, "evil"); p.reply(id, 200, "good") }
        assertEquals("good", y.post().body)
    }
    @Test fun redirectDuringARequestIsUnclear() = runTest {
        val y = page(); y.config(); b.server = { p, _, _ -> p.events.started("https://accounts.google.com/x") }
        assertEquals(lost, y.post())
    }
    @Test fun cancelledRequestCannotSendLater() = runTest {
        val y = page(); y.config(); b.server = { _, _, _ -> }
        val job = launch { y.post() }; runCurrent(); assertEquals(1, b.sent.size); job.cancelAndJoin()
        assertTrue(b.pages[0].destroyed)
    }
    @Test fun overlappingReadsGetTheirOwnAnswers() = runTest {
        val y = page(); y.config(); val waiting = mutableListOf<Pair<String, String>>()
        b.server = { _, id, a -> waiting += id to a.getValue("body").jsonPrimitive.content }
        val a = async { y.post("A") }; val c = async { y.post("C") }; runCurrent()
        waiting.reversed().forEach { (id, body) -> b.pages[0].reply(id, 200, body) }
        assertEquals("A", a.await().body); assertEquals("C", c.await().body)
    }

    @Test fun certainlyNotSentThrows() = runTest {
        val y = page()
        refused(Kind.UNREADABLE) { y.post() }                                      // headers cannot have been made yet
        b.opening = { p, _ -> p.events.failed(null) }; b.pages[0].events.gone(); refused(Kind.OFFLINE) { y.post() }
        b.opening = { p, _ -> p.events.failed(429) }; refused(Kind.BUSY) { y.post() }
        b.opening = { p, _ -> p.events.started("https://consent.youtube.com/m"); p.events.finished("https://consent.youtube.com/m") }; refused(Kind.UNREADABLE) { y.config() }
        b.opening = { p, _ -> p.events.started("https://accounts.google.com/s"); p.events.finished("https://accounts.google.com/s") }; refused(Kind.SIGNED_OUT) { y.config() }
        b.opening = { _, _ -> }; refused(Kind.OFFLINE) { y.config() }              // never loads
        assertEquals(0, b.sent.size); assertEquals(0, b.open.size); assertEquals(0, b.awake)
    }
    @Test fun signInDetourOnTheWayIsWaitedFor() = runTest {
        b.opening = { p, url -> p.events.started("https://accounts.google.com/passive"); p.events.finished("https://accounts.google.com/passive"); backgroundScope.launch { kotlinx.coroutines.delay(2_000); p.events.started(url) } }
        assertTrue("111||" in page().config())
    }
    @Test fun onlyYouTubeMusicRequests() = runTest {
        val y = page(); for (p in listOf("https://evil.example/youtubei/v1/", "/youtubei/v1/../../x", "/other", "//evil.example/youtubei/v1/")) try { y.fetch(p, emptyMap(), ""); fail(p) } catch (_: IllegalArgumentException) {}
    }

    @Test fun oldPageIsRenewedOnlyWhenIdle() = runTest {
        val y = page(); y.config(); val p = b.pages[0]
        b.server = { q, id, _ -> backgroundScope.launch { kotlinx.coroutines.delay(20_000); q.reply(id, 200, "ok") } }
        repeat(5) { advanceTimeBy(5 * 60_000); y.post() }                            // under 30 min
        assertEquals(1, p.loads.size)
        val slow = async(start = CoroutineStart.UNDISPATCHED) { advanceTimeBy(4 * 60_000 + 50_000); y.post() }; runCurrent()
        assertEquals("ok", slow.await().body); assertEquals(1, b.pages.size); assertEquals(2, p.loads.size)
    }
    @Test fun renewWaitsForRunningRequests() = runTest {
        val y = page(); y.config(); var id = ""; b.server = { _, i, _ -> id = i }
        val r = async { y.post() }; runCurrent(); val renewing = launch { y.renew() }; runCurrent()
        assertEquals(1, b.pages[0].loads.size); b.pages[0].reply(id, 200, "ok"); assertEquals("ok", r.await().body); renewing.join()
        assertEquals(2, b.pages[0].loads.size); assertTrue(b.saved > 0)
    }
    @Test fun unusedPageIsClosed() = runTest { val y = page(); y.config(); advanceTimeBy(11 * 60_000); assertEquals(0, b.open.size); y.config(); assertEquals(1, b.open.size) }

    @Test fun onlySigningCookies() = runTest { assertEquals("SAPISID=one; __Secure-3PAPISID=two", page().signingCookie()); b.jar = ""; assertEquals("", page().signingCookie()) }

    @Test fun accountIsRead() = runTest {
        val y = page(); y.check(); val a = y.account.value as Account.SignedIn
        assertEquals("Test Person", a.name); assertEquals("@test", a.detail); assertEquals(true, a.premium); assertTrue(Regex("[0-9a-f]{64}").matches(a.key)); assertFalse("111" in a.key)
        val again = page(); again.check(); assertEquals(a.key, (again.account.value as Account.SignedIn).key)
        b.datasync = "222||111"; again.check(); assertNotEquals(a.key, (again.account.value as Account.SignedIn).key)   // second channel, same person
    }
    @Test fun accountSwitchStopsEverythingUntilChecked() = runTest {
        val y = page(); y.check(); y.config(); val first = (y.account.value as Account.SignedIn).key
        b.datasync = "999||"; refused(Kind.SIGNED_OUT) { y.post() }; assertEquals(0, b.sent.size)
        repeat(2) { refused(Kind.SIGNED_OUT) { y.config() } }; assertTrue(y.account.value is Account.Problem); refused(Kind.UNREADABLE) { y.post() }
        y.check(); assertNotEquals(first, (y.account.value as Account.SignedIn).key); refused(Kind.UNREADABLE) { y.post() }
        y.config(); assertEquals(200, y.post().status)
    }
    @Test fun newSignInReloadsThePageBeforeUse() = runTest {
        val y = page(); y.check(); y.config(); b.jar = "SAPISID=other"; b.datasync = "999||"
        refused(Kind.SIGNED_OUT) { y.post() }; assertEquals(0, b.sent.size); assertEquals(2, b.pages[0].loads.size)
    }
    @Test fun signInChangeWhileBusyIsNotSent() = runTest {
        val y = page(); y.config(); b.server = { _, _, _ -> }
        val r = launch { y.post() }; runCurrent(); b.jar = "SAPISID=other"; refused(Kind.BUSY) { y.post() }; assertEquals(1, b.sent.size); r.cancelAndJoin()
    }
    @Test fun signedOutAndProblems() = runTest {
        val y = page(); b.jar = "SID=x"; y.check(); assertEquals(Account.SignedOut, y.account.value); assertEquals(0, b.pages.size)
        b.jar = "SAPISID=one"; b.account = { "fail" to "signed-out" }; y.check(); assertEquals(Account.SignedOut, y.account.value); assertEquals(2, b.pages[0].loads.size)   // one fresh page was tried
        for (k in listOf("rate-limited", "uncertain", "bad-shape")) { b.account = { "fail" to k }; y.check(); assertTrue(y.account.value is Account.Problem) }
        b.account = { "done" to """{"config":{"datasyncId":"1||"},"name":"N","noChannel":true}""" }; y.check(); assertTrue("channel" in (y.account.value as Account.Problem).message)
        b.account = { "done" to """{"config":{},"name":"N"}""" }; y.check(); assertTrue(y.account.value is Account.Problem)
        b.account = { "done" to "garbage" }; y.check(); assertTrue(y.account.value is Account.Problem)
        b.pages.last().events.gone(); b.opening = { p, _ -> p.events.started("https://consent.youtube.com/m"); p.events.finished("https://consent.youtube.com/m") }
        y.check(); assertTrue("cookies" in (y.account.value as Account.Problem).message)
    }
    @Test fun signedOutPageUpdatesTheAccount() = runTest { val y = page(); y.check(); b.loggedIn = false; y.config(); assertEquals(Account.SignedOut, y.account.value) }
    @Test fun signOutLogsOutFirstAndClears() = runTest {
        val y = page(); y.check(); y.config(); y.signOut()
        assertEquals(listOf("https://accounts.google.com/Logout"), b.pages.last().loads); assertEquals(emptyList<String>(), b.pages.last().scripts)
        assertEquals(1, b.forgotten); assertEquals(0, b.open.size); assertEquals(Account.SignedOut, y.account.value)
        b.jar = "SAPISID=new"; refused(Kind.UNREADABLE) { y.post() }
    }
}
