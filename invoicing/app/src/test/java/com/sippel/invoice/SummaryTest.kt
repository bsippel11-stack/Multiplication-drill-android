package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SummaryTest {
    private val zone = ZoneId.of("America/Chicago")
    private fun at(day: String, hour: Int) = LocalDate.parse(day).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    @Test fun moneyHoursAndRate() {
        val inv = Job(id = "a", invoice = Invoice(kind = "Invoice", items = listOf(Item("Water heater", "1500")), expenses = "650", paid = true),
            pdfAt = at("2026-12-10", 15))
        val inv2 = Job(id = "b", invoice = Invoice(kind = "Invoice", items = listOf(Item("Drain", "300")), expenses = "$20 + $5.50"),
            pdfAt = at("2026-12-12", 12))
        val quote = Job(id = "q", invoice = Invoice(kind = "Quote", items = listOf(Item("Toilet", "900"))), pdfAt = at("2026-12-11", 9))
        val lastMonth = Job(id = "old", invoice = Invoice(kind = "Invoice", items = listOf(Item("x", "999"))), pdfAt = at("2026-11-20", 9))
        val trips = listOf(
            Trip(jobId = "a", start = at("2026-12-10", 8), end = at("2026-12-10", 13), miles = 22.0),   // 5 h
            Trip(jobId = "b", start = at("2026-12-12", 9), end = at("2026-12-12", 11), miles = 8.0),    // 2 h
            Trip(label = "Errand", start = at("2026-12-13", 7), end = at("2026-12-14", 7), miles = 5.0), // left running: 12 h
            Trip(jobId = "old", start = at("2026-11-20", 7), end = at("2026-11-20", 9), miles = 3.0),
        )
        val logs = listOf(
            LogEntry(kind = "GAS", date = "2026-12-05", values = mapOf("total" to "60")),
            LogEntry(kind = "RECEIPT", date = "2026-12-06", values = mapOf("total" to "120", "category" to "Tools")),
            // Already in job a's expenses: not counted again.
            LogEntry(kind = "RECEIPT", date = "2026-12-09", values = mapOf("total" to "650", Spend.COUNTED_IN to "a", Receipts.JOB_ID to "a")),
        )
        val r = Summary.build(listOf(inv, inv2, quote, lastMonth), trips, logs, LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-31"), zone)
        assertEquals(2, r.invoices)
        assertEquals("1800.00", r.revenue.toPlainString())
        assertEquals("300.00", r.unpaid.toPlainString())
        assertEquals("675.50", r.jobExpenses.toPlainString())
        assertEquals(mapOf("Tools" to "120.00".toBigDecimal()), r.receipts)
        assertEquals("855.50", r.expenses.toPlainString())       // 675.50 + 60 gas + 120 tools
        assertEquals("944.50", r.profit.toPlainString())
        assertEquals(19.0, r.hours, 0.001)                        // 5 + 2 + 12 (capped)
        assertEquals(1, r.longTrips)
        assertEquals(35.0, r.miles, 0.001)
        assertEquals("94.74", r.rate()!!.toPlainString())        // 1800 / 19
        assertEquals("300.00", r.jobs.first { it.job.id == "a" }.rate()!!.toPlainString()) // 1500 / 5 h
        assertNull(Summary.perHour(r.revenue, 0.0))
        assertEquals("5h 30m", Summary.hoursText(5.5))
    }
}
