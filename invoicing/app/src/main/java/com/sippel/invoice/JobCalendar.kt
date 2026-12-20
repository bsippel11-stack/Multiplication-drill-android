package com.sippel.invoice

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.util.TimeZone

/**
 * Puts job visits in your Google Calendar (the one named in Settings, "Brachaett") through the
 * phone's calendar, so it works offline and Google syncs it. One event per job, kept up to date.
 */
object JobCalendar {

    data class Cal(val id: Long, val name: String, val account: String)

    val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    fun allowed(c: Context) = PERMISSIONS.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Calendars you can add events to. */
    fun calendars(c: Context): List<Cal> {
        if (!allowed(c)) return emptyList()
        val out = mutableListOf<Cal>()
        c.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL),
            null, null, null,
        )?.use { cur ->
            while (cur.moveToNext()) {
                if (cur.getInt(3) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR)
                    out += Cal(cur.getLong(0), cur.getString(1).orEmpty(), cur.getString(2).orEmpty())
            }
        }
        return out
    }

    /** The calendar called [name] (any capitals, spaces ignored). */
    fun find(c: Context, name: String): Cal? {
        val want = norm(name)
        return calendars(c).firstOrNull { norm(it.name) == want }
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** What goes in the event. */
    fun title(job: Job): String {
        val inv = job.invoice
        val work = inv.combinedLines().map { it.first }.filter { it.isNotBlank() }.joinToString(", ")
        return "🪠 " + listOf(job.shownNumber(), work, inv.name.trim()).filter { it.isNotBlank() }.joinToString(" · ") + " 🪠"
    }

    fun description(job: Job): String {
        val inv = job.invoice
        return buildString {
            appendLine("${inv.kind} #${job.shownNumber()}")
            if (inv.name.isNotBlank()) appendLine(inv.name.trim())
            if (inv.phone.isNotBlank()) appendLine(inv.phone.trim())
            if (inv.fullAddress().isNotBlank()) appendLine(inv.fullAddress())
            val lines = inv.combinedLines()
            if (lines.isNotEmpty()) {
                appendLine()
                for ((what, amount) in lines) appendLine(what + (amount?.let { "  " + Invoice.dollars(it) } ?: ""))
                appendLine("Total: ${Invoice.dollars(inv.totalValue())}")
            }
            if (inv.notes.isNotBlank()) { appendLine(); appendLine(inv.notes.trim()) }
        }.trim()
    }

    /**
     * Adds or updates the job's event in [cal]; returns the event id (0 if it couldn't).
     * [minutes]: how long the visit is.
     */
    fun save(c: Context, cal: Cal, job: Job, minutes: Int): Long {
        if (job.visitAt <= 0 || !allowed(c)) return 0
        val v = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, job.visitAt)
            put(CalendarContract.Events.DTEND, job.visitAt + minutes * 60_000L)
            put(CalendarContract.Events.TITLE, title(job))
            put(CalendarContract.Events.DESCRIPTION, description(job))
            put(CalendarContract.Events.EVENT_LOCATION, job.invoice.fullAddress())
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        val r = c.contentResolver
        if (job.eventId > 0) {
            val n = runCatching {
                r.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, job.eventId), v, null, null)
            }.getOrDefault(0)
            // Still there (and not deleted in the calendar app)?
            if (n > 0 && !deleted(c, job.eventId)) return job.eventId
        }
        v.put(CalendarContract.Events.CALENDAR_ID, cal.id)
        val uri = runCatching { r.insert(CalendarContract.Events.CONTENT_URI, v) }.getOrNull() ?: return 0
        val id = ContentUris.parseId(uri)
        // A reminder an hour before.
        runCatching {
            r.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, id)
                put(CalendarContract.Reminders.MINUTES, 60)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            })
        }
        return id
    }

    private fun deleted(c: Context, id: Long): Boolean = runCatching {
        c.contentResolver.query(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
            arrayOf(CalendarContract.Events.DELETED), null, null, null)?.use { cur ->
            !cur.moveToFirst() || cur.getInt(0) == 1
        } ?: true
    }.getOrDefault(true)

    fun delete(c: Context, id: Long) {
        if (id <= 0 || !allowed(c)) return
        runCatching { c.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null) }
    }
}
