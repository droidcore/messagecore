package com.droidcore.messagecore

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
import android.os.Build
import android.os.IBinder
import kotlin.concurrent.thread

/** How chat messages arrive while the app is closed. There is no push server, so the phone has to ask. */
object Delivery {
    private const val JOB = 1
    fun schedule(c: Context) {
        val chat = Chat.of(c)
        if (chat.signIn.value == null) return
        val jobs = c.getSystemService(JobScheduler::class.java)
        if (jobs.getPendingJob(JOB) == null) jobs.schedule(JobInfo.Builder(JOB, ComponentName(c, CheckJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15 * 60_000L).setPersisted(true).build())
        val service = Intent(c, ConnectedService::class.java)
        if (chat.vault.instant) try { c.startForegroundService(service) } catch (_: IllegalStateException) { /* Android allows it the next time the app is opened. */ } else c.stopService(service)
    }
    fun stop(c: Context) { c.getSystemService(JobScheduler::class.java).cancel(JOB); c.stopService(Intent(c, ConnectedService::class.java)) }
}

class CheckJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread { jobFinished(p, !Chat.of(this).tryCheck()) }
        return true
    }
    override fun onStopJob(p: JobParameters) = true
}

/** Optional: checks every few seconds and shows a notification while it does. */
class ConnectedService : Service() {
    @Volatile private var running = false
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("connected", getString(R.string.channel_connected), NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, "connected").setSmallIcon(R.drawable.ic_chat).setContentTitle(getString(R.string.connected)).setContentText(getString(R.string.connected_text)).setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(7, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING) else startForeground(7, note)
        val chat = Chat.of(this)
        if (chat.signIn.value == null || !chat.vault.instant) { stopSelf(); return START_NOT_STICKY }
        if (!running) {
            running = true
            thread {
                var wait = 10_000L
                while (running && chat.signIn.value != null) {
                    wait = if (chat.tryCheck()) 10_000L else minOf(wait * 2, 300_000L)
                    try { Thread.sleep(wait) } catch (_: InterruptedException) {}
                }
                stopSelf()
            }
        }
        return START_STICKY
    }
    override fun onDestroy() { running = false }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) Delivery.schedule(c)
    }
}
