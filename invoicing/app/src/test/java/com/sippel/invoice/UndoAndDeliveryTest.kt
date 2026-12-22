package com.sippel.invoice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class UndoAndDeliveryTest {
    private fun temp() = File.createTempFile("data", ".json").also { it.delete() }

    @Test fun pickWhichDeletedThingsComeBack() {
        val f = temp()
        val s = Store.at(f)
        val a = s.create(Job(invoice = Invoice(name = "Ann")))
        val b = s.create(Job(invoice = Invoice(name = "Bob")))
        s.put(a.copy(pdfAt = 1, uploaded = 5, updated = 5))
        val gas = LogEntry(kind = LogKind.GAS.name, values = mapOf("total" to "40.00"), uploaded = 9, updated = 9)
        s.put(gas)
        s.deleteJob(a.id, now = 0); s.deleteJob(b.id, now = 0); s.deleteLog(gas.id, now = 0)
        assertEquals(3, Store.at(f).trash().size)
        assertTrue(s.jobs().isEmpty())
        // Within the hour nothing is taken out of the sheet.
        assertTrue(s.deleted(now = 59 * 60_000L).isEmpty())

        // Bring back only Ann's.
        s.restore(s.trash().filter { it.id == a.id })
        assertEquals(listOf("Ann"), Store.at(f).jobs().map { it.invoice.name })
        assertEquals(5L, s.job(a.id)!!.uploaded) // still in the sheet: no re-upload
        assertEquals(2, s.trash().size)
        assertTrue(s.trash().any { it.describe().startsWith("Gas") && it.describe().contains("$40.00") })

        // After the hour only the gas row is deleted from the sheet (Bob was never uploaded).
        val due = s.deleted(now = 61 * 60_000L)
        assertEquals(listOf(SPEND_TAB to gas.id), due)
        s.clearDeleted(due)
        assertTrue(s.deleted(now = 61 * 60_000L).isEmpty())
        // Brought back after its row was taken out: it goes up again.
        s.restore(s.trash().filter { it.id == gas.id })
        assertEquals(0L, s.log(gas.id)!!.uploaded)
        assertEquals(1, s.pending().count { it.id == gas.id })
        f.delete()
    }

    @Test fun ordersComeAlongAndBlockTheVisit() {
        val o1 = Order(product = "Water heater", expected = "2026-12-28")
        val o2 = Order(product = "Valve", expected = "2027-01-03", status = Order.DELIVERED)
        val j = Job(orders = listOf(o1, o2))
        assertEquals("2026-12-28", j.partsBy())
        val back = Job.fromJson(JSONObject(j.toJson().toString()))
        assertEquals(j.orders, back.orders)
        val line = Quoting.Line("Water heater", "1200", "900", order = o1)
        assertEquals(listOf(o1), Quoting.orders(listOf(line, Quoting.Line("Labor", "100", ""))))
    }

    @Test fun emailNewsEarlyAndDelayed() {
        val f = temp()
        val s = Store.at(f)
        val early = Order(product = "Water heater", expected = "2026-12-28")
        val late = Order(product = "Toilet", expected = "2026-12-22")
        val quiet = Order(product = "Faucet", expected = "2026-12-24")
        val j = s.create(Job(invoice = Invoice(name = "Ann Lee", phone = "815-555-1212"), orders = listOf(early, late, quiet)))
        val ups = Deliveries.parse("""Here: {"updates":[
            {"order":"${early.id}","email":"m1","status":"delivered","expected":"","reason":""},
            {"order":"${late.id}","email":"m2","status":"shipped","expected":"2026-12-30","reason":"weather in Memphis"},
            {"order":"${quiet.id}","email":"m3","status":"shipped","expected":"2026-12-24","reason":""},
            {"order":"not-ours","email":"m4","status":"delivered","expected":"","reason":""}]}""",
            setOf(early.id, late.id, quiet.id))
        assertEquals(3, ups.size)
        val news = Deliveries.apply(s, ups, LocalDate.parse("2026-12-20"))
        assertEquals(listOf(Deliveries.Kind.EARLY, Deliveries.Kind.DELAYED), news.map { it.kind })
        val after = s.job(j.id)!!
        assertEquals(Order.DELIVERED, after.orders[0].status)
        assertEquals(Order.DELAYED, after.orders[1].status)
        assertEquals("2026-12-30", after.orders[1].expected)
        assertEquals(Order.SHIPPED, after.orders[2].status)
        assertEquals("2026-12-30", after.partsBy())
        val text = Deliveries.offerText("Ann", Deliveries.delayIntro(news[1]), listOf(2_000_000_000_000L, 1_990_000_000_000L))
        assertTrue(text, text.contains("delayed (weather in Memphis)") && text.contains("1. ") && text.contains("2. "))
        f.delete()
    }

    @Test fun claudeGetsOrdersAndEmails() {
        var sent: JSONObject? = null
        val o = Order(product = "Rheem 50 gal", store = "Ferguson", expected = "2026-12-28")
        PartFinderTest.Fake { raw ->
            sent = JSONObject(raw)
            200 to JSONObject().put("id", "msg_1").put("type", "message").put("role", "assistant").put("model", "claude-haiku-5-5")
                .put("content", org.json.JSONArray().put(JSONObject().put("type", "text")
                    .put("text", """{"updates":[{"order":"${o.id}","email":"e1","status":"delayed","expected":"2027-01-02","reason":"carrier delay"}]}""")))
                .put("stop_reason", "end_turn").put("stop_sequence", JSONObject.NULL)
                .put("usage", JSONObject().put("input_tokens", 900).put("output_tokens", 60)).toString()
        }.use { server ->
            val u = Deliveries.match("sk-ant-test", PartFinder.HAIKU, listOf(o),
                listOf(Deliveries.Email("e1", "2026-12-20", "Ferguson <x@y>", "Your order is delayed", "Carrier delay. New date Jan 2.")),
                LocalDate.parse("2026-12-20"), server.url)
            assertEquals(listOf(Deliveries.Update(o.id, Order.DELAYED, "2027-01-02", "carrier delay", "e1")), u)
            val msg = sent!!.getJSONArray("messages").getJSONObject(0).toString()
            assertTrue(msg.contains("Rheem 50 gal") && msg.contains("Your order is delayed"))
        }
    }

    @Test fun quotesAreUpcomingNotPast() {
        val today = 1_000_000_000L
        val q = Invoice.KINDS[0]; val inv = Invoice.KINDS[1]
        val soon = Job(id = "soon", invoice = Invoice(kind = inv), visitAt = today + 3600_000)
        val later = Job(id = "later", invoice = Invoice(kind = q), visitAt = today + 86_400_000)
        val quoteNoVisit = Job(id = "qnv", invoice = Invoice(kind = q), created = today - 5)
        val oldInvoice = Job(id = "old", invoice = Invoice(kind = inv), visitAt = today - 86_400_000)
        val plainInvoice = Job(id = "plain", invoice = Invoice(kind = inv), created = today - 5)
        val up = MainActivity.upcomingJobs(listOf(oldInvoice, quoteNoVisit, later, plainInvoice, soon), today)
        // "soon" is an invoice: it's in Jobs, not Upcoming.
        assertEquals(listOf("later", "qnv"), up.map { it.id })
    }
}
