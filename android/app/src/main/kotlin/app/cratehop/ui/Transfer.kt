package app.cratehop.ui

import app.cratehop.contract.Run
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.keepScreenOn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cratehop.R
import app.cratehop.contract.Cratehop
import app.cratehop.contract.Missing
import app.cratehop.contract.Need
import app.cratehop.contract.Phase
import app.cratehop.contract.SyncEvery

@Composable internal fun ProgressScreen(crate: Cratehop, onBack: () -> Unit, onFix: (Fix) -> Unit, onMatches: () -> Unit, onMissing: () -> Unit, onPlan: () -> Unit = {}, onRun: (String) -> Unit) {
    val s by crate.status.collectAsStateWithLifecycle(); val context = LocalContext.current; var stopping by rememberSaveable { mutableStateOf(false) }
    if (s.phase == Phase.DONE) return DoneScreen(crate, onBack, onMatches, onMissing, onRun)
    if (s.phase == Phase.IDLE) return Page(str(R.string.idle_title), onBack = onBack, bottom = { Main(str(R.string.go_home), onBack) }) { item { Body(str(R.string.idle_body)) } }
    // A plan older than half a day is read again before anything is added. The person then looks at the new one.
    val plan by crate.plan.collectAsStateWithLifecycle(); val again by produceState(false, s.phase, plan == null) { value = false; if (s.phase == Phase.READY && plan != null) { delay(1500); value = true } }
    if (s.phase == Phase.READING) return Page(str(R.string.home_reading), onBack = onBack) { item { Busy(s.headline.ifBlank { str(R.string.state_reading) }, readingDetail(s), s.part, Modifier.keepScreenOn()) } }
    if (again) return Page(str(R.string.plan_ready), str(R.string.plan_again), onBack, bottom = { Main(str(R.string.plan_ready_go), onPlan) }) {}
    val m = statusMessage(s); val panel = s.needs != null || s.phase == Phase.WAITING || s.phase == Phase.PAUSED; val undoing = s.phase == Phase.UNDOING; val plain = str(R.string.state_running)
    val title = str(if (undoing) R.string.undo_title else if (s.stuck) R.string.home_needs else if (s.phase == Phase.PAUSED && s.needs == null) R.string.progress_paused else if (s.needs == Need.NETWORK) R.string.on_hold else if (s.needs != null && m.fix != null) R.string.home_needs else R.string.progress_title)
    Page(title, onBack = onBack, bottom = when (s.phase) {
        Phase.RUNNING, Phase.WAITING -> { { FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.Center) { Quiet(str(R.string.stop_transfer), { stopping = true }, danger = true); Second(str(R.string.pause), { crate.pause() }) } } }
        Phase.PAUSED -> { { FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.Center) { Quiet(str(R.string.stop_transfer), { stopping = true }, danger = true); Button({ crate.resume() }, Modifier.heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium) { Text(str(if (s.stuck) R.string.try_again else R.string.resume), style = MaterialTheme.typography.titleSmall) } } } }
        else -> null }) {
        val stopped = s.stuck || s.needs != null && m.fix != null
        if (stopped) item { MessagePanel(if (s.stuck) m.copy(button = null) else m, onFix, Modifier.padding(bottom = 20.dp)) } // first, so the way out is in view on any screen
        item { Progress(s, true) }
        if (stopped) {} else if (panel) item { MessagePanel(if (s.phase == Phase.PAUSED && s.needs == null) m.copy(button = null) else m, onFix, Modifier.padding(top = 20.dp)) }
        else if (m.title != plain && m.title != title || m.body != null) item { Column(Modifier.padding(top = 20.dp).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(2.dp)) { if (m.title != title) Text(m.title, style = MaterialTheme.typography.titleMedium); m.body?.let { Note(it) } } }
        if (!stopped && !panel) s.current?.let { name -> item { Row(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Sleeve(name); Column { Note(str(if (undoing) R.string.now_undoing else R.string.now_filling)); Text(name, style = MaterialTheme.typography.titleMedium) } } } }
        if (!undoing && !stopped && s.phase != Phase.PAUSED) item { val shown = remember { context.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() }
            Note(str(R.string.lock_phone) + if (shown) " " + str(R.string.lock_phone_notice) else "", Modifier.padding(top = 24.dp)) }
    }
    if (stopping) Ask(str(R.string.stop_ask), str(R.string.stop_ask_body), str(R.string.stop_transfer), { crate.stopForGood(); onBack() }, { stopping = false }, cancel = str(R.string.keep_going))
}

