package app.cratehop.engine

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.cratehop.R
import app.cratehop.contract.Phase
import app.cratehop.contract.Settings
import app.cratehop.contract.Status
import app.cratehop.contract.SyncEvery
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android 14 and later: a data transfer started by the person, which has no time limit. Before that: a foreground service.
 * Neither may be started while the app is in the background, for instance after a long wait or a restart of the phone. Then the work goes on in slices of a
 * few minutes in WorkManager, which survives restarts. A check every 15 minutes picks up whatever a killed process left behind.
 */
class AndroidBackground(private val app: Context) : Background {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val work get() = WorkManager.getInstance(app)
    private val lock by lazy { app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cratehop:work").apply { setReferenceCounted(false) } }

    override fun begin() {
        work.enqueueUniquePeriodicWork(WATCH, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<GoOnWorker>(15, TimeUnit.MINUTES).setInitialDelay(15, TimeUnit.MINUTES).setConstraints(online()).build())
        // Both on Android 14 and later: the service, which can only be started while the app is on the screen, gets more of the processor; the job has no time limit.
        val busy = Worker.running; val service = service(); val job = Build.VERSION.SDK_INT >= 34 && (busy || protect())
        if (!service && !job) slice()
        // Android may accept the job and then never start it.
        else if (!service) scope.launch { if (!started(6_000)) { Trace.add(app, "job did not start"); slice() } }
    }
    /** Whether the job or the service is at work within this time. */
    suspend fun started(ms: Long) = withTimeoutOrNull(ms) { while (!Worker.running) delay(300); true } == true
    private fun service(): Boolean = try { app.startForegroundService(Intent(app, TransferService::class.java)); true }
        catch (e: IllegalStateException) { Trace.add(app, "service refused"); false } catch (e: SecurityException) { false }
    /** true: a job or service of ours is running or about to. */
    fun protect(): Boolean {
        if (Worker.running) { Worker.again = true; return true }
        return try {
            if (Build.VERSION.SDK_INT >= 34) app.getSystemService(JobScheduler::class.java).schedule(job()) == JobScheduler.RESULT_SUCCESS
            else service()
        } catch (e: IllegalStateException) { false } catch (e: SecurityException) { false }       // not from the background
    }
    @RequiresApi(34) private fun job() = JobInfo.Builder(1, ComponentName(app, TransferJob::class.java)).setUserInitiated(true)
        .setRequiredNetwork(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED).build())
        .setEstimatedNetworkBytes(50L shl 20, 5L shl 20).setPersisted(true).build()                 // persisted: also goes on after a restart of the phone
    private fun slice() { work.enqueueUniqueWork(SLICE, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<GoOnWorker>().setConstraints(online()).build()) }
    private fun online() = Constraints.Builder().setRequiredNetworkType(if (RealCratehop.current?.onlyOverWifi() == true) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    override fun wakeAt(time: Long?) {
        if (time == null) { work.cancelUniqueWork(WAKE); work.cancelUniqueWork(WATCH); return }
        work.enqueueUniqueWork(WAKE, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<GoOnWorker>().setInitialDelay((time - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS).setConstraints(online()).build())
    }
    /** What has to happen after a call of drive() ended this way. */
    fun after(o: Outcome) = when (o) {
        Outcome.Busy -> Unit
        Outcome.Yielded -> slice()
        is Outcome.Waiting -> wakeAt(o.until)
        Outcome.Idle, Outcome.NeedsPerson -> wakeAt(null)
    }

    override fun sync(settings: Settings) {
        if (settings.sync == SyncEvery.OFF) { work.cancelUniqueWork(SYNC); return }
        val net = Constraints.Builder().setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()
        work.enqueueUniquePeriodicWork(SYNC, ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<SyncWorker>(if (settings.sync == SyncEvery.DAILY) 1 else 7, TimeUnit.DAYS)
            .setConstraints(net).setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES).build())
    }
    override fun syncNow() { work.enqueueUniqueWork("$SYNC now", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()) }

    /** Longer than any pause between two steps; let go at once when the work ends, and by itself if it ever hangs. */
    @SuppressLint("WakelockTimeout") override fun stayAwake() = lock.acquire(10 * 60_000L)
    override fun mayRest() { if (lock.isHeld) lock.release() }

    override fun tell(news: String) = manager().notify(2, builder(NEWS).setContentText(news).setStyle(Notification.BigTextStyle().bigText(news)).setAutoCancel(true).build())

    private fun manager() = app.getSystemService(NotificationManager::class.java).also {
        it.createNotificationChannel(NotificationChannel(PROGRESS, "Copying", NotificationManager.IMPORTANCE_LOW)); it.createNotificationChannel(NotificationChannel(NEWS, "Results", NotificationManager.IMPORTANCE_LOW)) }
    private fun builder(channel: String) = Notification.Builder(app, channel).setSmallIcon(R.drawable.icon).setContentTitle("SongMover")
        .setContentIntent(app.packageManager.getLaunchIntentForPackage(app.packageName)?.let { PendingIntent.getActivity(app, 0, it, PendingIntent.FLAG_IMMUTABLE) })
    fun ongoing(s: Status): Notification { manager()
        val b = builder(PROGRESS).setContentTitle(s.headline.ifEmpty { "SongMover" }).setOngoing(true).setOnlyAlertOnce(true)
        val time = s.resumesAt?.let { "Goes on at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) } ?: s.minutesLeft?.let { if (it < 60) "about $it min left" else "about ${(it + 30) / 60} h left" }
        val finding = s.finding
        val count = if (s.total > 0) (if (finding) "${s.looked} of ${s.total} looked up, ${s.done} added" else "${s.done} of ${s.total} added") else null
        b.setContentText(listOfNotNull(s.current, count, time).joinToString(" · "))
        if (s.total > 0) b.setProgress(s.total * 2, s.looked.coerceAtLeast(s.done) + s.done, false)
        // Where the person hides sensitive notifications on the lock screen: the progress without the playlist's name.
        b.setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(builder(PROGRESS).setContentText(listOfNotNull(count, time).joinToString(" · ")).build())
        if (s.phase == Phase.RUNNING || s.phase == Phase.UNDOING) b.addAction(Notification.Action.Builder(null, "Pause", PendingIntent.getBroadcast(app, 0, Intent(app, PauseTapped::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
        return b.build()
    }
    fun show(id: Int, n: Notification) = manager().notify(id, n)
    fun hide(id: Int) = manager().cancel(id)

    companion object { const val WATCH = "watch"; const val SLICE = "slice"; const val WAKE = "wake"; const val SYNC = "sync"; const val PROGRESS = "progress"; const val NEWS = "news"
        /** WorkManager stops a worker after 10 minutes. */
        const val SLICE_MS = 8 * 60_000L }
}

/** The last few times Android stopped or refused the work, for the diagnostics. No names, no songs. */
internal object Trace {
    private fun notes(c: Context) = c.getSharedPreferences("trace", Context.MODE_PRIVATE)
    fun add(c: Context, what: String) { val old = notes(c).getString("t", "")!!.lines().takeLast(19); notes(c).edit().putString("t", (old + "${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date())} $what").joinToString("\n").trim()).apply() }
    fun read(c: Context): String = notes(c).getString("t", "")!! + if (Build.VERSION.SDK_INT < 30) "" else
        runCatching { c.getSystemService(android.app.ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 6).joinToString("") { "\nclosed ${Date(it.timestamp)}: reason ${it.reason}/${it.status}, importance ${it.importance}" } }.getOrDefault("")
}

/** The part the job and the service share. */
internal class Worker(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); val background = AndroidBackground(app)
    fun run(done: () -> Unit) {
        active.incrementAndGet()
        val shown: Job? = RealCratehop.current?.let { c -> scope.launch { c.status.collect { background.show(NOTIFICATION, background.ongoing(it)); delay(1000) } } }
        scope.launch {
            try { var o: Outcome; do { again = false; o = RealCratehop.current?.drive() ?: Outcome.Idle; if (o == Outcome.Busy) { delay(2000); again = true } } while (again); background.after(o) }
            finally { active.decrementAndGet(); shown?.cancel(); done(); scope.cancel() }
        }
    }
    companion object { const val NOTIFICATION = 1; private val active = AtomicInteger(); val running get() = active.get() > 0; @Volatile var again = false }
}

@RequiresApi(34) class TransferJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val w = Worker(applicationContext)
        setNotification(params, Worker.NOTIFICATION, w.background.ongoing(RealCratehop.current?.status?.value ?: Status(Phase.RUNNING, "SongMover")), JOB_END_NOTIFICATION_POLICY_REMOVE)
        w.run { jobFinished(params, false) }
        return true
    }
    override fun onNetworkChanged(params: JobParameters) = Unit             // the page finds the new way out by itself
    /** drive() stops at the next safe point and Worker plans what comes next, so Android need not repeat the job. */
    override fun onStopJob(params: JobParameters): Boolean {
        Trace.add(applicationContext, "job stopped, reason ${params.stopReason}")
        val c = RealCratehop.current ?: return false
        when (params.stopReason) { JobParameters.STOP_REASON_USER -> c.pause(); JobParameters.STOP_REASON_BACKGROUND_RESTRICTION -> { c.yieldNow(); c.restricted() }; else -> c.yieldNow() }
        return false
    }
}

class TransferService : Service() {
    private var started = false
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val w = Worker(applicationContext); val n = w.background.ongoing(RealCratehop.current?.status?.value ?: Status(Phase.RUNNING, "SongMover"))
        try { if (Build.VERSION.SDK_INT >= 29) startForeground(Worker.NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(Worker.NOTIFICATION, n) }
        catch (e: IllegalStateException) { Trace.add(this, "service not allowed"); stopSelf(); return START_NOT_STICKY }
        if (started) Worker.again = true else { started = true; w.run { started = false; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } }
        return START_NOT_STICKY                                            // the 15-minute check brings it back
    }
    /** Android 15 and later allow such a service six hours a day. The slices take over. */
    override fun onTimeout(startId: Int, fgsType: Int) { Trace.add(this, "service time used up"); RealCratehop.current?.yieldNow(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
}

class PauseTapped : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) { RealCratehop.current?.pause() } }

/** Goes on with whatever is unfinished. */
class GoOnWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = RealCratehop.current ?: return Result.success(); val b = AndroidBackground(applicationContext)
        if (!c.hasWork()) { b.wakeAt(null); return Result.success() }
        // From the background Android may accept the request and then never start it, so look whether it did.
        if (b.protect() && b.started(15_000)) return Result.success()
        Trace.add(applicationContext, "slice")
        coroutineScope {
            val shown = launch { c.status.collect { if (!Worker.running) b.show(Worker.NOTIFICATION, b.ongoing(it)); delay(1000) } }
            try { b.after(c.drive(AndroidBackground.SLICE_MS)) } finally { shown.cancel(); if (!Worker.running) b.hide(Worker.NOTIFICATION) }
        }
        return Result.success()
    }
}
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = RealCratehop.current ?: return Result.success(); val o = c.sync(AndroidBackground.SLICE_MS)
        if (c.hasWork()) { AndroidBackground(applicationContext).after(o); return Result.success() }
        return if (o == Outcome.Busy || o is Outcome.Waiting) Result.retry() else Result.success()
    }
}
