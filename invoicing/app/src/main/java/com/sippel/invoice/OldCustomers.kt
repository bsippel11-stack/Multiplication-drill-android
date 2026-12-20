package com.sippel.invoice

import org.json.JSONObject

/** A customer brought in from the old Google Sheet tracker (tab "Old customers"). */
data class Customer(
    val name: String,
    val phone: String = "",
    val street: String = "",
    val city: String = "",
    val state: String = "",
    val zip: String = "",
    val lat: Double = 0.0,
    val lon: Double = 0.0,
) {
    val key get() = name.trim().lowercase()

    fun invoice() = Invoice(name = name, phone = phone, street = street, city = city, state = state, zip = zip)

    fun toJson(): JSONObject = JSONObject().put("name", name).put("phone", phone).put("street", street)
        .put("city", city).put("state", state).put("zip", zip).put("lat", lat).put("lon", lon)

    companion object {
        private fun nameKey(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").trim().replace(Regex("\\s+"), " ")
        private fun phoneKey(s: String) = s.filter { it.isDigit() }.takeLast(10).takeIf { it.length == 10 }

        /**
         * One entry per customer across all the old tabs: the same name (ignoring capitals,
         * punctuation and spacing) or the same phone number is the same person. Their details
         * are merged: the row with the most filled in first, blanks filled from the others.
         */
        fun dedupe(list: List<Customer>): List<Customer> {
            val groups = mutableListOf<MutableList<Customer>>()
            val byName = HashMap<String, MutableList<Customer>>()
            val byPhone = HashMap<String, MutableList<Customer>>()
            for (c in list) {
                val nk = nameKey(c.name)
                val pk = phoneKey(c.phone)
                val g = byName[nk] ?: pk?.let { byPhone[it] } ?: mutableListOf<Customer>().also { groups += it }
                g += c
                byName[nk] = g
                if (pk != null) byPhone.putIfAbsent(pk, g)
            }
            return groups.map { g ->
                val sorted = g.sortedByDescending { listOf(it.phone, it.street, it.city, it.state, it.zip).count(String::isNotBlank) }
                val best = sorted.first()
                fun pick(f: (Customer) -> String) = sorted.map(f).firstOrNull { it.isNotBlank() }.orEmpty()
                // Keep the address parts together: city/state/zip from the row whose street is used.
                val home = sorted.firstOrNull { it.street.isNotBlank() } ?: best
                best.copy(
                    name = sorted.maxBy { it.name.length }.name,
                    phone = pick { it.phone },
                    street = home.street,
                    city = home.city.ifBlank { pick { it.city } },
                    state = home.state.ifBlank { pick { it.state } },
                    zip = home.zip.ifBlank { pick { it.zip } },
                    lat = sorted.firstOrNull { it.lat != 0.0 }?.lat ?: 0.0,
                    lon = sorted.firstOrNull { it.lat != 0.0 }?.lon ?: 0.0,
                )
            }
        }

        fun fromJson(o: JSONObject) = Customer(o.optString("name"), o.optString("phone"), o.optString("street"),
            o.optString("city"), o.optString("state"), o.optString("zip"), o.optDouble("lat", 0.0), o.optDouble("lon", 0.0))

        /**
         * One row of the old sheet (column name → value) as a customer, whatever the columns are
         * called: Name / Customer / First + Last, Phone / Cell, Street / Address, City, State, Zip.
         */
        fun fromRow(row: Map<String, String>): Customer? {
            val cells = row.mapKeys { it.key.trim().lowercase() }.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
            fun find(vararg patterns: String, not: List<String> = emptyList()): String = cells.entries.firstOrNull { (k, _) ->
                patterns.any { Regex(it).containsMatchIn(k) } && not.none { k.contains(it) }
            }?.value.orEmpty()
            val first = find("^first", "first name")
            val last = find("^last", "last name")
            var name = find("^name$", "^customer$", "customer name", "^client", "^full name", "^name\\b",
                not = listOf("first", "last", "business", "file", "pdf"))
            if (name.isEmpty()) name = listOf(first, last).filter { it.isNotEmpty() }.joinToString(" ")
            if (name.isEmpty()) name = find("customer", not = listOf("phone", "email", "address", "id", "number"))
            if (name.isEmpty()) return null
            // A repeated header row or a total line, not a customer.
            if (name.trim().lowercase() in setOf("name", "customer", "customer name", "client", "total", "totals")) return null
            val phone = find("phone", "cell", "mobile", "^tel")
            var street = find("street", "^address$", "address 1", "address line", "^address",
                not = listOf("email", "city", "zip", "state"))
            var city = find("^city", "town", not = listOf("state", "zip"))
            var state = find("^state", not = listOf("city", "zip"))
            var zip = find("zip", "postal", not = listOf("city", "state"))
            // "City, State, Zip" in one column, or the whole address in one.
            val combined = find("city, state", "city state")
            if (combined.isNotEmpty() && city.isEmpty()) {
                TextParse.address("1 X St, $combined")?.let { city = it.city; state = it.state.ifEmpty { state }; zip = it.zip.ifEmpty { zip } }
            }
            if (street.contains(',') && city.isEmpty()) {
                TextParse.address(street)?.let { street = it.street; city = it.city; state = it.state.ifEmpty { state }; zip = it.zip.ifEmpty { zip } }
            }
            // Sheets turn zip codes and phone numbers into numbers ("60102.0").
            zip = zip.removeSuffix(".0")
            val tidyPhone = phone.removeSuffix(".0").let(TextParse::formatPhone)
            return Customer(name.split(Regex("\\s+")).joinToString(" ") { w ->
                if (w == w.uppercase() || w == w.lowercase()) w.lowercase().replaceFirstChar { it.uppercase() } else w
            }, tidyPhone, street, city, state, zip)
        }
    }
}
