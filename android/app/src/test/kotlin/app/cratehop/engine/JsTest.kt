package app.cratehop.engine

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], application = android.app.Application::class)
class JsTest {
    open class Host : JsHost {
        override fun now() = 1_800_000_000_000L
        override suspend fun sleep(ms: Long) {}
        override fun random() = 0.5
        override fun halted() = false
        override suspend fun fetch(path: String, headers: Map<String, String>, body: String): Pair<Int, String> = 200 to "{}"
        override suspend fun config() = CONFIG
        override fun cookie() = "SAPISID=fake"
        override fun append(job: String, type: String, at: Long, record: String) {}
        override fun journal(job: String) = emptyList<String>()
        override fun creates() = emptyList<Long>()
        override fun writes(job: String) = emptyList<Long>()
        override fun notes() = emptyMap<String, String>()
        override fun note(key: String, json: String) {}
        override fun progress(json: String) {}
        override fun settled(json: String) {}
    }
    private val scripts = Js.assets(ApplicationProvider.getApplicationContext())
    private fun menu(name: String) = """{"x":{"activeAccountHeaderRenderer":{"accountName":{"simpleText":"$name"}}}}"""

    @Test fun signsRequestsAndKeepsEmoji() = runBlocking {
        var seen = emptyMap<String, String>()
        val host = object : Host() { override suspend fun fetch(path: String, headers: Map<String, String>, body: String): Pair<Int, String> { seen = headers; assertEquals("/youtubei/v1/account/account_menu?prettyPrint=false", path); return 200 to menu("Zoë 💪 日本") } }
        Js.open(host, scripts).use { assertEquals("Zoë 💪 日本", it.call("account").jsonObject["name"]!!.jsonPrimitive.content) }
        // printf '1800000000 fake https://music.youtube.com' | sha1sum
        assertEquals("SAPISIDHASH 1800000000_4cf8a98bb92216c82a05b8afd77943fad7e73538", seen["Authorization"])
    }
    @Test fun knownStopsHaveACode() = runBlocking {
        val host = object : Host() { override suspend fun fetch(path: String, headers: Map<String, String>, body: String) = 401 to "{}" }
        Js.open(host, scripts).use { js -> assertEquals("signedOut", assertThrows(JsStop::class.java) { runBlocking { js.call("account") } }.code) }
    }
    @Test fun bugsShowNoPrivateText() = runBlocking {
        Js.open(Host()) { n -> if (n == "mobile.js") "module.exports = host => async () => { throw new Error('Secret Song'); };" else scripts(n) }.use { js ->
            val e = assertThrows(JsError::class.java) { runBlocking { js.call("account") } }
            assertFalse(generateSequence<Throwable>(e) { it.cause }.any { it.message.orEmpty().contains("Secret") })
        }
    }
    @Test fun ourOwnErrorsComeThrough() = runBlocking {
        val host = object : Host() { override fun creates(): List<Long> = throw IllegalStateException("disk") }
        Js.open(host, scripts).use { js -> assertEquals("disk", assertThrows(IllegalStateException::class.java) { runBlocking { js.call("run", Json.parseToJsonElement("""{"id":"j","canary":true,"plan":{"jobId":"j","playlists":[{"key":"a","title":"A","tracks":[]}]}}""")) } }.message) }
    }
    @Test fun cancellingStopsAndClosesCleanly() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val host = object : Host() { override suspend fun fetch(path: String, headers: Map<String, String>, body: String): Pair<Int, String> { started.complete(Unit); awaitCancellation() } }
        val js = Js.open(host, scripts)
        val job = launch(Dispatchers.Default) { js.call("account") }
        started.await(); withTimeout(5000) { job.cancelAndJoin() }; js.close()
    }
    companion object { const val CONFIG = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1"}},"clientName":"67","clientVersion":"1","loggedIn":true,"sessionIndex":"0","datasyncId":"u1||"}""" }
}
