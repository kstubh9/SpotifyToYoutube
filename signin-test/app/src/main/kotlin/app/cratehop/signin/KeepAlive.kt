package app.cratehop.signin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager

/** Keeps the process running with the screen off, the way the real app will during a transfer. */
class KeepAlive : Service() {
    private var lock: PowerManager.WakeLock? = null
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("t", "Test", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "t").setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("Testing with the screen off").build())
        if (lock == null) lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cratehop:test").apply { acquire(6 * 60_000L) }
        return START_NOT_STICKY
    }
    override fun onTimeout(startId: Int, type: Int) = stopSelf()
    override fun onDestroy() { lock?.let { if (it.isHeld) it.release() }; super.onDestroy() }
}
