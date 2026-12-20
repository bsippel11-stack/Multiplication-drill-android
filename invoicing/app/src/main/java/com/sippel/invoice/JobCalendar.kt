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
        return "🔧 " + listOf(job.shownNumber(), work, inv.name.trim()).filter { it.isNotBlank() }.joinToString(" · ") + " 🔧"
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
            appendLine()
            append(tag(job.id))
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
        // Lost the id but the event is there? Update it rather than add a second one.
        eventsFor(c, job.id).firstOrNull()?.let { found ->
            val n = runCatching {
                r.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, found), v, null, null)
            }.getOrDefault(0)
            if (n > 0) return found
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

    /** Marks a job's event, so it can be found even if the app lost its event id. */

    /**
     * A plain calendar invite (.ics) for the customer: the visit time, place and quote number,
     * none of the app's own notes or prices. Opens in any calendar app or email.
     */
    fun invite(job: Job, minutes: Int, from: String, now: Long = System.currentTimeMillis()): String {
        val inv = job.invoice
        val utc = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", java.util.Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun esc(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r", "").replace("\n", "\\n")
        val work = inv.combinedLines().map { it.first }.filter { it.isNotBlank() && !it.equals(Settings.SERVICE_CALL, true) }.joinToString(", ")
        val name = from.ifBlank { "Sippel Plumbing" }
        val details = buildString {
            append("$name visit")
            if (work.isNotBlank()) append(" for $work")
            append(".\n${inv.kind} #${job.shownNumber()}")
        }
        val lines = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Sippel Plumbing//Invoice//EN", "METHOD:PUBLISH",
            "BEGIN:VEVENT",
            "UID:${job.id}@sippelplumbing.com",
            "DTSTAMP:${utc.format(now)}",
            "DTSTART:${utc.format(job.visitAt)}",
            "DTEND:${utc.format(job.visitAt + minutes * 60_000L)}",
            "SUMMARY:${esc("$name visit")}",
            "LOCATION:${esc(inv.fullAddress())}",
            "DESCRIPTION:${esc(details)}",
            "BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:${esc("$name visit")}", "TRIGGER:-PT60M", "END:VALARM",
            "END:VEVENT", "END:VCALENDAR")
        return lines.joinToString("\r\n", postfix = "\r\n")
    }
    fun tag(jobId: String) = "Sippel Plumbing app [job:$jobId]"

    /** The job's events in any calendar, found by their tag. */
    fun eventsFor(c: Context, jobId: String): List<Long> {
        if (!allowed(c)) return emptyList()
        return runCatching {
            c.contentResolver.query(CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID),
                "${CalendarContract.Events.DESCRIPTION} LIKE ? AND ${CalendarContract.Events.DELETED} = 0",
                arrayOf("%[job:$jobId]%"), null)?.use { cur ->
                buildList { while (cur.moveToNext()) add(cur.getLong(0)) }
            } ?: emptyList()
        }.getOrDefault(emptyList())
    }

    /** Takes the job's visit out of the calendar: its event, and any other carrying its tag. */
    fun deleteFor(c: Context, job: Job) {
        (eventsFor(c, job.id) + job.eventId).filter { it > 0 }.distinct().forEach { delete(c, it) }
    }

    /** Something already booked when a visit would be. */
    data class Busy(val start: Long, val end: Long, val title: String, val where: String, val eventId: Long)

    /**
     * Events in any of your calendars that overlap [start]–[end] (all-day ones left out), except
     * [ownEventId], the visit's own event.
     */
    fun busy(c: Context, start: Long, end: Long, ownEventId: Long): List<Busy> {
        if (!allowed(c)) return emptyList()
        val out = mutableListOf<Busy>()
        runCatching {
            CalendarContract.Instances.query(c.contentResolver,
                arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                    CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.CALENDAR_DISPLAY_NAME),
                start, end)?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    val b = cur.getLong(1)
                    val e = cur.getLong(2)
                    if (id == ownEventId || cur.getInt(4) == 1 || b >= end || e <= start) continue
                    out += Busy(b, e, cur.getString(3).orEmpty().ifBlank { "(busy)" }, cur.getString(5).orEmpty(), id)
                }
            }
        }
        return out.sortedBy { it.start }
    }

    /**
     * Other jobs' visits that overlap, from the app (for ones not in the calendar), merged with
     * [calendar] (what [busy] found). [minutes]: how long a visit is.
     */
    fun conflicts(jobs: List<Job>, jobId: String, start: Long, minutes: Int, calendar: List<Busy>): List<Busy> {
        val end = start + minutes * 60_000L
        val inCalendar = calendar.map { it.eventId }.toSet()
        val fromApp = jobs.filter { j ->
            j.id != jobId && j.visitAt > 0 && j.visitAt < end && j.visitAt + minutes * 60_000L > start &&
                (j.eventId == 0L || j.eventId !in inCalendar)
        }.map { Busy(it.visitAt, it.visitAt + minutes * 60_000L, "#${it.shownNumber()} ${it.invoice.name}".trim(), "Upcoming jobs", it.eventId) }
        return (calendar + fromApp).sortedBy { it.start }
    }

    fun delete(c: Context, id: Long) {
        if (id <= 0 || !allowed(c)) return
        runCatching { c.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null) }
    }
}
