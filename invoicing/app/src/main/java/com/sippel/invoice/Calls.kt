package com.sippel.invoice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CallLog
import android.telephony.TelephonyManager

/**
 * Who's on the phone: Android tells [CallWatcher] the number when a call rings or starts, so
 * "+ Inv / Quo" can put the caller in the new quote or invoice. Just after a call, the last call
 * in the call log is used instead.
 */
object Calls {
    val PERMISSIONS = arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)

    /** How long after hanging up the caller is still offered. */
    const val RECENT_MS = 30 * 60_000L

    data class Caller(val number: String, val onCall: Boolean, val at: Long)

    /** Their details for the new job: from past jobs with that number, else your contacts. */
    data class Found(val name: String, val from: Invoice?)

    private const val PREFS = "calls"

    fun allowed(c: Context) = PERMISSIONS.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Saves what [CallWatcher] heard. Pure-ish, for tests. */
    fun heard(c: Context, state: String?, number: String?, now: Long = System.currentTimeMillis()) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val e = p.edit()
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING, TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                // Android sends each change twice (with and without the number), in either order.
                if (!number.isNullOrBlank()) e.putString("number", number).putLong("at", now)
                else if (!p.getBoolean("onCall", false)) e.remove("number").putLong("at", now) // a new call: don't show the last caller
                e.putBoolean("onCall", true)
            }
            TelephonyManager.EXTRA_STATE_IDLE -> e.putBoolean("onCall", false).putLong("endedAt", now)
        }
        e.apply()
    }

    /** The caller now, or of a call that ended in the last half hour; null if none. */
    fun current(c: Context, now: Long = System.currentTimeMillis()): Caller? {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val number = p.getString("number", null)
        val onCall = p.getBoolean("onCall", false) &&
            (c.getSystemService(TelephonyManager::class.java)?.let { tm -> runCatching { tm.callState != TelephonyManager.CALL_STATE_IDLE }.getOrDefault(true) } ?: true)
        val at = p.getLong("at", 0)
        if (number != null && onCall && now - at < 6 * 3600_000L) return Caller(number, true, at)
        val ended = p.getLong("endedAt", 0)
        if (number != null && ended >= at && now - ended < RECENT_MS) return Caller(number, false, ended)
        return lastLogged(c, now)
    }

    /** True if a call is going on right now, even if its number wasn't heard (permission given mid-call). */
    fun onCallNow(c: Context): Boolean = runCatching {
        c.getSystemService(TelephonyManager::class.java)?.callState?.let { it != TelephonyManager.CALL_STATE_IDLE } ?: false
    }.getOrDefault(false)

    private fun lastLogged(c: Context, now: Long): Caller? {
        if (c.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            c.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                null, null, "${CallLog.Calls.DATE} DESC")?.use { cur ->
                if (!cur.moveToFirst()) return@use null
                val end = cur.getLong(1) + cur.getLong(2) * 1000
                cur.getString(0)?.takeIf { it.isNotBlank() && now - end < RECENT_MS }?.let { Caller(it, false, end) }
            }
        }.getOrNull()
    }

    /** Ten digits, for matching numbers written differently. */
    fun digits(s: String): String = s.filter { it.isDigit() }.let { if (it.length == 11 && it.startsWith("1")) it.substring(1) else it }

    /** The newest past job with this number (for name and address), else the contact's name. */
    fun lookUp(jobs: List<Job>, number: String, contactName: (String) -> String?): Found? {
        val d = digits(number)
        if (d.length < 7) return null
        val past = jobs.sortedByDescending { it.created }.firstOrNull { digits(it.invoice.phone) == d && it.invoice.name.isNotBlank() }
        if (past != null) return Found(past.invoice.name, past.invoice)
        return contactName(number)?.let { Found(it, null) }
    }
}

/** Hears calls ring and start (Android sends the number with call log permission). */
class CallWatcher : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        @Suppress("DEPRECATION")
        runCatching { Calls.heard(c, intent.getStringExtra(TelephonyManager.EXTRA_STATE), intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)) }
    }
}
