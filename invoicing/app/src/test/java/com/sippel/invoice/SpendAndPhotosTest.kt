package com.sippel.invoice

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpendAndPhotosTest {

    @Test fun receiptRowAndPhotoNameMatch() {
        val r = LogEntry(id = "ab12cd34ef", kind = "RECEIPT", date = "2026-12-21",
            values = mapOf("store" to "Home Depot", "total" to "45.6", "job" to "#12212026-01", "items" to "PEX 1/2\"",
                Receipts.PHOTO to "content://x", Receipts.LINK to "https://drive.google.com/file/d/1234567890123456789012345678/view"))
        val o = Sync.payload(listOf(r), emptyList()) { null }.getJSONArray("rows").getJSONObject(0)
        assertEquals(SPEND_TAB, o.getString("tab"))
        val v = o.getJSONObject("values")
        assertEquals("Receipt", v.getString("Category"))
        assertEquals("Home Depot", v.getString("Store"))
        assertEquals("R-ab12cd", v.getString("Ref"))
        assertEquals("2026-12-21 Home Depot $45.60 R-ab12cd.jpg", v.getString("Photo file"))
        // Already in Drive: it's renamed to match, not sent again.
        assertEquals(v.getString("Photo file"), o.getString("imageName"))
        assertTrue(o.getString("renameLink").startsWith("https://drive"))
        assertFalse(o.has("image"))
    }

    @Test fun gasAndReceiptsShareColumns() {
        val gas = LogEntry(kind = "GAS", values = mapOf("total" to "50", "station" to "Shell", "gallons" to "15"))
        val rec = LogEntry(kind = "RECEIPT", values = mapOf("store" to "Ferguson", "total" to "12"))
        assertEquals(Sync.spendValues(gas).keys().asSequence().toList(), Sync.spendValues(rec).keys().asSequence().toList())
        assertEquals("", Sync.spendValues(gas).getString("Photo file"))
    }

    @Test fun oldGasAndReceiptRowsMoveToTheNewTab() {
        val f = File.createTempFile("store", ".json")
        val gas = LogEntry(id = "g1", kind = "GAS", values = mapOf("total" to "40"), updated = 5, uploaded = 6)
        val rec = LogEntry(id = "r1", kind = "RECEIPT", values = mapOf("total" to "9"), updated = 5, uploaded = 6)
        val fix = LogEntry(id = "x1", kind = "REPAIR", values = mapOf("cost" to "9"), updated = 5, uploaded = 6)
        f.writeText(JSONObject().put("logs", JSONArray(listOf(gas, rec, fix).map { it.toJson() })).toString())
        val s = Store.at(f)
        assertEquals(setOf("Gas" to "g1", "Receipts" to "r1"), s.deleted().toSet())
        assertEquals(setOf("g1", "r1"), s.pending().map { it.id }.toSet())
        // Only once.
        s.clearDeleted(s.deleted())
        assertTrue(Store.at(f).deleted().isEmpty())
        f.delete()
    }

    @Test fun jobPhotosGoByAddressThenJob() {
        val j = Job(number = "12212026-01", invoice = Invoice(name = "Jane Smith", street = "123 Main St", city = "Crystal Lake"))
        assertEquals("123 Main St, Crystal Lake/#${j.shownNumber()} Jane Smith", JobPhotos.place(j))
        val none = Job(number = "12212026-02", invoice = Invoice(name = "Bob"))
        assertEquals("No address", JobPhotos.addressFolder(none))
    }

    @Test fun blankNewQuoteIsNotKept() {
        val start = Invoice(kind = "Quote", phone = "(815) 555-0100")
        val j = Job(invoice = start)
        assertTrue(j.untouched(start))
        // The form saves blank item rows and spaces: still nothing typed.
        assertTrue(j.copy(invoice = start.copy(items = listOf(Item(), Item()), name = " ")).untouched(start))
        assertFalse(j.copy(invoice = start.copy(name = "Ann")).untouched(start))
        assertFalse(j.copy(invoice = start.copy(items = listOf(Item("Snake drain", "")))).untouched(start))
        assertFalse(j.copy(visitAt = 5).untouched(start))
        assertFalse(j.untouched(start, photos = 1))
        assertFalse(j.copy(invoice = start.copy(kind = "Invoice")).untouched(start))
    }
}
