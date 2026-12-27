package app.cratehop

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.cratehop.Rig.say
import app.cratehop.Rig.shell
import app.cratehop.contract.SourceException
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Measures how late things happen with the screen off. Length: -e minutes 3. A test run counts as an active app, so battery limits are milder here than in use. */
class ScreenOffTest {
    private val power = Rig.app.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val seconds = (InstrumentationRegistry.getArguments().getString("minutes") ?: "2").toDouble() * 60

    /** One YouTube Music request every 5 s and one Spotify reading every 30 s, all on the phone's own clock. */
    private suspend fun phase(name: String, length: Double) {
        val start = SystemClock.elapsedRealtime(); val up = SystemClock.uptimeMillis()
        val late = ArrayList<Long>(); val took = ArrayList<Long>(); val reads = ArrayList<Long>(); val sent = ArrayList<Long>(); var failed = 0
        for (i in 0 until (length / 5).toInt()) {
            val due = start + i * 5000L; (due - SystemClock.elapsedRealtime()).let { if (it > 0) delay(it) }
            var t = SystemClock.elapsedRealtime(); late += t - due
            try { assertEquals(200, Rig.browse("VLPLfakeGym").status); sent += Rig.ytm.timings.last().untilSent } catch (e: SourceException) { failed++; say("$name: ${e.kind} ${e.message}") } catch (e: AssertionError) { failed++ }
            took += SystemClock.elapsedRealtime() - t
            if (i % 6 == 3) { t = SystemClock.elapsedRealtime(); try { Rig.spotify.lists() } catch (e: SourceException) { failed++; say("$name: Spotify ${e.kind} ${e.message}") }; reads += SystemClock.elapsedRealtime() - t }
        }
        val asleep = (SystemClock.elapsedRealtime() - start) - (SystemClock.uptimeMillis() - up)
        fun List<Long>.show() = if (isEmpty()) "none" else "avg ${average().toLong()} max ${max()}"
        say("$name, ${(SystemClock.elapsedRealtime() - start) / 1000} s: start late ${late.show()}; request ${took.show()}; until sent ${sent.show()}; Spotify lists ${reads.show()}; phone asleep $asleep ms; failed $failed of ${took.size + reads.size}")
        assertEquals(name, 0, failed)
    }
    @Test fun worksWithTheScreenOff() = Rig.onPhone((seconds * 4).toLong() + 400) {
        Rig.ready(); phase("screen on", 30.0)
        shell("dumpsys battery unplug"); if (power.isInteractive) shell("input keyevent 26"); delay(1500); assertFalse(power.isInteractive)
        phase("screen off", seconds)
        shell("cmd deviceidle enable"); say("force-idle: " + shell("cmd deviceidle force-idle")); delay(2000); say("deep: ${shell("cmd deviceidle get deep")}, idle mode ${power.isDeviceIdleMode}")
        phase("screen off, forced idle", seconds)
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cratehop:rig").apply { acquire(3_600_000) }
        try { phase("screen off, forced idle, kept awake", seconds) } finally { lock.release() }
    }
    @After fun wake() { shell("cmd deviceidle unforce"); shell("dumpsys battery reset"); shell("input keyevent 224") }
}