@Composable private fun DoneScreen(crate: Cratehop, onHome: () -> Unit, onMatches: () -> Unit, onMissing: () -> Unit, onRun: (String) -> Unit) {
    val runs by crate.runs.collectAsStateWithLifecycle(); val doubts by crate.doubts.collectAsStateWithLifecycle(); val missing by crate.missing.collectAsStateWithLifecycle(); val s by crate.status.collectAsStateWithLifecycle()
    val run = runs.maxByOrNull { it.startedAt }; val added = run?.rows?.sumOf { it.added } ?: s.done; val there = run?.rows?.sumOf { it.alreadyThere } ?: 0; val made = run?.rows?.count { it.created } ?: 0
    // Stopped, undone, nothing new: then the headline says it all, and "every song was found" would not be true.
    val own = s.headline.takeIf { it.isNotBlank() && it != "Done" }; val whole = own == null || s.done > 0; val copied = whole && run != null && (run.kind == Run.Kind.TRANSFER || run.kind == Run.Kind.SYNC)
    val detail = s.detail?.lines()?.filterNot { it.endsWith("waiting for you") || it.endsWith("not found") }?.joinToString("\n")?.ifBlank { null } // both have a row of their own below
    Page(own ?: if (added == 0) str(R.string.done_nothing) else many(R.plurals.done_title, added), detail, onHome, bottom = { Main(str(R.string.go_home), onHome) }) {
        if (whole) item { Spines(1f, str(R.string.state_done), height = 72.dp) }
        if (copied) item { Column(Modifier.padding(top = 16.dp, bottom = 8.dp), Arrangement.spacedBy(4.dp)) { if (made > 0) Body(many(R.plurals.done_new, made)); if (there > 0) Body(many(R.plurals.done_there, there)); if (doubts.isEmpty() && missing.isEmpty()) Body(str(R.string.done_all_found)) } }
        if (doubts.isNotEmpty()) item { Go(many(R.plurals.to_check, doubts.size), str(R.string.to_check_body), Icons.Rounded.Headphones, true, onMatches) }
        if (missing.isNotEmpty()) item { Go(many(R.plurals.not_found, missing.size), str(R.string.not_found_body), Icons.Rounded.SearchOff, onClick = onMissing) }
        item { SyncSwitch(crate) }
        if (run != null && run.undoable) item { Quiet(str(R.string.see_or_undo), { onRun(run.id) }, flush = true) }
    }
}

/** On means daily, unless weekly was chosen in Settings. */
@Composable internal fun SyncSwitch(crate: Cratehop) {
    val set by crate.settings.collectAsStateWithLifecycle(); val ready by crate.loaded.collectAsStateWithLifecycle(); if (!ready) return; val on = set.sync != SyncEvery.OFF
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(MaterialTheme.shapes.medium).toggleable(on, role = Role.Switch) { crate.change(set.copy(sync = if (it) SyncEvery.DAILY else SyncEvery.OFF)) }.heightIn(min = 60.dp).padding(vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(str(R.string.keep_in_sync), style = MaterialTheme.typography.titleMedium); Note(str(when (set.sync) { SyncEvery.OFF -> R.string.sync_off_body; SyncEvery.DAILY -> R.string.sync_daily_body; SyncEvery.WEEKLY -> R.string.sync_weekly_body })) }
        Switch(on, null) }
}

@Composable internal fun MissingScreen(crate: Cratehop, onBack: () -> Unit) {
    val missing by crate.missing.collectAsStateWithLifecycle(); val context = LocalContext.current; var copied by rememberSaveable { mutableStateOf(false) }
    val lists = remember(missing) { missing.groupBy { it.playlist } }; fun text() = lists.entries.joinToString("\n\n") { (p, l) -> p + "\n" + l.joinToString("\n") { line(it) } }
    Page(str(R.string.missing_title), if (missing.isEmpty()) null else str(R.string.missing_body), onBack, bottom = if (missing.isEmpty()) null else { {
        if (copied) Note(str(R.string.copied), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Second(str(R.string.copy_list), { context.copy(text()); copied = true }, icon = Icons.Rounded.ContentCopy); Second(str(R.string.share_list), { context.share(text()) }, icon = Icons.Rounded.Share) } } }) {
        if (missing.isEmpty()) item { Nothing(str(R.string.missing_none), str(R.string.missing_none_body)) }
        lists.forEach { (p, l) -> item { Heading(p) }; items(l) { x -> Column(Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics(mergeDescendants = true) {}) { Text(x.track.title, style = MaterialTheme.typography.titleMedium); Note(x.track.artists.joinToString(", ")); if (x.why != "Not found on YouTube Music") Note(x.why) }; Line() } }
    }
}
private fun line(m: Missing) = m.track.artists.joinToString(", ") + " – " + m.track.title
