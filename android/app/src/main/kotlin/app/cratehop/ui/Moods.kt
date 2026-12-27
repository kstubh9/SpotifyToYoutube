package app.cratehop.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cratehop.R
import app.cratehop.contract.Cratehop
import app.cratehop.contract.MoodGroup
import app.cratehop.contract.Notice
import app.cratehop.contract.PlanRow
import app.cratehop.contract.SplitMode
import app.cratehop.contract.Track

@Composable internal fun MoodScreen(crate: Cratehop, onBack: () -> Unit, onEdit: (String) -> Unit, only: String? = null, onNext: () -> Unit) {
    val plan by crate.plan.collectAsStateWithLifecycle(); val rows = plan?.rows?.filter { if (only != null) it.source.id == only else it.askMood } ?: return Gone(onBack)
    // What the person tapped, until the split has arrived and says the same.
    var wanted by rememberSaveable { mutableStateOf(emptyMap<String, SplitMode>()) }
    fun mode(r: PlanRow) = wanted[r.source.id] ?: r.split?.mode ?: SplitMode.ONE
    LaunchedEffect(plan, wanted) { for (r in rows) { val s = r.split; val w = wanted[r.source.id]; if (s != null && w != null && w != SplitMode.ONE && s.mode != w) crate.setSplit(r.source.id, s.copy(mode = w)) } }
    var failed by rememberSaveable { mutableStateOf(emptyMap<String, String>()) }; val notice by crate.notice.collectAsStateWithLifecycle()
    fun mine(n: Notice) = n.failed && rows.any { it.source.id == n.about && it.split == null && mode(it) != SplitMode.ONE }
    LaunchedEffect(notice) { notice?.let { n -> if (mine(n)) { failed = failed + (n.about!! to n.text); crate.seen(n.id) } } }
    fun sort(id: String) { failed = failed - id; if (only != null) crate.select(id, true); crate.suggestSplit(id) }
    val broken = rows.any { it.source.id in failed && it.split == null && mode(it) != SplitMode.ONE }; val sorting = rows.any { mode(it) != SplitMode.ONE && it.split == null }
    val few = rows.size <= 2; var opened by rememberSaveable { mutableStateOf("") } // many long playlists: one line each until opened, so it stays one quick question
    Page(str(if (only != null) R.string.sort_mood else R.string.mood_title), str(R.string.mood_body), onBack, bottom = { if (sorting) Note(str(if (broken) R.string.mood_broken else R.string.mood_wait)); Main(str(if (only != null) R.string.done else R.string.continue_), onNext, enabled = !sorting) }, mine = ::mine) {
        items(rows, { it.source.id }) { r -> if (!few && opened != r.source.id && !(mode(r) != SplitMode.ONE && r.split == null)) { val now = str(when (mode(r)) { SplitMode.ONE -> R.string.mood_one; SplitMode.SPLIT -> R.string.mood_split; SplitMode.BOTH -> R.string.mood_both })
                Go(r.source.name, many(R.plurals.songs, r.source.count ?: r.toAdd) + "\n" + (r.split?.let { now + ": " + many(R.plurals.playlists, it.groups.size) } ?: now)) { opened = r.source.id }; Line() } else Column(Modifier.padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Sleeve(r.source.name, url = r.source.cover); Column(Modifier.weight(1f)) {
                Text(r.source.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge); Note(many(R.plurals.songs, r.source.count ?: r.toAdd)) } }
            Column(Modifier.selectableGroup()) { for ((m, t, d) in listOf(Triple(SplitMode.ONE, R.string.mood_one, R.string.mood_one_body), Triple(SplitMode.SPLIT, R.string.mood_split, R.string.mood_split_body), Triple(SplitMode.BOTH, R.string.mood_both, R.string.mood_both_body)))
                Choice(str(t), str(d), mode(r) == m) { val idle = mode(r) == SplitMode.ONE || r.source.id in failed; wanted = wanted + (r.source.id to m); if (m == SplitMode.ONE) { failed = failed - r.source.id; crate.setSplit(r.source.id, null) } else r.split.let { s -> if (s == null) { if (idle) sort(r.source.id) } else crate.setSplit(r.source.id, s.copy(mode = m)) } } }
            if (mode(r) != SplitMode.ONE) { val s = r.split
                val why = failed[r.source.id]
                if (s == null && why != null) Panel(str(R.string.mood_failed), why, Tone.BAD, Modifier.padding(top = 8.dp)) { Main(str(R.string.try_again), { sort(r.source.id) }) } else if (s == null) Busy(str(R.string.mood_sorting, r.source.name)) else Panel(many(R.plurals.mood_result, s.groups.size), s.groups.joinToString(", ") { it.name + " " + it.trackUris.size }, modifier = Modifier.padding(top = 8.dp)) {
                    Second(str(R.string.mood_edit), { onEdit(r.source.id) }, icon = R.drawable.s_edit) } } } }
    }
}

@Composable internal fun SplitScreen(crate: Cratehop, id: String, onBack: () -> Unit, onGroup: (String) -> Unit) {
    val plan by crate.plan.collectAsStateWithLifecycle(); val r = plan?.rows?.find { it.source.id == id }; val s = r?.split ?: return Gone(onBack); val total = s.groups.sumOf { it.trackUris.size }
    Page(str(R.string.split_title, r.source.name), str(R.string.split_body), onBack, bottom = { Text(str(R.string.split_total, many(R.plurals.songs, total), many(R.plurals.playlists, s.groups.size)), style = MaterialTheme.typography.titleSmall); Main(str(R.string.done), onBack) }) {
        items(s.groups, { it.id }) { g -> Go(g.name, many(R.plurals.songs, g.trackUris.size)) { onGroup(g.id) }; Line() }
    }
}

