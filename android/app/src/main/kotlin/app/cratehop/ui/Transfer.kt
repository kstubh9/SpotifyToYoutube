package app.cratehop.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
import androidx.compose.material3.ripple
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.annotation.DrawableRes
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
    val stopped = s.stuck || s.needs != null && m.fix != null; val doubts by crate.doubts.collectAsStateWithLifecycle(); val touch = remember { MutableInteractionSource() }; val going = s.phase != Phase.PAUSED
    val controls: @Composable ColumnScope.() -> Unit = { Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Plain(R.drawable.s_close, str(R.string.stop_transfer)) { stopping = true }
        // Round while it runs, square when it rests.
        val corner by animateDpAsState(if (going) 38.dp else 26.dp, spring(.5f, 500f), label = "corner"); val shape = RoundedCornerShape(corner)
        Box(Modifier.size(76.dp).gives(touch).background(MaterialTheme.colorScheme.primary, shape).clip(shape).clickable(touch, ripple(), role = Role.Button) { if (going) crate.pause() else crate.resume() }, Alignment.Center) {
            Sym(if (going) R.drawable.s_pause_fill else R.drawable.s_play_arrow_fill, str(if (going) R.string.pause else if (s.stuck) R.string.try_again else R.string.resume), Modifier.size(38.dp), MaterialTheme.colorScheme.onPrimary) }
        if (doubts.isNotEmpty()) Plain(R.drawable.s_headphones, many(R.plurals.to_check, doubts.size), onMatches) else Spacer(Modifier.size(56.dp)) } }
    val roomy = LocalConfiguration.current.screenHeightDp >= 480 && LocalDensity.current.fontScale < 1.6f
    Page(title, onBack = onBack, quiet = true, bottom = if (undoing) null else controls) {
        if (stopped) item { MessagePanel(if (s.stuck) m.copy(button = null) else m, onFix, Modifier.padding(bottom = 20.dp)) } // first, so the way out is in view on any screen
        val name = s.current; if (roomy) item { val size by animateFloatAsState(if (s.moving) 1f else .94f, spring(.7f, 300f), label = "cover")
            Box(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 26.dp), Alignment.Center) { val picture = name ?: str(R.string.app_name); Cover(picture, Covers.of(picture) ?: s.cover, Modifier.fillMaxWidth(if (stopped) .5f else .76f).widthIn(max = 320.dp).aspectRatio(1f).graphicsLayer { scaleX = size; scaleY = size }.shadow(18.dp, MaterialTheme.shapes.extraLarge), MaterialTheme.shapes.extraLarge) } }
        if (name != null || s.song != null) item { Column(Modifier.fillMaxWidth().padding(bottom = 22.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
            if (name != null) Text(name, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(s.song?.takeIf { s.finding } ?: str(if (undoing) R.string.now_undoing else R.string.now_filling_short), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) } }
        item { Progress(s, true) }
        if (stopped) {} else if (panel) item { MessagePanel(if (s.phase == Phase.PAUSED && s.needs == null) m.copy(button = null) else m, onFix, Modifier.padding(top = 20.dp)) }
        else if (m.title != plain && m.title != title || m.body != null) item { Column(Modifier.padding(top = 20.dp).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(2.dp)) { if (m.title != title) Text(m.title, style = MaterialTheme.typography.titleMedium); m.body?.let { Note(it) } } }
        if (!undoing && !stopped && s.phase != Phase.PAUSED) item { Text(str(R.string.lock_phone), Modifier.fillMaxWidth().padding(top = 24.dp), MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium) }
    }
    if (stopping) Ask(str(R.string.stop_ask), str(R.string.stop_ask_body), str(R.string.stop_transfer), { crate.stopForGood(); onBack() }, { stopping = false }, cancel = str(R.string.keep_going))
}

@Composable private fun Plain(@DrawableRes icon: Int, said: String, onClick: () -> Unit) { val touch = remember { MutableInteractionSource() }
    Box(Modifier.size(56.dp).gives(touch).clip(CircleShape).clickable(touch, ripple(), role = Role.Button, onClick = onClick), Alignment.Center) { Sym(icon, said, Modifier.size(28.dp)) } }

