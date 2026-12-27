package app.cratehop.ui

import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalAccessibilityManager
import app.cratehop.contract.songPicture
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Animatable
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
    val picks = remember(d.id) { Animatable(0f) }; LaunchedEffect(d.id) { picks.animateTo(1f, spring(.8f, 380f)) }; val slides = Modifier.graphicsLayer { alpha = picks.value.coerceIn(0f, 1f); translationX = (1 - picks.value) * 28.dp.toPx() }
    Page(str(R.string.matches_question), many(R.plurals.left_to_check, left.size), onBack, list, bar = if (held.last != null) { { Undo(held) { at = it } } } else null, solid = playing != null, bottom = { if (!others) Main(str(R.string.same_song), { yes(d.suggestion) }) // with several versions open, each has its own button
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.Center) { Second(str(R.string.not_it), { no(false) }); Quiet(str(R.string.never_ask), { no(true) }) } }, roomy = true) {
        val from: @Composable (Modifier) -> Unit = { m -> Side(m, str(R.string.spotify), d.track.title, d.track.artists, d.track.album, d.track.durationMs, d.track.cover) }
        val into: @Composable (Modifier) -> Unit = { m -> val on = playing == d.suggestion.videoId; Side(m, str(R.string.ytm), d.suggestion.title, d.suggestion.artists, d.suggestion.album, d.suggestion.durationMs, songPicture(d.suggestion.videoId)) { b -> Round(if (on) R.drawable.s_stop else R.drawable.s_play_arrow_fill, str(if (on) R.string.stop else R.string.listen), { playing = if (on) null else d.suggestion.videoId }, Modifier.align(Alignment.BottomEnd).padding(8.dp), b) } }
        item(key = "a") { if (LocalDensity.current.fontScale > 1.3f) Column(slides, Arrangement.spacedBy(16.dp)) { from(Modifier.fillMaxWidth()); into(Modifier.fillMaxWidth()) } else Row(slides, Arrangement.spacedBy(14.dp)) { from(Modifier.weight(1f)); into(Modifier.weight(1f)) } }
        item(key = "b") { Column(Modifier.padding(top = 12.dp)) { Player(crate, d.suggestion, playing == d.suggestion.videoId, { playing = null }); if (others) Second(str(R.string.use_this), { yes(d.suggestion) }, Modifier.fillMaxWidth()) } }
        item(key = "c") { FlowRow(slides.padding(top = 4.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) { for (w in d.why.split("; ").map { plainly(it).replaceFirstChar { c -> c.uppercase() } }.distinct().take(3) + str(R.string.for_playlist, d.playlist)) Text(w, Modifier.glass(MaterialTheme.shapes.large).padding(14.dp, 9.dp), style = MaterialTheme.typography.bodyMedium) } }
        if (d.others.isNotEmpty()) item(key = "d") { Quiet(if (others) str(R.string.hide_others) else many(R.plurals.other_versions, d.others.size), { others = !others }, Modifier.padding(top = 8.dp), flush = true) }
        if (others) items(d.others.distinctBy { it.videoId }, { "o" + it.videoId }) { o -> Column(Modifier.fillMaxWidth().slab(MaterialTheme.shapes.large).padding(14.dp)) { Song(null, o.title, o.artists, o.album, o.durationMs, cover = songPicture(o.videoId))
            Listen(crate, o, playing == o.videoId) { playing = if (it) o.videoId else null }; Second(str(R.string.use_this), { yes(o) }, Modifier.fillMaxWidth().about(str(R.string.use_this), o.title + ", " + o.artists.joinToString())) }; Line() }
    }
}

/** One of the two songs that are compared. [on]: a button on the cover. */
@Composable private fun Side(modifier: Modifier, label: String, title: String, artists: List<String>, album: String?, ms: Long?, cover: String?, on: (@Composable BoxScope.(Backdrop) -> Unit)? = null) = Column(modifier) { val b = rememberBackdrop()
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.large)) { Cover(title, cover, Modifier.fillMaxSize().backdrop(b)); on?.invoke(this, b) }
    Column(Modifier.padding(top = 10.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp)) { Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary); Text(title, style = MaterialTheme.typography.titleMedium); Text(artists.joinToString(", "), style = MaterialTheme.typography.bodyMedium); Note(listOfNotNull(album, length(ms)).joinToString(", ")) } }
