package com.bsippel.thermo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoStopTest {
    private fun probe(n: Int, state: String, cur: Int?, target: Int?, uuid: String? = "cook$n") =
        Probe("probe$n", null, state, null, uuid, null, target, cur, null, 80, null)

    private val all = booleanArrayOf(true, true, true)

    @Test fun nothingUntilTheTarget() {
        val p = AutoStop.decide(listOf(probe(1, "cooking", 1500, 1650), null), all, ovenOn = true, already = emptySet(), ovenStopped = false)
        assertTrue(p.reachedNow.isEmpty()); assertFalse(p.ovenOff)
    }

    @Test fun oneProbeAtTargetTurnsTheOvenOff() {
        val p = AutoStop.decide(listOf(probe(1, "cooking", 1652, 1650), probe(2, "charged", 700, null)), all, true, emptySet(), false)
        assertEquals(listOf("cook1"), p.reachedNow.map { AutoStop.key(it) })
        assertTrue(p.ovenOff)
        // Reported as "ready" by the thermometer counts too, even a hair under.
        assertTrue(AutoStop.decide(listOf(probe(1, "ready", 1648, 1650), null), all, true, emptySet(), false).ovenOff)
    }

    @Test fun ovenWaitsForTheSecondProbe() {
        val first = AutoStop.decide(listOf(probe(1, "cooking", 1660, 1650), probe(2, "cooking", 1800, 2030)), all, true, emptySet(), false)
        assertEquals(1, first.reachedNow.size); assertFalse(first.ovenOff)
        // Probe 1 finished and went to standby; probe 2 gets there later.
        val later = AutoStop.decide(listOf(probe(1, "standby", 1500, null), probe(2, "cooking", 2031, 2030)), all, true, setOf("cook1"), false)
        assertEquals(listOf("cook2"), later.reachedNow.map { AutoStop.key(it) })
        assertTrue(later.ovenOff)
    }

    @Test fun onlyOnceAndRespectsTheSwitches() {
        val done = listOf(probe(1, "cooking", 1700, 1650), null)
        val again = AutoStop.decide(done, all, true, setOf("cook1"), ovenStopped = true)
        assertTrue(again.reachedNow.isEmpty()); assertFalse(again.ovenOff)
        // Oven switched off for this cook (e.g. grilling): probes finish, the oven is left alone.
        val grill = AutoStop.decide(done, booleanArrayOf(true, true, false), true, emptySet(), false)
        assertEquals(1, grill.reachedNow.size); assertFalse(grill.ovenOff)
        // Probe switched off: ignored.
        assertTrue(AutoStop.decide(done, booleanArrayOf(false, true, true), true, emptySet(), false).reachedNow.isEmpty())
    }
}
