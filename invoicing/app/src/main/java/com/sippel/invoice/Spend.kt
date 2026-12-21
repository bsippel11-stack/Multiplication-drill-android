package com.sippel.invoice

import java.math.BigDecimal

/**
 * Keeps a job's expenses from counting the same parts twice: once as the parts search's estimate
 * (added when a priced part goes on the quote) and again from the scanned receipt for them.
 * A receipt counted in a job replaces the estimates it covers; a part priced after its receipt was
 * counted isn't added again.
 */
object Spend {
    /** Receipt values: the job whose expenses its total is in, and what it replaced there. */
    const val COUNTED_IN = "countedIn"
    const val REPLACED = "replaced"

    private val STOP = setOf("the", "and", "for", "with", "inch", "in.", "pack", "each", "item", "items", "total",
        "white", "black", "brass", "chrome", "kit", "set", "per", "pcs", "piece", "pieces", "count")

    fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    /** "The Home Depot #1913" and "Home Depot" are the same store; so are "Lowes" and "Lowe's". */
    fun sameShop(a: String, b: String): Boolean {
        val x = norm(a).removePrefix("the ").replace(" ", "")
        val y = norm(b).removePrefix("the ").replace(" ", "")
        if (x.isEmpty() || y.isEmpty()) return false
        val cx = x.trimEnd { it.isDigit() }
        val cy = y.trimEnd { it.isDigit() }
        return cx.contains(cy) || cy.contains(cx)
    }

    /** Words that tell a product apart: model numbers and longer words. */
    fun words(s: String): Set<String> = norm(s).split(' ').filter { w ->
        w !in STOP && (w.length >= 4 || (w.length >= 3 && w.any { it.isDigit() }))
    }.toSet()

    /** How sure a receipt from [store] listing [items] covers [part]: 2 = names match, 1 = same store only, 0 = no. */
    fun score(part: PartCost, store: String, items: String): Int {
        if (!sameShop(part.shop, store)) return 0
        val shared = words(part.name + " " + part.title) intersect words(items)
        return if (shared.isNotEmpty() || items.isBlank()) 2 else 1
    }

    /** The job's not-yet-covered parts from the receipt's store, best matches first (with their score). */
    fun candidates(job: Job, receipt: LogEntry): List<Pair<PartCost, Int>> =
        job.partCosts.filter { it.receipt.isEmpty() }
            .map { it to score(it, receipt["store"], receipt[Receipts.ITEMS]) }
            .filter { it.second > 0 }.sortedByDescending { it.second }

    fun sum(parts: List<PartCost>): BigDecimal = parts.fold(BigDecimal.ZERO) { s, p -> s + (Invoice.money(p.cost) ?: BigDecimal.ZERO) }

    /** Changes the expenses by [delta] (up or down); text that isn't a number gets "+ $x" / "- $x". */
    fun adjust(old: String, delta: BigDecimal): String {
        if (delta.signum() == 0) return old
        val o = old.trim()
        val n = if (o.isEmpty()) BigDecimal.ZERO else Invoice.money(o)
        if (n != null) return Invoice.plain((n + delta).max(BigDecimal.ZERO))
        return "$o ${if (delta.signum() > 0) "+" else "-"} ${Invoice.dollars(delta.abs())}"
    }

    /**
     * Counts [receipt] in [job]'s expenses: its total goes in, the estimates of [covered] come out
     * (they're marked as covered by it). Returns the job and the receipt, changed.
     */
    fun count(job: Job, receipt: LogEntry, covered: List<PartCost>, now: Long = System.currentTimeMillis()): Pair<Job, LogEntry> {
        val total = Invoice.money(receipt["total"]) ?: BigDecimal.ZERO
        val ids = covered.map { it.id }.toSet()
        val j = job.copy(
            invoice = job.invoice.copy(expenses = adjust(job.invoice.expenses, total - sum(covered))),
            partCosts = job.partCosts.map { if (it.id in ids) it.copy(receipt = receipt.id) else it },
            updated = now)
        val r = receipt.copy(values = receipt.values + (COUNTED_IN to job.id) +
            (REPLACED to covered.joinToString("; ") { "${it.name} ${Invoice.money(it.cost)?.let(Invoice::dollars).orEmpty()}".trim() }),
            updated = now)
        return j to r
    }

    /** Takes [receipt] back out of [job]'s expenses (retagged or deleted): the estimates it covered count again. */
    fun uncount(job: Job, receipt: LogEntry, now: Long = System.currentTimeMillis()): Pair<Job, LogEntry> {
        val covered = job.partCosts.filter { it.receipt == receipt.id }
        val total = if (receipt[COUNTED_IN] == job.id) Invoice.money(receipt["total"]) ?: BigDecimal.ZERO else BigDecimal.ZERO
        val j = job.copy(
            invoice = job.invoice.copy(expenses = adjust(job.invoice.expenses, sum(covered) - total)),
            partCosts = job.partCosts.map { if (it.receipt == receipt.id) it.copy(receipt = "") else it },
            updated = now)
        return j to receipt.copy(values = receipt.values - COUNTED_IN - REPLACED, updated = now)
    }

    /**
     * A part just priced for a job: if one of the job's counted receipts already lists it, its cost is
     * already in the expenses. Returns that receipt, or null.
     */
    fun alreadyPaid(part: PartCost, receipts: List<LogEntry>): LogEntry? = receipts.firstOrNull { r ->
        val items = r[Receipts.ITEMS]
        items.isNotBlank() && sameShop(part.shop, r["store"]) &&
            (words(part.name + " " + part.title) intersect words(items)).isNotEmpty()
    }

    /** Jobs a receipt can go to: open quotes first, then invoices, newest at the top of each. */
    fun receiptChoices(jobs: List<Job>, max: Int = 80): List<Job> {
        fun newest(j: Job) = maxOf(j.created, j.visitAt, j.pdfAt)
        val (quotes, invoices) = jobs.partition { it.invoice.kind == Invoice.KINDS[0] }
        return (quotes.sortedByDescending(::newest) + invoices.sortedByDescending(::newest)).take(max)
    }

    /** "Parts search: Water heater $612.40 ✓ R-ab12cd · Fittings $40.10 (estimate, no receipt yet)" */
    fun summary(job: Job, ref: (String) -> String): String = job.partCosts.joinToString("\n") { p ->
        val c = Invoice.money(p.cost)?.let(Invoice::dollars).orEmpty()
        "• ${p.name} $c${if (p.shop.isNotBlank()) " (${p.shop})" else ""} — " +
            if (p.receipt.isNotEmpty()) "✓ receipt ${ref(p.receipt)} counted instead" else "estimate, no receipt yet"
    }
}
