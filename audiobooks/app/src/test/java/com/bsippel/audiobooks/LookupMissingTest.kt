package com.bsippel.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Re-looking-up books that have no summary (the Settings "Look up missing details" path). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.LEGACY)
class LookupMissingTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun clean() {
        java.io.File(app.filesDir, "library.json").delete(); Store.reset()
        app.getSharedPreferences("settings", 0).edit().clear().commit()
    }

    private fun book(id: String, series: String, summary: String, ready: Boolean = true, lookedUp: Boolean = true) =
        Book(id, "x/$id", false, listOf(BookFile("x/$id.m4b", 1, "a.m4b", 1)), "T$id", series = series, summary = summary,
            status = if (ready) Status.READY else Status.DOWNLOADING, lookedUp = lookedUp)

    @Test fun missingDetailsIgnoresSeriesAndCountsOnlyEmptySummaries() {
        // Has a series (from the filename) but no summary -> must still count. This was the bug.
        Store.put(app, book("a", series = "The War Game", summary = ""))
        Store.put(app, book("b", series = "", summary = "A real blurb."))   // has summary -> skip
        Store.put(app, book("c", series = "", summary = ""))                 // plain, no summary -> count
        Store.put(app, book("d", series = "", summary = "", ready = false))  // still downloading -> skip

        val missing = Sync.missingDetails(app).map { it.id }.toSet()
        assertEquals(setOf("a", "c"), missing)

        // Looking up missing clears the looked-up latch for exactly those, so the next sync retries them.
        val n = Sync.lookUpMissing(app)
        assertEquals(2, n)
        assertFalse(Store.get(app, "a")!!.lookedUp)
        assertFalse(Store.get(app, "c")!!.lookedUp)
        assertTrue(Store.get(app, "b")!!.lookedUp)
        assertTrue(Store.get(app, "d")!!.lookedUp)
    }
}