private fun length(ms: Long?) = ms?.let { "%d:%02d".format(it / 60000, it / 1000 % 60) }

@Composable private fun Undo(held: Held, onBack: (String) -> Unit) { val c = held.last ?: return
    key(c) { val manager = LocalAccessibilityManager.current; LaunchedEffect(Unit) { delay(manager?.calculateRecommendedTimeoutMillis(4000, containsText = true, containsControls = true) ?: 4000); held.send() } // then the answer is final
        Bar(str(c.said, c.title), held::send) { TextButton({ held.last = null; onBack(c.id) }) { Text(str(R.string.undo), style = MaterialTheme.typography.titleSmall) } } } }

@Composable private fun Song(label: String?, title: String, artists: List<String>, album: String?, ms: Long?, modifier: Modifier = Modifier, cover: String? = null) = Row(modifier.fillMaxWidth().padding(bottom = 10.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Sleeve(title, 64.dp, url = cover)
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { if (label != null) Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary); Text(title, style = MaterialTheme.typography.titleMedium); Text(artists.joinToString(", "), style = MaterialTheme.typography.bodyMedium)
        Note(listOfNotNull(album, length(ms)).joinToString(", ")) } }

/** Plays through the person's own YouTube Music. Nothing loads before they ask. */
@Composable internal fun Listen(crate: Cratehop, song: YtmSong, on: Boolean, onChange: (Boolean) -> Unit) = Player(crate, song, on, onChange) { Second(str(if (on) R.string.stop else R.string.listen), { onChange(!on) }, Modifier.about(str(if (on) R.string.stop else R.string.listen), song.title), icon = if (on) R.drawable.s_stop else R.drawable.s_play_arrow) }
@Composable private fun Player(crate: Cratehop, song: YtmSong, on: Boolean, onChange: (Boolean) -> Unit, button: (@Composable () -> Unit)? = null) { val context = LocalContext.current; var failed by rememberSaveable(song.videoId) { mutableStateOf(false) }; val label = str(R.string.player, song.title)
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { if (on) onChange(false) } // nothing plays on behind the lock screen or in another app
    if (on) key(song.videoId) { AndroidView({ Pages.fill(crate.playerView(it, song.videoId)) }, Modifier.fillMaxWidth().height(210.dp).clip(MaterialTheme.shapes.medium).semantics { contentDescription = label }, onRelease = { it.stopLoading(); it.destroy() }) }
    FlowRow(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp), Arrangement.Center) { button?.invoke()
        Quiet(str(R.string.open_ytm), { failed = !context.open(Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=" + Uri.encode(song.videoId)))) }, Modifier.about(str(R.string.open_ytm), song.title), flush = button == null) }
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
@Composable private fun SwapRow(crate: Cratehop, x: Swap, playing: String?, onPlay: (String?) -> Unit, going: Boolean, broken: String?, onSwap: () -> Unit) = Column(Modifier.fillMaxWidth().slab(MaterialTheme.shapes.large).padding(16.dp)) {
    Song(str(R.string.swap_now, x.playlist), x.now.title, x.now.artists, x.now.album, x.now.durationMs, cover = songPicture(x.now.videoId)); Song(str(R.string.swap_better), x.better.title, x.better.artists, x.better.album, x.better.durationMs, cover = songPicture(x.better.videoId)); Note(x.why)
    Listen(crate, x.better, playing == x.better.videoId) { onPlay(if (it) x.better.videoId else null) }
    if (broken != null) Panel(str(R.string.swap_failed), broken, Tone.BAD, Modifier.padding(vertical = 8.dp))
    if (going) Note(str(R.string.swapping), Modifier.padding(vertical = 14.dp).semantics { liveRegion = LiveRegionMode.Polite })
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onSwap, Modifier.heightIn(min = 48.dp).about(str(if (broken != null) R.string.try_again else R.string.swap_go), x.now.title), shape = CircleShape) { Text(str(if (broken != null) R.string.try_again else R.string.swap_go), style = MaterialTheme.typography.titleSmall) }; Quiet(str(R.string.swap_keep), { crate.skipSwap(x.id) }, Modifier.about(str(R.string.swap_keep), x.now.title)) } }
