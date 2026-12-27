package app.cratehop.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
import android.provider.Settings.ACTION_SETTINGS
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cratehop.R
import app.cratehop.contract.Account
import app.cratehop.contract.Cratehop
import app.cratehop.contract.Run
import app.cratehop.contract.SignIn
import app.cratehop.contract.SourceList
import app.cratehop.contract.SyncEvery
import kotlinx.coroutines.launch

@Composable internal fun SettingsScreen(crate: Cratehop, onBack: () -> Unit, onSpotify: () -> Unit, onYtm: () -> Unit, onBackground: () -> Unit, onDiagnostics: () -> Unit, onLists: () -> Unit, onLicences: () -> Unit, onDeleted: () -> Unit) {
    val set by crate.settings.collectAsStateWithLifecycle(); val status by crate.status.collectAsStateWithLifecycle(); val scope = rememberCoroutineScope(); val context = LocalContext.current
    var ask by rememberSaveable { mutableStateOf("") }; var deleting by rememberSaveable { mutableStateOf(false) }; var failed by rememberSaveable { mutableStateOf(false) }
    val ready by crate.loaded.collectAsStateWithLifecycle(); if (!ready) return Page(str(R.string.settings), onBack = onBack) { item { Busy(str(R.string.opening)) } }
    if (deleting) return Page(str(R.string.settings)) { item { Busy(str(R.string.deleting)) } }
    Page(str(R.string.settings), onBack = onBack) {
        item { Heading(str(R.string.keep_in_sync)); Note(str(R.string.sync_body), Modifier.padding(bottom = 4.dp)); Column(Modifier.selectableGroup()) {
            for ((v, t) in listOf(SyncEvery.OFF to R.string.sync_off, SyncEvery.DAILY to R.string.sync_daily, SyncEvery.WEEKLY to R.string.sync_weekly)) Choice(str(t), null, set.sync == v) { crate.change(set.copy(sync = v)) } } }
        if (set.sync != SyncEvery.OFF) item { Line(); Go(str(R.string.sync_lists), if (set.syncLists.isEmpty()) str(R.string.sync_lists_all) else many(R.plurals.playlists, set.syncLists.size), onClick = onLists) }
        item { Line(); Row(Modifier.fillMaxWidth().slab().clip(MaterialTheme.shapes.medium).toggleable(set.wifiOnly, role = Role.Switch) { crate.change(set.copy(wifiOnly = it)) }.heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(str(R.string.wifi_only), style = MaterialTheme.typography.titleMedium); Note(str(R.string.wifi_only_body)) }; Switch(set.wifiOnly, null) }; Line()
            Go(str(R.string.background_title), str(R.string.background_row), onClick = onBackground) }
        item { Heading(str(R.string.accounts)); AccountRow(str(R.string.spotify), crate.spotify, str(R.string.sign_in_spotify), onSpotify) { ask = "spotify" }; AccountRow(str(R.string.ytm), crate.youTubeMusic, str(R.string.sign_in_ytm), onYtm) { ask = "ytm" } }
        item { Heading(str(R.string.help_data)); Go(str(R.string.diagnostics), str(R.string.diagnostics_row), onClick = onDiagnostics)
            if (failed) Panel(str(R.string.delete_failed), str(R.string.delete_failed_body), Tone.BAD, Modifier.padding(vertical = 8.dp))
            Quiet(str(R.string.delete_all), { ask = "delete" }, danger = true, flush = true); Go(str(R.string.licences), null, onClick = onLicences); Note(str(R.string.about), Modifier.padding(top = 16.dp)) }
    }
    when (ask) {
        "spotify" -> Ask(str(R.string.sign_out_ask, str(R.string.spotify)), str(if (status.active) R.string.sign_out_running else R.string.sign_out_body), str(R.string.sign_out), { scope.launch { safely { crate.spotify.signOut() } } }, { ask = "" })
        "ytm" -> Ask(str(R.string.sign_out_ask, str(R.string.ytm)), str(if (status.active) R.string.sign_out_running else R.string.sign_out_body), str(R.string.sign_out), { scope.launch { safely { crate.youTubeMusic.signOut() } } }, { ask = "" })
        "delete" -> Ask(str(R.string.delete_ask), (if (status.active) str(R.string.delete_running) + " " else "") + str(R.string.delete_ask_body), str(R.string.delete_all), { failed = false; deleting = true; scope.launch { val ok = safely { crate.deleteEverything() }; Covers.clear(context); deleting = false; if (ok) onDeleted() else failed = true } }, { ask = "" })
    }
}

