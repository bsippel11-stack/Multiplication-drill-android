package com.sippel.invoice

import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Adds up driving distance from GPS fixes and notices getting back home. Ignores poor fixes,
 * GPS wander while parked and impossible jumps.
 */
class TripMeter(
    private val homeLat: Double,
    private val homeLon: Double,
    var meters: Double = 0.0,
    private var lastLat: Double = Double.NaN,
    private var lastLon: Double = Double.NaN,
    private var lastTime: Long = 0,
    /** Been more than [AWAY] from home, so arriving there ends the trip. */
    var leftHome: Boolean = false,
) {
    val miles get() = meters / METERS_PER_MILE

    /** Adds a fix; returns true when it means "back home". */
    fun add(lat: Double, lon: Double, accuracy: Float, time: Long): Boolean {
        if (accuracy > MAX_ACCURACY) return false
        val fromHome = distance(lat, lon, homeLat, homeLon)
        if (fromHome > AWAY) leftHome = true
        if (lastLat.isNaN()) {
            lastLat = lat; lastLon = lon; lastTime = time
        } else {
            val d = distance(lastLat, lastLon, lat, lon)
            // Speed is judged from the previous good fix (not the last point counted), so a
            // bad jump after a long time parked isn't taken as a drive.
            val seconds = (time - lastTime) / 1000.0
            if (d >= MIN_STEP) {
                if (seconds <= 0 || d / seconds <= MAX_SPEED) {
                    meters += d
                    lastLat = lat; lastLon = lon
                } else if (d / seconds <= MAX_SPEED * 3) {
                    // Probably a gap in fixes: move on from here without counting the jump.
                    lastLat = lat; lastLon = lon
                }
            }
            lastTime = time
        }
        return leftHome && fromHome <= HOME_RADIUS
    }

    fun toJson(): JSONObject = JSONObject().put("meters", meters).put("lastTime", lastTime).put("leftHome", leftHome)
        .apply { if (!lastLat.isNaN()) put("lastLat", lastLat).put("lastLon", lastLon) }

    companion object {
        const val METERS_PER_MILE = 1609.344
        const val MAX_ACCURACY = 50f
        const val MIN_STEP = 25.0
        /** About 155 mph. */
        const val MAX_SPEED = 70.0
        const val AWAY = 500.0
        const val HOME_RADIUS = 150.0

        fun fromJson(o: JSONObject, homeLat: Double, homeLon: Double) = TripMeter(
            homeLat, homeLon, o.optDouble("meters", 0.0),
            o.optDouble("lastLat", Double.NaN), o.optDouble("lastLon", Double.NaN),
            o.optLong("lastTime"), o.optBoolean("leftHome"),
        )

        fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
            return 2 * r * atan2(sqrt(a), sqrt(1 - a))
        }
    }
}
