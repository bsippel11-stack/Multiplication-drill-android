package com.sippel.invoice

import java.math.BigDecimal

/**
 * Customers for search: every job and every imported old customer, grouped into one person by
 * the same name (ignoring capitals and punctuation) or the same phone number.
 */
object Customers {

    data class Profile(
        /** Stable handle: the newest job's id, or "old:" + the old customer's name. */
        val key: String,
        val name: String,
        val phone: String,
        val street: String,
        val city: String,
        val state: String,
        val zip: String,
        /** Newest first. */
        val jobs: List<Job>,
        val old: Customer?,
        val lat: Double = 0.0,
        val lon: Double = 0.0,
        /** Every name used on their jobs (e.g. a spouse, or a new owner at the same house). */
        val names: List<String> = emptyList(),
    ) {
        val keys: Set<String> get() = jobs.map { it.id }.toSet() + listOfNotNull(old?.let { "old:" + it.name })
        fun address() = listOf(street, listOf(city, listOf(state, zip).filter { it.isNotBlank() }.joinToString(" "))
            .filter { it.isNotBlank() }.joinToString(", ")).filter { it.isNotBlank() }.joinToString(", ")
        fun invoice() = Invoice(name = name, phone = phone, street = street, city = city, state = state, zip = zip)

        private val invoices get() = jobs.filter { it.invoice.kind != Invoice.KINDS[0] }
        /** Invoices made (PDF) or paid. */
        val billed: BigDecimal get() = invoices.filter { it.pdfAt > 0 || it.invoice.paid }.sumOf { it.invoice.totalValue() }
        val paid: BigDecimal get() = invoices.filter { it.invoice.paid }.sumOf { it.invoice.totalValue() }
        val owed: BigDecimal get() = invoices.filter { it.pdfAt > 0 && !it.invoice.paid }.sumOf { it.invoice.totalValue() }
        val openQuotes: List<Job> get() = jobs.filter { it.invoice.kind == Invoice.KINDS[0] }
        val lastSeen: Long get() = jobs.maxOfOrNull { maxOf(it.created, it.visitAt) } ?: 0
    }

    fun nameKey(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").trim().replace(Regex("\\s+"), " ")
    private val WORDS = mapOf("street" to "st", "avenue" to "ave", "av" to "ave", "road" to "rd", "drive" to "dr", "lane" to "ln",
        "court" to "ct", "circle" to "cir", "boulevard" to "blvd", "place" to "pl", "parkway" to "pkwy", "terrace" to "ter",
        "highway" to "hwy", "trail" to "trl", "north" to "n", "south" to "s", "east" to "e", "west" to "w")

    /** "431 Mahogany Drive" and "431 mahogany dr." are the same house. Needs a house number. */
    fun addressKey(street: String): String? {
        val w = street.lowercase().replace(Regex("[^a-z0-9 ]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }.map { WORDS[it] ?: it }
        return w.takeIf { it.size >= 2 && it[0].any(Char::isDigit) }?.joinToString(" ")
    }

    fun phoneKey(s: String) = s.filter { it.isDigit() }.let { if (it.length == 11 && it.startsWith("1")) it.substring(1) else it }.takeIf { it.length == 10 }

    fun profiles(jobs: List<Job>, olds: List<Customer>): List<Profile> {
        // Union-find over jobs and old customers, joined by name and by phone.
        val items: List<Any> = jobs.filter { it.invoice.name.isNotBlank() || phoneKey(it.invoice.phone) != null || addressKey(it.invoice.street) != null } + olds
        val parent = IntArray(items.size) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        fun union(a: Int, b: Int) { parent[find(a)] = find(b) }
        val byKey = HashMap<String, Int>()
        items.forEachIndexed { i, it ->
            val (name, phone, street) = when (it) {
                is Job -> Triple(it.invoice.name, it.invoice.phone, it.invoice.street)
                is Customer -> Triple(it.name, it.phone, it.street)
                else -> Triple("", "", "")
            }
            // The same person: same name, same phone, or same house.
            listOfNotNull(nameKey(name).takeIf { k -> k.isNotEmpty() }?.let { k -> "n:$k" }, phoneKey(phone)?.let { k -> "p:$k" },
                addressKey(street)?.let { k -> "a:$k" })
                .forEach { k -> byKey[k]?.let { j -> union(i, j) } ?: byKey.put(k, i) }
        }
        return items.indices.groupBy(::find).values.map { group ->
            val js = group.mapNotNull { items[it] as? Job }.sortedByDescending { maxOf(it.created, it.visitAt) }
            val old = group.mapNotNull { items[it] as? Customer }.firstOrNull()
            fun pick(f: (Invoice) -> String, o: (Customer) -> String) =
                js.map { f(it.invoice).trim() }.firstOrNull { it.isNotEmpty() } ?: old?.let(o)?.trim().orEmpty()
            // The address as a group: the newest job's that has a street.
            val addr = js.firstOrNull { it.invoice.street.isNotBlank() }?.invoice
            val placed = js.firstOrNull { it.lat != 0.0 }
            Profile(
                key = js.firstOrNull()?.id ?: ("old:" + old!!.name),
                name = pick({ it.name }, { it.name }),
                phone = pick({ it.phone }, { it.phone }),
                street = addr?.street?.trim() ?: old?.street.orEmpty(),
                city = addr?.city?.trim() ?: old?.city.orEmpty(),
                state = addr?.state?.trim() ?: old?.state.orEmpty(),
                zip = addr?.zip?.trim() ?: old?.zip.orEmpty(),
                jobs = js, old = old,
                lat = placed?.lat ?: old?.lat ?: 0.0, lon = placed?.lon ?: old?.lon ?: 0.0,
                names = (js.map { it.invoice.name.trim() } + listOfNotNull(old?.name?.trim())).filter { it.isNotEmpty() }
                    .distinctBy { nameKey(it) },
            )
        }
    }

    /**
     * Matches name, phone (any way it's written), street/city, a job number, the work or the
     * notes. Every word must match something. Most recent customers first.
     */
    fun search(all: List<Profile>, query: String): List<Profile> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        val list = if (words.isEmpty()) all else all.filter { p ->
            val text = buildString {
                append(p.name).append(' ').append(p.names.joinToString(" ")).append(' ').append(p.address()).append(' ').append(p.phone).append(' ')
                append(p.phone.filter { it.isDigit() }).append(' ')
                p.jobs.forEach { j ->
                    append(j.number).append(' ').append(j.shownNumber()).append(' ').append(j.invoice.notes).append(' ')
                    j.invoice.combinedLines().forEach { append(it.first).append(' ') }
                    append(j.invoice.street).append(' ').append(j.invoice.phone.filter { it.isDigit() }).append(' ')
                }
            }.lowercase()
            words.all { w -> text.contains(w) || (w.any { it.isDigit() } && w.filter { it.isDigit() }.let { d -> d.length >= 3 && text.contains(d) }) }
        }
        return list.sortedWith(compareByDescending<Profile> { it.lastSeen }.thenBy { it.name.lowercase() })
    }

    fun find(all: List<Profile>, key: String): Profile? = all.firstOrNull { it.key == key } ?: all.firstOrNull { key in it.keys }
}
