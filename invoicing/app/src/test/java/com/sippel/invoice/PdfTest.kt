package com.sippel.invoice

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws sample invoices to PNGs in build/pdf-preview, to compare with the website's PDFs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PdfTest {

    private val tim = Invoice(
        kind = "Invoice", name = "Tim Sughroue", street = "431 Mahogany Drive",
        city = "Algonquin", state = "Illinois", zip = "60102",
        items = listOf(Item("Sump Pump", "1609"), Item("Expansion Tank", "250"), Item(), Item()),
    )

    @Test fun likeTheExample() = render("example", tim)

    @Test fun paidWithQuantityAndNotes() = render("paid-qty", tim.copy(
        paid = true,
        items = listOf(Item("Toilet install", "450"), Item("Toilet install", "350"), Item("Wax rings and supply lines", "38.50"),
            Item("Sink repair", "125"), Item("Garbage disposal", "289.99")),
        notes = "Replaced both upstairs toilets. Supply lines replaced with braided stainless.\nThank you for your business!",
    ))

    @Test fun quote() = render("quote", tim.copy(kind = "Quote"))

    private fun render(name: String, inv: Invoice) {
        val c = RuntimeEnvironment.getApplication()
        val logo = BitmapFactory.decodeResource(c.resources, R.drawable.logo)
        val scale = 2f
        val bmp = Bitmap.createBitmap((Pdf.WIDTH * scale).toInt(), (Pdf.HEIGHT * scale).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(scale, scale)
        Pdf.draw(canvas, inv, "01072026-01", java.util.GregorianCalendar(2026, 0, 7).timeInMillis, "Brett Sippel", "890 Broadway Ave, Village of Lakewood, IL 60014", logo)
        val dir = File("build/pdf-preview").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertEquals(1224, bmp.width)
    }
}

/** Standard items remember their last price, and a separate one for a second of the same. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PricesTest {
    @Test fun remembersLastPrices() {
        val s = Settings(RuntimeEnvironment.getApplication())
        assertEquals("", s.lastPrice("Toilet install"))
        s.rememberPrices(listOf(Item("Toilet install", "450"), Item("toilet install", "350"), Item("Custom thing", "10")))
        assertEquals("450", s.lastPrice("Toilet install"))
        assertEquals("350", s.lastPrice("Toilet install", 2))
        assertEquals("", s.lastPrice("Custom thing"))
        s.rememberPrices(listOf(Item("Toilet install", "475.50")))
        assertEquals("475.50", s.lastPrice("Toilet install"))
        assertEquals("350", s.lastPrice("Toilet install", 2))
        assertEquals("120", s.apply { rememberPrices(listOf(Item("Sink repair", "120"))) }.lastPrice("Sink repair", 2))
    }

    @Test fun flatRatePriceBook() {
        val s = Settings(RuntimeEnvironment.getApplication())
        assertEquals("", s.flatRate("Water heater (tank)"))
        s.setFlatRate("Water heater (tank)", "$650.00")
        assertEquals("650", s.flatRate("Water heater (tank)"))        // stored plain, case-insensitive
        assertEquals("650", s.flatRate("water heater (tank)"))
        s.setFlatRate("Water heater (tank)", "")                      // blank clears it
        assertEquals("", s.flatRate("Water heater (tank)"))
        s.setFlatRate("Toilet install", "0")                         // zero clears it too
        assertEquals("", s.flatRate("Toilet install"))
    }
}
