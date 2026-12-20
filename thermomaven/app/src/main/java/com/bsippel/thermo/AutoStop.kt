package com.bsippel.thermo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.IBinder
import android.os.PowerManager

/**
 * Auto-stop: when a probe reaches its target its cook is finished, and once every probe in the
 * cook has reached its target the oven is turned off. Pure decisions here, so they can be tested.
 */
object AutoStop {
    /** States the thermometer reports once the target is reached. */
    private val DONE_STATES = setOf("ready", "remove", "resting", "overheat")

    /** A cook's key: its cook id, or the probe if the thermometer gave none. */
    fun key(p: Probe): String = p.cookUuid ?: p.color

    fun reached(p: Probe): Boolean = p.isCooking &&
        (p.state in DONE_STATES || (p.target != null && p.current != null && p.target > 0 && p.current >= p.target))

    /** [reachedNow]: probes that just reached their target (finish them). [ovenOff]: turn the oven off. */
    data class Plan(val reachedNow: List<Probe>, val ovenOff: Boolean)

    /**
     * [probes]: probe 1 and 2 (null if not found). [use]: the on/off switches (probe 1, probe 2, oven).
     * [already]: keys of cooks that reached their target earlier. [ovenStopped]: auto-stop already turned it off.
     */
    fun decide(probes: List<Probe?>, use: BooleanArray, ovenOn: Boolean, already: Set<String>, ovenStopped: Boolean): Plan {
        val watched = probes.withIndex().mapNotNull { (i, p) -> p?.takeIf { use.getOrElse(i) { true } && (it.isCooking || key(it) in already) } }
        val now = watched.filter { reached(it) && key(it) !in already }
        val allDone = watched.isNotEmpty() && watched.all { key(it) in already || reached(it) }
        val ovenInCook = use.getOrElse(2) { true }
        return Plan(now, ovenOn && ovenInCook && allDone && !ovenStopped)
    }
}

/**
 * Keeps Probity running while a cook is on, so auto-stop still works with the screen off or
 * another app open: an ongoing notification and a CPU wake lock. Stopped when nothing is cooking.
 */
class CookWatch : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channels(this)
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Watching the cook"
        val n = Notification.Builder(this, CHANNEL_WATCH)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Probity is watching the cook")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp(this))
            .build()
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(ID_WATCH, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID_WATCH, n)
        } catch (e: Exception) {
            Diag.error("app", "start watching", e)
            stopSelf(); return START_NOT_STICKY
        }
        if (lock == null) lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Probity:cook").apply { acquire(12 * 3600_000L) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { lock?.release() }
        lock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_WATCH = "watch"
        private const val CHANNEL_DONE = "done"
        private const val ID_WATCH = 1
        private const val ID_DONE = 2
        private const val EXTRA_TEXT = "text"
        @Volatile var running = false; private set

        fun start(c: Context, text: String) {
            running = true
            runCatching { c.startForegroundService(Intent(c, CookWatch::class.java).putExtra(EXTRA_TEXT, text)) }
                .onFailure { running = false; Diag.error("app", "start watching", it) }
        }

        fun stop(c: Context) {
            if (!running) return
            running = false
            c.stopService(Intent(c, CookWatch::class.java))
        }

        /** The loud one: something is done. */
        fun alert(c: Context, title: String, text: String) {
            channels(c)
            val n = Notification.Builder(c, CHANNEL_DONE)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title).setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(c)).setAutoCancel(true)
                .build()
            runCatching { c.getSystemService(NotificationManager::class.java).notify(ID_DONE, n) }
        }

        private fun openApp(c: Context) = PendingIntent.getActivity(c, 0,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun channels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_WATCH, "Watching a cook", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Cook done", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 600)
            })
        }
    }
}
