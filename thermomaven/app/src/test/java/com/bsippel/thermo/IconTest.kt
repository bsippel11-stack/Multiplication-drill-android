package com.bsippel.thermo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws the launcher icon, as a round and a rounded-square launcher would, to build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class IconTest {
    @Test fun drawIcon() {
        val ctx = RuntimeEnvironment.getApplication()
        val icon = ctx.getDrawable(R.mipmap.ic_launcher)!!
        val size = 432
        val out = Bitmap.createBitmap(size * 2 + 40, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFFFFFFFF.toInt())
        for ((i, round) in listOf(true, false).withIndex()) {
            val x = i * (size + 40f)
            canvas.save()
            val clip = Path().apply {
                if (round) addCircle(x + size / 2f, size / 2f, size / 2f, Path.Direction.CW)
                else addRoundRect(x, 0f, x + size, size.toFloat(), size * 0.22f, size * 0.22f, Path.Direction.CW)
            }
            canvas.clipPath(clip)
            // A launcher shows only the middle 72 of the icon's 108 units.
            val extra = (size * 0.25f).toInt()
            icon.setBounds(x.toInt() - extra, -extra, x.toInt() + size + extra, size + extra)
            icon.draw(canvas)
            canvas.restore()
        }
        val f = File("build/screenshots/icon.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("icon -> ${f.absolutePath}")
    }
}
