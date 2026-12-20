package com.sippel.invoice

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URLEncoder

/** One line of work and its price, as typed (prices stay text so half-typed values survive). */
data class Item(val description: String = "", val amount: String = "")

/**
 * Everything the web form at sippelplumbing.com/invoicing-tool/ sends to topdf.php.
 * The field names in [fields] must match the web form exactly: the PHP reads them.
 */
data class Invoice(
    val kind: String = KINDS[1],
    val name: String = "",
    val phone: String = "",
    val street: String = "",
    val city: String = "",
    val state: String = "",
    val zip: String = "",
    val job: String = "",
    val payment: String = PAYMENTS[0],
    val items: List<Item> = List(ITEMS) { Item() },
    /** Blank means "use the sum of the items". */
    val total: String = "",
    val expenses: String = "",
    val mileage: String = "",
) {
    /** The total the items add up to, keeping cents (the web page dropped them). */
    fun itemsTotal(): BigDecimal =
        items.mapNotNull { money(it.amount) }.fold(BigDecimal.ZERO, BigDecimal::add)

    fun totalToSend(): String = money(total)?.let(::plain) ?: plain(itemsTotal())

    /** The fields the web form marks required, by the label shown in the app. */
    fun missing(): List<String> = listOf(
        "Name" to name, "Phone" to phone, "Street" to street,
        "City" to city, "State" to state, "Zip code" to zip,
    ).filter { it.second.isBlank() }.map { it.first }

    fun fields(): List<Pair<String, String>> = buildList {
        add("quote" to kind)
        add("Name" to name.trim())
        add("Phone" to phone.trim())
        add("Street" to street.trim())
        add("City" to city.trim())
        add("State" to state.trim())
        add("ZipCode" to zip.trim())
        add("JobDescription" to job.trim())
        add("paym" to payment)
        items.forEachIndexed { i, it -> add("DD${i + 1}" to it.description.trim()) }
        items.forEachIndexed { i, it -> add("DD${i + 1}A" to (money(it.amount)?.let(::plain) ?: "")) }
        add("Amount" to totalToSend())
        add("Expenses" to expenses.trim())
        add("Mileage" to mileage.trim())
    }

    fun formBody(): String = fields().joinToString("&") { (k, v) ->
        URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("kind", kind).put("name", name).put("phone", phone).put("street", street)
        .put("city", city).put("state", state).put("zip", zip).put("job", job)
        .put("payment", payment).put("total", total).put("expenses", expenses)
        .put("mileage", mileage)
        .put("items", JSONArray(items.map { JSONObject().put("d", it.description).put("a", it.amount) }))

    companion object {
        val KINDS = listOf("Quote", "Invoice")
        val PAYMENTS = listOf("Check", "Credit", "Cash")
        const val ITEMS = 4

        fun fromJson(o: JSONObject): Invoice {
            val arr = o.optJSONArray("items") ?: JSONArray()
            val items = List(ITEMS) { i ->
                arr.optJSONObject(i)?.let { Item(it.optString("d"), it.optString("a")) } ?: Item()
            }
            return Invoice(
                kind = o.optString("kind", KINDS[1]).takeIf { it in KINDS } ?: KINDS[1],
                name = o.optString("name"), phone = o.optString("phone"),
                street = o.optString("street"), city = o.optString("city"),
                state = o.optString("state"), zip = o.optString("zip"),
                job = o.optString("job"),
                payment = o.optString("payment").takeIf { it in PAYMENTS } ?: PAYMENTS[0],
                items = items, total = o.optString("total"),
                expenses = o.optString("expenses"), mileage = o.optString("mileage"),
            )
        }

        /** "$1,234.5" → 1234.50; blank or nonsense → null. */
        fun money(s: String): BigDecimal? {
            val t = s.trim().replace("$", "").replace(",", "")
            if (t.isEmpty()) return null
            return t.toBigDecimalOrNull()?.setScale(2, RoundingMode.HALF_UP)
        }

        /** 120.00 → "120", 99.50 → "99.50". */
        fun plain(d: BigDecimal): String {
            val v = d.setScale(2, RoundingMode.HALF_UP)
            return if (v.remainder(BigDecimal.ONE).signum() == 0) v.toBigInteger().toString() else v.toPlainString()
        }
    }
}
