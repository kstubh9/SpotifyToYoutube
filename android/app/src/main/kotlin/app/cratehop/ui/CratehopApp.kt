package app.cratehop.ui

import androidx.navigation.NavGraphBuilder
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.activity.compose.BackHandler
import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.cratehop.R
import app.cratehop.contract.Account
import app.cratehop.contract.Cratehop
import app.cratehop.contract.Need
import app.cratehop.contract.Phase
import kotlinx.coroutines.launch

/** Implemented by the Application, so the activity can find the app's parts. */
interface HasCratehop { val cratehop: Cratehop }

/** The only thing the interface remembers by itself: how far the person got, so the app opens in the right place. */
internal class Stage(context: Context) { private val p = context.getSharedPreferences("interface", Context.MODE_PRIVATE)
    var at: String get() = p.getString("stage", null) ?: "welcome"; set(v) = p.edit().putString("stage", v).apply() }

@Composable fun CratehopApp(app: Cratehop) = CratehopTheme {
    val context = LocalContext.current; val stage = remember { Stage(context) }; val nav = rememberNavController(); val scope = rememberCoroutineScope()
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var replan by rememberSaveable { mutableStateOf(false) } // switched account before starting: the old plan is for another library
    val pager = rememberPagerState { Tab.entries.size }; val back: () -> Unit = { if (nav.previousBackStackEntry != null) nav.popBackStack() }
    fun go(route: String) = nav.navigate(route) { launchSingleTop = true }
    fun root(route: String) = nav.navigate(route) { popUpTo(nav.graph.id) { inclusive = true } }
    fun tab(t: Tab) = scope.launch { pager.scrollToPage(t.ordinal) }
    /** The playlists: a tab once something was copied, a step of its own before that. */
    fun lists() { if (nav.currentDestination?.route == "plan") return; if (!nav.popBackStack("plan", false)) { if (stage.at == "home") { if (nav.currentDestination?.route != "home" && !nav.popBackStack("home", false)) root("home"); tab(Tab.LISTS) } else go("plan") } }
    fun signIn(which: String) = go("signin/$which")
    fun fix(f: Fix) { when (f) { Fix.SPOTIFY -> signIn("spotify"); Fix.YTM -> signIn("ytm"); Fix.BACKGROUND -> go("background"); Fix.RETRY -> app.resume()
        Fix.SWITCH -> { replan = !app.status.value.active; scope.launch { safely { app.youTubeMusic.signOut() }; signIn("ytm") } } } }
    // A plan or transfer that stopped for a sign-in goes on by itself after it.
    fun signedIn() { val s = app.status.value; val first = nav.currentBackStackEntry?.arg("which") == "spotify" && nav.previousBackStackEntry?.destination?.route == "connect"; back()
        if (first && app.youTubeMusic.account.value is Account.SignedOut) return signIn("ytm") // the next step anyway
        if (replan) { replan = false; app.prepare(); lists() } else if (s.needs == Need.SIGN_IN_SPOTIFY || s.needs == Need.SIGN_IN_YTM || s.needs == Need.WRONG_ACCOUNT) { if (s.phase == Phase.READING || app.plan.value == null && !s.active) app.prepare() else app.resume() } }
    val plan by app.plan.collectAsStateWithLifecycle(); val status by app.status.collectAsStateWithLifecycle(); val runs by app.runs.collectAsStateWithLifecycle(); val opened = remember { Covers.open(context) }
    LaunchedEffect(plan) { plan?.let { Covers.learn(context, it) } }
    // The colours behind everything: the playlist in hand, or the one that was copied last.
    val subject = status.current ?: runs.maxByOrNull { it.startedAt }?.rows?.filter { !it.undone }?.maxByOrNull { it.added }?.title; val url = subject?.let { Covers.of(it) }
    val ambient by produceState<ImageBitmap?>(null, subject, url, opened) { if (subject != null) value = withContext(Dispatchers.Default) { smear((url?.let { Covers.load(context, it) } ?: drawnCover(subject)).asAndroid()) } }
    val next: () -> Unit = { go(if (app.plan.value?.rows?.any { it.askMood && it.split == null } == true) "mood" else "confirm") }; val target: (String) -> Unit = { go("target/" + Uri.encode(it)) }; val sort: (String) -> Unit = { go("sort/" + Uri.encode(it)) }
    // Made once: a new graph or start would throw away the screens that are open.
    val start = remember { stage.at }; val routes = remember { val made: NavGraphBuilder.() -> Unit = {
        composable("welcome") { WelcomeScreen { stage.at = "connect"; go("connect") } }
        composable("connect") { ConnectScreen(app, if (nav.previousBackStackEntry != null) back else null, { signIn("spotify") }, { signIn("ytm") }) { files: List<Uri> -> if (files.isEmpty()) app.prepare() else app.prepareFromFiles(files); go("plan") } }
        composable("signin/{which}") { e -> val spotify = e.arg("which") == "spotify"
            SignInScreen(if (spotify) app.spotify else app.youTubeMusic, str(if (spotify) R.string.sign_in_spotify else R.string.sign_in_ytm), spotify, back, ::signedIn) }
        composable("plan") { PlanScreen(app, back, ::fix, target, sort, onNext = next) }
        composable("sort/{id}") { e -> MoodScreen(app, back, { go("split/" + Uri.encode(it)) }, e.arg("id"), back) }
        composable("target/{id}") { e -> TargetScreen(app, e.arg("id"), back) }
        composable("mood") { MoodScreen(app, back, { go("split/" + Uri.encode(it)) }) { go("confirm") } }
        composable("split/{id}") { e -> val id = e.arg("id"); SplitScreen(app, id, back) { go("group/" + Uri.encode(id) + "/" + Uri.encode(it)) } }
        composable("group/{id}/{group}") { e -> GroupScreen(app, e.arg("id"), e.arg("group"), back) }
        composable("confirm") { ConfirmScreen(app, back, { fix(Fix.SWITCH) }) { app.start(); stage.at = "home"; root("home"); tab(Tab.HOME); go("progress"); if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS) } }
        composable("home") { BackHandler(pager.currentPage != 0) { scope.launch { pager.animateScrollToPage(0) } }
            Shell(pager) { t -> when (t) {
                Tab.HOME -> HomeScreen(app, { go("progress") }, { app.prepare(); scope.launch { pager.animateScrollToPage(Tab.LISTS.ordinal) } }, ::fix, { go("matches") }, { go("settings") }, { go("run/" + Uri.encode(it)) }) { scope.launch { pager.animateScrollToPage(Tab.LISTS.ordinal) } }
                Tab.LISTS -> PlanScreen(app, null, ::fix, target, sort, true, next)
                Tab.ACTIVITY -> ActivityScreen(app, { go("run/" + Uri.encode(it)) }, { go("missing") }, { go("swaps") }) } } }
        composable("progress") { ProgressScreen(app, back, ::fix, { go("matches") }, { go("missing") }, ::lists) { go("run/" + Uri.encode(it)) } }
        composable("matches") { MatchesScreen(app, back) }
        composable("missing") { MissingScreen(app, back) }
        composable("swaps") { SwapsScreen(app, back, ::fix) }
        composable("run/{id}") { e -> RunScreen(app, e.arg("id"), back) }
        composable("settings") { SettingsScreen(app, back, { signIn("spotify") }, { signIn("ytm") }, { go("background") }, { go("diagnostics") }, { go("synclists") }, { go("licences") }) { stage.at = "welcome"; root("welcome") } }
        composable("background") { BackgroundScreen(back) }
        composable("diagnostics") { DiagnosticsScreen(app, back) }
        composable("licences") { LicencesScreen(back) }
        composable("synclists") { SyncListsScreen(app, back) }
    }; made }
    CompositionLocalProvider(LocalCrate provides app, LocalAmbient provides ambient, LocalToPlan provides ::lists) { NavHost(nav, start, enterTransition = { fadeIn(tween(220)) + slideInHorizontally(tween(320, easing = FastOutSlowInEasing)) { it / 14 } }, exitTransition = { fadeOut(tween(160)) }, popEnterTransition = { fadeIn(tween(220)) }, popExitTransition = { fadeOut(tween(160)) + slideOutHorizontally(tween(260)) { it / 14 } }, builder = routes) }
}
private fun NavBackStackEntry.arg(name: String) = arguments?.getString(name).orEmpty()
