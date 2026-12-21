package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.net.ServerSocket
import kotlin.concurrent.thread

class ModelTest {

    private val sample = Invoice(
        kind = "Invoice", name = "Tim Sughroue", phone = "847-555-0100", street = "431 Mahogany Drive",
        city = "Algonquin", state = "Illinois", zip = "60102",
        items = listOf(Item("Sump Pump", "1609"), Item("Expansion Tank", "$250"), Item(), Item()),
    )

    @Test fun totalKeepsCents() {
        assertEquals(BigDecimal("1859.00"), sample.totalValue())
        val cents = sample.copy(items = listOf(Item("A", "1,250.50"), Item("B", "45.25")))
        assertEquals("$1295.75", Invoice.dollars(cents.totalValue()))
        assertEquals(BigDecimal("1500.00"), sample.copy(total = "1500").totalValue())
        assertEquals(BigDecimal("1859.00"), sample.copy(total = "abc").totalValue())
    }

    @Test fun sameItemTwiceIsOneLineWithQuantity() {
        val inv = sample.copy(items = listOf(Item("Toilet install", "450"), Item("Wax ring", ""),
            Item("toilet install ", "350"), Item()))
        assertEquals(listOf("Toilet install (Qty 2)" to BigDecimal("800.00"), "Wax ring" to null), inv.combinedLines())
        assertEquals(BigDecimal("800.00"), inv.totalValue())
    }

    @Test fun cityLine() {
        assertEquals("Algonquin, Illinois 60102", sample.cityLine())
        assertEquals("431 Mahogany Drive, Algonquin, Illinois 60102", sample.fullAddress())
    }

    @Test fun required() {
        assertEquals(emptyList<String>(), sample.missing())
        assertEquals(listOf("Customer name", "At least one line of work"),
            sample.copy(name = " ", items = List(4) { Item() }).missing())
    }

    @Test fun jsonRoundTrip() {
        val j = Job(invoice = sample.copy(paid = true, notes = "Line 1\nLine 2"), pdfAt = 5, pdfName = "x.pdf", lat = 42.1, lon = -88.3)
        assertEquals(j, Job.fromJson(j.toJson()))
        val t = Trip(jobId = j.id, label = "Tim", miles = 23.4, end = 9)
        assertEquals(t, Trip.fromJson(t.toJson()))
        val l = LogEntry(kind = "GAS", values = mapOf("total" to "52.10"))
        assertEquals(l, LogEntry.fromJson(l.toJson()))
    }

    @Test fun gasWorksOutTheThirdNumber() {
        assertEquals("50.00", LogKind.GAS.complete(mapOf("gallons" to "16", "price" to "3.125"))["total"])
        assertEquals("16", LogKind.GAS.complete(mapOf("total" to "$50", "price" to "3.125"))["gallons"])
        assertEquals("3.125", LogKind.GAS.complete(mapOf("total" to "50", "gallons" to "16"))["price"])
    }

    @Test fun fileNameLikeTheWebsite() {
        val at = java.util.GregorianCalendar(2026, 0, 7).timeInMillis
        assertEquals("01.07.26_Tim_Sughroue_Invoice_01072026-01.pdf", Pdf.fileName(sample, at, "01072026-01"))
        assertEquals("01.07.26_Customer_Quote.pdf", Pdf.fileName(sample.copy(name = "", kind = "Quote"), at, ""))
    }

    @Test fun storeKeepsDataAndKnowsWhatToUpload() {
        val f = File.createTempFile("data", ".json")
        f.delete()
        val s = Store.at(f)
        val job = Job(invoice = sample)
        s.put(job)
        assertTrue(s.pending().isEmpty()) // no PDF yet: nothing for the sheet
        s.put(job.copy(pdfAt = 1, updated = 10))
        val trip = Trip(jobId = job.id, label = "Tim", miles = 12.34, end = 5)
        s.put(trip)
        assertEquals("12.3", s.job(job.id)!!.invoice.mileage)
        s.put(Trip(jobId = job.id, label = "Tim", miles = 1.0, end = 6))
        assertEquals("13.3", s.job(job.id)!!.invoice.mileage)
        assertEquals(3, Store.at(f).pending().size)

        val sent = s.pending().associate { it.id to it.updated }
        s.markUploaded(sent, mapOf(job.id to "https://drive/x"))
        assertTrue(s.pending().isEmpty())
        assertEquals("https://drive/x", Store.at(f).job(job.id)!!.driveLink)

        s.deleteTrip(trip.id, now = 1_000_000)
        assertEquals("1.0", s.job(job.id)!!.invoice.mileage)
        // Held for an hour, so Undo can bring it back as it was.
        assertTrue(Store.at(f).deleted(now = 1_000_000 + 30 * 60_000L).isEmpty())
        assertEquals(listOf("Trips" to trip.id), Store.at(f).deleted(now = 1_000_000 + 61 * 60_000L))
        f.delete()
    }