@Composable private fun DoneScreen(crate: Cratehop, onHome: () -> Unit, onMatches: () -> Unit, onMissing: () -> Unit, onRun: (String) -> Unit) {
    val runs by crate.runs.collectAsStateWithLifecycle(); val doubts by crate.doubts.collectAsStateWithLifecycle(); val missing by crate.missing.collectAsStateWithLifecycle(); val s by crate.status.collectAsStateWithLifecycle()
    val run = runs.maxByOrNull { it.startedAt }; val added = run?.rows?.sumOf { it.added } ?: s.done; val there = run?.rows?.sumOf { it.alreadyThere } ?: 0; val made = run?.rows?.count { it.created } ?: 0
    // Stopped, undone, nothing new: then the headline says it all, and "every song was found" would not be true.
    val own = s.headline.takeIf { it.isNotBlank() && it != "Done" }; val whole = own == null || s.done > 0; val copied = whole && run != null && (run.kind == Run.Kind.TRANSFER || run.kind == Run.Kind.SYNC)
    val detail = s.detail?.lines()?.filterNot { it.endsWith("waiting for you") || it.endsWith("not found") }?.joinToString("\n")?.ifBlank { null } // both have a row of their own below
    Page(own ?: if (added == 0) str(R.string.done_nothing) else many(R.plurals.done_title, added), detail, onHome, bottom = { Main(str(R.string.go_home), onHome) }) {
        if (whole && run != null) item { val names = run.rows.filter { !it.undone }.sortedByDescending { it.added }.map { it.title }.distinct().take(3); Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy((-28).dp)) { names.forEachIndexed { i, n -> Cover(n, Covers.of(n), Modifier.zIndex((names.size - i).toFloat()).size(112.dp).shadow(8.dp, MaterialTheme.shapes.large), MaterialTheme.shapes.large) } } }
        if (copied) item { Column(Modifier.padding(top = 16.dp, bottom = 8.dp), Arrangement.spacedBy(4.dp)) { if (made > 0) Body(many(R.plurals.done_new, made)); if (there > 0) Body(many(R.plurals.done_there, there)); if (doubts.isEmpty() && missing.isEmpty()) Body(str(R.string.done_all_found)) } }
        if (doubts.isNotEmpty()) item { Go(many(R.plurals.to_check, doubts.size), str(R.string.to_check_body), R.drawable.s_headphones, true, onClick = onMatches); Line() }
        if (missing.isNotEmpty()) item { Go(many(R.plurals.not_found, missing.size), str(R.string.not_found_body), R.drawable.s_search_off, onClick = onMissing); Line() }
        item { SyncSwitch(crate) }
        if (run != null && run.undoable) item { Quiet(str(R.string.see_or_undo), { onRun(run.id) }, flush = true) }
    }
}

/** On means daily, unless weekly was chosen in Settings. */
@Composable internal fun SyncSwitch(crate: Cratehop) {
    val set by crate.settings.collectAsStateWithLifecycle(); val ready by crate.loaded.collectAsStateWithLifecycle(); if (!ready) return; val on = set.sync != SyncEvery.OFF
    Row(Modifier.fillMaxWidth().slab().clip(MaterialTheme.shapes.medium).toggleable(on, role = Role.Switch) { crate.change(set.copy(sync = if (it) SyncEvery.DAILY else SyncEvery.OFF)) }.heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(str(R.string.keep_in_sync), style = MaterialTheme.typography.titleMedium); Note(str(when (set.sync) { SyncEvery.OFF -> R.string.sync_off_body; SyncEvery.DAILY -> R.string.sync_daily_body; SyncEvery.WEEKLY -> R.string.sync_weekly_body })) }
        Switch(on, null) }
}

@Composable internal fun MissingScreen(crate: Cratehop, onBack: () -> Unit) {
    val missing by crate.missing.collectAsStateWithLifecycle(); val context = LocalContext.current; var copied by rememberSaveable { mutableStateOf(false) }
    val lists = remember(missing) { missing.groupBy { it.playlist } }; fun text() = lists.entries.joinToString("\n\n") { (p, l) -> p + "\n" + l.joinToString("\n") { line(it) } }
    Page(str(R.string.missing_title), if (missing.isEmpty()) null else str(R.string.missing_body), onBack, bottom = if (missing.isEmpty()) null else { {
        if (copied) Note(str(R.string.copied), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Second(str(R.string.copy_list), { context.copy(text()); copied = true }, icon = R.drawable.s_content_copy); Second(str(R.string.share_list), { context.share(text()) }, icon = R.drawable.s_share) } } }) {
        if (missing.isEmpty()) item { Nothing(str(R.string.missing_none), str(R.string.missing_none_body)) }
        lists.forEach { (p, l) -> item { Heading(p) }; items(l) { x -> Row(Modifier.fillMaxWidth().slab().padding(10.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Sleeve(x.track.title, url = x.track.cover); Column(Modifier.weight(1f)) { Text(x.track.title, style = MaterialTheme.typography.titleMedium); Note(x.track.artists.joinToString(", ")); if (x.why != "Not found on YouTube Music") Note(x.why) } }; Line() } }
    }
}
private fun line(m: Missing) = m.track.artists.joinToString(", ") + " – " + m.track.title
