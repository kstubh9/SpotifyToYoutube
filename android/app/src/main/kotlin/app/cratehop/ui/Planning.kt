package app.cratehop.ui

import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.keepScreenOn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cratehop.R
import app.cratehop.contract.Certainty
import app.cratehop.contract.Cratehop
import app.cratehop.contract.Phase
import app.cratehop.contract.Plan
import app.cratehop.contract.PlanRow
import app.cratehop.contract.SplitMode
import app.cratehop.contract.Status

/** Playlists long enough that sorting by mood is worth asking about. */
internal val PlanRow.askMood get() = selected && blocked == null && toAdd > 0 && (source.liked || (source.count ?: 0) > 150)
private val PlanRow.idle get() = blocked == null && toAdd == 0
private val PlanRow.unsure get() = blocked == null && toAdd > 0 && certainty == Certainty.CHECK

@Composable private fun outcome(r: PlanRow) = if (r.leftOut > 0 && r.blocked == null) added(r) + "\n" + many(R.plurals.left_out, r.leftOut) else added(r)
@Composable private fun added(r: PlanRow): String = when {
        r.blocked != null -> r.blocked
        r.split != null && r.split.mode == SplitMode.SPLIT -> many(R.plurals.into_moods, r.split.groups.size)
        r.split != null && r.split.mode == SplitMode.BOTH -> many(R.plurals.into_moods_and_one, r.split.groups.size)
        r.toAdd == 0 -> if (r.target != null) str(R.string.all_there, r.target.name) else str(R.string.no_songs)
        r.target == null -> many(R.plurals.new_with, r.toAdd)
        else -> many(R.plurals.adds_to, r.toAdd, r.target.name)
}

@Composable internal fun PlanScreen(crate: Cratehop, onBack: (() -> Unit)?, onFix: (Fix) -> Unit, onTarget: (String) -> Unit, onNext: () -> Unit) {
    val plan by crate.plan.collectAsStateWithLifecycle(); val status by crate.status.collectAsStateWithLifecycle(); var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(plan == null) { if (plan == null && !asked && (status.phase == Phase.IDLE || status.phase == Phase.DONE)) { asked = true; crate.prepare() } }
    val p = remember(plan) { plan?.copy(rows = plan!!.rows.distinctBy { it.source.id }) }
    if (p == null || status.phase == Phase.READING) return PlanLoading(status, onBack, onFix) { crate.prepare() }
    var query by rememberSaveable { mutableStateOf("") }; var showIdle by rememberSaveable { mutableStateOf(false) }
    val found = p.rows.filter { query.isBlank() || it.source.name.contains(query.trim(), true) || it.target?.name?.contains(query.trim(), true) == true }
    val check = found.filter { it.unsure }; val go = found.filter { it.blocked == null && it.toAdd > 0 && !it.unsure }.sortedByDescending { it.source.liked }; val idle = found.filter { it.idle }; val stuck = found.filter { it.blocked != null }
    val usable = p.rows.filter { it.blocked == null && it.toAdd > 0 }; val picked = usable.count { it.selected }
    if (p.rows.isEmpty()) return Page(str(R.string.plan_title), onBack = onBack) { item { Nothing(str(R.string.plan_empty), str(R.string.plan_empty_body)) { Second(str(R.string.read_again), { crate.prepare() }) } } }
    Page(str(R.string.plan_title), if (usable.isEmpty()) null else str(R.string.plan_body), onBack, bottom = if (usable.isEmpty()) null else { {
        Text(if (picked == 0) str(R.string.none_picked) else str(R.string.two_facts, many(R.plurals.playlists, picked), many(R.plurals.songs_to_add, p.songsToAdd)), style = MaterialTheme.typography.titleSmall)
        Main(str(R.string.continue_), onNext, enabled = picked > 0) } }) {
        if (usable.isEmpty()) item { Nothing(str(R.string.plan_done), str(R.string.plan_done_body)) { Second(str(R.string.read_again), { crate.prepare() }) } }
        if (p.rows.size > 8) item(key = "search") { SearchField(query, { query = it }, str(R.string.search_playlists)) }
        if (found.isEmpty()) item { Nothing(str(R.string.no_match, query.trim()), str(R.string.no_match_body)) }
        if (check.isNotEmpty()) { item(key = "check") { UnsureHead() }
            itemsIndexed(check, { _, r -> "c" + r.source.id }) { i, r -> Unsure(r, i == 0, i == check.lastIndex, { crate.select(r.source.id, it) }, { crate.setTarget(r.source.id, r.target?.id) }, { onTarget(r.source.id) }) } }
        if (go.isNotEmpty()) { item(key = "h2") { FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.Center) { Heading(str(R.string.ready_to_copy, go.size)); val all = usable.all { it.selected }
                Quiet(str(if (all) R.string.select_none else R.string.select_all), { usable.forEach { if (it.selected == all) crate.select(it.source.id, !all) } }, Modifier.padding(top = 12.dp)) } }
            items(go, { "r" + it.source.id }) { r -> PlaylistRow(r, { crate.select(r.source.id, it) }, { onTarget(r.source.id) }); Line() } }
        if (stuck.isNotEmpty()) { item(key = "h3") { Heading(str(R.string.cant_copy)) }; items(stuck, { "r" + it.source.id }) { StillRow(it) } }
        if (idle.isNotEmpty()) { item(key = "h4") { val open = showIdle || query.isNotBlank(); val state = str(if (open) R.string.shown else R.string.hidden)
                Row(Modifier.fillMaxWidth().padding(top = 16.dp).clip(MaterialTheme.shapes.medium).toggleable(open, role = Role.Button) { showIdle = it }.heightIn(min = 56.dp).semantics { stateDescription = state }, verticalAlignment = Alignment.CenterVertically) {
                    Text(many(R.plurals.up_to_date, idle.size), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium); Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null) } }
            if (showIdle || query.isNotBlank()) items(idle, { "r" + it.source.id }) { StillRow(it) } }
    }
}

