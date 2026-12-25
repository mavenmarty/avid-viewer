package com.avidviewer.tv.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Keeps the app running, and the TV's processor and Wi-Fi on, while something is recorded. The work is [Recorder]'s. */
class RecordService : Service() {
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val r = Recorder.get(this)
        // Android closes the app if this doesn't come within seconds of the start, even when there's nothing left to do.
        runCatching { ServiceCompat.startForeground(this, ID, notification(), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0) }
            .onFailure { r.note("the background service couldn't start (${it.javaClass.simpleName})") }
        up = this
        r.fire()
        if (!r.busy) { finish(); return START_NOT_STICKY }
        hold()
        // Closed by Android to free memory: started again, and the recording goes on in a new file.
        return START_STICKY
    }

    @Suppress("DEPRECATION")
    private fun hold() {
        if (cpu == null) cpu = runCatching { (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "avidviewer:record").also { it.setReferenceCounted(false); it.acquire(MOST_MS) } }.getOrNull()
        if (wifi == null) wifi = runCatching { (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "avidviewer:record").also { it.setReferenceCounted(false); it.acquire() } }.getOrNull()
    }

    // (No longer [up] at once: a recording that starts while Android is still closing this gets a service of its own.)
    private fun finish() { if (up === this) up = null; ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }

    override fun onDestroy() {
        if (up === this) up = null
        runCatching { cpu?.release() }; runCatching { wifi?.release() }
        super.onDestroy()
    }

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= 26) (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE) }
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(com.avidviewer.tv.R.mipmap.ic_launcher).setContentTitle("Avid Viewer is recording")
            .setOngoing(true).setContentIntent(open).setCategory(NotificationCompat.CATEGORY_SERVICE).build()
    }

    companion object {
        private const val ID = 41
        private const val CHANNEL = "recording"
        private const val MOST_MS = 14 * 60 * 60_000L
        @Volatile private var up: RecordService? = null

        internal fun start(context: Context, r: Recorder) {
            if (up != null) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, RecordService::class.java)) }
                .onFailure { r.note("the background service wasn't allowed to start (${it.javaClass.simpleName}, the TV is ${Recorder.awake(context)})") }
        }
        /** A recording ended: nothing else to do, so the TV may sleep. */
        internal fun idle(r: Recorder) { val s = up ?: return; ContextCompat.getMainExecutor(s).execute { if (!r.busy) s.finish() } }
    }
}

/** It's time for a show that was set. */
class RecordAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The processor may go back to sleep between here and the service's start.
        runCatching { (context.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "avidviewer:alarm").acquire(30_000) }
        val r = Recorder.get(context)
        r.note("the alarm for a set show came, the TV is ${Recorder.awake(context)}")
        RecordService.start(context, r)
        r.fire()
    }
}

/** Android forgets alarms when the TV restarts, and they can be off after an update or a change of the clock. */
class RecordRearm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val r = Recorder.get(context)
        if (r.planned.isEmpty()) return
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) r.note("the TV restarted with ${r.planned.size} set to record")
        r.arm(soon = true)
    }
    private companion object { val ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED) }
}
