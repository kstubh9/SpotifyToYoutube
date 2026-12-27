package app.cratehop.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import app.cratehop.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What another app on the phone can do from outside. */
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) @RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class OutsideTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun opens(i: Intent) {
        Robolectric.buildActivity(MainActivity::class.java, i).use { it.setup(); rule.waitForIdle()
            assertEquals("Settings opened from outside", 0, rule.onAllNodesWithText("Keep in sync").fetchSemanticsNodes().size); assertEquals(1, rule.onAllNodesWithText("Get started").fetchSemanticsNodes().size) }
    }
    private val settings = "android-app://androidx.navigation/settings"
    @Test fun anotherAppCannotChooseTheScreenByAddress() = opens(Intent(Intent.ACTION_VIEW, Uri.parse(settings)))
    @Test fun anotherAppCannotChooseTheScreenByNumber() = opens(Intent().putExtra("android-support-nav:controller:deepLinkIds", intArrayOf(0, settings.hashCode())))
}
