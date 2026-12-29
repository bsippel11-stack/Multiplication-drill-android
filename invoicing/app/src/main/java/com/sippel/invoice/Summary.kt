package com.sippel.invoice

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId

/**
 * Money, miles and hours for a stretch of time (Expenses › Summary).
 * Revenue: invoices made in the period (quotes don't count). Expenses: each invoice's Expenses, plus
 * gas, car repairs, other expenses and receipts that aren't already counted in a job's Expenses.
 * Hours: trips (a trip runs from leaving until home or the next job, so it's driving plus time on site).
 */
object Summary {

    /** A trip longer than this was left running (forgot to end it): it counts this much. */
    const val MAX_TRIP_HOURS = 12.0

    data class JobLine(val job: Job, val revenue: BigDecimal, val expenses: BigDecimal, val hours: Double, val miles: Double) {
        val profit: BigDecimal get() = revenue - expenses
        fun rate(): BigDecimal? = perHour(revenue, hours)
    }

    data class Report(
        val from: LocalDate, val to: LocalDate,
        val revenue: BigDecimal, val paid: BigDecimal, val invoices: Int,
        val jobExpenses: BigDecimal, val gas: BigDecimal, val repairs: BigDecimal, val other: BigDecimal,
        /** Receipts not already in a job's Expenses, by category. */
        val receipts: Map<String, BigDecimal>,
        /** [trips] counts only invoice-tied trips (the ones the hourly rate is built from); [allTrips] counts errands too, for the mileage average. */
        val miles: Double, val hours: Double, val trips: Int, val allTrips: Int, val longTrips: Int,
        val jobs: List<JobLine>,
    ) {
        val expenses: BigDecimal get() = jobExpenses + gas + repairs + other + receipts.values.fold(BigDecimal.ZERO, BigDecimal::add)
        val profit: BigDecimal get() = revenue - expenses
        val unpaid: BigDecimal get() = revenue - paid
        fun rate(): BigDecimal? = perHour(revenue, hours)
        fun profitRate(): BigDecimal? = perHour(profit, hours)
    }

    fun perHour(money: BigDecimal, hours: Double): BigDecimal? =
        if (hours < 0.05) null else money.divide(BigDecimal.valueOf(hours), 2, RoundingMode.HALF_UP)

    /** Every dollar amount in an Expenses box: "120", "$45.10 + $12" → 57.10. */
    fun amount(s: String): BigDecimal = Invoice.money(s) ?: Regex("""-?\d[\d,]*(\.\d+)?""").findAll(s)
        .mapNotNull { it.value.replace(",", "").toBigDecimalOrNull() }.fold(BigDecimal.ZERO, BigDecimal::add)

    fun hours(t: Trip): Double = if (t.end <= t.start) 0.0 else minOf((t.end - t.start) / 3_600_000.0, MAX_TRIP_HOURS)

    fun build(jobs: List<Job>, trips: List<Trip>, logs: List<LogEntry>, from: LocalDate, to: LocalDate,
              zone: ZoneId = ZoneId.systemDefault()): Report {
        fun dayOf(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        fun inside(d: LocalDate) = !d.isBefore(from) && !d.isAfter(to)
        fun inside(date: String) = runCatching { inside(LocalDate.parse(date.take(10))) }.getOrDefault(false)
        val done = trips.filter { it.end > 0 }
        val invoices = jobs.filter { it.invoice.kind == Invoice.KINDS[1] && it.pdfAt > 0 && inside(dayOf(it.pdfAt)) }
        val periodTrips = done.filter { inside(dayOf(it.start)) }
        // The hourly rate counts only trips tied to an invoice/quote (jobId set) — not errands (parts runs,
        // etc.), which don't belong to a job. Miles below still count every trip, since errands burn gas too.
        val billableTrips = periodTrips.filter { it.jobId.isNotBlank() }
        fun sum(kind: LogKind, key: String, also: (LogEntry) -> Boolean = { true }) =
            logs.filter { it.kind == kind.name && inside(it.date) && also(it) }.map { amount(it[key]) }.fold(BigDecimal.ZERO, BigDecimal::add)
        val receipts = logs.filter { it.kind == LogKind.RECEIPT.name && inside(it.date) && it[Spend.COUNTED_IN].isEmpty() }
            .groupBy { Sync.category(it) }.mapValues { (_, l) -> l.map { amount(it["total"]) }.fold(BigDecimal.ZERO, BigDecimal::add) }
            .filterValues { it.signum() != 0 }
        val lines = invoices.map { j ->
            val mine = done.filter { it.jobId == j.id }
            JobLine(j, j.invoice.totalValue(), amount(j.invoice.expenses), mine.sumOf(::hours), mine.sumOf { it.miles })
        }.sortedByDescending { it.job.pdfAt }
        return Report(from, to,
            revenue = lines.fold(BigDecimal.ZERO) { s, l -> s + l.revenue },
            paid = invoices.filter { it.invoice.paid }.fold(BigDecimal.ZERO) { s, j -> s + j.invoice.totalValue() },
            invoices = invoices.size,
            jobExpenses = lines.fold(BigDecimal.ZERO) { s, l -> s + l.expenses },
            gas = sum(LogKind.GAS, "total"), repairs = sum(LogKind.REPAIR, "cost"), other = sum(LogKind.OTHER, "cost"),
            receipts = receipts,
            miles = periodTrips.sumOf { it.miles }, hours = billableTrips.sumOf(::hours),
            trips = billableTrips.size, allTrips = periodTrips.size,
            longTrips = billableTrips.count { (it.end - it.start) / 3_600_000.0 > MAX_TRIP_HOURS },
            jobs = lines)
    }

    /** The periods offered: label → first and last day. */
    fun periods(today: LocalDate): List<Triple<String, LocalDate, LocalDate>> {
        val week = today.minusDays((today.dayOfWeek.value - 1).toLong())
        val month = today.withDayOfMonth(1)
        val year = today.withDayOfYear(1)
        return listOf(
            Triple("This week", week, today),
            Triple("Last week", week.minusWeeks(1), week.minusDays(1)),
            Triple("This month", month, today),
            Triple("Last month", month.minusMonths(1), month.minusDays(1)),
            Triple("This year", year, today),
            Triple("Last year", year.minusYears(1), year.minusDays(1)),
            Triple("All time", LocalDate.of(2000, 1, 1), today),
        )
    }

    fun hoursText(h: Double): String {
        val m = Math.round(h * 60)
        return "${m / 60}h ${"%02d".format(m % 60)}m"
    }
}
