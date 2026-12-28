package com.bsippel.audiobooks

import android.widget.FrameLayout
import android.widget.Spinner
import android.widget.TextView
import com.bsippel.audiobooks.Ui.choices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The closed spinner box shows the picked choice (was blank on Samsung One UI: a checked row doesn't render there). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpinnerTest {
    @Test fun closedBoxShowsThePickedText() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val spin = Spinner(a)
        val opts = listOf("Not in a series", "Harry Potter", "Dungeon Crawler Carl")
        a.choices(spin, opts)
        val box = spin.adapter.getView(1, null, FrameLayout(a)) as TextView
        assertEquals("Harry Potter", box.text.toString())              // the box shows real text
        assertFalse("closed box is a plain row, not a checked one", box is android.widget.CheckedTextView)
        // the drop-down list still uses the checked row
        assertTrue(spin.adapter.getDropDownView(1, null, FrameLayout(a)) is android.widget.CheckedTextView)
    }
}