@Composable private fun PlanLoading(s: Status, onBack: (() -> Unit)?, onFix: (Fix) -> Unit, onRead: () -> Unit) = Page(str(R.string.plan_title), onBack = onBack) {
    item { when {
        s.needs != null || s.phase == Phase.WAITING || s.phase == Phase.PAUSED -> MessagePanel(statusMessage(s), { if (it == Fix.RETRY) onRead() else onFix(it) })
        s.active -> Panel(null, str(R.string.wait_for_transfer))
        s.phase == Phase.READING || s.phase == Phase.READY -> Busy(s.headline.ifBlank { str(R.string.state_reading) }, readingDetail(s), s.part, Modifier.keepScreenOn())
        else -> Nothing(str(R.string.not_read_yet), s.detail ?: str(R.string.not_read_yet_body)) { Main(str(R.string.read_playlists), onRead) } } }
}

/** Which playlist, how many, and what to know meanwhile. Reading stops when the phone puts the app to sleep. */
@Composable internal fun readingDetail(s: Status) = listOfNotNull(s.current?.let { if (s.total > 1) it + "\n" + str(R.string.of, s.done + 1, s.total) else it }, s.detail ?: str(R.string.state_reading_body)).joinToString("\n")

@Composable private fun Names(r: PlanRow, modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(2.dp)) { Text(r.source.name, style = MaterialTheme.typography.titleMedium); Note(outcome(r)) }

@Composable private fun PlaylistRow(r: PlanRow, onSelect: (Boolean) -> Unit, onChange: () -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.weight(1f).clip(MaterialTheme.shapes.medium).toggleable(r.selected, role = Role.Checkbox, onValueChange = onSelect).padding(vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Checkbox(r.selected, null); Sleeve(r.source.name); Names(r, Modifier.weight(1f)) }
    val label = str(R.string.change_target, r.source.name); IconButton(onChange) { Icon(Icons.Rounded.Edit, label, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}
@Composable private fun StillRow(r: PlanRow) = Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Sleeve(r.source.name); Names(r, Modifier.weight(1f)) }

/** All open questions in one block, so they read as one short task. Drawn row by row, because a big library can have many. */
@Composable private fun UnsureHead() { val r = MaterialTheme.shapes.medium
    Surface(Modifier.fillMaxWidth().padding(top = 12.dp), r.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)), MaterialTheme.colorScheme.tertiaryContainer) { Column(Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp)) {
        Text(str(R.string.check_these), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge); Text(str(R.string.check_these_body), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium) } } }
@Composable private fun Unsure(r: PlanRow, first: Boolean, last: Boolean, onSelect: (Boolean) -> Unit, onYes: () -> Unit, onChange: () -> Unit) { val c = MaterialTheme.colorScheme; val m = MaterialTheme.shapes.medium
    Surface(Modifier.fillMaxWidth(), if (last) m.copy(topStart = CornerSize(0.dp), topEnd = CornerSize(0.dp)) else RectangleShape, c.tertiaryContainer) { Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp)) {
        if (!first) HorizontalDivider(color = c.onTertiaryContainer.copy(alpha = .3f))
        Row(Modifier.fillMaxWidth().toggleable(r.selected, role = Role.Checkbox, onValueChange = onSelect).padding(top = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Checkbox(r.selected, null, colors = CheckboxDefaults.colors(checkedColor = c.onTertiaryContainer, checkmarkColor = c.tertiaryContainer, uncheckedColor = c.onTertiaryContainer)); Sleeve(r.source.name)
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(r.source.name, style = MaterialTheme.typography.titleMedium); Text(listOfNotNull(added(r), r.reason?.let(::plainPair)).joinToString("\n"), style = MaterialTheme.typography.bodyMedium) } }
        FlowRow(Modifier.fillMaxWidth(), Arrangement.End) { for ((t, f) in listOf(str(R.string.choose_another) to onChange, str(if (r.target != null) R.string.same_playlist else R.string.make_new) to onYes))
            TextButton(f, Modifier.heightIn(min = 48.dp).about(t, r.source.name), colors = ButtonDefaults.textButtonColors(contentColor = c.onTertiaryContainer), shape = m) { Text(t, style = MaterialTheme.typography.titleSmall) } } } } }

