package com.sippel.invoice

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Everything is kept in one file on the phone, so it all works without internet. The Google Sheet
 * is a copy, filled in by [Sync] whenever there's a connection.
 */
class Store private constructor(private val file: File) {

    private var jobs = mutableListOf<Job>()
    private var trips = mutableListOf<Trip>()
    private var logs = mutableListOf<LogEntry>()
    /** Customers from the old sheet tracker. */
    private var customers = mutableListOf<Customer>()
    /** Rows to take out of the sheet: (tab, id). */
    private var deleted = mutableListOf<Pair<String, String>>()
    /** Sheet layout the saved data matches (2: gas and receipts share one tab). */
    private var layout = 2
    /** Deleted jobs, entries and trips, kept so they can be brought back. */
    private var trash = mutableListOf<Trashed>()

    init { load() }

    @Synchronized fun jobs(): List<Job> = jobs.sortedByDescending { it.created }
    @Synchronized fun trips(): List<Trip> = trips.sortedByDescending { it.start }
    @Synchronized fun logs(): List<LogEntry> = logs.sortedWith(compareByDescending<LogEntry> { it.date }.thenByDescending { it.updated })
    @Synchronized fun job(id: String): Job? = jobs.firstOrNull { it.id == id }
    @Synchronized fun trip(id: String): Trip? = trips.firstOrNull { it.id == id }
    @Synchronized fun log(id: String): LogEntry? = logs.firstOrNull { it.id == id }

    /** Saves a new job with the next number for its day. */
    @Synchronized fun create(job: Job): Job {
        val numbered = job.copy(number = numberFor(job.created))
        put(numbered)
        return numbered
    }

    /** "12202026-01" for the first job on Dec 20 2026, "-02" for the second… */
    private fun numberFor(created: Long): String {
        val day = java.text.SimpleDateFormat("MMddyyyy", java.util.Locale.US).format(java.util.Date(created))
        val used = jobs.mapNotNull { j -> j.number.takeIf { it.startsWith("$day-") }?.substringAfter('-')?.toIntOrNull() }
        return "%s-%02d".format(day, (used.maxOrNull() ?: 0) + 1)
    }

    @Synchronized fun customers(): List<Customer> = customers.toList()

    /** Replaces the imported customers (keeping map positions already found). Returns how many. */
    @Synchronized fun setCustomers(list: List<Customer>): Int {
        val known = customers.associateBy { it.key + "|" + it.street.lowercase() }
        customers = Customer.dedupe(list).map { c -> known[c.key + "|" + c.street.lowercase()]?.let { c.copy(lat = it.lat, lon = it.lon) } ?: c }
            .toMutableList()
        save()
        return customers.size
    }

    @Synchronized fun placeCustomer(c: Customer, lat: Double, lon: Double) {
        customers = customers.map { if (it == c) it.copy(lat = lat, lon = lon) else it }.toMutableList()
        save()
    }

    @Synchronized fun put(job: Job) { jobs.removeAll { it.id == job.id }; jobs += job; save() }
    @Synchronized fun put(log: LogEntry) { logs.removeAll { it.id == log.id }; logs += log; save() }

    /** Saves a trip and, unless its mileage was typed over, sets the job's mileage to all its trips. */
    @Synchronized fun put(trip: Trip) {
        trips.removeAll { it.id == trip.id }; trips += trip
        if (trip.jobId.isNotEmpty()) refreshMiles(trip.jobId)
        save()
    }

    /** Throws away a job that was never filled in (no Undo: there's nothing to bring back). */
    @Synchronized fun discard(id: String) {
        if (jobs.removeAll { it.id == id && it.uploaded == 0L }) save()
    }

    @Synchronized fun deleteJob(id: String, now: Long = System.currentTimeMillis()) {
        val j = jobs.firstOrNull { it.id == id } ?: return
        jobs.remove(j)
        trash += Trashed(Trashed.JOB, now, j.toJson(), if (j.uploaded > 0) "Invoices" else "")
        save()
    }
    @Synchronized fun deleteLog(id: String, now: Long = System.currentTimeMillis()) {
        val l = logs.firstOrNull { it.id == id } ?: return
        logs.remove(l)
        trash += Trashed(Trashed.LOG, now, l.toJson(), if (l.uploaded > 0) LogKind.valueOf(l.kind).tab else "")
        save()
    }
    @Synchronized fun deleteTrip(id: String, now: Long = System.currentTimeMillis()) {
        val t = trips.firstOrNull { it.id == id } ?: return
        trips.remove(t)
        trash += Trashed(Trashed.TRIP, now, t.toJson(), if (t.uploaded > 0) "Trips" else "")
        if (t.jobId.isNotEmpty()) refreshMiles(t.jobId)
        save()
    }

