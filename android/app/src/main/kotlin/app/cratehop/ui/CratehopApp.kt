package app.cratehop.ui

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
    val back: () -> Unit = { if (nav.previousBackStackEntry != null) nav.popBackStack() }
    fun go(route: String) = nav.navigate(route) { launchSingleTop = true }
    fun root(route: String) = nav.navigate(route) { popUpTo(nav.graph.id) { inclusive = true } }
    fun signIn(which: String) = go("signin/$which")
    fun fix(f: Fix) { when (f) { Fix.SPOTIFY -> signIn("spotify"); Fix.YTM -> signIn("ytm"); Fix.BACKGROUND -> go("background"); Fix.RETRY -> app.resume()
        Fix.SWITCH -> { replan = !app.status.value.active; scope.launch { safely { app.youTubeMusic.signOut() }; signIn("ytm") } } } }
    // A plan or transfer that stopped for a sign-in goes on by itself after it.
    fun signedIn() { val s = app.status.value; val first = nav.currentBackStackEntry?.arg("which") == "spotify" && nav.previousBackStackEntry?.destination?.route == "connect"; back()
        if (first && app.youTubeMusic.account.value is Account.SignedOut) return signIn("ytm") // the next step anyway
        if (replan) { replan = false; app.prepare(); if (!nav.popBackStack("plan", false)) go("plan") } else if (s.needs == Need.SIGN_IN_SPOTIFY || s.needs == Need.SIGN_IN_YTM || s.needs == Need.WRONG_ACCOUNT) { if (s.phase == Phase.READING || app.plan.value == null && !s.active) app.prepare() else app.resume() } }
    CompositionLocalProvider(LocalCrate provides app, LocalToPlan provides { if (!nav.popBackStack("plan", false)) back() }) { NavHost(nav, stage.at, enterTransition = { fadeIn(tween(180)) }, exitTransition = { fadeOut(tween(120)) }) {
        composable("welcome") { WelcomeScreen { stage.at = "connect"; go("connect") } }
        composable("connect") { ConnectScreen(app, if (nav.previousBackStackEntry != null) back else null, { signIn("spotify") }, { signIn("ytm") }) { files: List<Uri> -> if (files.isEmpty()) app.prepare() else app.prepareFromFiles(files); go("plan") } }
        composable("signin/{which}") { e -> val spotify = e.arg("which") == "spotify"
            SignInScreen(if (spotify) app.spotify else app.youTubeMusic, str(if (spotify) R.string.sign_in_spotify else R.string.sign_in_ytm), spotify, back, ::signedIn) }
        composable("plan") { PlanScreen(app, back, ::fix, { go("target/" + Uri.encode(it)) }) { go(if (app.plan.value?.rows?.any { it.askMood } == true) "mood" else "confirm") } }
        composable("target/{id}") { e -> TargetScreen(app, e.arg("id"), back) }
        composable("mood") { MoodScreen(app, back, { go("split/" + Uri.encode(it)) }) { go("confirm") } }
        composable("split/{id}") { e -> val id = e.arg("id"); SplitScreen(app, id, back) { go("group/" + Uri.encode(id) + "/" + Uri.encode(it)) } }
        composable("group/{id}/{group}") { e -> GroupScreen(app, e.arg("id"), e.arg("group"), back) }
        composable("confirm") { ConfirmScreen(app, back, { fix(Fix.SWITCH) }) { app.start(); stage.at = "home"; root("home"); go("progress"); if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS) } }
        composable("home") { HomeScreen(app, { go("progress") }, { app.prepare(); go("plan") }, ::fix, { go("matches") }, { go("missing") }, { go("swaps") }, { go("history") }, { go("settings") }) { go("plan") } }
        composable("progress") { ProgressScreen(app, back, ::fix, { go("matches") }, { go("missing") }, { root("home"); go("plan") }) { go("run/" + Uri.encode(it)) } }
        composable("matches") { MatchesScreen(app, back) }
        composable("missing") { MissingScreen(app, back) }
        composable("swaps") { SwapsScreen(app, back, ::fix) }
        composable("history") { HistoryScreen(app, back) { go("run/" + Uri.encode(it)) } }
        composable("run/{id}") { e -> RunScreen(app, e.arg("id"), back) }
        composable("settings") { SettingsScreen(app, back, { signIn("spotify") }, { signIn("ytm") }, { go("background") }, { go("diagnostics") }, { go("synclists") }, { go("licences") }) { stage.at = "welcome"; root("welcome") } }
        composable("background") { BackgroundScreen(back) }
        composable("diagnostics") { DiagnosticsScreen(app, back) }
        composable("licences") { LicencesScreen(back) }
        composable("synclists") { SyncListsScreen(app, back) }
    } }
}
private fun NavBackStackEntry.arg(name: String) = arguments?.getString(name).orEmpty()
