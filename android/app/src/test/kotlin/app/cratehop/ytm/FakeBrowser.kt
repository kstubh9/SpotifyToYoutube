package app.cratehop.ytm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A pretend browser: answers the app's scripts the way test/ytm/page-scripts.test.js shows the real scripts do in Chromium. */
internal class FakeBrowser : Browser {
    override val bridge = "mtest"
    var jar = "SAPISID=one; __Secure-3PAPISID=two; SID=private; HSID=private"
    var datasync: String? = "111||"; var pageId: String? = null; var loggedIn = true; var session = "0"
    var account: (JsonObject) -> Pair<String, String> = { a -> "done" to buildJsonObject { put("who", who()); put("config", config()); put("name", "Test Person"); put("handle", "@test"); put("premium", true); put("noChannel", false) }.toString() }
    /** What loading a page does. Default: it opens. */
    var opening: (FakePage, String) -> Unit = { p, url -> p.events.started(url); p.events.finished(url) }
    /** What a request does. */
    var server: (FakePage, String, JsonObject) -> Unit = { p, id, _ -> p.reply(id, 200, "{}") }
    val pages = mutableListOf<FakePage>(); val sent = mutableListOf<JsonObject>()
    var saved = 0; var forgotten = 0; var awake = 0
    val open get() = pages.filter { !it.destroyed }

    fun who() = "[$datasync,$pageId,$session,$loggedIn]"
    fun config() = buildJsonObject { put("datasyncId", datasync?.let { JsonPrimitive(it) } ?: JsonNull); put("pageId", pageId?.let { JsonPrimitive(it) } ?: JsonNull); put("sessionIndex", session); put("loggedIn", loggedIn) }

    override fun script(name: String) = "/*$name*/"
    override fun open(events: PageEvents): Page = FakePage(events).also { pages += it }
    override fun cookies() = jar
    override fun saveCookies() { saved++ }
    override suspend fun forgetGoogle() { forgotten++; jar = "" }
    override fun stayAwake(ms: Long): AutoCloseable { awake++; return AutoCloseable { awake-- } }

    inner class FakePage(val events: PageEvents) : Page {
        val loads = mutableListOf<String>(); var destroyed = false; var url = ""
        /** Frozen: scripts wait and never answer. */
        var frozen = false; val scripts = mutableListOf<String>()
        override fun load(url: String) { check(!destroyed); this.url = url; loads += url; opening(this, url) }
        override fun destroy() { destroyed = true }
        override fun run(script: String, answer: (String?) -> Unit) {
            check(!destroyed); scripts += script; if (frozen) return
            val a = Json.parseToJsonElement(script.substringAfter("return 'ok'\n})(").dropLast(1)).jsonObject; val id = a.getValue("id").jsonPrimitive.content
            when {
                PageScripts.FETCH in script -> if (a.getValue("who").jsonPrimitive.content != who()) answer("no account") else { sent += a; answer("ok"); server(this, id, a) }
                PageScripts.ACCOUNT in script -> { answer("ok"); val (k, v) = account(a); say(id, k, v) }
                PageScripts.CONFIG in script -> { answer("ok"); say(id, "done", buildJsonObject { put("who", who()); put("config", config()) }.toString()) }
                else -> { answer("ok"); say(id, "done", "") }
            }
        }
        fun say(id: String, kind: String, text: String, origin: String = MUSIC, mainFrame: Boolean = true) = events.message("$id $kind\n$text", origin, mainFrame)
        fun reply(id: String, status: Int, body: String, cut: Int = 131072, announced: Int = body.length, origin: String = MUSIC, mainFrame: Boolean = true) {
            say(id, "head", """{"status":$status,"headers":{"content-type":"application/json"},"length":$announced,"t0":1,"t1":2,"t2":3}""", origin, mainFrame)
            body.chunked(cut).forEach { say(id, "part", it, origin, mainFrame) }
            say(id, "end", "", origin, mainFrame)
        }
    }
}
