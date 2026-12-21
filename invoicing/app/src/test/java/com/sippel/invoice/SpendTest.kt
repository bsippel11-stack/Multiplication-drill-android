package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpendTest {
    private val heater = PartCost(id = "p1", name = "Water heater", title = "Rheem Performance 40 Gal. Tall 6 Year 40,000 BTU Natural Gas",
        shop = "Home Depot", cost = "612.40")
    private val coupling = PartCost(id = "p2", name = "2 × SharkBite coupling", title = "SharkBite 1/2 in. Push-to-Connect Brass Coupling",
        shop = "Ferguson", cost = "21.50")
    private val job = Job(id = "j1", invoice = Invoice(kind = "Quote", expenses = "633.90"), partCosts = listOf(heater, coupling))

    private fun receipt(store: String, total: String, items: String = "") = LogEntry(id = "r1", kind = "RECEIPT",
        values = mapOf("store" to store, "total" to total, Receipts.ITEMS to items, Receipts.JOB_ID to "j1"))

    @Test fun storesMatchLoosely() {
        assertTrue(Spend.sameShop("Home Depot", "THE HOME DEPOT #1913"))
        assertTrue(Spend.sameShop("Lowe's", "LOWES"))
        assertFalse(Spend.sameShop("Ferguson", "Home Depot"))
        assertFalse(Spend.sameShop("", "Home Depot"))
    }

    @Test fun receiptReplacesTheEstimateItCovers() {
        val r = receipt("Ferguson Plumbing Supply", "23.12", "SHARKBITE 1/2 CPLG 2 @ 10.78")
        val c = Spend.candidates(job, r)
        assertEquals(listOf("p2"), c.map { it.first.id })
        assertEquals(2, c[0].second)
        val (j, rec) = Spend.count(job, r, c.map { it.first })
        // 633.90 - 21.50 estimate + 23.12 real = 635.52
        assertEquals("635.52", j.invoice.expenses)
        assertEquals("r1", j.partCosts.first { it.id == "p2" }.receipt)
        assertEquals("j1", rec[Spend.COUNTED_IN])
        // Nothing left to match: counting again can't double up.
        assertTrue(Spend.candidates(j, rec).isEmpty())
        // Taken back out (retagged or deleted): the estimate counts again.
        val (back, r2) = Spend.uncount(j, rec)
        assertEquals("633.90".toBigDecimal(), Invoice.money(back.invoice.expenses))
        assertEquals("", back.partCosts.first { it.id == "p2" }.receipt)
        assertEquals("", r2[Spend.COUNTED_IN])
    }

    @Test fun receiptForOtherThingsAddsOnTop() {
        val r = receipt("Menards", "15")
        assertTrue(Spend.candidates(job, r).isEmpty())
        assertEquals("648.90", Spend.count(job, r, emptyList()).first.invoice.expenses)
    }

    @Test fun partPricedAfterItsReceiptIsNotAddedAgain() {
        val counted = receipt("The Home Depot", "650", "RHEEM 40G NG TALL PERF 599.00").let { it.copy(values = it.values + (Spend.COUNTED_IN to "j1")) }
        assertNotNull(Spend.alreadyPaid(heater, listOf(counted)))
        assertNull(Spend.alreadyPaid(coupling, listOf(counted)))
    }

    @Test fun textExpensesStillAdjust() {
        assertEquals("parts + $5.00", Spend.adjust("parts", "5".toBigDecimal()))
        assertEquals("parts - $5.00", Spend.adjust("parts", "-5".toBigDecimal()))
        assertEquals("10", Spend.adjust("", "10".toBigDecimal()))
    }

    @Test fun receiptJobListHasOpenQuotesFirstNewestOnTop() {
        val q1 = Job(id = "q1", created = 1, invoice = Invoice(kind = "Quote"))
        val q2 = Job(id = "q2", created = 5, invoice = Invoice(kind = "Quote"))
        val i1 = Job(id = "i1", created = 9, invoice = Invoice(kind = "Invoice"))
        val i2 = Job(id = "i2", created = 3, invoice = Invoice(kind = "Invoice"))
        assertEquals(listOf("q2", "q1", "i1", "i2"), Spend.receiptChoices(listOf(q1, i1, q2, i2)).map { it.id })
    }

    @Test fun receiptCategories() {
        assertEquals("Car repair", ReceiptReader.category("auto service"))
        assertEquals("Gas", ReceiptReader.category("FUEL"))
        assertEquals("Tools", ReceiptReader.category("tools"))
        assertEquals("", ReceiptReader.category(""))
        val read = ReceiptReader.parse("""{"store":"Shell","total":"52.10","items":[],"category":"Gas","gallons":"15.2"}""")!!
        assertEquals("Gas", read.category); assertEquals("15.2", read.gallons)
        val gas = LogEntry(kind = "RECEIPT", values = mapOf("store" to "Shell", "total" to "52.10", "category" to "Gas", "gallons" to "15.2"))
        val v = Sync.spendValues(gas)
        assertEquals("Gas", v.getString("Category")); assertEquals(15.2, v.getDouble("Gallons"), 0.0)
        // No category read yet: a receipt tagged to a job is parts.
        assertEquals("Parts", Sync.category(LogEntry(kind = "RECEIPT", values = mapOf(Receipts.JOB_ID to "j1"))))
    }
}
