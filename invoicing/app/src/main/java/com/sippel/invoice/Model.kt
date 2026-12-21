package com.sippel.invoice

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** One line of work and its price, as typed (prices stay text so half-typed values survive). */
data class Item(val description: String = "", val amount: String = "") {
    fun isBlank() = description.isBlank() && amount.isBlank()
}

/**
 * True when nothing was added to a new job since it was made from [start] (what the app filled in,
 * e.g. the caller's number): no typing, PDF, visit, parts or photos. Backing out of it throws it away.
 */
fun Job.untouched(start: Invoice, photos: Int = 0): Boolean {
    fun Invoice.typed() = copy(items = items.filterNot { it.isBlank() }, name = name.trim(), phone = phone.trim(),
        street = street.trim(), city = city.trim(), state = state.trim(), zip = zip.trim(), notes = notes.trim(),
        total = total.trim(), expenses = expenses.trim(), mileage = mileage.trim())
    return pdfAt == 0L && visitAt == 0L && orders.isEmpty() && partCosts.isEmpty() && photos == 0 && invoice.typed() == start.typed()
}

/** What goes on the invoice or quote. */
data class Invoice(
    val kind: String = KINDS[1],
    val name: String = "",
    val phone: String = "",
    val street: String = "",
    val city: String = "",
    val state: String = "",
    val zip: String = "",
    /** Printed under "Notes" on the PDF. */
    val notes: String = "",
    val payment: String = PAYMENTS[0],
    val items: List<Item> = List(MIN_ITEMS) { Item() },
    /** Blank means "use the sum of the items". */
    val total: String = "",
    val expenses: String = "",
    val mileage: String = "",
    /** Prints "PAID IN FULL" on the PDF. */
    val paid: Boolean = false,
) {
    /** The total the items add up to, keeping cents. */
    fun itemsTotal(): BigDecimal =
        items.mapNotNull { money(it.amount) }.fold(BigDecimal.ZERO, BigDecimal::add)

    /**
     * The lines as printed: the same item on several lines becomes one line with its quantity
     * and the prices added up (a second toilet is usually cheaper than the first).
     */
    fun combinedLines(): List<Pair<String, BigDecimal?>> {
        val groups = LinkedHashMap<String, MutableList<Item>>()
        for (it in items.filter { !it.isBlank() }) {
            groups.getOrPut(it.description.trim().lowercase().ifEmpty { "\u0000" + groups.size }) { mutableListOf() } += it
        }
        return groups.values.map { g ->
            val name = g.first().description.trim()
            val amounts = g.mapNotNull { money(it.amount) }
            val sum = if (amounts.isEmpty()) null else amounts.fold(BigDecimal.ZERO, BigDecimal::add)
            (if (g.size > 1) "$name (Qty ${g.size})" else name) to sum
        }
    }

    fun totalValue(): BigDecimal = money(total) ?: itemsTotal()

    /** "Algonquin, IL 60102" */
    fun cityLine(): String = listOf(city.trim(), listOf(state.trim(), zip.trim()).filter { it.isNotEmpty() }.joinToString(" "))
        .filter { it.isNotEmpty() }.joinToString(", ")

    fun fullAddress(): String = listOf(street.trim(), cityLine()).filter { it.isNotEmpty() }.joinToString(", ")

    /** What must be filled in before a PDF is made. */
    fun missing(): List<String> = buildList {
        if (name.isBlank()) add("Customer name")
        if (street.isBlank()) add("Street")
        if (city.isBlank()) add("City")
        if (items.none { it.description.isNotBlank() }) add("At least one line of work")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("kind", kind).put("name", name).put("phone", phone).put("street", street)
        .put("city", city).put("state", state).put("zip", zip).put("notes", notes)
        .put("payment", payment).put("total", total).put("expenses", expenses)
        .put("mileage", mileage).put("paid", paid)
        .put("items", JSONArray(items.map { JSONObject().put("d", it.description).put("a", it.amount) }))

    companion object {
        val KINDS = listOf("Quote", "Invoice")
        val PAYMENTS = listOf("Check", "Credit", "Cash")
        const val MIN_ITEMS = 4

        fun fromJson(o: JSONObject): Invoice {
            val arr = o.optJSONArray("items") ?: JSONArray()
            val items = (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { Item(it.optString("d"), it.optString("a")) }
            }
            return Invoice(
                kind = o.optString("kind", KINDS[1]).takeIf { it in KINDS } ?: KINDS[1],
                name = o.optString("name"), phone = o.optString("phone"),
                street = o.optString("street"), city = o.optString("city"),
                state = o.optString("state"), zip = o.optString("zip"),
                notes = o.optString("notes", o.optString("job")),
                payment = o.optString("payment").takeIf { it in PAYMENTS } ?: PAYMENTS[0],
                items = items + List((MIN_ITEMS - items.size).coerceAtLeast(0)) { Item() },
                total = o.optString("total"),
                expenses = o.optString("expenses"), mileage = o.optString("mileage"),
                paid = o.optBoolean("paid"),
            )
        }

        /** "$1,234.5" → 1234.50; blank or nonsense → null. */
        fun money(s: String): BigDecimal? {
            val t = s.trim().replace("$", "").replace(",", "")
            if (t.isEmpty()) return null
            return t.toBigDecimalOrNull()?.setScale(2, RoundingMode.HALF_UP)
        }

        /** 1859 → "$1859.00", as on the invoices. */
        fun dollars(d: BigDecimal): String = "$" + d.setScale(2, RoundingMode.HALF_UP).toPlainString()

        /** Adds [cost] to an expenses field: "40" + "12.35" → "52.35"; something not a number keeps both. */
        fun addExpense(old: String, cost: String): String {
            val a = money(cost) ?: return old
            val o = old.trim()
            if (o.isEmpty()) return plain(a)
            val n = money(o) ?: return "$o + ${dollars(a)}"
            return plain(n + a)
        }

        /** 120.00 → "120", 99.50 → "99.50". */
        fun plain(d: BigDecimal): String {
            val v = d.setScale(2, RoundingMode.HALF_UP)
            return if (v.remainder(BigDecimal.ONE).signum() == 0) v.toBigInteger().toString() else v.toPlainString()
        }
    }
}

/** Anything kept on the phone and copied to the Google Sheet. Changed since the last upload = [pending]. */
interface Record {
    val id: String
    val updated: Long
    val uploaded: Long
    val pending get() = updated > uploaded
}

fun newId(): String = UUID.randomUUID().toString().substring(0, 13)

/** A customer visit: starts as a texted address, becomes a quote or invoice. */
data class Job(
    override val id: String = newId(),
    val created: Long = System.currentTimeMillis(),
    /** Invoice number: the day it was made and which job of that day, "12202026-01". */
    val number: String = "",
    val invoice: Invoice = Invoice(),
    /** When the PDF was last made; 0 = not yet. */
    val pdfAt: Long = 0,
    val pdfName: String = "",
    /** The copy in Downloads, so remaking the PDF replaces it. */
    val pdfUri: String = "",
    /** Link to the copy in Google Drive, once uploaded. */
    val driveLink: String = "",
    /** Mileage follows the trips until it's typed over. */
    val milesFromTrips: Boolean = true,
    /** Where the customer is on the map (0 = not known yet), for suggesting customers nearby. */
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    override val updated: Long = System.currentTimeMillis(),
    override val uploaded: Long = 0,
    /** When you're going out to it (0 = not scheduled), and its event in the calendar (0 = none). */
    val visitAt: Long = 0,
    val eventId: Long = 0,
    /** Parts ordered for the job that have to arrive before the visit. */
    val orders: List<Order> = emptyList(),
    /** Parts the parts search put in the expenses (estimates until a receipt covers them). */
    val partCosts: List<PartCost> = emptyList(),
) : Record {
    /** The day the last part still on its way should arrive ("" = nothing on order). */
    fun partsBy(): String = orders.filter { it.status != Order.DELIVERED && it.expected.isNotBlank() }.maxOfOrNull { it.expected }.orEmpty()

    /** The number as printed: a quote's has a Q in front ("Q12202026-01"), an invoice's doesn't. */
    fun shownNumber(): String = if (number.isNotEmpty() && invoice.kind == Invoice.KINDS[0]) "Q$number" else number

    /** "#12202026-01 Tim Sughroue" */
    fun title(): String = listOfNotNull(shownNumber().takeIf { it.isNotEmpty() }?.let { "#$it" }, invoice.name.trim().ifEmpty { null })
        .joinToString(" ").ifEmpty { "New job" }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("created", created).put("number", number)
        .put("invoice", invoice.toJson()).put("pdfAt", pdfAt).put("pdfName", pdfName)
        .put("pdfUri", pdfUri).put("driveLink", driveLink).put("milesFromTrips", milesFromTrips)
        .put("lat", lat).put("lon", lon)
        .put("updated", updated).put("uploaded", uploaded).put("visitAt", visitAt).put("eventId", eventId)
        .put("orders", JSONArray(orders.map { it.toJson() }))
        .put("partCosts", JSONArray(partCosts.map { it.toJson() }))

    companion object {
        fun fromJson(o: JSONObject) = Job(
            o.getString("id"), o.optLong("created"), o.optString("number"), Invoice.fromJson(o.optJSONObject("invoice") ?: JSONObject()),
            o.optLong("pdfAt"), o.optString("pdfName"), o.optString("pdfUri"), o.optString("driveLink"),
            o.optBoolean("milesFromTrips", true), o.optDouble("lat", 0.0), o.optDouble("lon", 0.0),
            o.optLong("updated"), o.optLong("uploaded"), o.optLong("visitAt"), o.optLong("eventId"),
            o.optJSONArray("orders")?.let { a -> (0 until a.length()).map { Order.fromJson(a.getJSONObject(it)) } }.orEmpty(),
            o.optJSONArray("partCosts")?.let { a -> (0 until a.length()).map { PartCost.fromJson(a.getJSONObject(it)) } }.orEmpty(),
        )
    }
}

/**
 * A part the parts search priced for a job: its cost with tax went into the job's expenses.
 * [receipt]: the scanned receipt that covers it (then the receipt's real total counts instead).
 */
data class PartCost(
    val id: String = newId(),
    val name: String,
    /** The product picked, e.g. "SharkBite 1/2 in. Push-to-Connect Coupling". */
    val title: String = "",
    val shop: String = "",
    val cost: String,
    val at: Long = System.currentTimeMillis(),
    val receipt: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("title", title).put("shop", shop)
        .put("cost", cost).put("at", at).put("receipt", receipt)

    companion object {
        fun fromJson(o: JSONObject) = PartCost(o.optString("id").ifEmpty { newId() }, o.optString("name"), o.optString("title"),
            o.optString("shop"), o.optString("cost"), o.optLong("at"), o.optString("receipt"))
    }
}

/**
 * A part ordered for a job (usually online), and when it should arrive. Shipping emails
 * (read through the Google Sheet script) move it along: shipped, delayed, delivered.
 */
data class Order(
    val id: String = newId(),
    val product: String,
    val store: String = "",
    val url: String = "",
    /** Expected by this day, "2026-12-29" ("" = not known). */
    val expected: String = "",
    val status: String = WAITING,
    /** The latest news, e.g. "Delayed: weather in Memphis". */
    val news: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("product", product).put("store", store).put("url", url)
        .put("expected", expected).put("status", status).put("news", news)

    companion object {
        const val WAITING = "on order"
        const val SHIPPED = "shipped"
        const val DELAYED = "delayed"
        const val DELIVERED = "delivered"
        fun fromJson(o: JSONObject) = Order(o.optString("id").ifEmpty { newId() }, o.optString("product"), o.optString("store"),
            o.optString("url"), o.optString("expected"), o.optString("status").ifEmpty { WAITING }, o.optString("news"))
    }
}

/** A drive, from leaving to getting home (or to the next job). */
data class Trip(
    override val id: String = newId(),
    val jobId: String = "",
    /** Customer name, or "Errand". */
    val label: String = "",
    val address: String = "",
    val start: Long = System.currentTimeMillis(),
    val end: Long = 0,
    val miles: Double = 0.0,
    val notes: String = "",
    override val updated: Long = System.currentTimeMillis(),
    override val uploaded: Long = 0,
) : Record {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("jobId", jobId).put("label", label)
        .put("address", address).put("start", start).put("end", end).put("miles", miles)
        .put("notes", notes).put("updated", updated).put("uploaded", uploaded)

    companion object {
        fun fromJson(o: JSONObject) = Trip(
            o.getString("id"), o.optString("jobId"), o.optString("label"), o.optString("address"),
            o.optLong("start"), o.optLong("end"), o.optDouble("miles", 0.0), o.optString("notes"),
            o.optLong("updated"), o.optLong("uploaded"),
        )
    }
}

/** A gas fill-up or a car repair: a few typed fields, defined by [LogKind]. */
data class LogEntry(
    override val id: String = newId(),
    val kind: String,
    val date: String = today(),
    val values: Map<String, String> = emptyMap(),
    override val updated: Long = System.currentTimeMillis(),
    override val uploaded: Long = 0,
) : Record {
    operator fun get(key: String) = values[key].orEmpty()

    fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind).put("date", date)
        .put("values", JSONObject(values)).put("updated", updated).put("uploaded", uploaded)

    companion object {
        fun fromJson(o: JSONObject): LogEntry {
            val v = o.optJSONObject("values") ?: JSONObject()
            return LogEntry(o.getString("id"), o.getString("kind"), o.optString("date"),
                v.keys().asSequence().associateWith { v.optString(it) }, o.optLong("updated"), o.optLong("uploaded"))
        }
    }
}

