package com.bsippel.sonos

import android.content.Context

/** The app's few saved preferences. */
class Store(c: Context) {
    private val p = c.getSharedPreferences("sonofinder", Context.MODE_PRIVATE)

    /** How long a scan listens for speakers, in seconds. */
    var scanSeconds: Int
        get() = p.getInt("scanSeconds", 3).coerceIn(2, 10)
        set(v) { p.edit().putInt("scanSeconds", v.coerceIn(2, 10)).apply() }

    /** The volume (0–100) a speaker is set to when you play the locating tone. */
    var toneVolume: Int
        get() = p.getInt("toneVolume", 30).coerceIn(0, 100)
        set(v) { p.edit().putInt("toneVolume", v.coerceIn(0, 100)).apply() }

    /** The volume (0–100) a speaker is set to when you start playing phone audio. */
    var playVolume: Int
        get() = p.getInt("playVolume", 25).coerceIn(0, 100)
        set(v) { p.edit().putInt("playVolume", v.coerceIn(0, 100)).apply() }

    /** The last speaker you used (its UDN), so it's remembered next time. */
    var lastSpeaker: String
        get() = p.getString("lastSpeaker", "") ?: ""
        set(v) { p.edit().putString("lastSpeaker", v).apply() }
}
