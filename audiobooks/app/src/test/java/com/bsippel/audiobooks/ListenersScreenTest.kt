package com.bsippel.audiobooks

import android.view.View
import android.view.ViewGroup
import android.widget.Spinner
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Settings › Listeners on Brett's phone: every name readable, the lock box says what it's set to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w384dp-h832dp-xxhdpi")
@SQLiteMode(SQLiteMode.Mode.LEGACY)
class ListenersScreenTest {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test fun listenerNamesAndLockShow() {
        val app = RuntimeEnvironment.getApplication()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(app)
        app.getSharedPreferences("settings", 0).edit().clear().putString("profile", "Brett").commit()
        Family.put(app, Family(listOf("Brett", "Emma", "Jack"), kids = setOf("Emma", "Jack")))
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val root = a.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        root.layout(0, 0, 1080, root.measuredHeight)
        val views = all(root)
        for (n in listOf("Emma", "Jack")) {
            val t = views.filterIsInstance<TextView>().single { it.text.toString() == n }
            assertTrue("$n is ${t.width} px wide", t.width > 150)
            assertTrue("$n row is ${t.height} px tall", t.height < 200)
        }
        val lock = views.filterIsInstance<Spinner>().single { s -> (0 until s.count).any { s.getItemAtPosition(it).toString().startsWith("Not locked") } }
        val shown = lock.selectedView as TextView
        assertEquals("Not locked (anyone can switch)", shown.text.toString())
        assertTrue("lock text is ${shown.width} px wide", shown.width > 150)
    }
}
