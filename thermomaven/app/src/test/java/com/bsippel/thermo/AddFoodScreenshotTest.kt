package com.bsippel.thermo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Opens Add a food, types "duck breast", and draws the dialog to build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AddFoodScreenshotTest {
    @Test fun addFoodDialog() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().visible().get()
        MainActivity::class.java.getDeclaredMethod("addFood").apply { isAccessible = true }.invoke(a)
        val dialog = ShadowDialog.getLatestDialog()
        val root = dialog.window!!.decorView
        fun find(v: android.view.View): EditText? = when (v) {
            is EditText -> v
            is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        find(root)!!.setText("duck breast")
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        val w = a.resources.displayMetrics.widthPixels
        root.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val bitmap = Bitmap.createBitmap(root.measuredWidth, root.measuredHeight, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val f = File("build/screenshots/add-food.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

        // Typing filled in the guide's duck breast temperatures; Save adds it to the list.
        dialog.findViewById<android.widget.Button>(android.R.id.button1).performClick()
        val mine = MyFoods(a.getSharedPreferences("grill", 0)).all()
        assertEquals(listOf("Duck breast"), mine.map { it.name })
        assertEquals(135, mine.first().probeF)
        assertEquals(400, mine.first().ovenF)
    }
}
