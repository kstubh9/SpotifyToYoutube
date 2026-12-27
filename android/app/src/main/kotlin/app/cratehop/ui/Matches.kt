package app.cratehop.ui

import androidx.compose.runtime.SideEffect
import android.content.Intent
import android.net.Uri
import app.cratehop.web.Pages
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cratehop.R
import app.cratehop.contract.Cratehop
import app.cratehop.contract.Notice
import app.cratehop.contract.Phase
import app.cratehop.contract.Swap
import app.cratehop.contract.YtmSong

/** A choice that can still be taken back. It is sent when the next one is made, or when the screen goes away. */
private class Said(val id: String, val said: Int, val title: String, val send: () -> Unit)
private class Held { var last by mutableStateOf<Said?>(null); var sent by mutableStateOf(emptySet<String>())
    fun send() { last?.let { sent = sent + it.id; last = null; it.send() } }
    fun choose(c: Said) { send(); last = c }
    fun hides(id: String) = id == last?.id || id in sent }
@Composable private fun held(): Held { val h = remember { Held() }; DisposableEffect(Unit) { onDispose { h.send() } }; LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { h.send() }; return h }

@Composable internal fun MatchesScreen(crate: Cratehop, onBack: () -> Unit) {
    val all by crate.doubts.collectAsStateWithLifecycle(); val held = held(); val left = all.filterNot { held.hides(it.id) }
    // The question on screen stays, also when a running transfer brings new ones.
    var at by rememberSaveable { mutableStateOf<String?>(null) }; val d = left.find { it.id == at } ?: left.firstOrNull(); SideEffect { at = d?.id }; val list = rememberLazyListState()
    var others by rememberSaveable(d?.id) { mutableStateOf(false) }; var playing by rememberSaveable(d?.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(d?.id) { list.scrollToItem(0) }
    fun yes(song: YtmSong) = held.choose(Said(d!!.id, R.string.said_same, d.track.title) { crate.approve(d.id, song) })
    fun no(forever: Boolean) = held.choose(Said(d!!.id, if (forever) R.string.said_never else R.string.said_no, d.track.title) { crate.reject(d.id, forever) })
    if (d == null) return Page(str(R.string.matches_title), onBack = onBack, bar = if (held.last != null) { { Undo(held) { at = it } } } else null, bottom = { Main(str(R.string.done), onBack) }) { item { Nothing(str(R.string.matches_none), str(R.string.matches_none_body)) } }
    Page(str(R.string.matches_question), many(R.plurals.left_to_check, left.size), onBack, list, bar = if (held.last != null) { { Undo(held) { at = it } } } else null, bottom = { if (!others) Main(str(R.string.same_song), { yes(d.suggestion) }) // with several versions open, each has its own button
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.Center) { Second(str(R.string.not_it), { no(false) }); Quiet(str(R.string.never_ask), { no(true) }) } }, roomy = true) {
        item(key = "a") { Song(str(R.string.on_spotify), d.track.title, d.track.artists, d.track.album, d.track.durationMs) }
        item(key = "b") { Line(); Song(str(R.string.suggested), d.suggestion.title, d.suggestion.artists, d.suggestion.album, d.suggestion.durationMs, Modifier.padding(top = 16.dp)); Listen(crate, d.suggestion, playing == d.suggestion.videoId) { playing = if (it) d.suggestion.videoId else null }; if (others) Second(str(R.string.use_this), { yes(d.suggestion) }, Modifier.fillMaxWidth()) }
        item(key = "c") { Note(str(R.string.why_asking, plainly(d.why)), Modifier.padding(top = 12.dp)); Note(str(R.string.for_playlist, d.playlist), Modifier.padding(top = 4.dp)) }
        if (d.others.isNotEmpty()) item(key = "d") { Quiet(if (others) str(R.string.hide_others) else many(R.plurals.other_versions, d.others.size), { others = !others }, Modifier.padding(top = 4.dp), flush = true) }
        if (others) items(d.others.distinctBy { it.videoId }, { "o" + it.videoId }) { o -> Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) { Song(null, o.title, o.artists, o.album, o.durationMs)
            Listen(crate, o, playing == o.videoId) { playing = if (it) o.videoId else null }; Second(str(R.string.use_this), { yes(o) }, Modifier.fillMaxWidth().about(str(R.string.use_this), o.title + ", " + o.artists.joinToString())) }; Line() }
    }
}

@Composable private fun Undo(held: Held, onBack: (String) -> Unit) { val c = held.last ?: return
    Bar(str(c.said, c.title)) { TextButton({ held.last = null; onBack(c.id) }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inversePrimary)) { Text(str(R.string.undo), style = MaterialTheme.typography.titleSmall) } } }

@Composable private fun Song(label: String?, title: String, artists: List<String>, album: String?, ms: Long?, modifier: Modifier = Modifier, small: Boolean = label == null) = Column(modifier.fillMaxWidth().padding(bottom = 12.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp)) {
    if (label != null) Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary); Text(title, style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall); Body(artists.joinToString(", "))
    Note(listOfNotNull(album, ms?.let { "%d:%02d".format(it / 60000, it / 1000 % 60) }).joinToString(", ")) }

