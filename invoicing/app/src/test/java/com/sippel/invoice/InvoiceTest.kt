package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.URLDecoder
import kotlin.concurrent.thread

class InvoiceTest {

    private val sample = Invoice(
        kind = "Invoice", name = "Jane Doe", phone = "815-555-0100", street = "12 Main St",
        city = "Marengo", state = "IL", zip = "60152", job = "Replace water heater & valve",
        payment = "Credit",
        items = listOf(Item("Water heater", "1,250.50"), Item("Labor", "$300"), Item(), Item("Permit", "45.25")),
        expenses = "Parts run", mileage = "12.4",
    )

    @Test fun sendsTheWebFormsFieldNames() {
        val names = sample.fields().map { it.first }
        assertEquals(
            listOf("quote", "Name", "Phone", "Street", "City", "State", "ZipCode", "JobDescription", "paym",
                "DD1", "DD2", "DD3", "DD4", "DD1A", "DD2A", "DD3A", "DD4A", "Amount", "Expenses", "Mileage"),
            names,
        )
    }

    @Test fun totalKeepsCents() {
        val f = sample.fields().toMap()
        assertEquals("1595.75", f["Amount"])
        assertEquals("1250.50", f["DD1A"])
        assertEquals("300", f["DD2A"])
        assertEquals("", f["DD3A"])
    }

    @Test fun typedTotalWins() {
        assertEquals("1500", sample.copy(total = "1500.00").fields().toMap()["Amount"])
        assertEquals("1595.75", sample.copy(total = "abc").fields().toMap()["Amount"])
    }

    @Test fun formBodyIsEncoded() {
        val body = sample.formBody()
        assertTrue(body.contains("JobDescription=Replace+water+heater+%26+valve"))
        val decoded = body.split("&").associate {
            val (k, v) = it.split("=", limit = 2); k to URLDecoder.decode(v, "UTF-8")
        }
        assertEquals("Jane Doe", decoded["Name"])
        assertEquals("Credit", decoded["paym"])
    }

    @Test fun requiredFields() {
        assertEquals(emptyList<String>(), sample.missing())
        assertEquals(listOf("Phone", "Zip code"), sample.copy(phone = " ", zip = "").missing())
    }

    @Test fun draftRoundTrip() {
        assertEquals(sample, Invoice.fromJson(sample.toJson()))
    }

    @Test fun geoapifyAddress() {
        val json = """{"results":[{"housenumber":"12","street":"Main Street","city":"Marengo",
            "state":"Illinois","state_code":"IL","postcode":"60152"}]}"""
        assertEquals(Geo.Address("12 Main Street", "Marengo", "IL", "60152"), Geo.parseAddress(json))
        assertNull(Geo.parseAddress("""{"results":[]}"""))
    }

    @Test fun geoapifyMiles() {
        assertEquals("12.4", Geo.parseMiles("""{"features":[{"properties":{"distance":12.37,"distance_units":"miles"}}]}"""))
        // Without units=imperial Geoapify answers in meters (what the web page's typo caused).
        assertEquals("10.0", Geo.parseMiles("""{"features":[{"properties":{"distance":16093.44,"distance_units":"meters"}}]}"""))
        assertNull(Geo.parseMiles("""{"features":[]}"""))
        assertTrue(Geo.routeUrl(1.0, 2.0).contains("&units=imperial&"))
    }

    @Test fun postsToServerAndSpotsPdf() {
        var received = ""
        val pdf = "%PDF-1.4 fake".toByteArray()
        serve("application/octet-stream", "attachment; filename=\"Invoice_Jane.pdf\"", pdf) { received = it }.use { s ->
            val reply = Server.postForm("http://127.0.0.1:${s.localPort}/topdf.php", sample.formBody())
            assertTrue(reply.isPdf)
            assertEquals("Invoice_Jane.pdf", reply.suggestedName())
            assertTrue(received.startsWith("POST /topdf.php"))
            assertTrue(received.contains("Name=Jane+Doe"))
        }
    }

    @Test fun htmlReplyIsNotPdf() {
        serve("text/html", "", "<html><body><p>Error: bad zip</p><script>x()</script></body></html>".toByteArray()) {}.use { s ->
            val reply = Server.postForm("http://127.0.0.1:${s.localPort}/topdf.php", "a=b")
            assertFalse(reply.isPdf)
            assertEquals("Error: bad zip", reply.text())
        }
    }

    @Test fun findsLinkedPdf() {
        val r = Reply(200, "text/html", "", "<a href='pdfs/Inv 1.pdf'>Download</a>".toByteArray())
        assertEquals("https://sippelplumbing.com/pdfs/Inv%201.pdf", r.pdfLink(Server.TOPDF))
        assertNull(Reply(200, "text/html", "", "<p>hi</p>".toByteArray()).pdfLink(Server.TOPDF))
    }

    @Test fun fileNameIsSafe() {
        assertEquals("Invoice - Jane Doe - 2026-12-20.pdf", Server.fileName(sample, "2026-12-20"))
        assertEquals("Quote - AB - 2026-12-20.pdf", Server.fileName(sample.copy(kind = "Quote", name = "A/B?"), "2026-12-20"))
    }

    /** A one-request HTTP server; hands the raw request to [seen]. */
    private fun serve(type: String, disposition: String, body: ByteArray, seen: (String) -> Unit): ServerSocket {
        val ss = ServerSocket(0)
        thread(isDaemon = true) {
            ss.accept().use { sock ->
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
                seen(head.toString() + "\n" + String(chars, 0, read))
                val out = sock.getOutputStream()
                val headers = buildString {
                    append("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n")
                    if (disposition.isNotEmpty()) append("Content-Disposition: $disposition\r\n")
                    append("\r\n")
                }
                out.write(headers.toByteArray()); out.write(body); out.flush()
            }
        }
        return ss
    }
}
