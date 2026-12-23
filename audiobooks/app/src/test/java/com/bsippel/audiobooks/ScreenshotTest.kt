package com.bsippel.audiobooks

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import java.io.File

/** Draws the screens at a phone's size into build/screenshots, and lists where each view landed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@Config(sdk = [34], qualifiers = "w384dp-h832dp-xxhdpi")
class ScreenshotTest {

    private fun dump(v: View, depth: Int = 0, out: StringBuilder = StringBuilder()): StringBuilder {
        val loc = IntArray(2).also { v.getLocationInWindow(it) }
        out.append("  ".repeat(depth)).append(v.javaClass.simpleName)
            .append(" @").append(loc[1]).append(" ").append(v.width).append("x").append(v.height)
            .append(if (v.visibility != View.VISIBLE) " (hidden)" else "")
            .append((v as? android.widget.TextView)?.text?.let { " \"${it.take(30)}\"" } ?: "").append('\n')
        if (v is ViewGroup) for (i in 0 until v.childCount) dump(v.getChildAt(i), depth + 1, out)
        return out
    }

    private fun shoot(a: Activity, name: String) {
        val v = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels; val h = a.resources.displayMetrics.heightPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File("build/screenshots/$name.txt").writeText(dump(v).toString())
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test fun screens() {
        val app = RuntimeEnvironment.getApplication()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val b = Book("b1", "downloads/rtorrent/x.m4b", false, listOf(BookFile("x", 1, "book.m4b", 3_600_000)),
            "The War Game 5", author = "August Aird", series = "The War Game", seriesNumber = "5", published = "2025-03-04",
            publisher = "Soundbooth Theater", summary = "The war goes on.\n\nAnd on.", status = Status.READY, positionMs = 600_000,
            chapters = listOf(Chapter("Chapter 1", 0), Chapter("Chapter 2", 900_000)))
        Store.put(app, b)
        Settings(app).current = b.id
        Store.put(app, b.copy(id = "b2", title = "The War Game 6", seriesNumber = "6", positionMs = 0))
        val lib = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun texts() = all(lib.window.decorView).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        // A series starts folded: its card, not its books.
        org.junit.Assert.assertTrue(texts().contains("The War Game"))
        org.junit.Assert.assertFalse(texts().contains("6. The War Game 6"))
        shoot(lib, "library")
        all(lib.window.decorView).filterIsInstance<android.widget.TextView>().first { it.text == "The War Game" }.let { (it.parent.parent as View).performClick() }
        org.junit.Assert.assertTrue(texts().contains("6. The War Game 6"))
        shoot(lib, "library-open")
        shoot(Robolectric.buildActivity(BookActivity::class.java, android.content.Intent().putExtra(BookActivity.ID, b.id)).setup().get(), "book")
        val player = Robolectric.buildActivity(PlayerActivity::class.java, android.content.Intent().putExtra(PlayerActivity.BOOK, b.id)).setup().get()
        shoot(player, "player")
        // v1.0 showed only the top row: a spacer stretched to the screen's height and pushed the rest off.
        // Brett's Galaxy S24 Ultra: 384 x 832 dp, less the status bar (~32 dp) and the 3-button bar (48 dp).
        val d = player.resources.displayMetrics.density
        val h = player.resources.displayMetrics.heightPixels - ((32 + 48) * d).toInt()
        val buttons = all(player.window.decorView).filterIsInstance<android.widget.ImageButton>()
        org.junit.Assert.assertEquals(5, buttons.size)
        buttons.forEach { val y = IntArray(2).also { a -> it.getLocationInWindow(a) }[1]; org.junit.Assert.assertTrue("controls off screen at $y", y + it.height <= h) }
        // The book shows straight away, before the player service connects.
        org.junit.Assert.assertTrue(all(player.window.decorView).filterIsInstance<android.widget.TextView>().any { it.text.toString() == "Chapter 1" })
    }

    /** Highlights: venom green in dark mode, deep forest green in light mode. */
    @Test @Config(qualifiers = "+night") fun nightGreen() {
        WorkManagerTestInitHelper.initializeTestWorkManager(RuntimeEnvironment.getApplication())
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        org.junit.Assert.assertEquals(Ui.VENOM, Ui.ACCENT)
        org.junit.Assert.assertTrue(Ui.night)
        shoot(a, "settings-night")
    }

    @Test @Config(qualifiers = "+notnight") fun dayGreen() {
        WorkManagerTestInitHelper.initializeTestWorkManager(RuntimeEnvironment.getApplication())
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        org.junit.Assert.assertEquals(Ui.FOREST, Ui.ACCENT)
        shoot(a, "settings-day")
    }

    /** The 4 x 1 widget: cover on the left, text and all three controls inside a ~360 x 80 dp cell. */
    @Test fun widgetFits() {
        val app = RuntimeEnvironment.getApplication()
        val v = android.view.LayoutInflater.from(app).inflate(R.layout.widget, null)
        val d = app.resources.displayMetrics.density
        val w = (360 * d).toInt(); val h = (80 * d).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        for (id in listOf(R.id.widget_cover, R.id.widget_back, R.id.widget_play, R.id.widget_forward, R.id.widget_title, R.id.widget_author)) {
            val c = v.findViewById<View>(id)
            val r = android.graphics.Rect(); c.getDrawingRect(r); (v as ViewGroup).offsetDescendantRectToMyCoords(c, r)
            org.junit.Assert.assertTrue("view $id out of the cell: $r", c.width > 0 && r.bottom <= h && r.right <= w)
        }
        org.junit.Assert.assertEquals(h, v.findViewById<View>(R.id.widget_cover).height)
    }

    /** Press and hold Sync to choose how often the server is checked. */
    @Test fun syncLongPressSetsPeriod() {
        val app = RuntimeEnvironment.getApplication()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        all(a.window.decorView).filterIsInstance<android.widget.Button>().first { it.text.toString().contains("Sync") }.performLongClick()
        val d = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() as android.app.AlertDialog
        val i = Settings.CHECK_CHOICES.indexOf(60)
        d.listView.performItemClick(d.listView.adapter.getView(i, null, d.listView), i, i.toLong())
        org.junit.Assert.assertEquals(60, Settings(app).checkMinutes)
    }

    @Test fun lockScreenShowsTheFifteenSecondSkips() {
        val all = androidx.media3.session.MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
        val c = lockScreenCommands(all)
        org.junit.Assert.assertFalse(c.contains(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS))
        org.junit.Assert.assertFalse(c.contains(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT))
        org.junit.Assert.assertTrue(c.contains(androidx.media3.common.Player.COMMAND_SEEK_BACK))
        org.junit.Assert.assertTrue(c.contains(androidx.media3.common.Player.COMMAND_PLAY_PAUSE))
        org.junit.Assert.assertEquals(listOf(androidx.media3.session.CommandButton.SLOT_BACK, androidx.media3.session.CommandButton.SLOT_FORWARD),
            LOCK_SCREEN_BUTTONS.map { it.slots.get(0) })
        // Custom commands (the lock screen shows those), handled by the service.
        org.junit.Assert.assertEquals(listOf("audiobooks.BACK_15", "audiobooks.AHEAD_15"), LOCK_SCREEN_BUTTONS.map { it.sessionCommand?.customAction })
    }
}
