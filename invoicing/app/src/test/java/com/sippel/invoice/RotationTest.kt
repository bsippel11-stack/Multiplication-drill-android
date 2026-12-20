package com.sippel.invoice

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Turning the phone must not restart a screen (it used to reset a part search). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RotationTest {
    private fun landscape() = Configuration(RuntimeEnvironment.getApplication().resources.configuration).apply {
        orientation = Configuration.ORIENTATION_LANDSCAPE
        val w = screenWidthDp; screenWidthDp = screenHeightDp; screenHeightDp = w
    }

    @Test fun mainScreenSurvivesTurning() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val a = c.get()
        MainActivity::class.java.declaredMethods.first { it.name == "settingsScreen" }.apply { isAccessible = true }.invoke(a)
        fun page(): View {
            val root = (a.findViewById<View>(android.R.id.content) as ViewGroup).getChildAt(0) as ViewGroup
            return (root.getChildAt(0) as ScrollView).getChildAt(0)
        }
        val before = page()
        c.configurationChange(landscape())
        assertSame("the activity was restarted", a, c.get())
        assertSame("the screen was rebuilt", before, page())
    }

    @Test fun priceCheckSurvivesTurning() {
        val c = Robolectric.buildActivity(PriceActivity::class.java).setup()
        val a = c.get()
        c.configurationChange(landscape())
        assertSame("the price check was restarted", a, c.get())
    }
}
