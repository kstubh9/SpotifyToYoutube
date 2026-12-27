package app.cratehop.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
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
    Bar(n.text) { IconButton(onSeen) { Icon(Icons.Rounded.Close, str(R.string.close_message)) } } }
@Composable internal fun Bar(text: String, action: @Composable () -> Unit) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.inverseSurface) { Row(Modifier.padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium); action() } }

/**
 * Every screen. The title scrolls with the content, so big text never eats a small phone.
 * [bottom] stays in reach of the thumb; on very low windows it moves to the end of the list instead, sooner when it is tall ([roomy]).
 * In short windows the title moves up beside the back button. [bar] and notices are always in view; [mine] = notices the screen shows itself.
 */
@Composable internal fun Page(title: String, intro: String? = null, onBack: (() -> Unit)? = null, state: LazyListState = rememberLazyListState(), actions: @Composable RowScope.() -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null, roomy: Boolean = false, bar: (@Composable () -> Unit)? = null, mine: (Notice) -> Boolean = { false }, content: LazyListScope.() -> Unit) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    BoxWithConstraints {
        val short = maxHeight < 420.dp && LocalDensity.current.fontScale < 1.3f; val typing = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }; val pinned = (maxHeight - typing) / LocalDensity.current.fontScale >= if (roomy) 380.dp else 300.dp; val edge = if (maxWidth < 360.dp) 16.dp else 20.dp; val side = maxOf(edge, (maxWidth - 600.dp) / 2)
        val safe = WindowInsets.safeDrawing.asPaddingValues(); val dir = LocalLayoutDirection.current; val start = maxOf(side, safe.calculateStartPadding(dir) + edge); val end = maxOf(side, safe.calculateEndPadding(dir) + edge)
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(top = safe.calculateTopPadding()).padding(start = start - 12.dp, end = end - 12.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, str(R.string.back)) }
                if (short) Text(title, Modifier.weight(1f).padding(start = if (onBack == null) 12.dp else 4.dp).semantics { heading() }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineSmall) else Spacer(Modifier.weight(1f)); actions()
            }
            val inline = bottom != null && !pinned
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state, PaddingValues(start, 0.dp, end, 24.dp + if (bottom == null || inline) safe.calculateBottomPadding() else 0.dp)) {
                if (!short || intro != null) item(key = "title") { Column(Modifier.padding(bottom = 16.dp)) {
                    if (!short) Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                    if (intro != null) Text(intro, Modifier.padding(top = if (short) 0.dp else 8.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                content()
                if (inline) item(key = "bottom") { Column(Modifier.padding(top = 24.dp), Arrangement.spacedBy(8.dp)) { bottom!!() } }
            }
            val crate = LocalCrate.current; val notice = crate?.notice?.collectAsStateWithLifecycle()?.value?.takeIf { !mine(it) }
            if (bar != null || notice != null) Column(Modifier.padding(start = start, end = end, top = 8.dp, bottom = 8.dp + if (bottom != null && pinned) 0.dp else safe.calculateBottomPadding()), Arrangement.spacedBy(8.dp)) { if (notice != null) NoticeBar(notice) { crate.seen(notice.id) }; bar?.invoke() }
            if (bottom != null && pinned) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(start = start, end = end, top = 12.dp, bottom = 12.dp + safe.calculateBottomPadding()), Arrangement.spacedBy(8.dp)) { bottom() } }
        }
    }
}

@Composable internal fun Main(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) = Button(onClick, modifier.fillMaxWidth().heightIn(min = 54.dp), enabled, MaterialTheme.shapes.medium,
    if (danger) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) { Text(text, textAlign = TextAlign.Center) }
@Composable internal fun Second(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) = OutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled, MaterialTheme.shapes.medium,
    ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary), border = BorderStroke(1.dp, if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) { if (icon != null) { Icon(icon, null, Modifier.padding(end = 8.dp).size(20.dp)) }; Text(text, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) }
