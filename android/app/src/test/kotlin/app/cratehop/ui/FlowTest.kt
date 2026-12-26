package app.cratehop.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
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
    private fun tap(text: String) { rule.onNodeWithText(text).performClick(); taps++; rule.waitForIdle() }
    private fun reach(text: String) { rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text)); tap(text) }
    private fun sees(text: String) = rule.onNodeWithText(text).assertIsDisplayed()
    private fun gone(text: String) = assertTrue("still shows $text", rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty())
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
    private fun open(crate: FakeCratehop, at: String = "welcome") { Stage(rule.activity).at = at; rule.setContent { CratehopApp(crate) }; rule.waitForIdle() }
    private fun signIn(crate: FakeCratehop) { tap("Sign in to Spotify"); rule.runOnUiThread { crate.spotify.finish() }; rule.waitForIdle(); tap("Sign in to YouTube Music"); rule.runOnUiThread { crate.youTubeMusic.finish() }; rule.waitForIdle() }

    @Test fun `two sign-ins and three taps start a transfer, nothing is sorted unasked`() {
        val crate = FakeCratehop(); open(crate); tap("Get started"); signIn(crate); sees("Your playlists"); taps = 0
        tap("Continue"); sees("Sort by mood?"); tap("Continue"); sees("Sam Rivers"); assertFalse("start" in crate.log); tap("Add 436 songs")
        assertEquals(3, taps); assertEquals(1, crate.log.count { it == "start" }); assertTrue(crate.log.none { it.startsWith("suggest") }); assertTrue(crate.plan.value!!.rows.all { it.split == null })
        sees("Adding your songs"); back(); sees("See progress"); assertEquals("home", Stage(rule.activity).at) }
    @Test fun `without a long playlist it takes two taps`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); rule.runOnUiThread { crate.ready(FakeCratehop.sampleRows.filter { !it.source.liked }) }; rule.waitForIdle(); taps = 0; tap("Continue"); tap("Add 131 songs"); assertEquals(2, taps); assertTrue("start" in crate.log) }
    @Test fun `back from the playlists stays on connect`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); sees("Your playlists"); back(); sees("Connect your accounts"); tap("Continue"); sees("Your playlists") }
    @Test fun `mood is sorted only when chosen, and songs can be moved and renamed`() {
        val crate = FakeCratehop(signedIn = true); open(crate, "connect"); tap("Continue"); tap("Split by mood"); assertTrue("suggest liked-songs" in crate.log); reach("Look and edit"); tap("Calm"); tap("Paper Lanterns"); tap("Move 1 song"); tap("Upbeat")
        fun split() = crate.plan.value!!.rows.first { it.source.liked }.split!!
        assertEquals(85, split().groups[0].trackUris.size); assertEquals(312, split().groups.flatMap { it.trackUris }.toSet().size); assertEquals(312, split().groups.sumOf { it.trackUris.size })
        tap("Rename"); rule.onNode(hasSetTextAction()).performTextReplacement("Upbeat"); rule.onNodeWithText("Save").assertIsNotEnabled(); rule.onNode(hasSetTextAction()).performTextReplacement("Quiet"); tap("Save"); assertEquals("Quiet", split().groups[0].name); tap("Small Weather II"); tap("Move 1 song"); tap("New playlist"); rule.onNode(hasSetTextAction()).performTextInput("Rain"); tap("Move 1 song"); assertEquals(6, split().groups.size); assertEquals(312, split().groups.flatMap { it.trackUris }.toSet().size)
        back(); back(); tap("Do both"); assertEquals(SplitMode.BOTH, split().mode); tap("Keep as one playlist"); assertTrue(crate.plan.value!!.rows.all { it.split == null }) }
    @Test fun `continue waits while sorting`() { val crate = FakeCratehop(live = true, signedIn = true).apply { ready() }; rule.setContent { CratehopTheme { MoodScreen(crate, {}, {}, {}) } }; tap("Split by mood"); rule.onNodeWithText("Continue").assertIsNotEnabled(); tap("Keep as one playlist"); rule.onNodeWithText("Continue").assertIsEnabled() }
    @Test fun `a pairing can be confirmed or changed`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); rule.onAllNodesWithText("Yes, the same")[0].performClick(); assertEquals(Certainty.SURE, crate.plan.value!!.rows[0].certainty)
        tap("Choose another"); tap("Kitchen"); assertEquals("Kitchen", crate.plan.value!!.rows[1].target!!.name); sees("Your playlists") }
    @Test fun `undo asks first`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); reach("History"); tap("Transfer")
        rule.onNodeWithContentDescription("Undo Gym").performClick(); rule.waitForIdle(); sees("Undo Gym?"); assertTrue(crate.log.none { it.startsWith("undo") }); tap("Cancel"); assertTrue(crate.log.none { it.startsWith("undo") })
        rule.onNodeWithContentDescription("Undo Gym").performClick(); rule.waitForIdle(); rule.onAllNodesWithText("Undo").let { it[it.fetchSemanticsNodes().size - 1].performClick() }; rule.waitForIdle(); assertEquals(listOf("undo first gym"), crate.log.filter { it.startsWith("undo") }); sees("Undone")
        reach("Undo everything"); sees("Undo this whole transfer?"); assertEquals(1, crate.log.count { it.startsWith("undo") }); rule.onAllNodesWithText("Undo everything")[1].performClick(); rule.waitForIdle(); assertTrue("undo first null" in crate.log) }
    @Test fun `delete, sign out and stop ask first`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Accounts")); rule.onNodeWithContentDescription("Sign out of Spotify").performClick(); rule.waitForIdle(); sees("Sign out of Spotify?"); tap("Cancel"); assertFalse("signOut" in crate.log)
        reach("Delete everything"); sees("Delete all Cratehop data?"); assertFalse("delete" in crate.log); rule.onAllNodesWithText("Delete everything")[1].performClick(); rule.waitForIdle(); assertTrue("delete" in crate.log); sees("Get started"); assertEquals("welcome", Stage(rule.activity).at) }
    @Test fun `stop asks first, pause does not`() { val crate = FakeCratehop(signedIn = true).used().apply { status.value = Status(Phase.RUNNING, "Adding songs", null, "Gym", 5, 20) }; open(crate, "home"); tap("See progress"); tap("Stop transfer"); sees("Stop this transfer?"); tap("Keep going"); assertFalse("stop" in crate.log); tap("Pause"); assertTrue("pause" in crate.log); tap("Resume"); assertTrue("resume" in crate.log) }
    @Test fun `the last choice can be taken back and nothing is lost on leaving`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); tap("3 songs to check"); tap("Same song, add it"); assertTrue(crate.log.isEmpty()); sees("Harbour Lights"); tap("Undo"); sees("Second Hand Sun"); assertTrue(crate.log.isEmpty())
        tap("Not this one"); tap("Never ask again"); assertEquals(listOf("reject d1 false"), crate.log); back(); assertEquals(listOf("reject d1 false", "reject d2 true"), crate.log) }
    @Test fun `with other versions open, each button belongs to one version`() { val crate = FakeCratehop(signedIn = true).used(); open(crate, "home"); tap("3 songs to check"); tap("See 2 other versions"); gone("Same song, add it")
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Field Notes (Deluxe), 3:35")); rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Kestrel")); val use = rule.onAllNodesWithText("Use this version"); use[use.fetchSemanticsNodes().size - 1].performClick(); rule.waitForIdle(); back(); assertEquals(1, crate.log.size); assertTrue(crate.log[0], crate.log[0] in listOf("approve d1 v2", "approve d1 v3")) }
    @Test fun `signing in again carries on`() { val crate = FakeCratehop(signedIn = true).used().apply { status.value = Status(Phase.WAITING, "", needs = Need.SIGN_IN_YTM, done = 5, total = 20) }; open(crate, "home"); tap("Sign in to YouTube Music"); rule.runOnUiThread { crate.youTubeMusic.finish() }; rule.waitForIdle(); assertTrue("resume" in crate.log); sees("Adding your songs") }
    @Test fun `switching the account before the start reads everything again`() { val crate = FakeCratehop(signedIn = true); open(crate, "connect"); tap("Continue"); tap("Continue"); crate.log.clear(); tap("Not you? Switch account"); rule.runOnUiThread { crate.youTubeMusic.finish() }; rule.waitForIdle(); assertEquals(listOf("signOut", "prepare"), crate.log); sees("Your playlists"); assertFalse("start" in crate.log) }
    @Test fun `every need has a message, and an action unless there is nothing to do`() { val seen = mutableMapOf<Need, Message>(); rule.setContent { for (n in Need.entries) seen[n] = needMessage(n) }; rule.waitForIdle(); for ((n, m) in seen) { assertTrue(m.title.isNotBlank() && !m.body.isNullOrBlank()); assertEquals(n != Need.NONE_WAITING_ON_YOUTUBE, m.button != null) }; assertEquals(Need.entries.size, seen.size) }
    @Test fun `typed text and choices survive a rebuild`() { val crate = FakeCratehop(signedIn = true).apply { ready() }; val t = StateRestorationTester(rule); t.setContent { CratehopTheme { PlanScreen(crate, null, {}, {}, {}) } }; rule.onNode(hasSetTextAction()).performTextInput("slow"); t.emulateSavedInstanceStateRestore(); sees("slow"); sees("Slow Sunday"); gone("Kitchen") }
    @Test fun `nothing ticked cannot start`() { val crate = FakeCratehop(signedIn = true).apply { ready() }; rule.setContent { CratehopTheme { PlanScreen(crate, null, {}, {}, {}) } }; tap("Select none"); rule.onNodeWithText("Continue").assertIsNotEnabled(); sees("Nothing is ticked"); tap("Select all"); rule.onNodeWithText("Continue").assertIsEnabled() }
    @Test fun `text colours have enough contrast`() { fun ratio(a: Color, b: Color) = (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)
        fun check(s: ColorScheme) { for ((n, a, b) in listOf(Triple("text", s.onSurface, s.surface), Triple("note", s.onSurfaceVariant, s.surface), Triple("note on panel", s.onSurfaceVariant, s.surfaceContainer), Triple("note in dialog", s.onSurfaceVariant, s.surfaceContainerHigh), Triple("link", s.primary, s.surface), Triple("link on panel", s.primary, s.surfaceContainer), Triple("button", s.onPrimary, s.primary), Triple("account", s.onPrimaryContainer, s.primaryContainer),
            Triple("attention", s.onTertiaryContainer, s.tertiaryContainer), Triple("bad", s.onErrorContainer, s.errorContainer), Triple("danger", s.error, s.surfaceContainerHigh), Triple("undo", s.inversePrimary, s.inverseSurface))) assertTrue("$n ${ratio(a, b)}", ratio(a, b) >= 4.5f)
            assertTrue(ratio(s.outline, s.surface) >= 3f) }; check(light); check(dark) }
    @Test fun `phone brands get their own steps`() { assertEquals(Brand.ONEPLUS, Brand.of("OnePlus")); assertEquals(Brand.ONEPLUS, Brand.of("realme")); assertEquals(Brand.XIAOMI, Brand.of("Xiaomi")); assertEquals(Brand.SAMSUNG, Brand.of("samsung")); assertEquals(Brand.OTHER, Brand.of("Google")) }
}
