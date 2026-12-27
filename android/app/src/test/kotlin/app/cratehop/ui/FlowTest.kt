package app.cratehop.ui

import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import app.cratehop.R
import app.cratehop.contract.MoodSplit
import app.cratehop.contract.MoodGroup
import org.junit.Assert.assertNotEquals
import app.cratehop.contract.Account
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.cratehop.contract.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [34], qualifiers = "w392dp-h800dp-xhdpi")
class FlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>(); private var taps = 0
    /** By its words, or by its spoken name when it is only a picture. */
    private fun node(text: String) = if (rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()) rule.onNodeWithContentDescription(text) else rule.onNodeWithText(text)
    private fun tap(text: String) { node(text).performClick(); taps++; rule.waitForIdle() }
    private fun list() = rule.onNode(hasScrollToNodeAction() and androidx.compose.ui.test.SemanticsMatcher("scrolls down") { androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange in it.config })
    private fun reach(text: String) { list().performScrollToNode(hasText(text)); tap(text) }
    private fun reach2(text: String) { list().performScrollToNode(hasText(text)); sees(text) }
    private fun sees(text: String) = node(text).assertIsDisplayed()
    private fun gone(text: String) = assertTrue("still shows $text", rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty())
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
    private fun open(crate: FakeCratehop, at: String = "welcome") { Covers.online = false; Stage(rule.activity).at = at; rule.setContent { CratehopApp(crate) }; rule.waitForIdle() }
    private fun signIn(crate: FakeCratehop) { tap("Sign in to Spotify"); rule.runOnUiThread { crate.spotify.finish() }; rule.waitForIdle(); rule.runOnUiThread { crate.youTubeMusic.finish() }; rule.waitForIdle() }

    @Test fun `two sign-ins and three taps start a transfer, nothing is sorted unasked`() {
        val crate = FakeCratehop(); open(crate); tap("Get started"); signIn(crate); sees("Your playlists"); taps = 0
        tap("Continue"); sees("Sort by mood?"); tap("Continue"); sees("Sam Rivers"); assertFalse("start" in crate.log); tap("Add 436 songs")
        assertEquals(3, taps); assertEquals(1, crate.log.count { it == "start" }); assertTrue(crate.log.none { it.startsWith("suggest") }); assertTrue(crate.plan.value!!.rows.all { it.split == null })
        sees("Adding your songs"); back(); sees("See progress"); assertEquals("home", Stage(rule.activity).at) }
    @Test fun `without a long playlist it takes two taps`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); rule.runOnUiThread { crate.ready(FakeCratehop.sampleRows.filter { !it.source.liked }) }; rule.waitForIdle(); taps = 0; tap("Continue"); tap("Add 131 songs"); assertEquals(2, taps); assertTrue("start" in crate.log) }
    @Test fun `back from the playlists stays on connect`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); sees("Your playlists"); back(); sees("Connect your accounts"); tap("Continue"); sees("Your playlists") }
    @Test fun `mood is sorted only when chosen, and songs can be moved and renamed`() {
        val crate = FakeCratehop(signedIn = true); open(crate, "connect"); tap("Continue"); tap("Split by mood"); assertTrue("suggest liked-songs" in crate.log); reach("See and edit"); tap("Calm"); tap("Paper Lanterns"); tap("Move 1 song"); tap("Upbeat")
        fun split() = crate.plan.value!!.rows.first { it.source.liked }.split!!
        assertEquals(85, split().groups[0].trackUris.size); assertEquals(312, split().groups.flatMap { it.trackUris }.toSet().size); assertEquals(312, split().groups.sumOf { it.trackUris.size })
        tap("Rename"); rule.onNode(hasSetTextAction()).performTextReplacement("Upbeat"); rule.onNodeWithText("Save").assertIsNotEnabled(); rule.onNode(hasSetTextAction()).performTextReplacement("Quiet"); tap("Save"); assertEquals("Quiet", split().groups[0].name); reach("Small Weather II"); tap("Move 1 song"); tap("New playlist"); rule.onNode(hasSetTextAction()).performTextInput("Rain"); tap("Move 1 song"); assertEquals(6, split().groups.size); assertEquals(312, split().groups.flatMap { it.trackUris }.toSet().size)
        back(); back(); tap("Do both"); assertEquals(SplitMode.BOTH, split().mode); tap("Keep as one playlist"); assertTrue(crate.plan.value!!.rows.all { it.split == null }) }
    @Test fun `continue waits while sorting`() { val crate = FakeCratehop(live = true, signedIn = true).apply { ready() }; rule.setContent { CratehopTheme { MoodScreen(crate, {}, {}, onNext = {}) } }; tap("Split by mood"); rule.onNodeWithText("Continue").assertIsNotEnabled(); tap("Keep as one playlist"); rule.onNodeWithText("Continue").assertIsEnabled() }
    @Test fun `a pairing can be confirmed or changed`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); rule.onAllNodesWithText("Yes, the same")[0].performClick(); assertEquals(Certainty.SURE, crate.plan.value!!.rows[0].certainty)
        tap("Choose another"); tap("Kitchen"); assertEquals("Kitchen", crate.plan.value!!.rows[1].target!!.name); sees("Your playlists") }
    @Test fun `undo asks first`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); tap("Activity"); tap("Copied playlists")
        rule.onNodeWithContentDescription("Undo Gym").performClick(); rule.waitForIdle(); sees("Undo Gym?"); assertTrue(crate.log.none { it.startsWith("undo") }); tap("Cancel"); assertTrue(crate.log.none { it.startsWith("undo") })
        rule.onNodeWithContentDescription("Undo Gym").performClick(); rule.waitForIdle(); rule.onAllNodesWithText("Undo").let { it[it.fetchSemanticsNodes().size - 1].performClick() }; rule.waitForIdle(); assertEquals(listOf("undo first gym"), crate.log.filter { it.startsWith("undo") }); sees("Undone")
        reach("Undo everything"); sees("Undo all of this?"); assertEquals(1, crate.log.count { it.startsWith("undo") }); rule.onAllNodesWithText("Undo everything")[1].performClick(); rule.waitForIdle(); assertTrue("undo first null" in crate.log) }
    @Test fun `delete, sign out and stop ask first`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle()
        list().performScrollToNode(hasText("Accounts")); rule.onNodeWithContentDescription("Sign out of Spotify").performClick(); rule.waitForIdle(); sees("Sign out of Spotify?"); tap("Cancel"); assertFalse("signOut" in crate.log)
        reach("Delete everything"); sees("Delete all SongMover data?"); assertFalse("delete" in crate.log); rule.onAllNodesWithText("Delete everything")[1].performClick(); rule.waitForIdle(); assertTrue("delete" in crate.log); sees("Get started"); assertEquals("welcome", Stage(rule.activity).at) }
    @Test fun `stop asks first, pause does not`() { val crate = FakeCratehop(signedIn = true).used().apply { status.value = Status(Phase.RUNNING, "Adding songs", null, "Gym", 5, 20) }; open(crate, "home"); tap("See progress"); tap("Stop copying"); sees("Stop copying?"); tap("Keep going"); assertFalse("stop" in crate.log); tap("Pause"); assertTrue("pause" in crate.log); tap("Resume"); assertTrue("resume" in crate.log) }
    @Test fun `the last choice can be taken back and nothing is lost on leaving`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); tap("3 songs to check"); tap("Same song, add it"); assertTrue(crate.log.isEmpty()); sees("Harbour Lights"); tap("Undo"); sees("Second Hand Sun"); assertTrue(crate.log.isEmpty())
        tap("Not this one"); tap("Never ask again"); assertEquals(listOf("reject d1 false"), crate.log); back(); assertEquals(listOf("reject d1 false", "reject d2 true"), crate.log) }
    @Test fun `with other versions open, each button belongs to one version`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); tap("3 songs to check"); tap("See 2 other versions"); gone("Same song, add it")
        list().performScrollToNode(hasText("Field Notes (Deluxe), 3:35")); list().performScrollToNode(hasText("Kestrel")); val use = rule.onAllNodesWithText("Use this version"); use[use.fetchSemanticsNodes().size - 1].performClick(); rule.waitForIdle(); back(); assertEquals(1, crate.log.size); assertTrue(crate.log[0], crate.log[0] in listOf("approve d1 v2", "approve d1 v3")) }
    @Test fun `a failed split ends the wait and can be retried`() { val crate = FakeCratehop(signedIn = true).apply { failing = true }; open(crate, "connect"); tap("Continue"); tap("Split by mood"); reach2("Sorting didn’t work"); assertEquals(null, crate.notice.value); rule.onNodeWithText("Continue").assertIsNotEnabled(); reach("Try again"); gone("Sorting didn’t work"); rule.onNodeWithText("Continue").assertIsEnabled(); assertEquals(2, crate.log.count { it == "suggest liked-songs" }) }
    @Test fun `the split editor never reads Spotify again`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); tap("Continue"); tap("Split by mood"); reach("See and edit"); tap("Calm"); sees("Paper Lanterns"); assertTrue("songs liked-songs" in crate.log); assertFalse("tracks" in crate.log) }
    @Test fun `a failed search and a failed swap can be retried`() { val crate = FakeCratehop(signedIn = true).used().apply { failing = true }; open(crate, "home"); tap("Activity"); reach("Better versions"); tap("Look for better versions"); sees("The search didn’t work"); tap("Try again"); sees("Northbound"); crate.failing = true; rule.onAllNodesWithText("Swap")[0].performClick(); rule.waitForIdle(); reach2("This one wasn’t swapped"); assertEquals(2, crate.swaps.value!!.size); reach("Try again"); assertEquals(1, crate.swaps.value!!.size); sees("Swapped. You can undo it in Activity.") }
    @Test fun `a restore tells how it went`() { val crate = FakeCratehop(signedIn = true).used().apply { failing = true }; open(crate, "home"); tap("Activity"); tap("Copied playlists"); reach("Add missing songs back"); rule.onAllNodesWithText("Add missing songs back")[1].performClick(); rule.waitForIdle(); sees("YouTube Music didn’t answer, so nothing was added."); rule.onNodeWithContentDescription("Close message").performClick(); rule.waitForIdle(); assertEquals(null, crate.notice.value) }
    @Test fun `loading is not shown as empty`() { val crate = FakeCratehop(signedIn = true); crate.loaded.value = false; open(crate, "home"); sees("Opening your history"); gone("Nothing copied yet"); crate.loaded.value = true; rule.waitForIdle(); sees("Nothing copied yet") }
    @Test fun `playlists to sync can be picked, never none`() { val crate = FakeCratehop(signedIn = true).used().apply { runs.value = listOf(FakeCratehop.sampleRun("r", 1, 2).let { r -> r.copy(rows = r.rows.take(2) + r.rows[2].copy(key = "likedxcalm", title = "Calm")) }) }; open(crate, "home"); rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle(); reach("Playlists to keep in sync")
        sees("Liked Songs"); gone("Calm"); gone("Slow Sunday"); tap("Gym"); assertEquals(setOf("kitchen", "liked-songs"), crate.settings.value.syncLists); tap("Kitchen"); rule.onNodeWithText("Liked Songs").assertIsNotEnabled(); tap("Gym"); tap("Kitchen"); assertEquals(emptySet<String>(), crate.settings.value.syncLists) }
    @Test @Config(qualifiers = "w800dp-h360dp-land-xhdpi") fun `in landscape undo and the way out stay in view`() { val crate = FakeCratehop(signedIn = true).used().apply { status.value = Status(Phase.WAITING, "", needs = Need.SIGN_IN_YTM, done = 5, total = 20) }; val matches = mutableStateOf(false); rule.setContent { CratehopTheme { if (matches.value) MatchesScreen(crate) {} else ProgressScreen(crate, {}, {}, {}, {}) {} } }; sees("Sign in to YouTube Music"); matches.value = true; rule.waitForIdle(); reach("Not this one"); sees("Second Hand Sun skipped"); sees("Undo") }
    @Test fun `signing in again carries on`() { val crate = FakeCratehop(signedIn = true).used().apply { status.value = Status(Phase.WAITING, "", needs = Need.SIGN_IN_YTM, done = 5, total = 20) }; open(crate, "home"); tap("Sign in to YouTube Music"); rule.runOnUiThread { crate.youTubeMusic.finish() }; rule.waitForIdle(); assertTrue("resume" in crate.log); gone("Sign in to YouTube Music") }
    @Test fun `switching the account before the start reads everything again`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); tap("Continue"); tap("Continue"); crate.log.clear(); tap("Not you? Switch account"); rule.runOnUiThread { crate.youTubeMusic.finish() }; rule.waitForIdle(); assertEquals(listOf("signOut", "prepare"), crate.log); sees("Your playlists"); assertFalse("start" in crate.log) }
    @Test fun `every need has a message, and an action unless there is nothing to do`() { val seen = mutableMapOf<Need, Message>(); rule.setContent { for (n in Need.entries) seen[n] = needMessage(n) }; rule.waitForIdle(); for ((n, m) in seen) { assertTrue(m.title.isNotBlank() && !m.body.isNullOrBlank()); assertEquals(n != Need.NONE_WAITING_ON_YOUTUBE, m.button != null) }; assertEquals(Need.entries.size, seen.size) }
    @Test fun `typed text and choices survive a rebuild`() { val crate = FakeCratehop(signedIn = true).apply { ready() }; val t = StateRestorationTester(rule); t.setContent { CratehopTheme { PlanScreen(crate, null, {}, {}, onNext = {}) } }; rule.onNode(hasSetTextAction()).performTextInput("slow"); t.emulateSavedInstanceStateRestore(); sees("slow"); sees("Slow Sunday"); gone("Kitchen") }
    @Test fun `nothing ticked cannot start`() { val crate = FakeCratehop(signedIn = true).apply { ready() }; rule.setContent { CratehopTheme { PlanScreen(crate, null, {}, {}, onNext = {}) } }; tap("Select none"); rule.onNodeWithText("Continue").assertIsNotEnabled(); sees("Nothing is ticked"); tap("Select all"); rule.onNodeWithText("Continue").assertIsEnabled() }
    @Test fun `one player at a time, only on request, and none after leaving`() { val views = ArrayList<android.webkit.WebView>(); val crate = object : FakeCratehop(signedIn = true) { override fun playerView(context: android.content.Context, videoId: String) = super.playerView(context, videoId).also { views += it } }.used(); fun open() = views.count { !org.robolectric.Shadows.shadowOf(it).wasDestroyCalled() }
        open(crate, "home"); tap("3 songs to check"); assertEquals(0, views.size); tap("Listen"); assertEquals(1, open()); tap("Stop"); assertEquals(0, open()); tap("Listen"); tap("Not this one"); assertEquals("the next song is silent", 0, open()); back(); val n = views.size
        tap("Activity"); reach("Better versions"); tap("Look for better versions"); rule.onAllNodesWithText("Listen")[0].performClick(); rule.waitForIdle(); assertEquals(1, open()); reach("Listen"); assertEquals("the first one stopped", 1, open()); assertEquals(n + 2, views.size)
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED); rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); rule.waitForIdle(); assertEquals("quiet in the background", 0, open()) }
    @Test fun `text colours have enough contrast`() { fun ratio(a: Color, b: Color) = (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)
        fun check(s: ColorScheme) { for ((n, a, b) in listOf(Triple("text", s.onSurface, s.surface), Triple("note", s.onSurfaceVariant, s.surface), Triple("note on panel", s.onSurfaceVariant, s.surfaceContainer), Triple("note in dialog", s.onSurfaceVariant, s.surfaceContainerHigh), Triple("link", s.primary, s.surface), Triple("link on panel", s.primary, s.surfaceContainer), Triple("button", s.onPrimary, s.primary), Triple("account", s.onPrimaryContainer, s.primaryContainer),
            Triple("attention", s.onTertiaryContainer, s.tertiaryContainer), Triple("bad", s.onErrorContainer, s.errorContainer), Triple("danger", s.error, s.surfaceContainerHigh), Triple("undo", s.inversePrimary, s.inverseSurface))) assertTrue("$n ${ratio(a, b)}", ratio(a, b) >= 4.5f)
            assertTrue(ratio(s.outline, s.surface) >= 3f) }; check(light); check(dark) }
    @Test fun `phone brands get their own steps`() { assertEquals(Brand.ONEPLUS, Brand.of("OnePlus")); assertEquals(Brand.ONEPLUS, Brand.of("realme")); assertEquals(Brand.XIAOMI, Brand.of("Xiaomi")); assertEquals(Brand.SAMSUNG, Brand.of("samsung")); assertEquals(Brand.OTHER, Brand.of("Google")) }
    @Test fun `a sign-in page shows its address and stays out of screenshots`() { val crate = FakeCratehop(); open(crate, "connect"); fun secret() = rule.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0
        assertFalse(secret()); val at = object : app.cratehop.contract.SignIn by crate.spotify { override fun signInView(context: android.content.Context, onDone: () -> Unit) = android.webkit.WebView(context).apply { loadUrl("https://accounts.spotify.com/login") } }
        val shown = mutableStateOf(true); rule.runOnUiThread { rule.activity.setContent { CratehopTheme { if (shown.value) SignInScreen(at, "Sign in", false, {}, {}) } } }; rule.mainClock.advanceTimeBy(1000); rule.waitForIdle()
        sees("accounts.spotify.com"); assertTrue(secret()); shown.value = false; rule.waitForIdle(); assertFalse(secret()) }
    // ---------- what the engine says, in its own words ----------
    private fun says(s: Status, crate: FakeCratehop = FakeCratehop(signedIn = true).used()) = crate.apply { status.value = s }
    @Test fun `a problem is never called a pause`() { val s = mutableStateOf(Status(Phase.PAUSED, "YouTube refused this account", "Open YouTube Music.", done = 5, total = 20)); val crate = says(s.value); rule.setContent { CratehopTheme { ProgressScreen(crate, {}, {}, {}, {}) {} } }
        sees("YouTube refused this account"); gone("You paused this"); tap("Try again"); assertTrue("resume" in crate.log); crate.status.value = Status(Phase.PAUSED, "Paused", done = 5, total = 20); rule.waitForIdle(); sees("You paused this"); sees("Resume") }
    @Test fun `reading that failed can be tried again and does not look like copying`() { val crate = says(Status(Phase.PAUSED, "That didn’t work", "Spotify is not answering.")); open(crate, "home"); sees("That didn’t work"); gone("See progress"); gone("Paused"); tap("Try again"); assertTrue("resume" in crate.log) }
    @Test fun `without internet nothing is promised that will not happen`() { val crate = FakeCratehop().apply { status.value = Status(Phase.PAUSED, "No internet connection", needs = Need.NETWORK) }; rule.setContent { CratehopTheme { PlanScreen(crate, null, {}, {}, onNext = {}) } }; sees("Check your connection, then try again."); gone("It carries on by itself when you’re back online."); tap("Try again"); assertTrue("prepare" in crate.log) }
    @Test fun `stopped is not done`() { val crate = says(Status(Phase.DONE, "Stopped", "What was added so far stays.")).apply { doubts.value = emptyList(); missing.value = emptyList() }; open(crate, "progress".let { "home" }); sees("Stopped"); gone("You’re all set"); rule.runOnUiThread { rule.activity.setContent { CratehopTheme { ProgressScreen(crate, {}, {}, {}, {}) {} } } }; rule.waitForIdle(); sees("Stopped"); gone("Every song was found.") }
    @Test fun `an old plan that was read again leads back to the playlists`() { val crate = object : FakeCratehop(signedIn = true) { override fun start() { log += "start"; ready() } }; open(crate, "connect"); tap("Continue"); tap("Continue"); tap("Add 436 songs"); rule.mainClock.advanceTimeBy(2000); rule.waitForIdle(); tap("Choose what to copy"); sees("Continue"); assertEquals(1, crate.log.count { it == "prepare" }); back(); sees("Your playlists have been read"); tap("Choose what to copy"); assertEquals(1, crate.log.count { it == "prepare" }) }
    @Test fun `home says when sync is signed out`() { val crate = FakeCratehop(signedIn = true).used().apply { spotify.account.value = Account.SignedOut }; open(crate, "home"); sees("Spotify signed you out"); tap("Sign in to Spotify"); rule.runOnUiThread { crate.spotify.finish() }; rule.waitForIdle(); gone("Spotify signed you out"); sees("Sync now") }
    @Test fun `sync now answers the tap`() { val crate = object : FakeCratehop(signedIn = true) { override fun syncNow() { log += "sync" } }.used(); open(crate, "home"); tap("Sync now"); sees("Looking for new songs on Spotify. This can take a few minutes."); rule.onNodeWithText("Sync now").assertIsNotEnabled(); crate.lastSync.value = System.currentTimeMillis(); rule.waitForIdle(); rule.onNodeWithText("Sync now").assertIsEnabled() }
    @Test fun `the message after an answer leaves by itself, or when it is pushed away`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); tap("3 songs to check"); tap("Same song, add it"); sees("Undo"); rule.mainClock.advanceTimeBy(5000); rule.waitForIdle(); gone("Undo"); assertEquals(1, crate.log.size)
        tap("Not this one"); sees("Undo"); rule.onNodeWithText("Undo").onParent().performTouchInput { swipeRight() }; rule.waitForIdle(); gone("Undo"); assertEquals(2, crate.log.size) }
    @Test fun `the question on screen stays when more songs arrive`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); tap("3 songs to check"); sees("Second Hand Sun"); crate.doubts.value = crate.doubts.value.reversed(); rule.waitForIdle(); sees("Second Hand Sun"); tap("Same song, add it"); sees("Tidal"); tap("Undo"); sees("Second Hand Sun") }
    @Test fun `out of date screens lead straight to the playlists`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); tap("Continue"); tap("Split by mood"); reach("See and edit"); tap("Calm"); crate.plan.value = null; rule.waitForIdle(); sees("This list is out of date"); tap("Back to your playlists"); sees("Your playlists"); gone("This list is out of date") }
    @Test fun `many long playlists stay one short question`() { val crate = FakeCratehop(signedIn = true).apply { ready(List(30) { i -> FakeCratehop.sampleRows[2].let { it.copy(source = it.source.copy("l$i", "Long list $i")) } }) }; rule.setContent { CratehopTheme { MoodScreen(crate, {}, {}, onNext = {}) } }; gone("Split by mood"); rule.onNodeWithText("Continue").assertIsEnabled(); tap("Long list 1"); tap("Split by mood"); assertTrue("suggest l1" in crate.log) }
    @Test fun `big libraries are drawn row by row`() { val rows = List(300) { i -> FakeCratehop.sampleRows[if (i < 150) 0 else 3].let { it.copy(source = it.source.copy("p$i", "List $i")) } }; val crate = FakeCratehop(signedIn = true).apply { ready(rows) }; val group = mutableStateOf(false)
        rule.setContent { CratehopTheme { if (group.value) GroupScreen(crate, "big", "g0", {}) else PlanScreen(crate, null, {}, {}, onNext = {}) } }; 
        fun few() { val n = rule.onAllNodes(androidx.compose.ui.test.isToggleable()).fetchSemanticsNodes().size; assertTrue("$n rows", n in 3..30) }
        few(); list().performScrollToNode(hasText("List 299"))
        crate.ready(listOf(FakeCratehop.sampleRows[2].let { it.copy(source = it.source.copy("big", count = 5000), split = MoodSplit(SplitMode.SPLIT, listOf(MoodGroup("g0", "All", List(5000) { "t$it" })))) })); group.value = true; rule.waitForIdle(); sees("5,000 songs"); few()
        rule.onNode(hasSetTextAction()).performTextInput("tidal"); rule.waitForIdle(); rule.onAllNodesWithText("Tidal")[1].assertIsDisplayed(); gone("Paper Lanterns") }
    @Test fun `every reason the matcher can give is in plain words`() { val src = java.io.File("../../src/matcher.js").readText(); val own = Regex("limit\\('maybe', (?:official \\? )?'([^']+)'(?: : '([^']+)')?\\)").findAll(src).flatMap { it.groupValues.drop(1) }.filter { it.isNotEmpty() }.toList() + Regex("'doubt: ([^']+)'").findAll(src).map { it.groupValues[1] }.filter { it.length > 1 }; assertTrue("$own", own.size > 14)
        for (w in own) assertNotEquals(w, plainly(w)); assertEquals("the length differs by 1 second", plainly("length differs by 1 s")); assertEquals("the title also says “lyrics”, and the length differs by 9 seconds", plainly("unexplained title part: lyrics; length differs by 9 s; music video")) }
    @Test fun `what changes all the time is not read aloud`() { val crate = says(Status(Phase.RUNNING, "Adding your songs", "12 of 40 songs looked up", "Gym", 5, 40, 9)); rule.setContent { CratehopTheme { ProgressScreen(crate, {}, {}, {}, {}) {} } }; assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.LiveRegion)).fetchSemanticsNodes().size) }
    @Test fun `right-to-left names keep their place in a sentence`() { var said = ""; rule.setContent { said = str(R.string.goes_into, "أغاني", "Gym") }; rule.waitForIdle(); assertTrue(said, "\u202b" in said && "\u202c" in said); assertTrue(said.endsWith("goes into Gym")) }
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun `the keyboard leaves room to type`() { val crate = FakeCratehop(signedIn = true).apply { ready() }; val signIn = mutableStateOf(false); rule.setContent { CratehopTheme { if (signIn.value) SignInScreen(crate.youTubeMusic, "Sign in", false, {}, {}) else PlanScreen(crate, null, {}, {}, onNext = {}) } }
        fun keyboard(px: Int) { rule.runOnUiThread { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0), androidx.core.view.WindowInsetsCompat.Builder().setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, px)).setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), px > 0).build()) }; rule.waitForIdle() }
        sees("Continue"); keyboard(560); gone("Continue"); rule.onNode(hasSetTextAction()).assertIsDisplayed(); keyboard(0); sees("Continue"); signIn.value = true; rule.waitForIdle(); sees("I’m signed in"); keyboard(560); gone("I’m signed in") }
    @Test fun `the place is kept when Android closes the app`() { val crate = FakeCratehop(signedIn = true).used(); Stage(rule.activity).at = "home"; val t = StateRestorationTester(rule); t.setContent { CratehopApp(crate) }; rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle(); t.emulateSavedInstanceStateRestore(); sees("Accounts"); back(); sees("Sync now") }
    @Test fun `spoken names say what a button is about`() { val crate = FakeCratehop(signedIn = true).apply { ready() }; rule.setContent { CratehopTheme { PlanScreen(crate, null, {}, {}, onNext = {}) } }; rule.onNodeWithContentDescription("Yes, the same: Road trip").assertIsDisplayed(); rule.onNodeWithContentDescription("Choose another: Dinner").assertIsDisplayed() }
}