@Composable internal fun Quiet(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true, flush: Boolean = false) = TextButton(onClick, modifier.then(if (flush) Modifier.offset(x = (-12).dp) else Modifier).heightIn(min = 48.dp), enabled, MaterialTheme.shapes.medium,
    if (danger) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) { Text(text, style = MaterialTheme.typography.titleSmall, textAlign = if (flush) TextAlign.Start else TextAlign.Center) }

@Composable internal fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(top = 24.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
@Composable internal fun Body(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodyLarge)
@Composable internal fun Note(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Text(text, modifier, color, style = MaterialTheme.typography.bodyMedium)
@Composable internal fun Line() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

/** A row that opens something. */
@Composable internal fun Go(title: String, detail: String? = null, icon: ImageVector? = null, attention: Boolean = false, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(vertical = if (attention) 6.dp else 0.dp).clip(MaterialTheme.shapes.medium).background(if (attention) MaterialTheme.colorScheme.tertiaryContainer else Color.Transparent)
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = if (attention) 16.dp else 0.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
    val on = if (attention) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurface
    if (icon != null) Icon(icon, null, tint = if (attention) on else MaterialTheme.colorScheme.primary)
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(title, style = MaterialTheme.typography.titleMedium, color = on); if (detail != null) Note(detail, color = if (attention) on else MaterialTheme.colorScheme.onSurfaceVariant) }
    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = if (attention) on else MaterialTheme.colorScheme.onSurfaceVariant)
}

enum class Tone { PLAIN, ATTENTION, BAD }
/** A tinted block: one message, at most one main action. Announced by TalkBack when it appears. */
@Composable internal fun Panel(title: String?, body: String?, tone: Tone = Tone.PLAIN, modifier: Modifier = Modifier, content: (@Composable ColumnScope.() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme; val (back, on) = when (tone) { Tone.PLAIN -> c.surfaceContainer to c.onSurface; Tone.ATTENTION -> c.tertiaryContainer to c.onTertiaryContainer; Tone.BAD -> c.errorContainer to c.onErrorContainer }
    Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.medium, back, on) { Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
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
    Spines(progress, label, height = 56.dp); Text(label, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium); if (detail != null) Note(detail) }

/** Asks before anything that removes or stops. The confirm button says what happens. */
@Composable internal fun Ask(title: String, body: String, confirm: String, onConfirm: () -> Unit, onClose: () -> Unit, danger: Boolean = true, cancel: String = str(R.string.cancel)) = AlertDialog(onClose,
    confirmButton = { Quiet(confirm, { onClose(); onConfirm() }, danger = danger) }, dismissButton = { Quiet(cancel, onClose) }, title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
    text = { Text(body, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyLarge) }, shape = MaterialTheme.shapes.large)

@Composable internal fun SearchField(value: String, onChange: (String) -> Unit, label: String) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth().padding(bottom = 8.dp), label = { Text(label) }, singleLine = true, shape = MaterialTheme.shapes.medium, leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = if (value.isEmpty()) null else { { IconButton({ onChange("") }) { Icon(Icons.Rounded.Close, str(R.string.clear_search)) } } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
}

@Composable internal fun time(minutes: Int): String = when {
    minutes < 1 -> str(R.string.time_moment); minutes < 60 -> many(R.plurals.time_minutes, minutes)
    minutes < 48 * 60 -> many(R.plurals.time_hours, (minutes + 30) / 60); else -> many(R.plurals.time_days, (minutes + 719) / 1440) }
@Composable internal fun whenWas(at: Long): String = DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_SHOW_TIME)
/** "14:32", with the day when it is not today. */
@Composable internal fun clock(at: Long): String = DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(at)) 0 else DateUtils.FORMAT_SHOW_WEEKDAY)

internal fun Context.copy(text: String) { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Cratehop", text)) }
internal fun Context.share(text: String) { open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
/** False when no app or settings page answers. */
internal fun Context.open(intent: Intent): Boolean = try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