    /** Recently deleted, newest first. */
    @Synchronized fun trash(): List<Trashed> = trash.sortedByDescending { it.at }

    /**
     * Brings deleted things back. If their sheet row is still there (under an hour), it stays;
     * if it was already taken out, they go up again.
     */
    @Synchronized fun restore(items: List<Trashed>) {
        for (t in items) {
            if (trash.none { it.at == t.at && it.id == t.id }) continue
            trash.removeAll { it.at == t.at && it.id == t.id }
            val gone = t.sheetGone
            when (t.type) {
                Trashed.JOB -> Job.fromJson(t.item).let { j ->
                    jobs.removeAll { it.id == j.id }
                    jobs += if (gone) j.copy(uploaded = 0, eventId = 0) else j.copy(eventId = 0)
                }
                Trashed.LOG -> LogEntry.fromJson(t.item).let { l -> logs.removeAll { it.id == l.id }; logs += if (gone) l.copy(uploaded = 0) else l }
                Trashed.TRIP -> Trip.fromJson(t.item).let { tr ->
                    trips.removeAll { it.id == tr.id }; trips += if (gone) tr.copy(uploaded = 0) else tr
                    if (tr.jobId.isNotEmpty()) refreshMiles(tr.jobId)
                }
            }
        }
        save()
    }

    /**
     * Sheet rows of things deleted over an hour ago, ready to take out of the sheet. Things
     * deleted in the last hour stay in the sheet, so Undo can bring them back as they were.
     */
    @Synchronized fun deleted(now: Long = System.currentTimeMillis()): List<Pair<String, String>> =
        deleted.toList() + trash.filter { it.tab.isNotEmpty() && !it.sheetGone && now - it.at >= Trashed.HOLD_MS }.map { it.tab to it.id }

    /** Waiting to be taken out of the sheet, including those still held for undo. */
    @Synchronized fun deletesWaiting(): Int = deleted.size + trash.count { it.tab.isNotEmpty() && !it.sheetGone }

    /** Drops what's been in the trash over a week. Returns them, so their files can go too. */
    @Synchronized fun emptyTrash(now: Long = System.currentTimeMillis()): List<Trashed> {
        val old = trash.filter { now - it.at > Trashed.KEEP_MS && (it.tab.isEmpty() || it.sheetGone) }
        if (old.isEmpty()) return old
        trash.removeAll(old.toSet())
        save()
        return old
    }

    @Synchronized fun milesFor(jobId: String): Double = trips.filter { it.jobId == jobId && it.end > 0 }.sumOf { it.miles }

    private fun refreshMiles(jobId: String) {
        val j = jobs.firstOrNull { it.id == jobId } ?: return
        if (!j.milesFromTrips) return
        val total = milesFor(jobId)
        val text = if (total > 0) miles(total) else ""
        if (text != j.invoice.mileage) {
            jobs.remove(j)
            jobs += j.copy(invoice = j.invoice.copy(mileage = text), updated = System.currentTimeMillis())
        }
    }

    /** What still has to go up to the Google Sheet. */
    @Synchronized fun pending(): List<Record> = jobs.filter { it.pending && it.pdfAt > 0 } +
        trips.filter { it.pending && it.end > 0 } + logs.filter { it.pending }

    @Synchronized fun clearDeleted(done: List<Pair<String, String>>) {
        val set = done.toSet()
        deleted.removeAll(set)
        trash = trash.map { if (it.tab.isNotEmpty() && (it.tab to it.id) in set) it.copy(sheetGone = true) else it }.toMutableList()
        save()
    }

