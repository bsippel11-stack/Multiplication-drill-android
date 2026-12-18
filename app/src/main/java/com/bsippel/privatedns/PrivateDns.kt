package com.bsippel.privatedns

import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.quicksettings.TileService
import android.widget.Toast

/**
 * Reads and switches Private DNS.
 *
 * Switching needs WRITE_SECURE_SETTINGS, which only a computer (adb) or this app's
 * one-time setup (Wireless debugging) can grant. Without it, the widget opens the
 * system screen where it is changed instead.
 */
object PrivateDns {
    enum class State { ON, OFF, UNKNOWN }

    const val PERMISSION = "android.permission.WRITE_SECURE_SETTINGS"

    private const val KEY_MODE = "private_dns_mode"
    private const val KEY_SPECIFIER = "private_dns_specifier"
    /** Preference key of the Private DNS row in AOSP's Network & internet screen. */
    private const val PREF_KEY = "private_dns_settings"

    val modeUri get() = Settings.Global.getUriFor(KEY_MODE)!!
    val specifierUri get() = Settings.Global.getUriFor(KEY_SPECIFIER)!!

    // Some devices block reading these keys; then we just show no state.
    private fun read(context: Context, key: String): String? = try {
        Settings.Global.getString(context.contentResolver, key)
    } catch (e: SecurityException) {
        null
    }

    fun state(context: Context): State = when (read(context, KEY_MODE)) {
        null -> State.UNKNOWN
        "off" -> State.OFF
        else -> State.ON
    }

    /** e.g. "dns.adguard-dns.com", "Automatic", "Off", or "Tap to change". */
    fun statusLabel(context: Context): String = when (read(context, KEY_MODE)) {
        null -> context.getString(R.string.status_unknown)
        "off" -> context.getString(R.string.status_off)
        "hostname" -> read(context, KEY_SPECIFIER).orEmpty()
            .ifBlank { context.getString(R.string.status_on) }
        else -> context.getString(R.string.status_auto)
    }

    /** Short label that fits a 1x1 widget: "On", "Auto", "Off" or "DNS". */
    fun shortLabel(context: Context): String = when (read(context, KEY_MODE)) {
        null -> context.getString(R.string.short_unknown)
        "off" -> context.getString(R.string.status_off)
        "hostname" -> context.getString(R.string.status_on)
        else -> context.getString(R.string.short_auto)
    }

    fun canWrite(context: Context) =
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** The DNS server name saved in Settings (kept there even while Private DNS is off). */
    fun hostname(context: Context): String = read(context, KEY_SPECIFIER).orEmpty().trim()

    /**
     * On (your DNS server) <-> Off. Returns false when it can't: no permission yet, or
     * no server name saved (then the caller opens Settings / the app instead).
     */
    fun toggle(context: Context): Boolean {
        if (!canWrite(context)) return false
        val turnOn = read(context, KEY_MODE) != "hostname"
        if (turnOn && hostname(context).isEmpty()) return false
        return try {
            Settings.Global.putString(context.contentResolver, KEY_MODE, if (turnOn) "hostname" else "off")
            refreshUi(context)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    /** Saves a DNS server name and switches Private DNS on with it. */
    fun setHostname(context: Context, host: String): Boolean = try {
        Settings.Global.putString(context.contentResolver, KEY_SPECIFIER, host.trim())
        Settings.Global.putString(context.contentResolver, KEY_MODE, "hostname")
        refreshUi(context)
        true
    } catch (e: SecurityException) {
        false
    }

    /**
     * Opens the screen that holds the Private DNS row:
     *  - Samsung: Connections > More connection settings
     *    (Settings\$WirelessSettingsActivity in Samsung's Settings app)
     *  - Others: Network & internet, asking Settings to highlight the row.
     */
    fun openSettings(context: Context) {
        val highlight = Bundle().apply { putString(":settings:fragment_args_key", PREF_KEY) }
        val samsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
        val samsungMoreConnections = Intent().setClassName(
            "com.android.settings", "com.android.settings.Settings\$WirelessSettingsActivity")
        val candidates = listOfNotNull(
            samsungMoreConnections.takeIf { samsung },
            Intent(Settings.ACTION_WIRELESS_SETTINGS)
                .putExtra(":settings:fragment_args_key", PREF_KEY)
                .putExtra(":settings:show_fragment_args", highlight),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Toast.makeText(context, R.string.toast_hint, Toast.LENGTH_LONG).show()
                return
            } catch (e: ActivityNotFoundException) {
            } catch (e: SecurityException) {
            }
        }
    }

    /** Redraws every widget instance and the Quick Settings tile. */
    fun refreshUi(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, DnsWidgetProvider::class.java))
        DnsWidgetProvider.render(context, manager, ids)
        TileService.requestListeningState(context, ComponentName(context, DnsTileService::class.java))
    }
}
