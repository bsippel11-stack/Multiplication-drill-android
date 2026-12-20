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
        assertTrue(d, d.endsWith("[job:${j.id}]"))
    }

    @Test fun conflictsWarnButIncludeAppAndCalendar() {
        val nine = 1_800_000_000_000L
        val hour = 3_600_000L
        val a = Job(id = "a", number = "1", invoice = Invoice(name = "Smith"), visitAt = nine)
        val b = Job(id = "b", number = "2", invoice = Invoice(name = "Jones"), visitAt = nine + 2 * hour, eventId = 7)
        val me = Job(id = "me", visitAt = nine)
        // 9:30 for an hour overlaps Smith (9-10) but not Jones (11-12).
        val c = JobCalendar.conflicts(listOf(a, b, me), "me", nine + hour / 2, 60, emptyList())
        assertEquals(listOf("#1 Smith"), c.map { it.title })
        // A calendar event, and Jones's visit already in the calendar isn't listed twice.
        val cal = listOf(JobCalendar.Busy(nine + 2 * hour, nine + 3 * hour, "Jones visit", "Brachaett", 7),
            JobCalendar.Busy(nine + 2 * hour, nine + 3 * hour, "Dentist", "Personal", 9))
        val d = JobCalendar.conflicts(listOf(a, b, me), "me", nine + 2 * hour, 60, cal)
        assertEquals(listOf("Jones visit", "Dentist"), d.map { it.title })
    }

    @Test fun customerInviteIsPlain() {
        val visit = 1_800_000_000_000L // 2027-01-15 08:00 UTC
        val j = Job(id = "abc", number = "01152027-01", visitAt = visit, invoice = Invoice(kind = Invoice.KINDS[0],
            name = "Smith", street = "1 Main St", city = "Crystal Lake", state = "IL", zip = "60014",
            items = listOf(Item("Water heater", "1500"), Item("Service call", "89"))))
        val ics = JobCalendar.invite(j, 90, "Sippel Plumbing", now = visit)
        assert(ics.contains("DTSTART:20270115T080000Z")) { ics }
        assert(ics.contains("DTEND:20270115T093000Z")) { ics }
        assert(ics.contains("SUMMARY:Sippel Plumbing visit\r\n")) { ics }
        assert(ics.contains("LOCATION:1 Main St\\, Crystal Lake")) { ics }
        assert(ics.contains("visit for Water heater.\\nQuote #Q01152027-01")) { ics }
        assert(!ics.contains("1500") && !ics.contains("[job:")) { ics }
    }

    @Test fun severalProductsMakeOneQuote() {
        val inv = Quoting.invoice(listOf(
            Quoting.Line("Water heater", "2400", "1157.25", "Rheem 50 gal gas"),
            Quoting.Line("Sump pump", "650", "312.40", "Zoeller M53"),
            Quoting.Line("Kohler toilet", "420", "229.00")))
        assertEquals(Invoice.KINDS[0], inv.kind)
        assertEquals(listOf("Water heater", "Sump pump", "Kohler toilet", ""), inv.items.map { it.description })
        assertEquals("1698.65", inv.expenses)
        assertEquals("Rheem 50 gal gas\nZoeller M53", inv.notes)
        assertEquals("3470", Invoice.plain(Quoting.total(listOf(Quoting.Line("a", "2400", "0"), Quoting.Line("b", "1070", "0")))))
    }
}
