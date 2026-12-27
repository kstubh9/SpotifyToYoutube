package app.cratehop.engine

import android.content.Context
import app.cratehop.contract.SourceException
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** What the scripts may ask of the phone. Ordinary functions run on the engine's thread and may block on storage. */
interface JsHost {
    fun now(): Long
    suspend fun sleep(ms: Long)
    fun random(): Double
    fun halted(): Boolean
    /** SourceException = certainly not sent. Status 0 = nobody knows. */
    suspend fun fetch(path: String, headers: Map<String, String>, body: String): Pair<Int, String>
    suspend fun config(): String
    fun cookie(): String
    /** Must be on disk before it returns: the next thing that happens may be a change in the person's library. */
    fun append(job: String, type: String, at: Long, record: String)
    fun journal(job: String): List<String>
    fun creates(): List<Long>
    /** When songs were added or removed lately by other jobs than this one. */
    fun writes(job: String): List<Long>
    fun notes(): Map<String, String>
    fun note(key: String, json: String)
    fun progress(json: String)
    fun settled(json: String)
}

/** An error in the scripts themselves. The message holds a kind and code positions, never songs, names or tokens. */
class JsError(where: String) : Exception("The transfer code failed: $where")
/** The scripts stopped for a reason we know, see code() in mobile.js. */
class JsStop(val code: String, val resumeAt: Long?) : Exception("stopped: $code")

/** src/mobile.js and the shared scripts inside QuickJS. One call at a time; close it when done. */
class Js private constructor(private val host: JsHost) : AutoCloseable {
    private val q = QuickJs.create(Dispatchers.IO)
    private val turn = Mutex()
    private var arg = ""
    @Volatile private var hostError: Throwable? = null

    /** Calls a function of mobile.js. Cancelling the caller stops the script at its next request or pause. */
    suspend fun call(name: String, args: JsonElement = JsonObject(emptyMap())): JsonElement = withContext(Dispatchers.IO) {
        turn.withLock {
            arg = ascii(args.toString()); hostError = null
            val out = try { q.evaluate<String>("await __call(${JsonPrimitive(name)})") }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { throw hostError ?: JsError(e.javaClass.simpleName) }
            val o = Json.parseToJsonElement(out).jsonObject
            o["ok"]?.let { return@withLock it }
            when (val code = o["code"]?.jsonPrimitive?.content) {
                null -> JsonNull                                       // the function returned nothing
                "bug" -> throw hostError ?: JsError(o["where"]?.jsonPrimitive?.contentOrNull ?: "?")
                else -> throw JsStop(code, o["resumeAt"]?.jsonPrimitive?.longOrNull)
            }
        }
    }
    override fun close() { runCatching { q.close() } }

    /** Remembers what really went wrong on our side: the scripts only see "an error". */
    private inline fun <T> guarded(f: () -> T): T = try { f() } catch (e: Throwable) { hostError = e; throw e }

    private suspend fun load(script: (String) -> String) = withContext(Dispatchers.IO) {
        q.maxStackSize = 512 * 1024L
        q.function("__arg") { arg }
        q.function("__now") { host.now().toDouble() }
        q.function("__random") { host.random() }
        q.function("__halted") { host.halted() }
        q.function("__cookie") { guarded { host.cookie() } }
        q.function("__sha1") { a -> MessageDigest.getInstance("SHA-1").digest((a[0] as String).chunked(2).map { it.toInt(16).toByte() }.toByteArray()).joinToString("") { "%02x".format(it) } }
        q.function("__append") { a -> guarded { host.append(a[0] as String, a[1] as String, (a[2] as Number).toLong(), a[3] as String) }; true }
        q.function("__journal") { a -> guarded { ascii(host.journal(a[0] as String).joinToString(",", "[", "]")) } }
        q.function("__creates") { guarded { host.creates().joinToString(",", "[", "]") } }
        q.function("__writes") { a -> guarded { host.writes(a[0] as String).joinToString(",", "[", "]") } }
        q.function("__notes") { guarded { ascii(host.notes().entries.joinToString(",", "{", "}") { "${JsonPrimitive(it.key)}:${it.value}" }) } }
        q.function("__note") { a -> guarded { host.note(Json.parseToJsonElement(a[0] as String).jsonPrimitive.content, a[1] as String) }; true }
        q.function("__progress") { a -> guarded { host.progress(a[0] as String) }; true }
        q.function("__settled") { a -> guarded { host.settled(a[0] as String) }; true }
        q.asyncFunction("__sleep") { a -> guarded { host.sleep((a[0] as Number).toLong()) }; true }
        q.asyncFunction("__config") { try { ascii("{\"config\":" + host.config() + "}") } catch (e: SourceException) { "{\"fail\":\"${e.kind}\"}" } catch (e: Throwable) { hostError = e; throw e } }
        q.asyncFunction("__fetch") { a ->
            try {
                val (status, body) = host.fetch(a[0] as String, Json.parseToJsonElement(a[1] as String).jsonObject.mapValues { it.value.jsonPrimitive.content }, a[2] as String)
                ascii(buildJsonObject { put("status", status); put("body", body) }.toString())
            } catch (e: SourceException) { "{\"notSent\":true}" } catch (e: Throwable) { hostError = e; throw e }
        }
        q.evaluate<Any?>(PRELUDE, "prelude.js")
        for (n in SCRIPTS) q.evaluate<Any?>("__defs['./$n.js'] = function (module, exports, require) {" + script("$n.js") + "\n};0", "$n.js")
        q.evaluate<Any?>("globalThis.__call = __start();0", "prelude.js")
    }

