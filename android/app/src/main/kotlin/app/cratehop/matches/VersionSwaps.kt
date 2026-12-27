package app.cratehop.matches

import app.cratehop.contract.Run
import app.cratehop.contract.Swap
import app.cratehop.engine.SwapRec
import app.cratehop.engine.Swaps
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.putJsonArray

/**
 * Offers the official version of songs that Cratehop added as an upload, lyric video, live take or the like. The rules are in src/swaps.js.
 * Every search result is kept at once, so an interrupted look goes on where it stopped. Restored songs were the person's own and are left alone.
 */
class VersionSwaps : Swaps {
    override val found = MutableStateFlow<List<Swap>?>(null)
    private lateinit var work: Swaps.Journaled
    private var offers = emptyList<SwapRec>()

    @Synchronized override fun load(work: Swaps.Journaled) { this.work = work; show(work[FOUND]?.let { json.decodeFromString(LIST, it) }) }
    private fun show(l: List<SwapRec>?) { offers = l.orEmpty(); found.value = l?.map { Swap(it.id, it.playlist, it.now.song(), it.better.song(), it.why) } }
    private fun skipped(): Set<String> = work[SKIPPED]?.let { json.decodeFromString<Set<String>>(it) }.orEmpty()

    override suspend fun look(work: Swaps.Journaled): String? {
        val runs = work.runs.filter { r -> r.kind in KINDS && r.rows.any { !it.undone && it.added > 0 } }.sortedBy { it.startedAt }
        val got: List<SwapRec> = if (runs.isEmpty()) emptyList() else work.script("look", buildJsonObject {
            putJsonArray("runs") { runs.forEach { add(JsonPrimitive(it.id)) } }; putJsonArray("skip") { skipped().forEach { add(JsonPrimitive(it)) } }
        }).jsonObject.getValue("swaps").let { json.decodeFromJsonElement(LIST, it) }
        synchronized(this) { val no = skipped(); val l = got.filter { it.id !in no }; work[FOUND] = json.encodeToString(LIST, l); show(l) }      // some may have been settled meanwhile
        return null
    }
    /** Only written down here. The engine tells how it went when it is done. */
    override suspend fun swap(id: String, work: Swaps.Journaled): String? { synchronized(this) { offers.firstOrNull { it.id == id } }?.let { work.queue(it) }; return null }

    @Synchronized override fun skip(id: String) {
        work[SKIPPED] = json.encodeToString(skipped() + id)
        if (offers.any { it.id == id }) { val l = offers.filter { it.id != id }; work[FOUND] = json.encodeToString(LIST, l); show(l) }
    }

    private companion object {
        const val FOUND = "swaps"; const val SKIPPED = "swapsNo"
        val KINDS = setOf(Run.Kind.TRANSFER, Run.Kind.SYNC, Run.Kind.APPROVED); val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }; val LIST = ListSerializer(SwapRec.serializer())
    }
}