/** Plays through the person's own YouTube Music. Nothing loads before they ask. */
@Composable internal fun Listen(crate: Cratehop, song: YtmSong, on: Boolean, onChange: (Boolean) -> Unit) { val context = LocalContext.current; var failed by rememberSaveable(song.videoId) { mutableStateOf(false) }; val label = str(R.string.player, song.title)
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { if (on) onChange(false) } // nothing plays on behind the lock screen or in another app
    if (on) key(song.videoId) { AndroidView({ Pages.fill(crate.playerView(it, song.videoId)) }, Modifier.fillMaxWidth().height(210.dp).semantics { contentDescription = label }, onRelease = { it.stopLoading(); it.destroy() }) }
    FlowRow(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp), Arrangement.Center) { Second(str(if (on) R.string.stop else R.string.listen), { onChange(!on) }, Modifier.about(str(if (on) R.string.stop else R.string.listen), song.title), icon = if (on) Icons.Rounded.Stop else Icons.Rounded.PlayArrow)
        Quiet(str(R.string.open_ytm), { failed = !context.open(Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=" + Uri.encode(song.videoId)))) }, Modifier.about(str(R.string.open_ytm), song.title)) }
    if (failed) Note(str(R.string.cant_open), color = MaterialTheme.colorScheme.error) }

@Composable internal fun SwapsScreen(crate: Cratehop, onBack: () -> Unit, onFix: (Fix) -> Unit) {
    val found by crate.swaps.collectAsStateWithLifecycle(); val s by crate.status.collectAsStateWithLifecycle(); val runs by crate.runs.collectAsStateWithLifecycle(); val notice by crate.notice.collectAsStateWithLifecycle()
    var asked by remember { mutableStateOf(false) }; var failed by rememberSaveable { mutableStateOf<String?>(null) }; var playing by rememberSaveable { mutableStateOf<String?>(null) }
    var going by rememberSaveable { mutableStateOf(emptySet<String>()) }; var broken by rememberSaveable { mutableStateOf(emptyMap<String, String>()) }; val swaps = found; val busy = s.active
    fun look() { failed = null; asked = true; crate.findBetterVersions() }
    fun ofSearch(n: Notice) = n.failed && asked && swaps == null && runs.none { it.id == n.about }
    fun ofSwap(n: Notice) = n.failed && swaps?.any { it.id == n.about } == true
    LaunchedEffect(notice, swaps == null) { notice?.let { n -> if (ofSearch(n)) { asked = false; failed = n.text; crate.seen(n.id) } else if (ofSwap(n)) { going = going - n.about!!; broken = broken + (n.about to n.text); crate.seen(n.id) } } }
    Page(str(R.string.swaps_title), str(R.string.swaps_body), onBack, mine = { ofSearch(it) || ofSwap(it) }) {
        if (s.needs != null || s.phase == Phase.WAITING || s.phase == Phase.PAUSED) item { MessagePanel(statusMessage(s), onFix, Modifier.padding(bottom = 16.dp)) }
        val why = failed
        when {
            swaps == null && why != null -> item { Panel(str(R.string.swaps_failed), why, Tone.BAD) { Main(str(R.string.try_again), { look() }, enabled = !busy) } }
            swaps == null && asked -> item { Busy(str(R.string.swaps_looking), str(R.string.swaps_looking_body), if (s.phase == Phase.READING) s.part else null) }
            swaps == null -> item { Main(str(R.string.swaps_go), { look() }, enabled = !busy); if (busy) Note(str(R.string.wait_for_transfer), Modifier.padding(top = 8.dp)) }
            swaps.isEmpty() -> item { Nothing(str(R.string.swaps_none), str(R.string.swaps_none_body)) { Second(str(R.string.look_again), { look() }, enabled = !busy) } }
            else -> items(swaps, { it.id }) { x -> SwapRow(crate, x, playing, { playing = it }, x.id in going, broken[x.id]) { broken = broken - x.id; going = going + x.id; crate.swap(x.id) }; Line() }
        }
    }
}
@Composable private fun SwapRow(crate: Cratehop, x: Swap, playing: String?, onPlay: (String?) -> Unit, going: Boolean, broken: String?, onSwap: () -> Unit) = Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
    Song(str(R.string.swap_now, x.playlist), x.now.title, x.now.artists, x.now.album, x.now.durationMs, small = true); Song(str(R.string.swap_better), x.better.title, x.better.artists, x.better.album, x.better.durationMs); Note(x.why)
    Listen(crate, x.better, playing == x.better.videoId) { onPlay(if (it) x.better.videoId else null) }
    if (broken != null) Panel(str(R.string.swap_failed), broken, Tone.BAD, Modifier.padding(vertical = 8.dp))
    if (going) Note(str(R.string.swapping), Modifier.padding(vertical = 14.dp).semantics { liveRegion = LiveRegionMode.Polite })
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onSwap, Modifier.heightIn(min = 48.dp).about(str(if (broken != null) R.string.try_again else R.string.swap_go), x.now.title), shape = MaterialTheme.shapes.medium) { Text(str(if (broken != null) R.string.try_again else R.string.swap_go), style = MaterialTheme.typography.titleSmall) }; Quiet(str(R.string.swap_keep), { crate.skipSwap(x.id) }, Modifier.about(str(R.string.swap_keep), x.now.title)) } }
