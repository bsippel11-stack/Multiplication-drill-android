package com.bsippel.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Test

/** A book whose file duration never parsed (shows "0 s") must still map a skip/chapter target to that spot, not to 0. */
class SeekZeroDurationTest {
    @Test fun locateKeepsTheTargetWhenDurationIsUnknown() {
        val b = Book("r", "x", false, listOf(BookFile("x.m4b", 1, "a.m4b", 0)), "Reunion")
        assertEquals(0L, b.durationMs)                       // the symptom: no known length
        assertEquals(0 to 1_234_567L, b.locate(1_234_567L))  // a chapter at ~20 min still maps there, not to the start
    }
}