class LogField(val key: String, val label: String, val number: Boolean = false, val money: Boolean = false)

/** The two logs, and the Google Sheet tab each goes to. */
/** Gas and receipts share one sheet tab, with a Category column. */
const val SPEND_TAB = "Gas & Receipts"

enum class LogKind(val title: String, val tab: String, val fields: List<LogField>) {
    GAS("Gas", SPEND_TAB, listOf(
        LogField("total", "Total $", number = true, money = true),
        LogField("gallons", "Gallons", number = true),
        LogField("price", "Price per gallon $", number = true, money = true),
        LogField("odometer", "Odometer", number = true),
        LogField("station", "Station"),
        LogField("notes", "Notes"),
    )),
    REPAIR("Car repair", "Car repairs", listOf(
        LogField("what", "What was done"),
        LogField("cost", "Cost $", number = true, money = true),
        LogField("shop", "Shop"),
        LogField("odometer", "Odometer", number = true),
        LogField("notes", "Notes"),
    )),
    /** Anything else for the business: tools, supplies, phone, insurance... */
    OTHER("Expense", "Expenses", listOf(
        LogField("what", "What for"),
        LogField("cost", "Amount $", number = true, money = true),
        LogField("category", "Category"),
        LogField("vendor", "Where (store, company)"),
        LogField("notes", "Notes"),
    )),
    /** A scanned receipt: Claude fills these in from the photo; the photo goes to Google Drive. */
    RECEIPT("Receipt", SPEND_TAB, listOf(
        LogField("store", "Store"),
        LogField("category", "Category (Parts, Gas, Car repair, Tools…)"),
        LogField("total", "Total $", number = true, money = true),
        LogField("job", "For job"),
        LogField("items", "Items (one per line)"),
        LogField("notes", "Notes"),
    ));

