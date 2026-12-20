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

    @Synchronized fun deleteJob(id: String) {
        val j = jobs.firstOrNull { it.id == id } ?: return
        jobs.remove(j)
        if (j.uploaded > 0) deleted += "Invoices" to id
        save()
    }
    @Synchronized fun deleteLog(id: String) {
        val l = logs.firstOrNull { it.id == id } ?: return
        logs.remove(l)
        if (l.uploaded > 0) deleted += LogKind.valueOf(l.kind).tab to id
        save()
    }
    @Synchronized fun deleteTrip(id: String) {
        val t = trips.firstOrNull { it.id == id } ?: return
        trips.remove(t)
        if (t.uploaded > 0) deleted += "Trips" to id
        if (t.jobId.isNotEmpty()) refreshMiles(t.jobId)
        save()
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

    @Synchronized fun deleted(): List<Pair<String, String>> = deleted.toList()
    @Synchronized fun clearDeleted(done: List<Pair<String, String>>) { deleted.removeAll(done.toSet()); save() }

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
            customers = list("customers", Customer::fromJson)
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
    var claudeKey: String
        get() = p.getString("claudeKey", "") ?: ""
        set(v) = p.edit().putString("claudeKey", v.trim()).apply()
    /** Which Claude: Haiku 5.5 (about 2–3¢ a search) or Sonnet 5.5 (about 9¢). */
    var claudeModel: String
        get() = p.getString("claudeModel", null) ?: PartFinder.HAIKU
        set(v) = p.edit().putString("claudeModel", v).apply()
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

    private fun key(item: String) = item.trim().lowercase()

    companion object {
        const val SERVICE_CALL = "Service call"
        val STANDARD_ITEMS = listOf("Service call", "Water heater", "Sump pump", "Garbage disposal", "Toilet install",
            "Toilet repair", "Sink repair", "Sink install")

        /** 890 Broadway Ave, Lakewood (the point the web tool measured mileage to). */
        const val HOME_LAT = 42.22915214285841
        const val HOME_LON = -88.3536583571264
    }
}
