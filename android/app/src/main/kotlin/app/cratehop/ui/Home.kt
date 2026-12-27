package app.cratehop.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.material3.ripple
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.LinearEasing
import androidx.annotation.DrawableRes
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

@Composable internal fun HomeScreen(crate: Cratehop, onProgress: () -> Unit, onAdd: () -> Unit, onFix: (Fix) -> Unit, onMatches: () -> Unit, onSettings: () -> Unit, onRun: (String) -> Unit = {}, onPlan: () -> Unit = {}) {
    val s by crate.status.collectAsStateWithLifecycle(); val doubts by crate.doubts.collectAsStateWithLifecycle(); val runs by crate.runs.collectAsStateWithLifecycle(); val synced by crate.lastSync.collectAsStateWithLifecycle()
    val last = runs.maxByOrNull { it.startedAt }; val open = runs.any { it.finishedAt == null }
    val active = s.active && (open || s.total > 0 || s.phase != Phase.PAUSED); val reading = s.phase == Phase.READING; val need = s.needs != null || s.stuck; val waiting = s.phase == Phase.READY && crate.plan.collectAsStateWithLifecycle().value != null
    // What a finished job has to say when it is not simply done: stopped, undone, nothing to add.
    val word = s.headline.takeIf { s.phase == Phase.DONE && s.done == 0 && s.detail != null && it.isNotBlank() }; val set by crate.settings.collectAsStateWithLifecycle(); val from by crate.spotify.account.collectAsStateWithLifecycle(); val into by crate.youTubeMusic.account.collectAsStateWithLifecycle()
    val out = if (set.sync == SyncEvery.OFF || last == null || active || reading || need) null else if (from is Account.SignedOut) Need.SIGN_IN_SPOTIFY else if (into is Account.SignedOut) Need.SIGN_IN_YTM else null; val ready by crate.loaded.collectAsStateWithLifecycle()
    if (!ready && !active) return Page(str(R.string.app_name)) { item { Busy(str(R.string.opening)) } }
    val mine = remember(runs) { runs.sortedByDescending { it.startedAt }.flatMap { r -> r.rows.filter { !it.undone } }.distinctBy { it.title } }
    Page(if (word != null) word else str(when { s.needs == Need.NETWORK && active -> R.string.on_hold; need && s.needs != Need.NONE_WAITING_ON_YOUTUBE || out != null -> R.string.home_needs; s.phase == Phase.UNDOING -> R.string.undo_title; s.phase == Phase.PAUSED -> R.string.progress_paused; last == null && !active && !reading -> R.string.home_empty; else -> R.string.tab_home }),
        if (word != null) s.detail else if (last == null && !active && !reading) str(R.string.home_empty_body) else null, actions = { Round(R.drawable.s_settings, str(R.string.settings), onSettings) }) {
        if (active) item(key = "now") { Column(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(12.dp)) { if (need) MessagePanel(statusMessage(s), onFix); Hero(s.current ?: statusMessage(s).title, s.cover.takeIf { s.current == null }, str(R.string.see_progress), onProgress) { Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(2.dp)) {
            Text(s.current ?: statusMessage(s).title, style = MaterialTheme.typography.titleLarge); Progress(s, false) } } } }
        else if (reading) item(key = "now") { Box(Modifier.fillMaxWidth().padding(bottom = 12.dp).slab(MaterialTheme.shapes.large).padding(18.dp, 4.dp)) { Busy(s.headline.ifBlank { str(R.string.state_reading) }, readingDetail(s), s.part, Modifier.keepScreenOn()) } }
        else if (need) item(key = "now") { MessagePanel(statusMessage(s), onFix, Modifier.padding(bottom = 12.dp)) }
        else if (out != null) item(key = "now") { MessagePanel(needMessage(out).copy(body = str(R.string.sync_signed_out)), onFix, Modifier.padding(bottom = 12.dp)) }
        else if (waiting) item(key = "now") { Panel(str(R.string.plan_ready), null, modifier = Modifier.padding(bottom = 12.dp)) { Main(str(R.string.plan_ready_go), onPlan) } }
        else if (last != null) item(key = "now") { val top = last.rows.filter { !it.undone }.maxByOrNull { it.added }?.title ?: mine.firstOrNull()?.title ?: kind(last.kind); val n = last.rows.sumOf { it.added }
            Hero(top, null, str(R.string.see_or_undo), { onRun(last.id) }, Modifier.padding(bottom = 12.dp)) { Text(if (n == 0) str(R.string.nothing_added) else many(R.plurals.songs_added, n), style = MaterialTheme.typography.titleLarge); Note(if (last.rows.isNotEmpty() && last.rows.all { it.undone }) str(R.string.undone) else str(R.string.two_facts, kind(last.kind), whenWas(last.startedAt))) } }
        else item(key = "now") { Move(Modifier.padding(top = 12.dp, bottom = 32.dp)); Main(str(R.string.home_empty_go), onAdd, Modifier.padding(bottom = 16.dp)) }
        if (last != null) item(key = "tiles") { val one: @Composable (Modifier) -> Unit = { m -> if (doubts.isNotEmpty()) Tile(R.drawable.s_headphones, many(R.plurals.to_check, doubts.size), str(R.string.to_check_short), m, onClick = onMatches) else Tile(R.drawable.s_playlist_add, str(R.string.add_playlists), str(R.string.add_playlists_short), m, !active && !reading, onClick = onAdd) }
            if (LocalDensity.current.fontScale > 1.3f) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { one(Modifier.fillMaxWidth()); SyncTile(crate, synced, !active && !reading, Modifier.fillMaxWidth()) }
            else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), Arrangement.spacedBy(10.dp)) { one(Modifier.weight(1f).fillMaxHeight()); SyncTile(crate, synced, !active && !reading, Modifier.weight(1f).fillMaxHeight()) } }
        if (mine.isNotEmpty()) item(key = "mine") { Heading(str(R.string.copied_lists)); val edge = 20.dp
            LazyRow(Modifier.layout { m, c -> val e = edge.roundToPx(); val p = m.measure(c.copy(minWidth = c.maxWidth + e * 2, maxWidth = c.maxWidth + e * 2)); layout(c.maxWidth, p.height) { p.place(-e, 0) } }, contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(mine.take(20), { it.title }) { r -> Column(Modifier.width(128.dp).semantics(mergeDescendants = true) {}) { Cover(r.title, Covers.of(r.title), Modifier.size(128.dp), MaterialTheme.shapes.medium); Text(r.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall); Note(many(R.plurals.songs, r.added + r.alreadyThere)) } } } }
        if (last != null) item(key = "sync") { Box(Modifier.padding(top = 20.dp)) { SyncSwitch(crate) } }
    }
}