    companion object {
        /** Quick picks for an expense's category. */
        /** What a scanned receipt is for: the Category column of Gas & Receipts. */
        val RECEIPT_CATEGORIES = listOf("Parts", "Gas", "Car repair", "Tools", "Supplies", "Other")
        val CATEGORIES = listOf("Tools", "Supplies", "Phone", "Insurance", "License / permits", "Truck", "Meals", "Office", "Advertising", "Other")
    }

    /** Gas: any two of total, gallons and price work out the third. */
    fun complete(values: Map<String, String>): Map<String, String> {
        if (this != GAS) return values
        fun num(k: String) = values[k]?.trim()?.replace("$", "")?.replace(",", "")?.toBigDecimalOrNull()
            ?.takeIf { it.signum() > 0 }
        val total = num("total"); val gallons = num("gallons"); val price = num("price")
        val out = values.toMutableMap()
        when {
            total == null && gallons != null && price != null ->
                out["total"] = (gallons * price).setScale(2, RoundingMode.HALF_UP).toPlainString()
            gallons == null && total != null && price != null ->
                out["gallons"] = total.divide(price, 3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            price == null && total != null && gallons != null ->
                out["price"] = total.divide(gallons, 3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
        return out
    }
}

fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
fun dateOf(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
fun timeOf(ms: Long): String = SimpleDateFormat("h:mm a", Locale.US).format(Date(ms))
fun miles(m: Double): String = BigDecimal(m).setScale(1, RoundingMode.HALF_UP).toPlainString()