@Composable internal fun GroupScreen(crate: Cratehop, id: String, groupId: String, onBack: () -> Unit) {
    val plan by crate.plan.collectAsStateWithLifecycle(); val r = plan?.rows?.find { it.source.id == id }; val s = r?.split; val g = s?.groups?.find { it.id == groupId } ?: return Gone(onBack)
    val songs by produceState<Map<String, Track>?>(null, id) { var m = emptyMap<String, Track>(); safely { m = crate.songs(id).associateBy { it.uri } }; value = m }
    var picked by rememberSaveable { mutableStateOf(emptySet<String>()) }; var dialog by rememberSaveable { mutableStateOf("") }; val list = rememberLazyListState(); val here = remember(picked, g.trackUris) { picked.intersect(g.trackUris.toSet()) }; var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(query, g.trackUris, songs) { if (query.isBlank()) g.trackUris else g.trackUris.filter { u -> songs?.get(u)?.let { t -> t.title.contains(query.trim(), true) || t.artists.any { it.contains(query.trim(), true) } } == true } }
    fun save(groups: List<MoodGroup>) = crate.setSplit(id, s.copy(groups = groups.filter { it.trackUris.isNotEmpty() }))
    fun move(to: String?, name: String = "") {
        val moved = g.trackUris.filter { it in here }; val rest = s.groups.map { x -> when (x.id) { groupId -> x.copy(trackUris = x.trackUris - moved.toSet()); to -> x.copy(trackUris = x.trackUris + moved); else -> x } }
        val left = rest.first { it.id == groupId }.trackUris.isNotEmpty(); picked = emptySet(); dialog = ""; if (!left) onBack()
        save(if (to == null) rest + MoodGroup(generateSequence(1) { it + 1 }.map { "own$it" }.first { n -> s.groups.none { it.id == n } }, name, moved) else rest) }
    if (dialog == "rename") return NameScreen(str(R.string.rename_title), g.name, s.groups.filter { it.id != groupId }.map { it.name.lowercase() }, str(R.string.save), { dialog = "" }) { n -> dialog = ""; save(s.groups.map { if (it.id == groupId) it.copy(name = n) else it }) }
    if (dialog == "new") return NameScreen(str(R.string.new_playlist), "", s.groups.map { it.name.lowercase() }, many(R.plurals.move_songs, here.size), { dialog = "" }) { move(null, it) }
    Page(g.name, many(R.plurals.songs, g.trackUris.size), onBack, state = list, actions = { Quiet(str(R.string.rename), { dialog = "rename" }) },
        bottom = if (here.isEmpty()) null else { { Main(many(R.plurals.move_songs, here.size), { dialog = "move" }) } }) {
        val names = songs
        if (names == null) item { Busy(str(R.string.reading_songs)) } else if (names.isEmpty()) item { Panel(str(R.string.no_song_names), str(R.string.no_song_names_body)) }
        else { item { Note(str(R.string.pick_songs), Modifier.padding(bottom = 8.dp)) }
            if (g.trackUris.size > 40) item(key = "search") { SearchField(query, { query = it }, str(R.string.search_songs)) }
            if (shown.isEmpty()) item { Nothing(str(R.string.no_match, query.trim()), str(R.string.no_match_body)) }
            items(shown, { it }) { uri -> val t = names[uri]; Row(Modifier.fillMaxWidth().slab().clip(MaterialTheme.shapes.medium).toggleable(uri in here, role = Role.Checkbox) { picked = if (it) picked + uri else picked - uri }.heightIn(min = 68.dp).padding(10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Sleeve(t?.title ?: uri, 48.dp, url = t?.cover); Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(t?.title ?: str(R.string.unknown_song), style = MaterialTheme.typography.titleMedium); if (t != null) Note(t.artists.joinToString(", ")) }; Tick(uri in here) }; Line() } }
    }
    if (dialog == "move") AlertDialog({ dialog = "" }, confirmButton = { Quiet(str(R.string.cancel), { dialog = "" }) }, title = { Text(many(R.plurals.move_songs, here.size), style = MaterialTheme.typography.headlineSmall) }, shape = MaterialTheme.shapes.large,
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { for (x in s.groups) if (x.id != groupId) Go(x.name, many(R.plurals.songs, x.trackUris.size)) { move(x.id) }; Line(); Go(str(R.string.new_playlist)) { dialog = "new" } } })
}

/** A page, not a dialog: with the keyboard open and big text, a dialog has no room left. */
@Composable private fun NameScreen(title: String, start: String, taken: List<String>, save: String, onClose: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(start, TextRange(start.length))) }; val clean = name.text.trim(); val used = clean.lowercase() in taken; val ok = clean.isNotEmpty() && !used; val focus = remember { FocusRequester() }
    BackHandler(onBack = onClose); LaunchedEffect(Unit) { focus.requestFocus() }
    Page(title, onBack = onClose, bottom = { Main(save, { onSave(clean) }, enabled = ok) }) { item { OutlinedTextField(name, { if (it.text.length <= 100) name = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(str(R.string.playlist_name)) }, singleLine = true, isError = used, shape = MaterialTheme.shapes.medium,
        supportingText = if (used) { { Text(str(R.string.name_taken)) } } else null, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { if (ok) onSave(clean) })) } }
}