    /** Marks records uploaded, unless they changed again after [sentUpdated]. */
    @Synchronized fun markUploaded(sent: Map<String, Long>, links: Map<String, String>) {
        val now = System.currentTimeMillis()
        jobs = jobs.map { j ->
            if (sent[j.id] == j.updated) j.copy(uploaded = maxOf(now, j.updated), driveLink = links[j.id] ?: j.driveLink) else j
        }.toMutableList()
        trips = trips.map { t -> if (sent[t.id] == t.updated) t.copy(uploaded = maxOf(now, t.updated)) else t }.toMutableList()
        logs = logs.map { l ->
            if (sent[l.id] == l.updated) l.copy(uploaded = maxOf(now, l.updated),
                values = links[l.id]?.let { l.values + (Receipts.LINK to it) } ?: l.values) else l
        }.toMutableList()
        save()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val o = JSONObject(file.readText())
            fun <T> list(key: String, f: (JSONObject) -> T): MutableList<T> {
                val a = o.optJSONArray(key) ?: JSONArray()
                return (0 until a.length()).mapNotNull { i -> runCatching { f(a.getJSONObject(i)) }.getOrNull() }.toMutableList()
            }
            jobs = list("jobs", Job::fromJson)
            trips = list("trips", Trip::fromJson)
            logs = list("logs", LogEntry::fromJson)
            deleted = list("deleted") { it.getString("tab") to it.getString("id") }
            trash = list("trash", Trashed::fromJson)
            customers = list("customers", Customer::fromJson)
            // v2.39: gas and receipts moved from their own tabs to "Gas & Receipts": send them again, take the old rows out.
            if (o.optInt("layout") < 2) {
                val old = mapOf(LogKind.GAS.name to "Gas", LogKind.RECEIPT.name to "Receipts")
                logs.filter { it.uploaded > 0 && it.kind in old }.forEach { deleted += old.getValue(it.kind) to it.id }
                logs = logs.map { if (it.uploaded > 0 && it.kind in old) it.copy(updated = maxOf(it.updated, it.uploaded + 1)) else it }
                    .toMutableList()
                layout = 2
                save()
            }
            // Jobs from before day numbers: number them by day, in the order they were made.
            val old = jobs.filter { !NUMBER.matches(it.number) }.sortedBy { it.created }
            if (old.isNotEmpty()) {
                for (j in old) {
                    val n = numberFor(j.created)
                    jobs = jobs.map { if (it.id == j.id) it.copy(number = n, updated = maxOf(it.updated, it.uploaded + 1)) else it }
                        .toMutableList()
                }
                save()
            }
        }
    }

    private fun save() {
        val o = JSONObject()
            .put("jobs", JSONArray(jobs.map { it.toJson() }))
            .put("trips", JSONArray(trips.map { it.toJson() }))
            .put("logs", JSONArray(logs.map { it.toJson() }))
            .put("customers", JSONArray(customers.map { it.toJson() }))
            .put("deleted", JSONArray(deleted.map { JSONObject().put("tab", it.first).put("id", it.second) }))
            .put("trash", JSONArray(trash.map { it.toJson() }))
            .put("layout", layout)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        @Volatile private var instance: Store? = null
        fun get(context: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(File(context.applicationContext.filesDir, "data.json")).also { instance = it }
        }
        private val NUMBER = Regex("\\d{8}-\\d{2,}")
        /** For tests. */
        fun at(file: File) = Store(file)
    }
}