    companion object {
        private val SCRIPTS = listOf("parse-export", "source", "ytm", "matcher", "pairing", "runner", "engine", "swaps", "mobile")
        suspend fun open(host: JsHost, script: (String) -> String): Js {
            val js = Js(host)
            try { js.load(script) } catch (e: Throwable) { js.close(); throw e }
            return js
        }
        fun assets(context: Context): (String) -> String = { n -> context.assets.open("js/$n").bufferedReader().use { it.readText() } }

        /** Strings cross into native code as modified UTF-8, which breaks emoji. JSON escapes avoid the question. */
        internal fun ascii(json: String): String {
            if (json.all { it.code in 1..126 }) return json
            return buildString(json.length + 64) { for (c in json) if (c.code in 1..126) append(c) else append("\\u").append("%04x".format(c.code)) }
        }

        private const val PRELUDE = """
globalThis.__defs = {};
globalThis.TextEncoder = class { encode(s) { const out = []; for (const ch of String(s)) { const c = ch.codePointAt(0);
  if (c < 0x80) out.push(c); else if (c < 0x800) out.push(0xc0 | c >> 6, 0x80 | c & 63); else if (c < 0x10000) out.push(0xe0 | c >> 12, 0x80 | c >> 6 & 63, 0x80 | c & 63);
  else out.push(0xf0 | c >> 18, 0x80 | c >> 12 & 63, 0x80 | c >> 6 & 63, 0x80 | c & 63); } return new Uint8Array(out); } };
globalThis.crypto = { subtle: { digest: async (kind, bytes) => { if (kind !== 'SHA-1') throw new Error('only SHA-1');
  const hex = __sha1(Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('')); return Uint8Array.from(hex.match(/../g), h => parseInt(h, 16)).buffer; } } };
globalThis.__start = () => {
  const cache = {}, load = n => { if (!cache[n]) { const m = cache[n] = { exports: {} }; __defs[n](m, m.exports, load); } return cache[n].exports; };
  const plain = s => s.replace(/[^\x01-\x7e]/g, c => '\\u' + c.charCodeAt(0).toString(16).padStart(4, '0')), json = o => plain(JSON.stringify(o));
  const api = load('./mobile.js')({
    now: () => __now(), sleep: ms => __sleep(ms), random: () => __random(), halted: () => __halted(), cookie: () => __cookie(), config: async () => JSON.parse(await __config()),
    fetch: async (path, headers, body) => JSON.parse(await __fetch(path, json(headers), plain(body))),
    append: (job, type, t, record) => __append(job, type, t, plain(record)), journal: job => JSON.parse(__journal(job)), creates: () => JSON.parse(__creates()), writes: job => JSON.parse(__writes(job)),
    notes: () => JSON.parse(__notes()), note: (k, v) => __note(json(k), plain(v)), progress: o => __progress(json(o)), settled: o => __settled(json(o)) });
  return async name => plain(await api(name, __arg()));
};0"""
    }
}
