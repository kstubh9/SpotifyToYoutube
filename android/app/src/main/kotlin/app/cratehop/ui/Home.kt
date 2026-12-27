package app.cratehop.ui

import app.cratehop.contract.SyncEvery
import app.cratehop.contract.Account
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.keepScreenOn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Upgrade
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cratehop.R
import app.cratehop.contract.Cratehop
import app.cratehop.contract.Need
import app.cratehop.contract.Phase
import app.cratehop.contract.Run

@Composable internal fun HomeScreen(crate: Cratehop, onProgress: () -> Unit, onAdd: () -> Unit, onFix: (Fix) -> Unit, onMatches: () -> Unit, onMissing: () -> Unit, onSwaps: () -> Unit, onHistory: () -> Unit, onSettings: () -> Unit, onPlan: () -> Unit = {}) {
    val s by crate.status.collectAsStateWithLifecycle(); val doubts by crate.doubts.collectAsStateWithLifecycle(); val missing by crate.missing.collectAsStateWithLifecycle(); val runs by crate.runs.collectAsStateWithLifecycle(); val synced by crate.lastSync.collectAsStateWithLifecycle()
    val last = runs.maxByOrNull { it.startedAt }; val open = runs.any { it.finishedAt == null }
    val active = s.active && (open || s.total > 0 || s.phase != Phase.PAUSED); val reading = s.phase == Phase.READING; val need = s.needs != null || s.stuck; val waiting = s.phase == Phase.READY && crate.plan.collectAsStateWithLifecycle().value != null
    // What a finished job has to say when it is not simply done: stopped, undone, nothing to add.
    val word = s.headline.takeIf { s.phase == Phase.DONE && s.done == 0 && s.detail != null && it.isNotBlank() }; val set by crate.settings.collectAsStateWithLifecycle(); val from by crate.spotify.account.collectAsStateWithLifecycle(); val into by crate.youTubeMusic.account.collectAsStateWithLifecycle()
    val out = if (set.sync == SyncEvery.OFF || last == null || active || reading || need) null else if (from is Account.SignedOut) Need.SIGN_IN_SPOTIFY else if (into is Account.SignedOut) Need.SIGN_IN_YTM else null; val ready by crate.loaded.collectAsStateWithLifecycle()
    if (!ready && !active) return Page(str(R.string.app_name)) { item { Busy(str(R.string.opening)) } }
    Page(if (word != null) word else str(when { s.needs == Need.NETWORK && active -> R.string.on_hold; need && s.needs != Need.NONE_WAITING_ON_YOUTUBE || out != null -> R.string.home_needs; s.phase == Phase.UNDOING -> R.string.undo_title; s.phase == Phase.PAUSED -> R.string.progress_paused; active -> R.string.progress_title; reading -> R.string.home_reading; last == null -> R.string.home_empty; doubts.isNotEmpty() -> R.string.home_almost; else -> R.string.home_done }),
        if (active || reading) null else if (word != null) s.detail else if (last == null) str(R.string.home_empty_body) else runLine(last), actions = { IconButton(onSettings) { Icon(Icons.Rounded.Settings, str(R.string.settings)) } }) {
        if (active) item(key = "now") { Column(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(12.dp)) { Progress(s, false); if (need || s.phase == Phase.PAUSED) MessagePanel(statusMessage(s), onFix); Second(str(R.string.see_progress), onProgress, Modifier.fillMaxWidth()) } }
        else if (reading) item(key = "now") { Busy(s.headline.ifBlank { str(R.string.state_reading) }, readingDetail(s), s.part, Modifier.keepScreenOn()) }
        else if (need) item(key = "now") { MessagePanel(statusMessage(s), onFix, Modifier.padding(bottom = 12.dp)) }
        else if (out != null) item(key = "now") { MessagePanel(needMessage(out).copy(body = str(R.string.sync_signed_out)), onFix, Modifier.padding(bottom = 12.dp)) }
        else if (waiting) item(key = "now") { Panel(str(R.string.plan_ready), null, modifier = Modifier.padding(bottom = 12.dp)) { Main(str(R.string.plan_ready_go), onPlan) } }
        else if (last != null) item(key = "shelf") { Shelf(runs.sortedByDescending { it.startedAt }.flatMap { r -> r.rows.filter { !it.undone }.map { it.title } }.distinct(), Modifier.padding(bottom = 12.dp)) }
        else if (last == null) item(key = "now") { Main(str(R.string.home_empty_go), onAdd, Modifier.padding(bottom = 16.dp)) }
        if (doubts.isNotEmpty()) item(key = "doubts") { Go(many(R.plurals.to_check, doubts.size), str(R.string.to_check_body), Icons.Rounded.Headphones, true, onMatches) }
        if (last != null) item(key = "sync") { SyncSwitch(crate); SyncNow(crate, synced, !active && !reading); Line() }
        if (!active && !reading && last != null) item(key = "add") { Go(str(R.string.add_playlists), str(R.string.add_playlists_body), Icons.AutoMirrored.Rounded.PlaylistAdd, onClick = onAdd); Line() }
        if (missing.isNotEmpty()) item(key = "missing") { Go(many(R.plurals.not_found, missing.size), str(R.string.not_found_body), Icons.Rounded.SearchOff, onClick = onMissing); Line() }
        if (last != null) item(key = "more") { Go(str(R.string.swaps_title), str(R.string.swaps_row), Icons.Rounded.Upgrade, onClick = onSwaps); Line(); Go(str(R.string.history), str(R.string.history_row), Icons.Rounded.History, onClick = onHistory) }
    }
}

