package app.cratehop.signin

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpensTest {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    @Test fun opensAndEveryButtonWorks() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val buttons = all(a.window.decorView).filterIsInstance<Button>()
        assertEquals(6, buttons.size)
        buttons.forEach { it.performClick() }
        org.robolectric.shadows.ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
    }
}