/** The few settings: who checks are payable to, home, and the Google Sheet link. */
class Settings(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var payableTo: String
        get() = p.getString("payableTo", null) ?: "Brett Sippel"
        set(v) = p.edit().putString("payableTo", v).apply()
    var payableAddress: String
        get() = p.getString("payableAddress", null) ?: "890 Broadway Ave, Village of Lakewood, IL 60014"
        set(v) = p.edit().putString("payableAddress", v).apply()
    var sheetUrl: String
        get() = p.getString("sheetUrl", "") ?: ""
        set(v) = p.edit().putString("sheetUrl", v.trim()).apply()
    /** Link to the old Google Sheet tracker, to import customers from all its tabs. */
    var oldSheetUrl: String
        get() = p.getString("oldSheetUrl", "") ?: ""
        set(v) = p.edit().putString("oldSheetUrl", v.trim()).apply()
    var homeLat: Double
        get() = p.getString("homeLat", null)?.toDoubleOrNull() ?: HOME_LAT
        set(v) = p.edit().putString("homeLat", v.toString()).apply()
    var homeLon: Double
        get() = p.getString("homeLon", null)?.toDoubleOrNull() ?: HOME_LON
        set(v) = p.edit().putString("homeLon", v.toString()).apply()
    /** Sales tax % on parts ("" until asked; McHenry County is 7.0). */
    var taxRate: String
        get() = p.getString("taxRate", "") ?: ""
        set(v) = p.edit().putString("taxRate", v.trim()).apply()
    /** Your Claude API key (platform.claude.com), for Find a new part. "" = search the store yourself. */
    /** His Home Depot, "#1913 Crystal Lake, IL" (read from the site once he picks it). */
    var homeDepotStore: String
        get() = p.getString("homeDepotStore", "") ?: ""
        set(v) = p.edit().putString("homeDepotStore", v.trim()).apply()

    var claudeKey: String
        get() = p.getString("claudeKey", "") ?: ""
        set(v) = p.edit().putString("claudeKey", v.trim()).apply()
    /** Which Claude: Haiku 5.5 (about 2–3¢ a search) or Sonnet 5.5 (about 9¢). */
    var claudeModel: String
        get() = p.getString("claudeModel", null) ?: PartFinder.HAIKU
        set(v) = p.edit().putString("claudeModel", v).apply()
    /** Your Google review link (Google Business Profile → "Get more reviews"), added to every Ask-for-reviews text. */
    var reviewLink: String
        get() = p.getString("reviewLink", "") ?: ""
        set(v) = p.edit().putString("reviewLink", v.trim()).apply()
    /** The text sent to a past customer. {name} = their first name, {link} = your review link. */
    var reviewMessage: String
        get() = p.getString("reviewMessage", null) ?: DEFAULT_REVIEW_MSG
        set(v) = p.edit().putString("reviewMessage", v).apply()
    /** The "on my way" text sent from a customer's page. {name} = first name, {eta} = the time picked. */
    var onMyWayMessage: String
        get() = p.getString("onMyWayMessage", null) ?: DEFAULT_ON_MY_WAY
        set(v) = p.edit().putString("onMyWayMessage", v).apply()
    /** The Google Calendar visits go in. */
    var calendarName: String
        get() = p.getString("calendarName", null)?.takeIf { it.isNotBlank() } ?: "Brachaett"
        set(v) = p.edit().putString("calendarName", v.trim()).apply()
    /** How long a visit is in the calendar. */
    var visitMinutes: Int
        get() = p.getInt("visitMinutes", 60)
        set(v) = p.edit().putInt("visitMinutes", v.coerceIn(15, 600)).apply()
    var lastSync: String
        get() = p.getString("lastSync", "") ?: ""
        set(v) = p.edit().putString("lastSync", v).apply()

    /** The pick list for lines of work. */
    var standardItems: List<String>
        get() = p.getString("standardItems", null)?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: STANDARD_ITEMS
        set(v) = p.edit().putString("standardItems", v.joinToString("\n")).apply()

    /**
     * The last price used for an item ("" if never). [nth] 2 or more is the price for another
     * one on the same invoice (a second toilet), falling back to the first one's price.
     */
    fun lastPrice(item: String, nth: Int = 1): String {
        val o = runCatching { JSONObject(p.getString("prices", "{}")!!) }.getOrDefault(JSONObject())
        return if (nth > 1) o.optString(key(item) + "#2").ifEmpty { o.optString(key(item)) } else o.optString(key(item))
    }

    /** Remembers the prices on an invoice, for the items on the pick list: first one, and each one after. */
    fun rememberPrices(items: List<Item>) {
        val o = runCatching { JSONObject(p.getString("prices", "{}")!!) }.getOrDefault(JSONObject())
        val known = standardItems.map(::key).toSet()
        val seen = mutableMapOf<String, Int>()
        for (it in items) {
            val k = key(it.description)
            if (k !in known && k != key(SERVICE_CALL)) continue
            val n = (seen[k] ?: 0) + 1
            seen[k] = n
            val price = Invoice.money(it.amount) ?: continue
            o.put(if (n == 1) k else "$k#2", Invoice.plain(price))
        }
        p.edit().putString("prices", o.toString()).apply()
    }

    /**
     * Flat-rate price book: a set price for a standard item that fills in automatically when you pick
     * it on an invoice. "" = not set, so the last price charged is used instead.
     */
    fun flatRate(item: String): String {
        val o = runCatching { JSONObject(p.getString("flatRates", "{}")!!) }.getOrDefault(JSONObject())
        return o.optString(key(item))
    }

    /** Sets (or, with a blank/zero price, clears) the flat rate for an item. Prices are stored plain ("450"). */
    fun setFlatRate(item: String, price: String) {
        val o = runCatching { JSONObject(p.getString("flatRates", "{}")!!) }.getOrDefault(JSONObject())
        val clean = Invoice.money(price)?.takeIf { it.signum() > 0 }?.let { Invoice.plain(it) } ?: ""
        if (clean.isEmpty()) o.remove(key(item)) else o.put(key(item), clean)
        p.edit().putString("flatRates", o.toString()).apply()
    }

    private fun key(item: String) = item.trim().lowercase()

    companion object {
        const val SERVICE_CALL = "Service call"
        const val DEFAULT_REVIEW_MSG = "Hi {name}, thanks again for letting Sippel Plumbing help out! " +
            "If we did right by you, a quick Google review would mean a lot to a small local business: {link}"
        const val DEFAULT_ON_MY_WAY = "Hi {name}, it's Brett with Sippel Plumbing — I'm on my way, I'll be there {eta}. See you soon!"
        val STANDARD_ITEMS = listOf(
            "Service call", "Water heater (tank)", "Water heater (tankless)", "Toilet install", "Toilet repair",
            "Kitchen faucet", "Bathroom faucet", "Shower valve repair", "Shower valve replace", "Sink install",
            "Sink repair", "Garbage disposal", "Dishwasher hookup", "Sump pump", "Ejector pump", "Leak repair",
            "Pipe repair", "Shut-off valve", "Pressure reducing valve", "Outdoor spigot", "Gas line hookup", "Water softener")

        /** 890 Broadway Ave, Lakewood (the point the web tool measured mileage to). */
        const val HOME_LAT = 42.22915214285841
        const val HOME_LON = -88.3536583571264
    }
}