/** The large cover on Home, with a glass panel that says what it is about. */
@Composable private fun Hero(name: String, url: String?, said: String, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) { val b = rememberBackdrop(); val touch = remember { MutableInteractionSource() }; val shape = MaterialTheme.shapes.extraLarge; val tall = LocalDensity.current.fontScale > 1.3f
    Box(modifier.fillMaxWidth().gives(touch).clip(shape).clickable(touch, ripple(), onClickLabel = said, role = Role.Button, onClick = onClick), Alignment.BottomStart) {
        Cover(name, url ?: Covers.of(name), Modifier.matchParentSize().backdrop(b)); Spacer(Modifier.fillMaxWidth().then(if (tall) Modifier.height(280.dp) else if (LocalConfiguration.current.screenHeightDp < 480) Modifier.height(190.dp) else if (LocalConfiguration.current.screenWidthDp > 480) Modifier.height(380.dp) else Modifier.aspectRatio(1.06f)))
        Row(Modifier.fillMaxWidth().padding(10.dp).glass(MaterialTheme.shapes.large, b, blur = 18f).padding(start = 18.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp), content = content); Sym(R.drawable.s_chevron_right, said) }
    } }

@Composable private fun Tile(@DrawableRes icon: Int, title: String, detail: String, modifier: Modifier = Modifier, enabled: Boolean = true, turning: Boolean = false, onClick: () -> Unit) { val touch = remember { MutableInteractionSource() }; val shape = MaterialTheme.shapes.large
    val turn = if (turning) rememberInfiniteTransition(label = "turn").animateFloat(0f, -360f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "turn") else null
    Column(modifier.gives(touch).glass(shape).clip(shape).clickable(touch, ripple(), enabled, role = Role.Button, onClick = onClick).padding(16.dp)) { Sym(icon, null, Modifier.padding(bottom = 16.dp).graphicsLayer { rotationZ = turn?.value ?: 0f }, MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium); Note(detail, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } }

/** Looking for new songs shows no progress of its own, so this says that the tap was heard, and when nothing came of it. */
@Composable private fun SyncTile(crate: Cratehop, synced: Long?, free: Boolean, modifier: Modifier) {
    var since by rememberSaveable { mutableStateOf<Long?>(null) }; var before by rememberSaveable { mutableStateOf<Long?>(null) }; var late by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(synced, free) { if (since != null && (synced != before || !free)) { since = null; late = false } }
    LaunchedEffect(since) { since?.let { delay((it + 5 * 60_000 - System.currentTimeMillis()).coerceAtLeast(0)); since = null; late = true } }
    Tile(R.drawable.s_sync, str(R.string.sync_now), if (since != null) str(R.string.syncing) else if (late) str(R.string.sync_late) else synced?.let { str(R.string.last_sync, whenWas(it)) } ?: str(R.string.never_synced), modifier, free && since == null, since != null) { before = synced; late = false; since = System.currentTimeMillis(); crate.syncNow() }
}

@Composable private fun kind(k: Run.Kind) = str(when (k) { Run.Kind.TRANSFER -> R.string.kind_transfer; Run.Kind.SYNC -> R.string.kind_sync; Run.Kind.APPROVED -> R.string.kind_approved; Run.Kind.SWAP -> R.string.kind_swap; Run.Kind.RESTORE -> R.string.kind_restore })
@Composable private fun runLine(r: Run): String { val n = r.rows.sumOf { it.added }; val text = if (n == 0) str(R.string.nothing_added) else many(R.plurals.songs_added, n)
    return str(R.string.two_facts, text, if (r.rows.isNotEmpty() && r.rows.all { it.undone }) str(R.string.undone) else whenWas(r.startedAt)) }

/** What was done, newest first, and what is left to do about it. */
@Composable internal fun ActivityScreen(crate: Cratehop, onRun: (String) -> Unit, onMissing: () -> Unit, onSwaps: () -> Unit) { val runs by crate.runs.collectAsStateWithLifecycle(); val missing by crate.missing.collectAsStateWithLifecycle(); val ready by crate.loaded.collectAsStateWithLifecycle()
    if (!ready) return Page(str(R.string.tab_activity)) { item { Busy(str(R.string.opening)) } }
    Page(str(R.string.tab_activity)) {
        if (runs.isEmpty()) item { Nothing(str(R.string.history_none), str(R.string.history_none_body)) }
        if (missing.isNotEmpty()) item(key = "missing") { Go(many(R.plurals.not_found, missing.size), str(R.string.not_found_body), R.drawable.s_search_off, onClick = onMissing); Line() }
        if (runs.isNotEmpty()) { item(key = "swaps") { Go(str(R.string.swaps_title), str(R.string.swaps_row), R.drawable.s_upgrade, onClick = onSwaps) }; item(key = "h") { Heading(str(R.string.history)) } }
        items(runs.sortedByDescending { it.startedAt }, { it.id }) { r -> Go(kind(r.kind), runLine(r), cover = r.rows.maxByOrNull { it.added }?.title ?: kind(r.kind)) { onRun(r.id) }; Line() } }
}

@Composable internal fun RunScreen(crate: Cratehop, id: String, onBack: () -> Unit) {
    val runs by crate.runs.collectAsStateWithLifecycle(); val s by crate.status.collectAsStateWithLifecycle(); val r = runs.find { it.id == id }; val ready by crate.loaded.collectAsStateWithLifecycle()
    if (r == null && !ready) return Page(str(R.string.history), onBack = onBack) { item { Busy(str(R.string.opening)) } }
    if (r == null) return Page(str(R.string.history), onBack = onBack) { item { Nothing(str(R.string.run_gone), str(R.string.run_gone_body)) } }
    var ask by rememberSaveable { mutableStateOf<String?>(null) } // a row key, "*" for the whole run, "+" for restore. A row key is prefixed with "="
    val free = !s.active && s.phase != Phase.READING; val open = r.rows.filter { !it.undone && (it.added > 0 || it.created) }; val swap = r.kind == Run.Kind.SWAP
    Page(kind(r.kind), runLine(r), onBack) {
        if (s.phase == Phase.UNDOING) item { Column(Modifier.padding(bottom = 16.dp).slab(MaterialTheme.shapes.large).padding(18.dp), Arrangement.spacedBy(8.dp)) { Text(statusMessage(s).title, style = MaterialTheme.typography.titleMedium); Progress(s, false) } }
        else if (!free) item { Panel(null, str(R.string.wait_for_transfer), modifier = Modifier.padding(bottom = 16.dp)) }
        if (r.rows.isEmpty()) item { Nothing(str(R.string.nothing_added), str(R.string.nothing_added_body)) }
        items(r.rows, { it.key }) { x -> Row(Modifier.fillMaxWidth().slab().padding(10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Sleeve(x.title)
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
