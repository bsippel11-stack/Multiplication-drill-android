package com.bsippel.privatedns

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.quicksettings.TileService

/**
 * Reads and writes the system Private DNS setting.
 *
 * Android stores it in two Settings.Global keys:
 *  - private_dns_mode:      "off" | "opportunistic" (Automatic) | "hostname"
 *  - private_dns_specifier: the provider hostname, used when mode is "hostname"
 *
 * Writing them needs WRITE_SECURE_SETTINGS, which can only be granted over adb.
 */
object PrivateDns {
    const val MODE_OFF = "off"
    const val MODE_AUTO = "opportunistic"
    const val MODE_HOSTNAME = "hostname"

    private const val KEY_MODE = "private_dns_mode"
    private const val KEY_DEFAULT_MODE = "private_dns_default_mode"
    private const val KEY_SPECIFIER = "private_dns_specifier"

    private const val PREFS = "private_dns_prefs"
    private const val PREF_ON_MODE = "on_mode"

    fun grantCommand(context: Context) =
        "adb shell pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun mode(context: Context): String {
        val cr = context.contentResolver
        return Settings.Global.getString(cr, KEY_MODE)
            ?: Settings.Global.getString(cr, KEY_DEFAULT_MODE)
            ?: MODE_AUTO
    }

    fun hostname(context: Context): String =
        Settings.Global.getString(context.contentResolver, KEY_SPECIFIER).orEmpty()

    fun isOn(context: Context) = mode(context) != MODE_OFF

    /** The mode to use when switching back on: the last "on" mode the user had. */
    fun preferredOnMode(context: Context): String {
        val saved = prefs(context).getString(PREF_ON_MODE, null)
        val wanted = saved ?: if (hostname(context).isNotBlank()) MODE_HOSTNAME else MODE_AUTO
        return if (wanted == MODE_HOSTNAME && hostname(context).isBlank()) MODE_AUTO else wanted
    }

    fun setPreferredOnMode(context: Context, mode: String) {
        prefs(context).edit().putString(PREF_ON_MODE, mode).apply()
    }

    /** Human-readable status, e.g. "dns.adguard.com", "Automatic" or "Off". */
    fun statusLabel(context: Context): String = when (mode(context)) {
        MODE_OFF -> context.getString(R.string.status_off)
        MODE_HOSTNAME -> hostname(context).ifBlank { context.getString(R.string.status_on) }
        else -> context.getString(R.string.status_auto)
    }

    /** Applies [mode] (and optionally a new hostname). Returns false without permission. */
    fun apply(context: Context, mode: String, newHostname: String? = null): Boolean {
        if (!hasPermission(context)) return false
        val cr = context.contentResolver
        return try {
            if (newHostname != null) Settings.Global.putString(cr, KEY_SPECIFIER, newHostname)
            Settings.Global.putString(cr, KEY_MODE, mode)
            if (mode != MODE_OFF) setPreferredOnMode(context, mode)
            true
        } catch (e: SecurityException) {
            false
        } finally {
            refreshUi(context)
        }
    }

    /** Flips Private DNS off, or back on to the last-used mode. */
    fun toggle(context: Context): Boolean {
        val current = mode(context)
        return if (current == MODE_OFF) {
            apply(context, preferredOnMode(context))
        } else {
            setPreferredOnMode(context, current)
            apply(context, MODE_OFF)
        }
    }

    /** Redraws every widget instance and the Quick Settings tile. */
    fun refreshUi(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, DnsWidgetProvider::class.java))
        DnsWidgetProvider.render(context, manager, ids)
        TileService.requestListeningState(context, ComponentName(context, DnsTileService::class.java))
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
