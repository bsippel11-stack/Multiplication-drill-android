package com.sippel.invoice

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/**
 * Products priced for a quote that isn't made yet ("Add anything else"), kept until "Quote now".
 * Saved on the phone, so they survive the app being closed in between.
 */
object Quoting {
    data class Line(val description: String, val amount: String, val cost: String, val detail: String = "",
                    /** Set when it has to be shipped. */
                    val order: Order? = null,
                    /** Its parts, store and cost each (for matching receipts later). */
                    val parts: List<PartCost> = emptyList())

    private const val PREFS = "quoting"

    fun lines(c: Context): List<Line> {
        val a = runCatching { JSONArray(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lines", "[]")) }
            .getOrDefault(JSONArray())
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Line(it.optString("d"), it.optString("a"), it.optString("c"), it.optString("n"), it.optJSONObject("o")?.let(Order::fromJson),
                it.optJSONArray("p")?.let(::partCosts).orEmpty())
        }
    }

    private fun write(c: Context, lines: List<Line>) {
        val a = JSONArray()
        lines.forEach {
            a.put(JSONObject().put("d", it.description).put("a", it.amount).put("c", it.cost).put("n", it.detail)
                .apply { it.order?.let { o -> put("o", o.toJson()) } }
                .put("p", JSONArray(it.parts.map(PartCost::toJson))))
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("lines", a.toString()).apply()
    }

    fun add(c: Context, line: Line) = write(c, lines(c) + line)
    fun drop(c: Context, index: Int) = write(c, lines(c).filterIndexed { i, _ -> i != index })
    fun clear(c: Context) = write(c, emptyList())

    fun orders(lines: List<Line>): List<Order> = lines.mapNotNull { it.order }

    fun partCosts(lines: List<Line>): List<PartCost> = lines.flatMap { it.parts }

    fun partCosts(a: JSONArray): List<PartCost> = (0 until a.length()).mapNotNull { runCatching { PartCost.fromJson(a.getJSONObject(it)) }.getOrNull() }

    fun total(lines: List<Line>): BigDecimal = lines.fold(BigDecimal.ZERO) { s, l -> s + (Invoice.money(l.amount) ?: BigDecimal.ZERO) }

    /** The quote: one line per product, the costs (parts with tax) added up as expenses, details in the notes. */
    fun invoice(lines: List<Line>): Invoice {
        val items = lines.map { Item(it.description, it.amount) }
        val padded = items + List((Invoice.MIN_ITEMS - items.size).coerceAtLeast(0)) { Item() }
        val cost = lines.fold(BigDecimal.ZERO) { s, l -> s + (Invoice.money(l.cost) ?: BigDecimal.ZERO) }
        return Invoice(kind = Invoice.KINDS[0], items = padded, expenses = Invoice.plain(cost),
            notes = lines.map { it.detail }.filter { it.isNotBlank() }.joinToString("\n"))
    }
}