@Composable internal fun TargetScreen(crate: Cratehop, id: String, onBack: () -> Unit) {
    val plan by crate.plan.collectAsStateWithLifecycle(); val r = plan?.rows?.find { it.source.id == id } ?: return Gone(onBack); var query by rememberSaveable { mutableStateOf("") }
    val shown = r.choices.filter { query.isBlank() || it.name.contains(query.trim(), true) }
    fun use(target: String?) { crate.setTarget(id, target); onBack() }
    Page(str(R.string.target_title, r.source.name), str(R.string.target_body), onBack) {
        item { Choice(str(R.string.target_new, r.source.name), str(R.string.target_new_body), r.target == null) { use(null) }; Line() }
        if (r.choices.isNotEmpty()) item { Heading(str(R.string.your_ytm_playlists)); if (r.choices.size > 8) SearchField(query, { query = it }, str(R.string.search_playlists)) }
        if (r.choices.isNotEmpty() && shown.isEmpty()) item { Nothing(str(R.string.no_match, query.trim()), str(R.string.no_match_body)) }
        items(shown, { it.id }) { t -> Choice(t.name, listOfNotNull(t.count?.let { many(R.plurals.songs, it) }, if (t.editable) null else str(R.string.not_editable)).joinToString(". ").ifEmpty { null }, r.target?.id == t.id, t.editable) { use(t.id) } }
    }
}

@Composable internal fun Choice(title: String, detail: String?, on: Boolean, enabled: Boolean = true, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).selectable(on, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    .heightIn(min = 56.dp).padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    RadioButton(on, null, enabled = enabled); Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant); if (detail != null) Note(detail) } }

/** From any screen that needs the plan straight back to it. */
internal val LocalToPlan = staticCompositionLocalOf<(() -> Unit)?> { null }
/** The plan was thrown away while a screen that needs it was open. */
@Composable internal fun Gone(onBack: () -> Unit) = Page(str(R.string.gone_title), onBack = onBack) { item { Body(str(R.string.gone_body)); Main(str(R.string.back_to_playlists), LocalToPlan.current ?: onBack, Modifier.padding(top = 16.dp)) } }

@Composable internal fun ConfirmScreen(crate: Cratehop, onBack: () -> Unit, onSwitch: () -> Unit, onStart: () -> Unit) {
    val plan by crate.plan.collectAsStateWithLifecycle(); val p: Plan = plan ?: return Gone(onBack); val rows = p.rows.filter { it.selected && it.blocked == null && it.toAdd > 0 }
    val fresh = p.newPlaylists; val old = rows.count { it.target != null && it.split?.mode != SplitMode.SPLIT }; val unsure = rows.filter { it.unsure && it.target != null }
    Page(many(R.plurals.confirm_title, p.songsToAdd), onBack = onBack, bottom = { Main(many(R.plurals.confirm_go, p.songsToAdd), onStart, enabled = rows.isNotEmpty()) }) {
        item { Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.primaryContainer) { Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
            Column(Modifier.semantics(mergeDescendants = true) {}) { Text(str(R.string.confirm_account), style = MaterialTheme.typography.bodyMedium); Text(p.account.name, style = MaterialTheme.typography.headlineSmall); p.account.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium) } }
            TextButton(onSwitch, Modifier.offset(x = (-12).dp).heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) { Text(str(R.string.not_you), style = MaterialTheme.typography.titleSmall) } } } }
        item { Heading(str(R.string.what_happens)); Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (old > 0) Body(many(R.plurals.confirm_old, old)); if (fresh > 0) Body(many(R.plurals.confirm_new, fresh)); Body(str(R.string.confirm_time, time(p.estimateMinutes))); Body(str(R.string.confirm_first)); Body(str(R.string.confirm_never)) } }
        if (unsure.isNotEmpty()) item { Panel(str(R.string.confirm_unsure), null, Tone.ATTENTION, Modifier.padding(top = 20.dp)) { for (r in unsure.take(6)) Text(str(R.string.goes_into, r.source.name, r.target!!.name), style = MaterialTheme.typography.bodyLarge); if (unsure.size > 6) Text(many(R.plurals.and_more, unsure.size - 6), style = MaterialTheme.typography.bodyLarge) } }
        if (p.warnings.isNotEmpty()) item { Panel(str(R.string.good_to_know), p.warnings.joinToString("\n\n"), modifier = Modifier.padding(top = 20.dp)) }
    }
}