/** Which copied playlists stay in sync. All ticked is saved as "all", so playlists copied later join by themselves. */
@Composable internal fun SyncListsScreen(crate: Cratehop, onBack: () -> Unit) {
    val set by crate.settings.collectAsStateWithLifecycle(); val runs by crate.runs.collectAsStateWithLifecycle(); val plan by crate.plan.collectAsStateWithLifecycle(); val ready by crate.loaded.collectAsStateWithLifecycle()
    var read by remember { mutableStateOf<List<SourceList>?>(null) }; var failed by remember { mutableStateOf(false) }; var turn by remember { mutableIntStateOf(0) }
    // Names and ids come from the plan, or from Spotify when there is none: a history row of a mood playlist is not a Spotify playlist.
    LaunchedEffect(turn) { if (read == null) { val p = plan?.rows?.map { it.source }; if (p != null) read = p else failed = !safely { read = crate.spotify.lists() } } }
    val lists = read?.let { copied(it, runs) }; val all = lists.orEmpty().map { it.id }.toSet(); val on = set.syncLists.intersect(all).ifEmpty { if (set.syncLists.isEmpty()) all else emptySet() }
    Page(str(R.string.sync_lists), str(R.string.sync_lists_body), onBack) { when {
        failed -> item { Nothing(str(R.string.sync_lists_failed), str(R.string.sync_lists_failed_body)) { Second(str(R.string.try_again), { failed = false; turn++ }) } }
        lists == null || !ready -> item { Busy(str(R.string.state_reading)) }
        lists.isEmpty() -> item { Nothing(str(R.string.history_none), str(R.string.sync_lists_none)) }
        else -> { items(lists, { it.id }) { l -> val last = on == setOf(l.id)
                Row(Modifier.fillMaxWidth().slab().clip(MaterialTheme.shapes.medium).toggleable(l.id in on, enabled = !last, role = Role.Checkbox) { tick -> val now = if (tick) on + l.id else on - l.id; crate.change(set.copy(syncLists = if (now == all) emptySet() else now)) }.heightIn(min = 76.dp).padding(10.dp).padding(end = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Sleeve(l.name, url = l.cover); Text(l.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium); Tick(l.id in on, !last) }; Line() }
            if (on.size == 1) item { Note(str(R.string.sync_lists_last), Modifier.padding(top = 16.dp)) } else if (on != all) item { Note(str(R.string.sync_lists_some), Modifier.padding(top = 16.dp)) } } } }
}
/** Spotify playlists that a past transfer touched, also through their mood playlists, whose row keys start with the playlist's id. If none can be recognised, all. */
internal fun copied(lists: List<SourceList>, runs: List<Run>): List<SourceList> { val keys = runs.flatMap { r -> r.rows.filter { !it.undone }.map { it.key } }
    if (keys.isEmpty()) return emptyList()
    return lists.filter { l -> val bare = l.id.substringAfterLast(':'); keys.any { it == l.id || it.startsWith(bare) || l.liked && it.startsWith("liked") } }.ifEmpty { lists } }

@Composable private fun AccountRow(name: String, service: SignIn, signIn: String, onSignIn: () -> Unit, onSignOut: () -> Unit) { val a by service.account.collectAsStateWithLifecycle(); val on = a as? Account.SignedIn
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 3.dp).slab().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), Arrangement.SpaceBetween, Arrangement.Center) {
        Column(Modifier.padding(vertical = 6.dp).semantics(mergeDescendants = true) {}) { Text(name, style = MaterialTheme.typography.titleMedium); Note(when (val x = a) { is Account.SignedIn -> listOfNotNull(x.name, x.detail).joinToString(", "); Account.Checking -> str(R.string.checking_account); is Account.Problem -> x.message; else -> str(R.string.signed_out) }) }
        val label = str(R.string.sign_out_of, name); if (on != null) Quiet(str(R.string.sign_out), onSignOut, Modifier.semantics { this[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription] = listOf(label) }) else Quiet(signIn, onSignIn) } }

