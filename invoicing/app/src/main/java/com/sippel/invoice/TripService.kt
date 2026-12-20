package com.sippel.invoice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject

/**
 * Tracks the miles of a trip from when it starts (usually: tapping a texted address) until the
 * phone is back home, including any stops on the way (hardware store, supply house). Shows a
 * notification with the miles so far and an "End trip" button.
 */
class TripService : Service(), LocationListener {

    private var meter: TripMeter? = null
    private var trip: Trip? = null
    private var lastNotified = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                finishTrip("Next job started")
                begin(Trip(
                    jobId = intent.getStringExtra(EXTRA_JOB).orEmpty(),
                    label = intent.getStringExtra(EXTRA_LABEL).orEmpty().ifBlank { "Errand" },
                    address = intent.getStringExtra(EXTRA_ADDRESS).orEmpty(),
                ), TripMeter(settings().homeLat, settings().homeLon))
            }
            ACTION_STOP -> { finishTrip("Ended by you"); stopSelf(); return START_NOT_STICKY }
            else -> {
                // Restarted by Android after being stopped: carry on with the saved trip.
                val saved = load(this)
                if (saved == null) { stopSelf(); return START_NOT_STICKY }
                begin(saved.first, saved.second)
            }
        }
        return START_STICKY
    }

    private fun settings() = Settings(this)

    private fun begin(t: Trip, m: TripMeter) {
        trip = t
        meter = m
        save()
        val n = notification(t, m)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ONGOING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(ONGOING, n)
        val lm = getSystemService(LocationManager::class.java)
        try {
            lm.removeUpdates(this)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 3_000L, 10f, this, Looper.getMainLooper())
        } catch (e: SecurityException) {
            finishTrip("No location permission")
            stopSelf()
        } catch (e: IllegalArgumentException) {
            // No GPS on this device: nothing to track.
            finishTrip("No GPS")
            stopSelf()
        }
    }

    override fun onLocationChanged(loc: Location) {
        val m = meter ?: return
        val t = trip ?: return
        val acc = if (loc.hasAccuracy()) loc.accuracy else 0f
        val home = m.add(loc.latitude, loc.longitude, acc, loc.time)
        save()
        if (home) {
            finishTrip("Back home")
            stopSelf()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastNotified > 10_000) {
            lastNotified = now
            getSystemService(NotificationManager::class.java).notify(ONGOING, notification(t, m))
        }
    }

    @Deprecated("Needed below API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    /** Saves the trip's miles (and puts them on the job), then forgets it. */
    private fun finishTrip(why: String) {
        val t = trip ?: load(this)?.first ?: return
        val m = meter ?: load(this)?.second
        val miles = (m?.miles ?: 0.0)
        val done = t.copy(end = System.currentTimeMillis(), miles = miles, updated = System.currentTimeMillis())
        Store.get(this).put(done)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove("trip").apply()
        trip = null
        meter = null
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(this) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        channel(this)
        val n = Notification.Builder(this, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Trip done: ${miles(miles)} miles")
            .setContentText("${done.label} · $why")
            .setContentIntent(openApp(this))
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(DONE, n)
        Sync.schedule(this)
    }

    private fun save() {
        val t = trip ?: return
        val m = meter ?: return
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("trip", JSONObject().put("trip", t.toJson()).put("meter", m.toJson()).toString()).apply()
    }

    private fun notification(t: Trip, m: TripMeter): Notification {
        channel(this)
        val stop = PendingIntent.getService(this, 1, Intent(this, TripService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL_TRIP)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("${miles(m.miles)} miles · ${t.label}")
            .setContentText(if (m.leftHome) "Stops counting when you get home" else "Counting miles until you're back home")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(this))
            .addAction(Notification.Action.Builder(null, "End trip", stop).build())
            .build()
    }

    override fun onDestroy() {
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(this) }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val EXTRA_JOB = "job"
        const val EXTRA_LABEL = "label"
        const val EXTRA_ADDRESS = "address"
        private const val PREFS = "trip"
        private const val CHANNEL_TRIP = "trip"
        private const val CHANNEL_DONE = "trip_done"
        private const val ONGOING = 10
        private const val DONE = 11

        fun canTrack(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /** Starts tracking (ending any trip already going, which keeps its miles so far). */
        fun start(c: Context, jobId: String, label: String, address: String) {
            c.startForegroundService(Intent(c, TripService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_JOB, jobId).putExtra(EXTRA_LABEL, label).putExtra(EXTRA_ADDRESS, address))
        }

        fun stop(c: Context) {
            if (load(c) != null) c.startService(Intent(c, TripService::class.java).setAction(ACTION_STOP))
        }

        /** The trip going now and its meter, if any. */
        fun load(c: Context): Pair<Trip, TripMeter>? {
            val s = c.getSharedPreferences(PREFS, MODE_PRIVATE).getString("trip", null) ?: return null
            return runCatching {
                val o = JSONObject(s)
                val settings = Settings(c)
                Trip.fromJson(o.getJSONObject("trip")) to
                    TripMeter.fromJson(o.getJSONObject("meter"), settings.homeLat, settings.homeLon)
            }.getOrNull()
        }

        private fun openApp(c: Context) = PendingIntent.getActivity(c, 0,
            Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun channel(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_TRIP, "Trip mileage", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Trip finished", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}
