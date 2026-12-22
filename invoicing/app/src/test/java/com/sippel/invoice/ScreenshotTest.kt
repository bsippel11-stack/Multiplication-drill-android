package com.sippel.invoice

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.ScrollView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws the screens with sample data to build/screenshots (whole scrolling page). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xhdpi")
class ScreenshotTest {

    @Test fun screens() {
        val app = RuntimeEnvironment.getApplication()
        val store = Store.get(app)
        val job = Job(invoice = Invoice(name = "Tim Sughroue", phone = "847-555-0100", street = "431 Mahogany Drive",
            city = "Algonquin", state = "IL", zip = "60102", mileage = "23.4", paid = true,
            items = listOf(Item("Toilet install", "450"), Item("Toilet install", "350"), Item(), Item())), pdfAt = 1, pdfName = "x.pdf",
            visitAt = System.currentTimeMillis() + 86_400_000L,
            orders = listOf(Order(product = "Rheem 50 gal gas water heater", store = "Ferguson", url = "https://ferguson.com/x",
                expected = java.time.LocalDate.now().plusDays(4).toString(), status = Order.DELAYED,
                news = "Delayed: weather in Memphis · now Thu Dec 24"),
                Order(product = "Toilet flange", store = "Amazon", status = Order.DELIVERED, news = "Delivered Sun Dec 20")))
        store.put(job)
        store.put(Job(invoice = Invoice(name = "Mary Jones", street = "12 Main St", city = "Cary")))
        store.put(Trip(jobId = job.id, label = "Tim Sughroue", address = "431 Mahogany Drive", miles = 23.4, end = System.currentTimeMillis()))
        store.put(LogEntry(kind = "GAS", values = mapOf("total" to "52.10", "gallons" to "15.2", "station" to "Shell")))
        store.put(LogEntry(kind = "REPAIR", values = mapOf("what" to "Front brakes", "cost" to "389.00", "shop" to "Midas")))
        store.put(LogEntry(id = "gone1", kind = "GAS", values = mapOf("total" to "61.20", "station" to "Mobil"), uploaded = 5, updated = 5))
        store.deleteLog("gone1")
        store.put(LogEntry(kind = "OTHER", values = mapOf("what" to "Milwaukee PEX expander", "cost" to "429.00", "category" to "Tools", "vendor" to "Home Depot")))

        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val a = c.get()
        fun call(name: String, vararg args: Any?) = MainActivity::class.java.declaredMethods
            .first { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(a, *args)
        shoot(a, "home")
        call("jobScreen", job.id); shoot(a, "job")
        call("trashScreen"); shoot(a, "trash")
        call("customersScreen"); shoot(a, "customers")
        call("customerScreen", job.id); shoot(a, "customer")
        // The visit picker, with Mary's visit already booked tomorrow at 10.
        val tomorrow10 = java.time.LocalDate.now().plusDays(1).atTime(10, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        store.put(store.jobs().first { it.invoice.name == "Mary Jones" }.copy(visitAt = tomorrow10))
        MainActivity::class.java.declaredMethods.first { it.name == "pickSlot" }.apply { isAccessible = true }
            .invoke(a, "Visit day and time", job.id, java.time.LocalDate.now(), null, emptyList<Any>(), { } as () -> Unit, { _: Long -> } as (Long) -> Unit)
        val d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        val v = d.window!!.decorView
        val w = a.resources.displayMetrics.widthPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = Bitmap.createBitmap(w, v.measuredHeight, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE); v.draw(android.graphics.Canvas(bmp))
        File("build/screenshots/picker.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        d.dismiss()
        call("logScreen", LogKind.GAS, null); shoot(a, "gas")
        call("historyScreen"); shoot(a, "history")
        call("summaryScreen"); shoot(a, "summary")
        call("settingsScreen"); shoot(a, "settings")
        Parts.saveLink(app, "Water heater|Rheem|50 gal|Gas|Power vent", Parts.Link("https://www.homedepot.com/p/1", "Rheem Performance 50 gal.",
            Parts.Shop.HOME_DEPOT, 1849.0, System.currentTimeMillis(), "Rheem 50 gal gas, power vent water heater"))
        Parts.saveLink(app, Parts.FAVORITE + "1/2 in. SharkBite coupling", Parts.Link("https://www.homedepot.com/p/2", "SharkBite 1/2 in.",
            Parts.Shop.HOME_DEPOT, 8.98, System.currentTimeMillis(), "1/2 in. SharkBite coupling"))
        Quoting.add(app, Quoting.Line("Water heater", "2400", "1157.25")); Quoting.add(app, Quoting.Line("Sump pump", "650", "312.40"))
        call("partsScreen", null); shoot(a, "parts")
    }

    private fun shoot(a: MainActivity, name: String) {
        val root = (a.findViewById<View>(android.R.id.content) as android.view.ViewGroup).getChildAt(0) as android.view.ViewGroup
        val scroll = root.getChildAt(0) as ScrollView
        val content = scroll.getChildAt(0)
        val w = a.resources.displayMetrics.widthPixels
        content.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        content.layout(0, 0, content.measuredWidth, content.measuredHeight)
        val bmp = Bitmap.createBitmap(w, content.measuredHeight.coerceAtMost(6000), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(android.graphics.Color.WHITE)
        content.draw(canvas)
        File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
