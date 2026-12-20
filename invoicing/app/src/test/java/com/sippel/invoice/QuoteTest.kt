package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteTest {

    @Test fun understandsPlainRequests() {
        val w = Parts.understand("find the cheapest kohler toilet at home depot")
        assertEquals("kohler toilet", w.name)
        assertEquals(Parts.Shop.HOME_DEPOT, w.shop)
        assertTrue(w.cheapest)
        val f = Parts.understand("Zoeller M53 from Ferguson")
        assertEquals("Zoeller M53", f.name)
        assertEquals(Parts.Shop.FERGUSON, f.shop)
        assertFalse(f.cheapest)
        val n = Parts.understand("1/2 in. SharkBite coupling")
        assertEquals("1/2 in. SharkBite coupling", n.name)
        assertNull(n.shop)
        assertTrue(Parts.Shop.HOME_DEPOT.searchUrl("kohler toilet", cheapest = true).endsWith("?sortby=price&sortorder=asc"))
    }

    @Test fun markupOnRoundedUpCost() {
        // $1,156.67 with tax → $1,157, + 25% → $1,446.25 → $1,447.
        assertEquals(1157L to 1447L, Parts.sellPrice(1156.67, Parts.parseMarkup("25%")))
        assertEquals(1157L to 1407L, Parts.sellPrice(1156.67, Parts.parseMarkup("$250")))
        assertEquals(1157L to 1157L, Parts.sellPrice(1156.67, null))
        assertEquals(1000L to 1000L, Parts.sellPrice(1000.0, null))
        assertEquals("25%", Parts.parseMarkup("25")!!.toString())
        assertEquals("$150", Parts.parseMarkup("$150")!!.toString())
        assertNull(Parts.parseMarkup("lots"))
    }

    @Test fun quoteNumbersHaveAQ() {
        val q = Job(number = "12202026-01", invoice = Invoice(kind = "Quote", name = "Tim Sughroue"))
        assertEquals("Q12202026-01", q.shownNumber())
        assertEquals("#Q12202026-01 Tim Sughroue", q.title())
        assertEquals("12202026-01", q.copy(invoice = q.invoice.copy(kind = "Invoice")).shownNumber())
        val back = Job.fromJson(q.copy(visitAt = 123L, eventId = 9L).toJson())
        assertEquals(123L, back.visitAt)
        assertEquals(9L, back.eventId)
    }

    @Test fun calendarEventText() {
        val j = Job(number = "12202026-01", invoice = Invoice(kind = "Quote", name = "Tim Sughroue", phone = "847-555-0100",
            street = "431 Mahogany Drive", city = "Algonquin", state = "IL", zip = "60102",
            items = listOf(Item("Water heater", "1447"), Item(), Item(), Item())))
        assertEquals("🔧 Q12202026-01 · Water heater · Tim Sughroue 🔧", JobCalendar.title(j))
        val d = JobCalendar.description(j)
        assertTrue(d, d.startsWith("Quote #Q12202026-01"))
        assertTrue(d, "431 Mahogany Drive" in d && "847-555-0100" in d && "Total: $1447.00" in d)
    }
}
