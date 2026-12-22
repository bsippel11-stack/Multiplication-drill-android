package com.bsippel.audiobooks

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Turning the phone must not restart a screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.LEGACY)
class RotationTest {
    @Before fun work() { WorkManagerTestInitHelper.initializeTestWorkManager(RuntimeEnvironment.getApplication()) }

    private fun landscape() = Configuration(RuntimeEnvironment.getApplication().resources.configuration).apply {
        orientation = Configuration.ORIENTATION_LANDSCAPE
        val w = screenWidthDp; screenWidthDp = screenHeightDp; screenHeightDp = w
    }

    private fun content(a: android.app.Activity): View = (a.findViewById<View>(android.R.id.content) as ViewGroup).getChildAt(0)

    private fun <T : android.app.Activity> check(cls: Class<T>) {
        val c = Robolectric.buildActivity(cls).setup()
        val a = c.get()
        val before = content(a)
        c.configurationChange(landscape())
        assertSame("${cls.simpleName} was restarted", a, c.get())
        assertSame("${cls.simpleName} was rebuilt", before, content(a))
    }

    @Test fun library() = check(MainActivity::class.java)
    @Test fun settings() = check(SettingsActivity::class.java)
    @Test fun setup() = check(SetupActivity::class.java)
    @Test fun player() = check(PlayerActivity::class.java)
}
