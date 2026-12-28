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
    /** For testing: skip Claude and use only Google Books, even with a key saved. */
    var googleOnly: Boolean get() = p.getBoolean("googleOnly", false); set(v) = p.edit().putBoolean("googleOnly", v).apply()

    /** How often to check the server, in minutes; 0 = only when you tap Sync. */
    var checkMinutes: Int get() = p.getInt("checkMinutes", 15); set(v) = p.edit().putInt("checkMinutes", v).apply()
    var wifiOnly: Boolean get() = p.getBoolean("wifiOnly", true); set(v) = p.edit().putBoolean("wifiOnly", v).apply()

    /**
     * Whose app this is ("Brett", "Mike"): each profile keeps its books in its own subfolder of [folder], so
     * people sharing one seedbox don't see each other's downloads in the app. Blank = the whole folder.
     */
    var profile: String get() = p.getString("profile", "").orEmpty(); set(v) = p.edit().putString("profile", cleanProfile(v)).apply()
    /** The folder this app adds downloads to: [folder], or its [profile] subfolder. */
    val booksFolder get() = folder.trimEnd('/') + if (profile.isBlank()) "" else "/$profile"
    /** With a profile: also show books lying in the main folder (from before profiles), but never other profiles' folders. */
    var includeMain: Boolean get() = p.getBoolean("includeMain", false); set(v) = p.edit().putBoolean("includeMain", v).apply()
    /** The folder this app looks for books in. */
    val scanFolder get() = if (profile.isNotBlank() && includeMain) folder.trimEnd('/') else booksFolder

    /** Pieces a big file is downloaded in at once, each over its own connection (1 = one at a time). */
    /** Pieces to download at once; set by the speed test (Server.benchmark). */
    var connections: Int get() = p.getInt("connections", 4); set(v) = p.edit().putInt("connections", v).apply()
    /** True once the speed test has picked [connections] for this seedbox. */
    var connectionsTested: Boolean get() = p.getBoolean("connectionsTested", false); set(v) = p.edit().putBoolean("connectionsTested", v).apply()

    /** rTorrent's control socket on the server (a path, or host:port); found in rtorrent.rc if blank. */
    var rtSocket: String get() = p.getString("rtSocket", "").orEmpty(); set(v) = p.edit().putString("rtSocket", clean(v)).apply()
    /** Login for rTorrent's web address (ruTorrent's); blank = the server's username / password. */
    var rtUser: String get() = p.getString("rtUser", "").orEmpty(); set(v) = p.edit().putString("rtUser", clean(v)).apply()
    var rtPassword: String get() = p.getString("rtPassword", "").orEmpty(); set(v) = p.edit().putString("rtPassword", clean(v)).apply()
    /** rTorrent's watch folder: .torrent files put here start downloading. Found in rtorrent.rc if blank. */
    var rtWatch: String get() = p.getString("rtWatch", "").orEmpty(); set(v) = p.edit().putString("rtWatch", clean(v).trimEnd('/')).apply()
    /** Once a book is on the phone: take its torrent out of rTorrent and delete its files on the server. Off by default — it removes your seedbox copy and stops seeding. */
    var cleanup: Boolean get() = p.getBoolean("cleanup", false); set(v) = p.edit().putBoolean("cleanup", v).apply()

    /** Each listener's own speed. */
    var speed: Float get() = p.getFloat(key("speed"), 1f); set(v) = p.edit().putFloat(key("speed"), v).apply()

    /** Sleep timer length, minutes. */
    var sleepMinutes: Int get() = p.getInt("sleepMinutes", 30); set(v) = p.edit().putInt("sleepMinutes", v).apply()
    /** Start the sleep timer by itself when you listen between [autoFrom] and [autoTo]. */
    var autoSleep: Boolean get() = p.getBoolean("autoSleep", false); set(v) = p.edit().putBoolean("autoSleep", v).apply()
    /** Minutes after midnight. */
    var autoFrom: Int get() = p.getInt("autoFrom", 21 * 60); set(v) = p.edit().putInt("autoFrom", v).apply()
    var autoTo: Int get() = p.getInt("autoTo", 6 * 60); set(v) = p.edit().putInt("autoTo", v).apply()

    /** The book playing last (for the widget and the "Continue" bar). */
    var current: String get() = p.getString(key("current"), "").orEmpty(); set(v) = p.edit().putString(key("current"), v).apply()

    /** Who's listening on this device now ("Brett", "Emma"); each listener has their own place in every book. */
    val listener: String get() = p.getString("listener", null)?.takeIf { it.isNotBlank() } ?: profile.ifBlank { "Me" }
    /** True once a listener was picked here (a new device otherwise takes the family's first listener). */
    var listenerChosen: Boolean get() = p.contains("listener"); set(v) { if (v) p.edit().putString("listener", listener).apply() }
    /** This device always opens as this listener ("" = not locked). */
    var lockedListener: String get() = p.getString("lockedListener", "").orEmpty(); set(v) = p.edit().putString("lockedListener", v).apply()
    /** Shown to other devices: "Jump to 3:12:04 from Kids tablet?" */
    var deviceName: String get() = p.getString("deviceName", null)?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL.orEmpty().ifBlank { "another device" }
        set(v) = p.edit().putString("deviceName", v.trim()).apply()

    // Speed and the book you're on are kept per listener (before listeners: one shared value).
    private fun key(name: String) = if (p.getBoolean("perListener", false)) "$name@$listener" else name

    fun switchListener(to: String) {
        val e = p.edit()
        if (!p.getBoolean("perListener", false)) {
            e.putString("current@$listener", p.getString("current", "")).putFloat("speed@$listener", p.getFloat("speed", 1f)).putBoolean("perListener", true)
        }
        e.putString("listener", cleanProfile(to)).commit()
    }

    /** Set up from an invite: the login is never shown on this phone (Settings hides it, reports blank it out). */
    var managed: Boolean get() = p.getBoolean("managed", false); set(v) = p.edit().putBoolean("managed", v).apply()

    /** [t] with the server's address, usernames and passwords blanked out, on a phone set up from an invite. */
    fun hide(t: String): String {
        if (!managed) return t
        var r = t
        listOf(password, rtPassword, rtSocket, host, rtUser, user).filter { it.length >= 3 }.distinct()
            .sortedByDescending { it.length }.forEach { r = r.replace(it, "•••", ignoreCase = true) }
        return r
    }

    /** Takes the invite's login off this phone. */
    fun forgetServer() {
        p.edit().remove("host").remove("port").remove("user").remove("password").remove("hostKey").remove("rtSocket")
            .remove("rtWatch").remove("rtUser").remove("rtPassword").remove("managed").apply()
    }

    val serverSet get() = host.isNotBlank() && user.isNotBlank() && password.isNotBlank()

    companion object {
        /** Drops spaces, line breaks and invisible characters a paste can bring along at either end. */
        fun clean(v: String) = v.trim { it.isWhitespace() || it == '\u00A0' || it == '\u200B' || it == '\uFEFF' }
        /** Letters, digits, - and _ only, so it's a safe folder name. */
        fun cleanProfile(v: String) = v.trim().replace(Regex("""\s+"""), "_").replace(Regex("""[^\w\-]"""), "").take(32)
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
