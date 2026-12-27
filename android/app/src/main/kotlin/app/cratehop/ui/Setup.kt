package app.cratehop.ui

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.ime
import android.net.Uri
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.webkit.WebView
import app.cratehop.web.Pages
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cratehop.R
import app.cratehop.contract.Account
import app.cratehop.contract.Cratehop
import app.cratehop.contract.SignIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable internal fun WelcomeScreen(onNext: () -> Unit) = Page(str(R.string.welcome_title), str(R.string.welcome_body), bottom = { Main(str(R.string.welcome_go), onNext) }) {
    item { Crates(Modifier.padding(bottom = 20.dp), 136.dp) }
    item { Panel(str(R.string.welcome_risk), str(R.string.welcome_risk_body)) }
    item { Column(Modifier.padding(top = 20.dp), Arrangement.spacedBy(8.dp)) { for (line in listOf(R.string.welcome_adds, R.string.welcome_background)) Body(str(line)) } }
}

@Composable internal fun ConnectScreen(crate: Cratehop, onBack: (() -> Unit)?, onSpotify: () -> Unit, onYtm: () -> Unit, onReady: (List<Uri>) -> Unit) {
    val from by crate.spotify.account.collectAsStateWithLifecycle(); val into by crate.youTubeMusic.account.collectAsStateWithLifecycle()
    var files by rememberSaveable { mutableStateOf(emptyList<Uri>()) }; var went by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) files = it }
    val ready = (files.isNotEmpty() || from is Account.SignedIn) && into is Account.SignedIn; val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { for (s in listOf(crate.spotify, crate.youTubeMusic)) if (s.account.value is Account.Unknown) launch { safely { s.check() } } }
    // Goes on by itself once, so the second sign-in is the last step here. Coming back with the back button stays put.
    LaunchedEffect(ready) { if (ready && !went) { went = true; onReady(files) } else if (!ready && (from is Account.SignedOut || into is Account.SignedOut)) went = false }
    Page(str(R.string.connect_title), str(R.string.connect_body), onBack, bottom = if (ready) { { Main(str(R.string.continue_), { onReady(files) }) } } else null) {
        item { AccountCard(str(R.string.from_spotify), from, str(R.string.sign_in_spotify), str(R.string.connect_spotify_hint), onSpotify, { scope.launch { safely { crate.spotify.check() } } },
            if (files.isEmpty()) null else many(R.plurals.files_chosen, files.size)) }
        item { AccountCard(str(R.string.into_ytm), into, str(R.string.sign_in_ytm), str(R.string.connect_ytm_hint), onYtm, { scope.launch { safely { crate.youTubeMusic.check() } } }, null, Modifier.padding(top = 12.dp)) }
        item { Column(Modifier.padding(top = 16.dp)) { Note(str(R.string.connect_passwords))
            Quiet(if (files.isEmpty()) str(R.string.use_files) else str(R.string.use_spotify_instead), { if (files.isEmpty()) pick.launch(arrayOf("text/*", "application/zip", "application/octet-stream")) else files = emptyList() }, Modifier.padding(top = 8.dp), flush = true) } }
    }
}

@Composable private fun AccountCard(label: String, account: Account, signIn: String, hint: String, onSignIn: () -> Unit, onRetry: () -> Unit, files: String?, modifier: Modifier = Modifier) =
    Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceContainer) { Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
        val done = files != null || account is Account.SignedIn
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            if (account is Account.Checking && files == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            else Icon(if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null, tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(label, style = MaterialTheme.typography.titleMedium)
                Note(when { files != null -> files; account is Account.SignedIn -> listOfNotNull(str(R.string.signed_in_as, account.name), account.detail).joinToString("\n"); account is Account.Checking || account is Account.Unknown -> str(R.string.checking_account)
                    account is Account.Problem -> account.message; else -> hint }) } }
        if (!done) when (account) { is Account.Problem -> { Main(str(R.string.try_again), onRetry); Quiet(signIn, onSignIn, Modifier.fillMaxWidth()) }; Account.Checking -> {}; else -> Main(signIn, onSignIn) }
    } }

/** Spotify's or Google's own page. We only show it; [onDone] runs when the service says the person is in. */
@Composable internal fun SignInScreen(service: SignIn, title: String, canSwitch: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    val account by service.account.collectAsStateWithLifecycle(); var asked by rememberSaveable { mutableStateOf(false) }; var web by remember { mutableStateOf<WebView?>(null) }; val finish by rememberUpdatedState(onDone)
    var over by remember { mutableStateOf(false) }; fun done() { if (!over) { over = true; finish() } } // the page and the button may both report it
    BackHandler { val w = web; if (w != null && w.canGoBack()) w.goBack() else onBack() }
    LaunchedEffect(account, asked) { if (asked && account is Account.SignedIn) done() }
    // The address is how a person tells the real page from a copy. Asked again and again, because the page's own code changes it without telling us.
    var address by remember { mutableStateOf("") }; LaunchedEffect(web) { while (true) { address = Uri.parse(web?.url.orEmpty()).takeIf { it.scheme == "https" }?.host.orEmpty(); delay(300) } }
    // No picture of a half-typed password in the list of recent apps, in screenshots or in screen recordings.
    val window = LocalActivity.current?.window; DisposableEffect(window) { window?.addFlags(FLAG_SECURE); onDispose { window?.clearFlags(FLAG_SECURE) } }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, str(R.string.back)) }; Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge) }
        if (address.isNotEmpty()) { val spoken = str(R.string.page_address, address); Note(address, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics { contentDescription = spoken }) }
        val page = str(R.string.sign_in_page, title)
        AndroidView({ c -> Pages.fill(service.signInView(c) { done() }).also { web = it } }, Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = page }, onRelease = { it.stopLoading(); it.destroy() })
        val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0 // the keyboard needs the room
        if (!typing) Surface(color = MaterialTheme.colorScheme.surfaceContainer) { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (asked && account !is Account.SignedIn) Note(when (val a = account) { is Account.Problem -> a.message; is Account.Checking -> str(R.string.checking_account); else -> str(R.string.not_signed_in_yet) }, Modifier.padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite })
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.Center) {
                if (canSwitch) Quiet(str(R.string.try_another_way), { asked = false; service.tryAnotherWay() }) else Note(str(R.string.sign_in_auto), Modifier.padding(vertical = 14.dp))
                Second(str(R.string.im_signed_in), { asked = true; service.confirmSignedIn() }) } } }
    } }
}

/** Runs something that talks to a service. Its own state flow reports the problem, so nothing may crash the screen. */
internal suspend fun safely(block: suspend () -> Unit): Boolean = try { block(); true } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
