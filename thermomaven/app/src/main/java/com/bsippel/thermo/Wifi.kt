package com.bsippel.thermo

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager

/** Reads which Wi-Fi the phone is on, for the "are you sure, you're not home" check before starting the oven. */
object Wifi {
    /**
     * The current Wi-Fi network name (SSID), or null if the phone isn't on Wi-Fi or the name can't be read.
     * Android only reveals the SSID when the app has the Location permission and Location is turned on.
     */
    fun ssid(context: Context): String? = runCatching {
        val app = context.applicationContext
        // WifiManager first: on Android 12+ the active network's transportInfo comes back redacted
        // ("<unknown ssid>") on a plain synchronous read, while this returns the real name once the app
        // has the Location permission and Location is on. Deprecated, but still the reliable read.
        @Suppress("DEPRECATION")
        clean((app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo?.ssid)?.let { return@runCatching it }
        // Fallback: the active Wi-Fi network's WifiInfo (often redacted on 12+, but try anyway).
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@runCatching null
        clean((caps.transportInfo as? WifiInfo)?.ssid)
    }.getOrNull()  // a missing permission or a vendor quirk must never crash the app from a status read

    /** Whether the phone is on Wi-Fi at all (even when the name can't be read). */
    fun onWifi(context: Context): Boolean = runCatching {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }.getOrDefault(false)

    private fun clean(raw: String?): String? {
        val name = raw?.trim('"') ?: return null
        return if (name.isBlank() || name == WifiManager.UNKNOWN_SSID || name == "0x") null else name
    }
}
