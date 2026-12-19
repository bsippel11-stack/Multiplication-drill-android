package com.bsippel.thermo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.ScrollView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws the main screen with sample data at two phone sizes, saves PNGs to
 * build/screenshots, and checks that it fits without scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreenshotTest {

    @Test @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun largePhone() = shoot("pixel-large")

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun smallPhone() = shoot("phone-small")

    /** Grilling with one probe: probe 2 and the oven switched off. */
    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun grillOneProbe() = shoot("grill-one-probe", use = booleanArrayOf(true, false, false))

    private fun shoot(name: String, use: BooleanArray? = null) {
        // Pretend both accounts are signed in (only presence is checked to choose the screen).
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("grill", Context.MODE_PRIVATE)
        prefs.edit().putString("tm.email", "a@b.c").putString("s.tm.pw", "x").putString("s.ge.refresh", "x").commit()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val a = controller.get()
        fun call(method: String, vararg args: Any) = MainActivity::class.java.declaredMethods
            .first { it.name == method }.apply { isAccessible = true }.invoke(a, *args)
        fun set(field: String, value: Any?) = MainActivity::class.java.getDeclaredField(field)
            .apply { isAccessible = true }.set(a, value)

        set("tm", ThermoMavenClient("US", "sn"))
        val probes = listOf(
            Probe("probe1", null, "cooking", "manual", "u1", "android", 1750, 1421, 3500, 86, 1500),
            Probe("probe2", null, "charged", null, null, null, 1750, null, null, null, null),
        )
        call("onDevices", listOf(Device("d1", "WT07", "G2", true, 80, probes)))
        call("onOven", OvenState("Range", online = true, remoteEnabled = true, stateHex = "05", modeCode = 1, targetF = 400, displayF = 385))
        call("applySetup", Presets.COOKS.first(), Presets.COOKS.first().recommended)
        if (use != null) {
            val field = MainActivity::class.java.getDeclaredField("use").apply { isAccessible = true }
            use.copyInto(field.get(a) as BooleanArray)
            call("renderProbeArea"); call("renderOvenArea"); call("refreshBottom")
            val text = allText(a.window.decorView)
            assertTrue("probe 2 should say it's off: $text", text.contains("Off: Start cooking leaves it out"))
            assertTrue("oven should say it's off: $text", text.contains("Off: Start cooking won't turn it on"))
        }
        controller.visible()

        // A real phone's status bar (24dp) and 3-button navigation bar (48dp) over the app.
        val density = a.resources.displayMetrics.density
        val insets = android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, (24 * density).toInt(), 0, 0))
            .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 0, (48 * density).toInt()))
            .build()
        val content = (findScroll(a.window.decorView)!!).getChildAt(0)
        content.dispatchApplyWindowInsets(insets)
        val navBarTop = a.resources.displayMetrics.heightPixels - (48 * density).toInt()
        a.window.decorView.apply {
            measure(
                android.view.View.MeasureSpec.makeMeasureSpec(a.resources.displayMetrics.widthPixels, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(a.resources.displayMetrics.heightPixels, android.view.View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, measuredWidth, measuredHeight)
        }

        val scroll = a.window.decorView.rootView
        val w = scroll.width.takeIf { it > 0 } ?: a.resources.displayMetrics.widthPixels
        val h = scroll.height.takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        scroll.draw(Canvas(bitmap))
        val out = File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

        // Draw the pretend navigation bar, to see what it would cover.
        Canvas(bitmap).drawRect(0f, navBarTop.toFloat(), w.toFloat(), h.toFloat(),
            android.graphics.Paint().apply { color = 0xCC000000.toInt() })
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val sv = findScroll(a.window.decorView)!!
        println("$name: screen ${sv.height}px, content ${content.height}px -> ${out.absolutePath}")
        assertTrue("$name needs scrolling: content ${content.height} > screen ${sv.height}", content.height <= sv.height)

        // The lowest button must end above the navigation bar.
        val stop = findText(a.window.decorView, "Stop everything")!!
        val loc = IntArray(2).also { stop.getLocationInWindow(it) }
        val bottom = loc[1] + stop.height
        println("$name: Stop button bottom $bottom, navigation bar starts $navBarTop")
        assertTrue("$name: Stop button (bottom $bottom) is under the navigation bar ($navBarTop)", bottom <= navBarTop)
    }

    private fun findText(v: android.view.View, text: String): android.view.View? = when {
        v is android.widget.TextView && v.text.toString().equals(text, ignoreCase = true) -> v
        v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findText(v.getChildAt(it), text) }
        else -> null
    }

    private fun allText(v: android.view.View): String = when (v) {
        is android.widget.TextView -> v.text.toString()
        is android.view.ViewGroup -> (0 until v.childCount).joinToString(" | ") { allText(v.getChildAt(it)) }
        else -> ""
    }

    private fun findScroll(v: android.view.View): ScrollView? = when (v) {
        is ScrollView -> v
        is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findScroll(v.getChildAt(it)) }
        else -> null
    }
}
