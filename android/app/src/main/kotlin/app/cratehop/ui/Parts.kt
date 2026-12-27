package app.cratehop.ui

import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.ime
import android.text.BidiFormatter
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cratehop.R
import app.cratehop.contract.Cratehop
import app.cratehop.contract.Notice
import kotlinx.coroutines.delay

@Composable internal fun str(@StringRes id: Int, vararg a: Any) = stringResource(id, *whole(a))
/** Plural with the number first; more arguments follow it. */
@Composable internal fun many(@PluralsRes id: Int, n: Int, vararg more: Any) = pluralStringResource(id, n, n, *whole(more))
/** A name written right to left keeps its place in an English sentence. */
private fun whole(a: Array<out Any>) = Array(a.size) { i -> a[i].let { if (it is String) BidiFormatter.getInstance(false).unicodeWrap(it) else it } }

/** Where [Page] finds the newest notice. Set once, at the top of the app. */
internal val LocalCrate = staticCompositionLocalOf<Cratehop?> { null }

/** One line that says what just happened. Good news leaves by itself; a failure stays until it is closed. */
@Composable internal fun NoticeBar(n: Notice, onSeen: () -> Unit) { val seen by rememberUpdatedState(onSeen); val manager = LocalAccessibilityManager.current
    LaunchedEffect(n.id) { if (!n.failed) { delay(manager?.calculateRecommendedTimeoutMillis(6000, containsText = true, containsControls = true) ?: 6000); seen() } }
    Bar(n.text, onSeen) { if (n.failed) IconButton(onSeen) { Sym(R.drawable.s_close, str(R.string.close_message), Modifier.size(20.dp)) } } }

/** What the glass pills at the bottom float over. Null = nothing to see through. */
internal val LocalBehind = compositionLocalOf<Backdrop?> { null }
/** A small glass pill. It rises when it comes, and a finger can push it away to any side but up. */
@Composable internal fun Bar(text: String, onGone: () -> Unit, action: @Composable () -> Unit) { val gone by rememberUpdatedState(onGone); val scope = rememberCoroutineScope(); val x = remember { Animatable(0f) }; val y = remember { Animatable(0f) }; val come = remember { Animatable(0f) }; val far = with(LocalDensity.current) { 64.dp.toPx() }
    LaunchedEffect(Unit) { come.animateTo(1f, spring(.75f, 420f)) }
    val shape = MaterialTheme.shapes.extraLarge; val back = LocalBehind.current; val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), Alignment.Center) { Row(Modifier.graphicsLayer { translationX = x.value; translationY = y.value + (1 - come.value) * 20.dp.toPx(); alpha = come.value.coerceIn(0f, 1f) * (1 - maxOf(abs(x.value), y.value) / (far * 5)).coerceIn(0f, 1f) }
        .semantics { dismiss { gone(); true } }
        .pointerInput(Unit) { detectDragGestures(onDragCancel = { scope.launch { x.animateTo(0f) }; scope.launch { y.animateTo(0f) } }, onDragEnd = { scope.launch {
            if (abs(x.value) > far) { x.animateTo(if (x.value > 0) far * 5 else -far * 5, tween(160)); gone() } else if (y.value > far / 2) { y.animateTo(far * 5, tween(160)); gone() } else { launch { x.animateTo(0f, spring(.7f, 500f)) }; y.animateTo(0f, spring(.7f, 500f)) } } }) { e, by -> e.consume(); scope.launch { x.snapTo(x.value + by.x); y.snapTo((y.value + by.y).coerceAtLeast(0f)) } } }
        .then(if (back != null) Modifier.glass(shape, back) else Modifier.background(c.surfaceContainerHighest, shape)).heightIn(min = 48.dp).padding(start = 18.dp, end = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f, false).semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 10.dp).padding(end = 12.dp), color = c.onSurface, style = MaterialTheme.typography.titleSmall); action() } } }

/** Inside the three tabs: the room that the tab bar takes at the bottom. The background is drawn once behind all of them. */
internal val LocalTabRoom = compositionLocalOf<Dp?> { null }

