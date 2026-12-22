package com.bsippel.audiobooks

import android.content.Context

/** Everything set on the Settings screen. Kept only on the phone (never in the app's code). */
class Settings(c: Context) {
    private val p = c.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var host: String get() = p.getString("host", "").orEmpty(); set(v) = p.edit().putString("host", v.trim()).apply()
    var port: Int get() = p.getInt("port", 22); set(v) = p.edit().putInt("port", v).apply()
    var user: String get() = p.getString("user", "").orEmpty(); set(v) = p.edit().putString("user", v.trim()).apply()
    var password: String get() = p.getString("password", "").orEmpty(); set(v) = p.edit().putString("password", clean(v)).apply()
    /** The server folder the books download into. */
    var folder: String get() = p.getString("folder", DEFAULT_FOLDER).orEmpty(); set(v) = p.edit().putString("folder", v.trim().trimEnd('/')).apply()
    /** The server's key, saved the first time; a different one later means it isn't your server. */
    var hostKey: String get() = p.getString("hostKey", "").orEmpty(); set(v) = p.edit().putString("hostKey", v).apply()

    var apiKey: String get() = p.getString("apiKey", "").orEmpty(); set(v) = p.edit().putString("apiKey", v.trim()).apply()
    var model: String get() = p.getString("model", Lookup.DEFAULT_MODEL).orEmpty(); set(v) = p.edit().putString("model", v).apply()

    /** How often to check the server, in minutes; 0 = only when you tap Sync. */
    var checkMinutes: Int get() = p.getInt("checkMinutes", 15); set(v) = p.edit().putInt("checkMinutes", v).apply()
    var wifiOnly: Boolean get() = p.getBoolean("wifiOnly", true); set(v) = p.edit().putBoolean("wifiOnly", v).apply()

    var speed: Float get() = p.getFloat("speed", 1f); set(v) = p.edit().putFloat("speed", v).apply()

    /** Sleep timer length, minutes. */
    var sleepMinutes: Int get() = p.getInt("sleepMinutes", 30); set(v) = p.edit().putInt("sleepMinutes", v).apply()
    /** Start the sleep timer by itself when you listen between [autoFrom] and [autoTo]. */
    var autoSleep: Boolean get() = p.getBoolean("autoSleep", false); set(v) = p.edit().putBoolean("autoSleep", v).apply()
    /** Minutes after midnight. */
    var autoFrom: Int get() = p.getInt("autoFrom", 21 * 60); set(v) = p.edit().putInt("autoFrom", v).apply()
    var autoTo: Int get() = p.getInt("autoTo", 6 * 60); set(v) = p.edit().putInt("autoTo", v).apply()

    /** The book playing last (for the widget and the "Continue" bar). */
    var current: String get() = p.getString("current", "").orEmpty(); set(v) = p.edit().putString("current", v).apply()

    val serverSet get() = host.isNotBlank() && user.isNotBlank() && password.isNotBlank()

    companion object {
        /** Drops spaces, line breaks and invisible characters a paste can bring along at either end. */
        fun clean(v: String) = v.trim { it.isWhitespace() || it == '\u00A0' || it == '\u200B' || it == '\uFEFF' }
        const val DEFAULT_FOLDER = "downloads/rtorrent"
        /** Choices for "Check the server for new books". */
        val CHECK_CHOICES = listOf(15, 30, 60, 120, 240, 720, 0)
        fun checkLabel(m: Int) = when {
            m == 0 -> "Only when I tap Sync"
            m < 60 -> "Every $m minutes"
            m == 60 -> "Every hour"
            else -> "Every ${m / 60} hours"
        }
    }
}
