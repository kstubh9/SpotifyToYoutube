package app.cratehop

import com.dokar.quickjs.quickJs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) @RunWith(RobolectricTestRunner::class) @Config(sdk = [34])
class SmokeTest {
    @Test fun opens() { Robolectric.buildActivity(MainActivity::class.java).setup().get() }
    @Test fun scriptsRun() = runBlocking { assertEquals("a b", quickJs { evaluate<String>("'A B'.normalize('NFKC').toLowerCase().replace(/[^\\p{L} ]/gu,'')") }) }
}