/** Looking for new songs shows no progress of its own, so this says that the tap was heard, and when nothing came of it. */
@Composable private fun SyncNow(crate: Cratehop, synced: Long?, free: Boolean) {
    var since by rememberSaveable { mutableStateOf<Long?>(null) }; var before by rememberSaveable { mutableStateOf<Long?>(null) }; var late by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(synced, free) { if (since != null && (synced != before || !free)) { since = null; late = false } }
    LaunchedEffect(since) { since?.let { delay((it + 5 * 60_000 - System.currentTimeMillis()).coerceAtLeast(0)); since = null; late = true } }
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.spacedBy(12.dp), Arrangement.Center) {
        Second(str(R.string.sync_now), { before = synced; late = false; since = System.currentTimeMillis(); crate.syncNow() }, icon = Icons.Rounded.Sync, enabled = free && since == null)
        Note(if (since != null) str(R.string.syncing) else if (late) str(R.string.sync_late) else synced?.let { str(R.string.last_sync, whenWas(it)) } ?: str(R.string.never_synced), Modifier.padding(vertical = 14.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
}

@Composable private fun kind(k: Run.Kind) = str(when (k) { Run.Kind.TRANSFER -> R.string.kind_transfer; Run.Kind.SYNC -> R.string.kind_sync; Run.Kind.APPROVED -> R.string.kind_approved; Run.Kind.SWAP -> R.string.kind_swap; Run.Kind.RESTORE -> R.string.kind_restore })
@Composable private fun runLine(r: Run): String { val n = r.rows.sumOf { it.added }; val text = if (n == 0) str(R.string.nothing_added) else many(R.plurals.songs_added, n)
    return str(R.string.two_facts, text, if (r.rows.isNotEmpty() && r.rows.all { it.undone }) str(R.string.undone) else whenWas(r.startedAt)) }

@Composable internal fun HistoryScreen(crate: Cratehop, onBack: () -> Unit, onRun: (String) -> Unit) { val runs by crate.runs.collectAsStateWithLifecycle(); val ready by crate.loaded.collectAsStateWithLifecycle()
    if (!ready) return Page(str(R.string.history), onBack = onBack) { item { Busy(str(R.string.opening)) } }
    Page(str(R.string.history), if (runs.isEmpty()) null else str(R.string.history_body), onBack) {
        if (runs.isEmpty()) item { Nothing(str(R.string.history_none), str(R.string.history_none_body)) }
        items(runs.sortedByDescending { it.startedAt }, { it.id }) { r -> Go(kind(r.kind), runLine(r)) { onRun(r.id) }; Line() } }
}

@Composable internal fun RunScreen(crate: Cratehop, id: String, onBack: () -> Unit) {
    val runs by crate.runs.collectAsStateWithLifecycle(); val s by crate.status.collectAsStateWithLifecycle(); val r = runs.find { it.id == id }; val ready by crate.loaded.collectAsStateWithLifecycle()
    if (r == null && !ready) return Page(str(R.string.history), onBack = onBack) { item { Busy(str(R.string.opening)) } }
    if (r == null) return Page(str(R.string.history), onBack = onBack) { item { Nothing(str(R.string.run_gone), str(R.string.run_gone_body)) } }
    var ask by rememberSaveable { mutableStateOf<String?>(null) } // a row key, "*" for the whole run, "+" for restore. A row key is prefixed with "="
    val free = !s.active && s.phase != Phase.READING; val open = r.rows.filter { !it.undone && (it.added > 0 || it.created) }; val swap = r.kind == Run.Kind.SWAP
    Page(kind(r.kind), runLine(r), onBack) {
        if (s.phase == Phase.UNDOING) item { Column(Modifier.padding(bottom = 16.dp), Arrangement.spacedBy(8.dp)) { Progress(s, false); Text(statusMessage(s).title, style = MaterialTheme.typography.titleMedium) } }
        else if (!free) item { Panel(null, str(R.string.wait_for_transfer), modifier = Modifier.padding(bottom = 16.dp)) }
        if (r.rows.isEmpty()) item { Nothing(str(R.string.nothing_added), str(R.string.nothing_added_body)) }
        items(r.rows, { it.key }) { x -> Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Sleeve(x.title)
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp)) { Text(x.title, style = MaterialTheme.typography.titleMedium)
                Note(listOfNotNull(if (x.created) str(R.string.new_playlist) else null, if (x.added > 0) many(R.plurals.songs_added, x.added) else str(R.string.nothing_added), if (x.missing > 0) many(R.plurals.not_found, x.missing) else null).joinToString("\n")) }
            if (x.undone) Note(str(R.string.undone), Modifier.padding(12.dp)) else if (r.undoable && x in open) { val label = str(R.string.undo_one, x.title); Quiet(str(R.string.undo), { ask = "=" + x.key }, Modifier.semantics { contentDescription = label }, enabled = free) } }; Line() }
        if (r.undoable && open.isNotEmpty()) item { Second(str(if (swap) R.string.undo_swaps else R.string.undo_all), { ask = "*" }, Modifier.fillMaxWidth().padding(top = 20.dp), enabled = free) }
        else if (free && !r.undoable && open.isNotEmpty()) item { Note(str(R.string.cant_undo), Modifier.padding(top = 20.dp)) }
        item { Heading(str(R.string.restore_title)); Note(str(R.string.restore_body)); Quiet(str(R.string.restore_go), { ask = "+" }, enabled = free, flush = true) }
    }
    val a = ask; val close = { ask = null }
    when { a == null -> {}
        a == "+" -> Ask(str(R.string.restore_ask), str(R.string.restore_ask_body), str(R.string.restore_go), { crate.restore(id) }, close, danger = false)
        a == "*" -> Ask(str(if (swap) R.string.undo_swaps_ask else R.string.undo_all_ask), if (swap) str(R.string.undo_swaps_body) else many(R.plurals.undo_ask_body, open.sumOf { it.added }) + if (open.any { it.created }) " " + str(R.string.undo_created) else "", str(if (swap) R.string.undo_swaps else R.string.undo_all), { crate.undo(id) }, close)
        else -> open.find { "=" + it.key == a }?.let { x -> Ask(str(R.string.undo_ask, x.title), if (swap) str(R.string.undo_swaps_body) else many(R.plurals.undo_ask_body, x.added) + if (x.created) " " + str(R.string.undo_created) else "", str(R.string.undo), { crate.undo(id, x.key) }, close) } }
}
