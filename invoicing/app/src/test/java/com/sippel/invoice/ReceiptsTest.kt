package com.sippel.invoice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReceiptsTest {
    private fun receipt(vararg v: Pair<String, String>, date: String = "2026-12-18") =
        LogEntry(id = "r1", kind = LogKind.RECEIPT.name, date = date, values = mapOf(*v))

    @Test fun readsClaudesAnswer() {
        val r = ReceiptReader.parse("""{"store": "Home Depot", "date": "2026-12-18", "total": "$1,045.62",
            "items": ["Rheem 50 gal gas water heater 1 @ 899.00", " ", "SharkBite 3/4 coupling 2 @ 12.98 = 25.96"], "note": ""}""")!!
        assertEquals("Home Depot", r.store)
        assertEquals("1045.62", r.total)
        assertEquals("2026-12-18", r.date)
        assertEquals(2, r.items.size)
        assertEquals("", ReceiptReader.parse("""{"store": "Menards", "date": "12/18", "total": "n/a", "items": []}""")!!.date)
        assertNull(ReceiptReader.parse("can't read it"))
    }

    @Test fun searchByProductAmountStoreOrJob() {
        val r = receipt("store" to "Home Depot", "total" to "1045.62", "job" to "Invoice #12182026-01 Tim Sughroue",
            Receipts.ITEMS to "Rheem 50 gal gas water heater 1 @ 899.00\nSharkBite 3/4 coupling 2 @ 12.98 = 25.96")
        assertTrue(Receipts.matches(r, ""))
        assertTrue(Receipts.matches(r, "sharkbite"))
        assertTrue(Receipts.matches(r, "rheem water heater"))
        assertTrue(Receipts.matches(r, "$1,045.62"))
        assertTrue(Receipts.matches(r, "1045"))          // whole dollars
        assertTrue(Receipts.matches(r, "12.98"))         // a price on the receipt
        assertTrue(Receipts.matches(r, "sughroue"))
        assertTrue(Receipts.matches(r, "2026-12"))
        assertFalse(Receipts.matches(r, "menards"))
        assertFalse(Receipts.matches(r, "1046"))
    }

    @Test fun photoGoesUpOnceThenIsLinked() {
        Sync.encode = { java.util.Base64.getEncoder().encodeToString(it) }
        val f = File.createTempFile("receipt", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)); deleteOnExit() }
        val r = receipt("store" to "Menards", "total" to "45.99", Receipts.PHOTO to "content://x", Receipts.JOB_ID to "j")
        val row = Sync.payload(listOf(r), emptyList(), receipt = { f }) { null }.getJSONArray("rows").getJSONObject(0)
        assertEquals(SPEND_TAB, row.getString("tab"))
        assertEquals("AQID", row.getString("image"))
        assertTrue(row.getString("imageName").startsWith("2026-12-18 Menards \$45.99 R-"))
        val v: JSONObject = row.getJSONObject("values")
        assertEquals(45.99, v.getDouble("Total"), 0.0)
        assertFalse("hidden values aren't columns", v.has("photo") || v.has("jobId"))
        val linked = receipt("store" to "Menards", Receipts.LINK to "https://drive.google.com/file/d/abc")
        val row2 = Sync.payload(listOf(linked), emptyList(), receipt = { f }) { null }.getJSONArray("rows").getJSONObject(0)
        assertFalse(row2.has("image"))
        assertEquals("https://drive.google.com/file/d/abc", row2.getJSONObject("values").getString("Photo"))
    }

    /** The real SDK against a stand-in server: the photo goes as an image block and the answer is read. */
    @Test fun claudeReadsThePhoto() {
        var sent: JSONObject? = null
        PartFinderTest.Fake { raw ->
            sent = JSONObject(raw)
            200 to JSONObject().put("id", "msg_1").put("type", "message").put("role", "assistant").put("model", "claude-haiku-5-5")
                .put("content", org.json.JSONArray().put(JSONObject().put("type", "text")
                    .put("text", """{"store": "Ace Hardware", "date": "2026-12-19", "total": "18.47", "items": ["Teflon tape 2 @ 3.49"]}""")))
                .put("stop_reason", "end_turn").put("stop_sequence", JSONObject.NULL)
                .put("usage", JSONObject().put("input_tokens", 1500).put("output_tokens", 60)).toString()
        }.use { server ->
            val r = ReceiptReader.read("sk-ant-test", PartFinder.HAIKU, byteArrayOf(9, 9, 9), server.url)
            assertEquals("Ace Hardware", r.store)
            assertEquals("18.47", r.total)
            val content = sent!!.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
            val image = content.getJSONObject(0)
            assertEquals("image", image.getString("type"))
            assertEquals("image/jpeg", image.getJSONObject("source").getString("media_type"))
            assertEquals("CQkJ", image.getJSONObject("source").getString("data"))
        }
    }
}