/**
 * Every screen. The title scrolls with the content, so big text never eats a small phone.
 * [bottom] is a glass panel in reach of the thumb, with the list passing behind it; on very low windows it moves to the end of the list instead, sooner when it is tall ([roomy]).
 * In short windows the title moves up beside the back button, and with [quiet] always. [bar] and notices are always in view; [mine] = notices the screen shows itself.
 * [solid]: a web page is on screen, which glass cannot show through.
 */
@Composable internal fun Page(title: String, intro: String? = null, onBack: (() -> Unit)? = null, state: LazyListState = rememberLazyListState(), actions: @Composable RowScope.() -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null, roomy: Boolean = false, bar: (@Composable () -> Unit)? = null, mine: (Notice) -> Boolean = { false }, quiet: Boolean = false, solid: Boolean = false, content: LazyListScope.() -> Unit) = Surface(Modifier.fillMaxSize(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
    val room = LocalTabRoom.current; val back = rememberBackdrop()
    if (room == null && solid) Ambient()
    BoxWithConstraints {
        val tab = room != null && LocalDensity.current.fontScale < 1.3f; val short = tab || maxHeight < 420.dp && LocalDensity.current.fontScale < 1.3f; val typing = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }; val pinned = (maxHeight - typing) / LocalDensity.current.fontScale >= if (roomy) 380.dp else 300.dp; val edge = if (maxWidth < 360.dp) 16.dp else 20.dp; val side = maxOf(edge, (maxWidth - 600.dp) / 2)
        val safe = WindowInsets.safeDrawing.asPaddingValues(); val dir = LocalLayoutDirection.current; val start = maxOf(side, safe.calculateStartPadding(dir) + edge); val end = maxOf(side, safe.calculateEndPadding(dir) + edge)
        val inline = bottom != null && !pinned; val low = if (typing > 0.dp) safe.calculateBottomPadding() else maxOf(room ?: 0.dp, safe.calculateBottomPadding()); val crate = LocalCrate.current; val notice = crate?.notice?.collectAsStateWithLifecycle()?.value?.takeIf { !mine(it) }
        val over = bar != null || notice != null || bottom != null && pinned; var tall by remember { mutableIntStateOf(0) }; val covered = if (over) with(LocalDensity.current) { tall.toDp() } else low
        Box(if (solid) Modifier else Modifier.backdrop(back)) { if (room == null && !solid) Ambient()
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(top = safe.calculateTopPadding()).padding(start = start - 4.dp, end = end - 4.dp).heightIn(min = 60.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                if (onBack != null) Round(R.drawable.s_arrow_back, str(R.string.back), onBack)
                if (short || quiet) Text(title, Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = if (quiet) MaterialTheme.typography.titleMedium else if (tab && fitsLarge(title)) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall) else Spacer(Modifier.weight(1f)); actions()
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state, PaddingValues(start, 0.dp, end, 24.dp + covered)) {
                if (!short && !quiet || intro != null) item(key = "title") { Column(Modifier.padding(bottom = 18.dp, top = 4.dp)) {
                    if (!short && !quiet) Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                    if (intro != null) Text(intro, Modifier.padding(top = if (short) 0.dp else 8.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                content()
                if (inline) item(key = "bottom") { Column(Modifier.padding(top = 24.dp), Arrangement.spacedBy(8.dp)) { bottom!!() } }
            }
        } }
        if (over) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { tall = it.height }.padding(start = start - 8.dp, end = end - 8.dp, top = 8.dp, bottom = low + if (room == null) 12.dp else 8.dp), Arrangement.spacedBy(8.dp)) {
            CompositionLocalProvider(LocalBehind provides back.takeIf { !solid }) { if (notice != null) key(notice.id) { NoticeBar(notice) { crate.seen(notice.id) } }; bar?.invoke() }
            if (bottom != null && pinned) { val shape = MaterialTheme.shapes.extraLarge
                Column(Modifier.fillMaxWidth().then(if (solid) Modifier.background(MaterialTheme.colorScheme.surfaceContainer, shape) else Modifier.glass(shape, back)).padding(12.dp), Arrangement.spacedBy(8.dp)) { bottom() } } }
    }
}

/** Short enough to stand large beside the buttons. */
private fun fitsLarge(t: String) = t.length <= 16

/** Gives a little when it is pressed. */
@Composable internal fun Modifier.gives(touch: MutableInteractionSource): Modifier { val down by touch.collectIsPressedAsState(); val s by animateFloatAsState(if (down) .965f else 1f, spring(.55f, 700f), label = "press"); return graphicsLayer { scaleX = s; scaleY = s } }

/** A round glass button with a picture only. */
@Composable internal fun Round(@DrawableRes icon: Int, said: String, onClick: () -> Unit, modifier: Modifier = Modifier, behind: Backdrop? = null, size: Dp = 48.dp, tint: Color = MaterialTheme.colorScheme.onSurface, enabled: Boolean = true) { val touch = remember { MutableInteractionSource() }
    Box(modifier.size(size).gives(touch).glass(CircleShape, behind, blur = 9f).clip(CircleShape).clickable(touch, ripple(), enabled, role = Role.Button, onClick = onClick), Alignment.Center) { Sym(icon, said, Modifier.size(size / 2), tint) } }

@Composable internal fun Main(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) { val touch = remember { MutableInteractionSource() }
    Button(onClick, modifier.fillMaxWidth().gives(touch).heightIn(min = 56.dp), enabled, CircleShape,
        if (danger) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(), interactionSource = touch) { Text(text, textAlign = TextAlign.Center) } }
@Composable internal fun Second(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) { val touch = remember { MutableInteractionSource() }; val on = MaterialTheme.colorScheme.onSurface
    Button(onClick, modifier.gives(touch).heightIn(min = 48.dp), enabled, CircleShape, ButtonDefaults.buttonColors(on.copy(alpha = .09f), on, on.copy(alpha = .05f), on.copy(alpha = .38f)), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp), interactionSource = touch) {
        if (icon != null) Sym(icon, null, Modifier.padding(end = 8.dp).size(20.dp)); Text(text, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) } }
@Composable internal fun Quiet(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true, flush: Boolean = false) = TextButton(onClick, modifier.then(if (flush) Modifier.offset(x = (-12).dp) else Modifier).heightIn(min = 48.dp), enabled, CircleShape,
    if (danger) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) { Text(text, style = MaterialTheme.typography.titleSmall, textAlign = if (flush) TextAlign.Start else TextAlign.Center) }

/** The round tick of a list row. The row itself is what gets tapped and read out. */
@Composable internal fun Tick(on: Boolean, enabled: Boolean = true) { val c = MaterialTheme.colorScheme; val s by animateFloatAsState(if (on) 1f else 0f, spring(.6f, 600f), label = "tick")
    Box(Modifier.size(28.dp).drawBehind { drawCircle(c.onSurface.copy(alpha = .3f), size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx())); drawCircle(c.primary.copy(alpha = if (enabled) 1f else .4f), size.minDimension / 2 * s.coerceIn(0f, 1f)) }, Alignment.Center) {
        Sym(R.drawable.s_check, null, Modifier.size(20.dp).graphicsLayer { scaleX = s; scaleY = s; alpha = s.coerceIn(0f, 1f) }, c.onPrimary) } }

