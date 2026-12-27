package app.cratehop.engine

import android.app.Application
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.cratehop.contract.*
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What is handed to Android. Whether a phone then keeps its word can only be seen on one. */
@RunWith(RobolectricTestRunner::class) @Config(sdk = [34], application = Application::class)
class BackgroundTest {
    private val app: Application = ApplicationProvider.getApplicationContext(); private val b = AndroidBackground(app)
    private fun work(name: String) = WorkManager.getInstance(app).getWorkInfosForUniqueWork(name).get().filter { it.state != WorkInfo.State.CANCELLED }

    @Before fun workManager() { if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build()) }
    @Test fun aTransferIsAUserInitiatedJob() {
        b.begin(); val j = app.getSystemService(JobScheduler::class.java).allPendingJobs.single { it.service.className == TransferJob::class.java.name }
        assertTrue(j.isUserInitiated); assertTrue("goes on after a restart", j.isPersisted); assertTrue(j.estimatedNetworkUploadBytes > 0 && j.estimatedNetworkDownloadBytes > 0); assertTrue(j.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertEquals(TimeUnit.MINUTES.toMillis(15), work(AndroidBackground.WATCH).single().periodicityInfo!!.repeatIntervalMillis)
    }
    @Test fun aJobThatNeverStartsIsReplacedByTheService() {
        b.begin(); repeat(30) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300)) }
        assertEquals(TransferService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        assertTrue(app.getSystemService(JobScheduler::class.java).allPendingJobs.none { it.service.className == TransferJob::class.java.name }); assertTrue("job did not start" in Trace.read(app))
    }
    @Test fun theManifestKnowsThem() {
        val pm = app.packageManager; assertEquals("android.permission.BIND_JOB_SERVICE", pm.getServiceInfo(ComponentName(app, TransferJob::class.java), 0).permission)
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, pm.getServiceInfo(ComponentName(app, TransferService::class.java), 0).foregroundServiceType)
        assertFalse(pm.getReceiverInfo(ComponentName(app, PauseTapped::class.java), 0).exported)
        val asked = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.toSet()
        for (n in listOf("RUN_USER_INITIATED_JOBS", "FOREGROUND_SERVICE_DATA_SYNC", "RECEIVE_BOOT_COMPLETED", "POST_NOTIFICATIONS", "WAKE_LOCK")) assertTrue(n, "android.permission.$n" in asked)
    }
    @Test fun aLongWaitIsPlannedWithoutHoldingThePhoneAwake() {
        b.stayAwake(); b.mayRest(); b.wakeAt(System.currentTimeMillis() + 3_600_000)
        val w = work(AndroidBackground.WAKE).single(); assertTrue("${w.initialDelayMillis}", w.initialDelayMillis in 3_500_000..3_600_000)
        assertFalse(org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock().isHeld); b.wakeAt(null); assertTrue(work(AndroidBackground.WAKE).isEmpty())
    }
    @Test fun syncFollowsTheSettings() {
        b.sync(Settings(SyncEvery.DAILY, wifiOnly = true)); work(AndroidBackground.SYNC).single().let { assertEquals(NetworkType.UNMETERED, it.constraints.requiredNetworkType); assertEquals(TimeUnit.DAYS.toMillis(1), it.periodicityInfo!!.repeatIntervalMillis) }
        b.sync(Settings(SyncEvery.WEEKLY)); work(AndroidBackground.SYNC).single().let { assertEquals(NetworkType.CONNECTED, it.constraints.requiredNetworkType); assertEquals(TimeUnit.DAYS.toMillis(7), it.periodicityInfo!!.repeatIntervalMillis) }
        b.sync(Settings()); assertTrue(work(AndroidBackground.SYNC).isEmpty())
    }
    @Test fun theNotificationSaysWhatHappens() {
        val n = b.ongoing(Status(Phase.RUNNING, "Adding your songs", current = "Gym", done = 5, total = 20, minutesLeft = 7)); assertEquals("Adding your songs", n.extras.getString("android.title")); assertEquals("Gym · 5 of 20 · about 7 min left", n.extras.getCharSequence("android.text").toString()); assertEquals("Pause", n.actions.single().title.toString())
        assertEquals("5 of 20 · about 7 min left", n.publicVersion.extras.getCharSequence("android.text").toString())
        assertNull(b.ongoing(Status(Phase.WAITING, "YouTube asked for a break", resumesAt = 1)).actions)
        b.tell("Added 3 songs"); b.tell("Added 4 songs"); assertEquals(1, shadowOf(app.getSystemService(NotificationManager::class.java)).size())
    }
}
