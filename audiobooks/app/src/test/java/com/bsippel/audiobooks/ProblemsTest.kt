package com.bsippel.audiobooks

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProblemsTest {
    @Test fun reportSaysWhereWhatWhy() {
        Problems.step("screen: Parts & prices")
        val e = RuntimeException("search failed", NoClassDefFoundError("com/anthropic/Thing"))
        val r = Problems.report("Parts › Find a new part", e, extra = "[0.0s] sending…")
        assertTrue(r, r.contains("WHERE: Parts › Find a new part"))
        assertTrue(r, r.contains("  code: ProblemsTest.reportSaysWhereWhatWhy (ProblemsTest.kt:"))
        assertTrue(r, r.contains("WHAT: java.lang.RuntimeException: search failed"))
        assertTrue(r, r.contains("caused by: java.lang.NoClassDefFoundError"))
        assertTrue(r, r.contains("WHY (likely): The app build left out code"))
        assertTrue(r, r.contains("screen: Parts & prices") && r.contains("DETAILS:") && r.contains("STACK:"))
        assertTrue(Problems.why(UnknownHostException("x")).startsWith("No internet"))
    }

    @Test fun keepsTheLastFiveAndFlagsCrashes() {
        val c = RuntimeEnvironment.getApplication() as Context
        Problems.clear(c)
        repeat(7) { Problems.save(c, "report $it") }
        assertEquals(listOf("report 6", "report 5", "report 4", "report 3", "report 2"), Problems.all(c))
        assertEquals(null, Problems.takeCrash(c))
        Problems.save(c, "crash", crash = true)
        assertEquals("crash", Problems.takeCrash(c))
        assertEquals(null, Problems.takeCrash(c))
    }
}