    @Test fun invoiceNumbersByDay() {
        val f = File.createTempFile("data", ".json").also { it.delete() }
        val s = Store.at(f)
        val dec20 = java.util.GregorianCalendar(2026, 11, 20, 9, 0).timeInMillis
        val jan7 = java.util.GregorianCalendar(2027, 0, 7, 9, 0).timeInMillis
        assertEquals("12202026-01", s.create(Job(created = dec20, invoice = sample)).number)
        assertEquals("12202026-02", s.create(Job(created = dec20 + 3600_000)).number)
        assertEquals("01072027-01", s.create(Job(created = jan7)).number)
        assertEquals("12202026-03", Store.at(f).create(Job(created = dec20 + 7200_000)).number)
        assertEquals("#12202026-01 Tim Sughroue", s.jobs().first { it.number == "12202026-01" }.title())
        // Jobs saved before day numbers (or with the old #1001 numbers) get them, in order.
        val old = File.createTempFile("old", ".json")
        val a = Job(created = dec20, invoice = sample); val b = Job(created = dec20 + 60_000)
        old.writeText(org.json.JSONObject().put("jobs", org.json.JSONArray(listOf(
            b.toJson().put("number", 1002), a.toJson().remove("number").let { a.toJson().put("number", "") }))).toString())
        val migrated = Store.at(old)
        assertEquals("12202026-01", migrated.job(a.id)!!.number)
        assertEquals("12202026-02", migrated.job(b.id)!!.number)
        f.delete(); old.delete()
    }

    @Test fun typedMileageStaysPut() {
        val f = File.createTempFile("data", ".json").also { it.delete() }
        val s = Store.at(f)
        val job = Job(invoice = sample.copy(mileage = "40"), milesFromTrips = false)
        s.put(job)
        s.put(Trip(jobId = job.id, miles = 12.0, end = 5))
        assertEquals("40", s.job(job.id)!!.invoice.mileage)
        f.delete()
    }

    @Test fun sheetPayload() {
        Sync.encode = { java.util.Base64.getEncoder().encodeToString(it) }
        val pdf = File.createTempFile("pdf", ".pdf").apply { writeBytes("%PDF".toByteArray()) }
        val job = Job(number = "12202026-07", invoice = sample.copy(paid = true, mileage = "12.5",
            items = listOf(Item("Toilet install", "450"), Item("Toilet install", "350"))), pdfAt = 1, pdfName = "a.pdf")
        val gas = LogEntry(kind = "GAS", date = "2026-12-01", values = mapOf("total" to "52.10", "gallons" to "15", "station" to "Shell"))
        val o = Sync.payload(listOf(job, gas, Trip(label = "Errand", miles = 3.14159, end = 1)), listOf("Gas" to "old")) { pdf }
        val rows = o.getJSONArray("rows")
        val inv = rows.getJSONObject(0)
        assertEquals("Invoices", inv.getString("tab"))
        assertEquals("JVBERg==", inv.getString("pdf"))
        val v = inv.getJSONObject("values")
        assertEquals("Toilet install (Qty 2)  $800.00", v.getString("Work"))
        assertEquals(800.0, v.getDouble("Total"), 0.0)
        assertEquals(12.5, v.getDouble("Miles"), 0.0)
        assertEquals("Yes", v.getString("Paid in full"))
        assertEquals("'12202026-07", v.getString("Number"))
        val g = rows.getJSONObject(1)
        assertEquals(SPEND_TAB, g.getString("tab"))
        assertEquals("Gas", g.getJSONObject("values").getString("Category"))
        assertEquals(52.1, g.getJSONObject("values").getDouble("Total"), 0.0)
        assertEquals("Shell", g.getJSONObject("values").getString("Store"))
        assertEquals("2026-12-01", g.getJSONObject("values").getString("Date"))
        assertEquals(3.1, rows.getJSONObject(2).getJSONObject("values").getDouble("Miles"), 0.0)
        assertEquals("old", o.getJSONArray("delete").getJSONObject(0).getString("id"))
        pdf.delete()
    }

    @Test fun netFollowsScriptRedirectAsGet() {
        val first = ServerSocket(0)
        val second = ServerSocket(0)
        var firstReq = ""
        var secondReq = ""
        thread(isDaemon = true) {
            first.accept().use { s ->
                firstReq = readRequest(s)
                s.getOutputStream().write(("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${second.localPort}/echo?x=1\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
            }
        }
        thread(isDaemon = true) {
            second.accept().use { s ->
                secondReq = readRequest(s)
                val body = """{"ok":true}"""
                s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\n" +
                    "Connection: close\r\n\r\n$body").toByteArray())
            }
        }
        val r = Net.post("http://127.0.0.1:${first.localPort}/exec", """{"rows":[]}""".toByteArray(), "application/json")
        assertEquals("""{"ok":true}""", r.text())
        assertTrue(firstReq.startsWith("POST /exec"))
        assertTrue(firstReq.endsWith("""{"rows":[]}"""))
        assertTrue(secondReq.startsWith("GET /echo?x=1"))
        first.close(); second.close()
    }

    private fun readRequest(sock: java.net.Socket): String {
        val input = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val head = StringBuilder()
        var length = 0
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            head.append(line).append("\n")
            if (line.lowercase().startsWith("content-length:")) length = line.substringAfter(':').trim().toInt()
        }
        val chars = CharArray(length)
        var read = 0
        while (read < length) { val n = input.read(chars, read, length - read); if (n < 0) break; read += n }
        return head.toString() + "\n" + String(chars, 0, read)
    }

    @Test fun geoapifyAddress() {
        val json = """{"results":[{"housenumber":"12","street":"Main Street","city":"Marengo",
            "state":"Illinois","state_code":"IL","postcode":"60152"}]}"""
        assertEquals(Geo.Address("12 Main Street", "Marengo", "IL", "60152"), Geo.parseAddress(json))
        assertNull(Geo.parseAddress("""{"results":[]}"""))
        assertEquals(42.2, Geo.parseAddress("""{"results":[{"street":"Main St","lat":42.2,"lon":-88.3}]}""")!!.lat, 0.0)
        assertFalse(Geo.reverseUrl(1.0, 2.0).contains(" "))
    }
}