/** Something deleted, kept for undo. [tab]: its sheet tab if it was in the sheet; [sheetGone]: its row was taken out. */
data class Trashed(val type: String, val at: Long, val item: JSONObject, val tab: String = "", val sheetGone: Boolean = false) {
    val id: String get() = item.optString("id")

    fun toJson(): JSONObject = JSONObject().put("type", type).put("at", at).put("item", item).put("tab", tab).put("gone", sheetGone)

    /** One line for the list: "Invoice #12202026-01 · Jane Smith · $450". */
    fun describe(): String = runCatching {
        when (type) {
            JOB -> Job.fromJson(item).let { j ->
                listOf("${j.invoice.kind} #${j.shownNumber()}", j.invoice.name, j.invoice.totalValue().takeIf { it.signum() > 0 }?.let { Invoice.dollars(it) })
                    .filter { !it.isNullOrBlank() }.joinToString(" · ")
            }
            LOG -> LogEntry.fromJson(item).let { l ->
                val k = runCatching { LogKind.valueOf(l.kind) }.getOrNull()
                listOf(k?.title ?: l.kind, l.date, k?.fields?.firstOrNull { it.money }?.let { f -> l[f.key].takeIf { it.isNotBlank() }?.let { "$$it" } },
                    l.values.entries.firstOrNull { (key, v) -> v.isNotBlank() && k?.fields?.any { it.key == key && !it.number } == true }?.value?.take(40))
                    .filter { !it.isNullOrBlank() }.joinToString(" · ")
            }
            else -> Trip.fromJson(item).let { t -> "Trip · ${dateOf(t.start)} · ${t.label.ifBlank { "Errand" }} · ${miles(t.miles)} mi" }
        }
    }.getOrDefault(type)

    companion object {
        const val JOB = "job"
        const val LOG = "log"
        const val TRIP = "trip"
        /** Deleted rows stay in the Google Sheet this long, so Undo puts things back as they were. */
        const val HOLD_MS = 60 * 60_000L
        /** And stay in Recently deleted on the phone this long. */
        const val KEEP_MS = 7 * 24 * 3600_000L

        fun fromJson(o: JSONObject) = Trashed(o.getString("type"), o.getLong("at"), o.getJSONObject("item"),
            o.optString("tab"), o.optBoolean("gone"))
    }
}
