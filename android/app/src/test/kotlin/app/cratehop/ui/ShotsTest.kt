package app.cratehop.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import app.cratehop.contract.*
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders every screen in every look to build/shots/<look>/<screen>.png. Look at them after a change. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [34])
class ShotsTest(private val look: String, private val size: String, private val font: Float) {
    companion object { @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}") fun looks() = listOf(arrayOf<Any>("light", "w392dp-h800dp-notnight-420dpi", 1f), arrayOf<Any>("dark", "w392dp-h800dp-night-420dpi", 1f),
        arrayOf<Any>("small", "w320dp-h568dp-notnight-xhdpi", 1f), arrayOf<Any>("bigtext", "w320dp-h640dp-notnight-xhdpi", 2f), arrayOf<Any>("wide", "w800dp-h360dp-land-notnight-xhdpi", 1f)) }
    private val rule = createAndroidComposeRule<ComponentActivity>()
    // The size must be set before the activity starts.
    @get:Rule val rules: org.junit.rules.RuleChain = org.junit.rules.RuleChain.outerRule(object : org.junit.rules.ExternalResource() { override fun before() { RuntimeEnvironment.setQualifiers("+$size"); RuntimeEnvironment.setFontScale(font) } }).around(rule)

    private var shown: @Composable () -> Unit = {}
    private val none = {}; private val any: (Any) -> Unit = {}
    @Test fun every() {
        val slot = androidx.compose.runtime.mutableStateOf<Pair<String, @Composable () -> Unit>?>(null)
        rule.setContent { CratehopTheme { androidx.compose.runtime.key(slot.value?.first) { slot.value?.second?.invoke() } } }
        fun shot(name: String, bottom: Boolean = false, act: () -> Unit = {}, screen: @Composable () -> Unit) { slot.value = null; rule.waitForIdle(); slot.value = name to screen; rule.waitForIdle(); act(); rule.waitForIdle()
            save(name); if (bottom) { rule.onNode(hasScrollToIndexAction()).performScrollToIndex(999.coerceAtMost(lastIndex())); rule.waitForIdle(); save("$name-end") } }
        fun tap(text: String) { if (rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()) rule.onNode(hasScrollToIndexAction()).performScrollToNode(androidx.compose.ui.test.hasText(text)); rule.onNodeWithText(text).let { n -> runCatching { n.performScrollTo() }; rule.waitForIdle(); n.performClick() } }
        val fresh = FakeCratehop(); val ready = FakeCratehop(signedIn = true).apply { ready() }; val used = FakeCratehop(signedIn = true).used()
        fun status(s: Status) = FakeCratehop(signedIn = true).used().apply { status.value = s }
        shot("01-welcome", true) { WelcomeScreen(none) }
        shot("02-connect", true) { ConnectScreen(fresh, none, none, none, any) }
        shot("02-connect-half") { ConnectScreen(FakeCratehop().apply { spotify.account.value = FakeCratehop.fromAccount; youTubeMusic.account.value = Account.Problem("Google didn’t answer. Check your connection.") }, none, none, none, any) }
        shot("02-signin") { SignInScreen(fresh.spotify, "Sign in to Spotify", true, none, none) }
        shot("03-plan", true) { PlanScreen(ready, none, any, any, none) }
        shot("03-plan-reading") { PlanScreen(FakeCratehop().apply { status.value = Status(Phase.READING, "Reading your playlists", null, "Slow Sunday", 4, 14) }, none, any, any, none) }
        shot("03-plan-offline") { PlanScreen(FakeCratehop().apply { status.value = Status(Phase.WAITING, "", needs = Need.NETWORK) }, none, any, any, none) }
        shot("03-plan-empty") { PlanScreen(FakeCratehop().apply { ready(emptyList()) }, none, any, any, none) }
        shot("03-plan-nothing-to-add") { PlanScreen(FakeCratehop().apply { ready(FakeCratehop.sampleRows.filter { it.toAdd == 0 }) }, none, any, any, none) }
        shot("03-target") { TargetScreen(ready, "road-trip", none) }
        shot("04-mood", true) { MoodScreen(ready, none, any, none) }
        val split = FakeCratehop(signedIn = true).apply { ready(); suggestSplit("liked-songs") }
        shot("04-mood-split", true) { MoodScreen(split, none, any, none) }
        shot("04-split") { SplitScreen(split, "liked-songs", none, any) }
        shot("04-group") { GroupScreen(split, "liked-songs", "g0", none) }
        shot("04-group-move", act = { tap("Paper Lanterns"); rule.waitForIdle(); tap("Move 1 song") }) { GroupScreen(split, "liked-songs", "g0", none) }
        shot("04-rename", act = { tap("Rename") }) { GroupScreen(split, "liked-songs", "g0", none) }
        shot("05-confirm", true) { ConfirmScreen(ready, none, none, none) }
        val running = Status(Phase.RUNNING, "Adding songs", null, "Slow Sunday", 212, 436, 28)
        shot("06-progress") { ProgressScreen(status(running), none, any, none, none, any) }
        shot("06-idle") { ProgressScreen(status(Status(Phase.IDLE, "")), none, any, none, none, any) }
        shot("06-progress-paused") { ProgressScreen(status(running.copy(phase = Phase.PAUSED)), none, any, none, none, any) }
        shot("06-progress-stop", act = { tap("Stop transfer") }) { ProgressScreen(status(running), none, any, none, none, any) }
        for (n in Need.entries) shot("06-need-" + n.name.lowercase()) { ProgressScreen(status(running.copy(phase = Phase.WAITING, needs = n, resumesAt = 1_792_000_000_000, minutesLeft = null)), none, any, none, none, any) }
        shot("06-undoing") { ProgressScreen(status(Status(Phase.UNDOING, "", null, "Gym", 40, 120, 6)), none, any, none, none, any) }
        shot("07-matches", true) { MatchesScreen(used, none) }
        shot("07-matches-undo", act = { tap("Not this one") }) { MatchesScreen(FakeCratehop().used(), none) }
        shot("07-matches-others", true, { tap("See 2 other versions") }) { MatchesScreen(FakeCratehop().used(), none) }
        shot("07-matches-none") { MatchesScreen(fresh, none) }
        val finished = FakeCratehop(signedIn = true).apply { ready(); finish() }
        shot("08-done", true) { ProgressScreen(finished, none, any, none, none, any) }
        shot("08-missing") { MissingScreen(used, none) }
        shot("09-home", true) { HomeScreen(used, none, none, any, none, none, none, none, none) }
        shot("09-home-running") { HomeScreen(status(running), none, none, any, none, none, none, none, none) }
        shot("09-home-needs") { HomeScreen(status(running.copy(phase = Phase.WAITING, needs = Need.SIGN_IN_YTM)), none, none, any, none, none, none, none, none) }
        shot("09-home-empty") { HomeScreen(fresh, none, none, any, none, none, none, none, none) }
        shot("10-history") { HistoryScreen(used, none, any) }
        shot("10-history-empty") { HistoryScreen(fresh, none, any) }
        shot("10-run", true) { RunScreen(used, "first", none) }
        shot("10-run-undo", act = { tap("Undo everything") }) { RunScreen(used, "first", none) }
        shot("12-swaps") { SwapsScreen(FakeCratehop().used().apply { swaps.value = FakeCratehop.sampleSwaps }, none, any) }
        shot("12-swaps-none") { SwapsScreen(FakeCratehop().used().apply { swaps.value = emptyList() }, none, any) }
        shot("03-plan-search", act = { rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("fo") }) { PlanScreen(ready, none, any, any, none) }
        shot("12-swaps-start") { SwapsScreen(used, none, any) }
        shot("11-settings", true) { SettingsScreen(used, none, none, none, none, none, none, none, none) }
        shot("11-licences") { LicencesScreen(none) }
        shot("11-sync-lists", true) { SyncListsScreen(FakeCratehop(signedIn = true).used().apply { settings.value = Settings(SyncEvery.DAILY, syncLists = setOf("gym", "kitchen")) }, none) }
        shot("04-mood-failed", true, { tap("Split by mood") }) { MoodScreen(remember { FakeCratehop(signedIn = true).apply { ready(); failing = true } }, none, any, none) }
        shot("12-swaps-failed", act = { tap("Look for better versions") }) { SwapsScreen(remember { FakeCratehop(signedIn = true).used().apply { failing = true } }, none, any) }
        for ((n, f) in listOf("good" to false, "bad" to true)) shot("10-notice-$n") { val c = remember { FakeCratehop().used().apply { failing = f; restore("first") } }; androidx.compose.runtime.CompositionLocalProvider(LocalCrate provides c) { RunScreen(c, "first", none) } }
        shot("09-home-loading") { HomeScreen(FakeCratehop().apply { loaded.value = false }, none, none, any, none, none, none, none, none) }
        shot("11-background", true) { BackgroundScreen(none, Brand.ONEPLUS) }
        shot("11-diagnostics") { DiagnosticsScreen(used, none) }
    }
    private fun lastIndex(): Int = rule.onNode(hasScrollToIndexAction()).fetchSemanticsNode().config.let { c -> c[androidx.compose.ui.semantics.SemanticsProperties.CollectionInfo].rowCount - 1 }
    private fun save(name: String) = captureScreenRoboImage("build/shots/$look/$name.png", RoborazziOptions(taskType = RoborazziTaskType.Record))
}