@Composable internal fun DiagnosticsScreen(crate: Cratehop, onBack: () -> Unit) { val context = LocalContext.current; var text by rememberSaveable { mutableStateOf<String?>(null) }; var failed by rememberSaveable { mutableStateOf(false) }; var copied by rememberSaveable { mutableStateOf(false) }; var turn by remember { mutableIntStateOf(0) }
    LaunchedEffect(turn) { if (text == null) failed = !safely { text = crate.diagnostics() } }; val t = text
    Page(str(R.string.diagnostics), str(R.string.diagnostics_body), onBack, bottom = if (t == null) null else { { if (copied) Note(str(R.string.copied), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Second(str(R.string.copy_text), { context.copy(t); copied = true }, icon = R.drawable.s_content_copy); Second(str(R.string.share_text), { context.share(t) }, icon = R.drawable.s_share) } } }) {
        item { when { t != null -> SelectionContainer { Text(t, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }; failed -> Nothing(str(R.string.diagnostics_failed), str(R.string.diagnostics_failed_body)) { Second(str(R.string.try_again), { failed = false; turn++ }) }; else -> Busy(str(R.string.diagnostics_busy)) } }
    } }

/** Everything that is inside the app. To check: gradlew :app:dependencies --configuration releaseRuntimeClasspath */
internal val LICENCES = listOf(
    Triple("AndroidX, Jetpack Compose, WorkManager, Room and Guava ListenableFuture (Google)", "Apache License 2.0", "apache-2.0"), Triple("Kotlin, kotlinx.coroutines, kotlinx.serialization and annotations (JetBrains)", "Apache License 2.0", "apache-2.0"),
    Triple("JSpecify", "Apache License 2.0", "apache-2.0"), Triple("quickjs-kt (dokar3)", "Apache License 2.0", "apache-2.0"), Triple("QuickJS (Fabrice Bellard, Charlie Gordon)", "MIT License", "quickjs-MIT"),
    Triple("c-vector (Evan Teran)", "MIT License", "c-vector-MIT"), Triple("Google Sans Flex typeface (The Google Sans Flex Authors)", "SIL Open Font License 1.1", "google-sans-flex-OFL"), Triple("Material Symbols (Google)", "Apache License 2.0", "apache-2.0"))
@Composable internal fun LicencesScreen(onBack: () -> Unit) { val context = LocalContext.current; var open by rememberSaveable { mutableStateOf<String?>(null) }
    Page(str(R.string.licences), str(R.string.licences_body), onBack) { items(LICENCES, { it.first }) { (what, licence, file) ->
        Go(what, licence) { open = if (open == what) null else what }
        if (open == what) Text(remember(file) { context.assets.open("licenses/$file.txt").bufferedReader().use { it.readText() } }, Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.bodySmall); Line() } } }

// ---------- running in the background ----------
internal enum class Brand(@param:StringRes val steps: Int, val names: List<String>, val pages: List<Pair<String, String>>) {
    ONEPLUS(R.string.steps_oneplus, listOf("oneplus", "oppo", "realme"), listOf("com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity", "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity", "com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity", "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")),
    XIAOMI(R.string.steps_xiaomi, listOf("xiaomi", "redmi", "poco"), listOf("com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity")),
    SAMSUNG(R.string.steps_samsung, listOf("samsung"), emptyList()),
    HUAWEI(R.string.steps_huawei, listOf("huawei", "honor"), listOf("com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity", "com.hihonor.systemmanager" to "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
    VIVO(R.string.steps_vivo, listOf("vivo", "iqoo"), listOf("com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")),
    OTHER(R.string.steps_other, emptyList(), emptyList());
    companion object { fun of(maker: String) = entries.firstOrNull { b -> b.names.any { it == maker.trim().lowercase() } } ?: OTHER }
}
/** The app's own page, where every brand keeps its battery choice. Falls back to the general lists. */
internal fun Context.openAppPage() = open(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) || open(Intent(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) || open(Intent(ACTION_SETTINGS))
/** The brand's own auto-start list. These pages are undocumented and move between versions, so each one may be missing. */
internal fun Context.openAutoStart(b: Brand) = b.pages.any { (pack, page) -> open(Intent().setComponent(ComponentName(pack, page))) } || openAppPage()

@SuppressLint("BatteryLife") @Composable internal fun BackgroundScreen(onBack: () -> Unit, brand: Brand = Brand.of(Build.MANUFACTURER)) { val context = LocalContext.current
    fun free() = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
    var ok by remember { mutableStateOf(free()) }; var failed by rememberSaveable { mutableStateOf(false) }; LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ok = free() }
    Page(str(R.string.background_title), str(R.string.background_body), onBack, bottom = { Main(str(R.string.open_battery), { failed = !context.openAppPage() }); if (brand.pages.isNotEmpty()) Second(str(R.string.open_autostart), { failed = !context.openAutoStart(brand) }, Modifier.fillMaxWidth()) }, roomy = true) {
        if (ok) item { Panel(str(R.string.background_ok), str(R.string.background_ok_body), modifier = Modifier.padding(bottom = 16.dp)) }
        if (failed) item { Panel(str(R.string.cant_open_settings), str(R.string.cant_open_settings_body), Tone.BAD, Modifier.padding(bottom = 16.dp)) }
        item { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { str(brand.steps).split("\n").forEachIndexed { i, step -> Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp)) {
            Text("${i + 1}", Modifier.widthIn(min = 16.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary); Body(step.trim(), Modifier.weight(1f)) } } } }
        item { Note(str(R.string.background_note), Modifier.padding(top = 24.dp)) }
    } }