@Composable internal fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(top = 24.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
@Composable internal fun Body(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodyLarge)
@Composable internal fun Note(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Text(text, modifier, color, style = MaterialTheme.typography.bodyMedium)
/** The gap between two rows: each is a card of its own. */
@Composable internal fun Line() = Spacer(Modifier.height(6.dp))

/** A row that opens something. [cover]: the name of a playlist whose picture stands in front. */
@Composable internal fun Go(title: String, detail: String? = null, @DrawableRes icon: Int? = null, attention: Boolean = false, cover: String? = null, onClick: () -> Unit) { val touch = remember { MutableInteractionSource() }; val shape = MaterialTheme.shapes.medium
    Row(Modifier.fillMaxWidth().gives(touch).then(if (attention) Modifier.background(MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = .6f), shape) else Modifier.slab(shape)).clip(shape)
        .clickable(touch, ripple(), role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(horizontal = if (cover != null) 10.dp else 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        val on = if (attention) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface
        if (cover != null) Sleeve(cover) else if (icon != null) Sym(icon, null, tint = if (attention) on else MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(title, style = MaterialTheme.typography.titleMedium, color = on); if (detail != null) Note(detail, color = if (attention) on else MaterialTheme.colorScheme.onSurfaceVariant) }
        Sym(R.drawable.s_chevron_right, null, tint = if (attention) on else MaterialTheme.colorScheme.onSurfaceVariant)
    } }

enum class Tone { PLAIN, ATTENTION, BAD }
/** A tinted block: one message, at most one main action. Announced by TalkBack when it appears. */
@Composable internal fun Panel(title: String?, body: String?, tone: Tone = Tone.PLAIN, modifier: Modifier = Modifier, content: (@Composable ColumnScope.() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme; val (back, on) = when (tone) { Tone.PLAIN -> Color.Transparent to c.onSurface; Tone.ATTENTION -> c.tertiaryContainer.copy(alpha = .6f) to c.onTertiaryContainer; Tone.BAD -> c.errorContainer to c.onErrorContainer }
    Surface(modifier.fillMaxWidth().then(if (tone == Tone.PLAIN) Modifier.slab(MaterialTheme.shapes.large) else Modifier), MaterialTheme.shapes.large, back, on) { Column(Modifier.padding(18.dp), Arrangement.spacedBy(12.dp)) {
        if (title != null || body != null) Column(Modifier.semantics(mergeDescendants = true) { if (tone != Tone.PLAIN) liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(4.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium); if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium) }
        content?.invoke(this) } }
}

/** The label says what the button is about, for when its row is not in sight: "Undo: Gym". The visible word comes first, for voice control. */
@Composable internal fun Modifier.about(action: String, what: String): Modifier { val label = str(R.string.labelled, action, what); return semantics { contentDescription = label } }

/** Nothing here yet, or nothing left to do. */
@Composable internal fun Nothing(title: String, body: String, modifier: Modifier = Modifier, content: (@Composable ColumnScope.() -> Unit)? = null) = Column(modifier.fillMaxWidth().padding(vertical = 24.dp), Arrangement.spacedBy(12.dp)) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall); Body(body); content?.invoke(this) }

@Composable internal fun Busy(label: String, detail: String? = null, progress: Float? = null, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth().padding(vertical = 16.dp), Arrangement.spacedBy(12.dp)) {
    Wave(progress, label); Text(label, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium); if (detail != null) Note(detail) }

/** Asks before anything that removes or stops. The confirm button says what happens. */
@Composable internal fun Ask(title: String, body: String, confirm: String, onConfirm: () -> Unit, onClose: () -> Unit, danger: Boolean = true, cancel: String = str(R.string.cancel)) = AlertDialog(onClose,
    confirmButton = { Quiet(confirm, { onClose(); onConfirm() }, danger = danger) }, dismissButton = { Quiet(cancel, onClose) }, title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
    text = { Text(body, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyLarge) }, shape = MaterialTheme.shapes.large)

@Composable internal fun SearchField(value: String, onChange: (String) -> Unit, label: String) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth().padding(bottom = 8.dp), label = { Text(label) }, singleLine = true, shape = CircleShape, leadingIcon = { Sym(R.drawable.s_search, null) }, colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = .45f), focusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = .7f), unfocusedBorderColor = Color.Transparent),
        trailingIcon = if (value.isEmpty()) null else { { IconButton({ onChange("") }) { Sym(R.drawable.s_close, str(R.string.clear_search)) } } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
}

@Composable internal fun time(minutes: Int): String = when {
    minutes < 1 -> str(R.string.time_moment); minutes < 60 -> many(R.plurals.time_minutes, minutes)
    minutes < 48 * 60 -> many(R.plurals.time_hours, (minutes + 30) / 60); else -> many(R.plurals.time_days, (minutes + 719) / 1440) }
@Composable internal fun whenWas(at: Long): String = DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_SHOW_TIME)
/** "14:32", with the day when it is not today. */
@Composable internal fun clock(at: Long): String = DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(at)) 0 else DateUtils.FORMAT_SHOW_WEEKDAY)

internal fun Context.copy(text: String) { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("SongMover", text)) }
internal fun Context.share(text: String) { open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
/** False when no app or settings page answers. */
internal fun Context.open(intent: Intent): Boolean = try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
