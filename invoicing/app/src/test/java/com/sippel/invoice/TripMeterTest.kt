package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripMeterTest {
    private val homeLat = Settings.HOME_LAT
    private val homeLon = Settings.HOME_LON
    /** About 111 m per 0.001° of latitude. */
    private fun north(m: Double) = homeLat + m / 111_195.0

    @Test fun countsTheDriveAndStopsAtHome() {
        val t = TripMeter(homeLat, homeLon)
        var time = 0L
        // Drive 5 km north in 100 m steps every 5 s, then back.
        var home = false
        for (i in 0..50) home = home || t.add(north(i * 100.0), homeLon, 8f, (time++) * 5000)
        assertFalse(home)
        for (i in 50 downTo 0) home = t.add(north(i * 100.0), homeLon, 8f, (time++) * 5000)
        assertTrue(home)
        assertEquals(10_000.0, t.meters, 50.0)
        assertEquals(6.2, t.miles, 0.05)
    }

    @Test fun doesNotEndRightAwayWhenLeavingHome() {
        val t = TripMeter(homeLat, homeLon)
        assertFalse(t.add(homeLat, homeLon, 5f, 0))
        assertFalse(t.add(north(60.0), homeLon, 5f, 5000))
    }

    @Test fun ignoresWanderBadFixesAndJumps() {
        val t = TripMeter(homeLat, homeLon)
        t.add(north(2000.0), homeLon, 5f, 0)
        // Parked: GPS wanders 10 m back and forth for an hour.
        for (i in 1..720) t.add(north(2000.0 + if (i % 2 == 0) 10.0 else 0.0), homeLon, 10f, i * 5000L)
        assertEquals(0.0, t.meters, 0.1)
        // A wild fix 300 m off with poor accuracy is ignored.
        t.add(north(2300.0), homeLon, 200f, 3_700_000)
        // An impossible jump: 50 km in 5 s.
        t.add(north(52_000.0), homeLon, 5f, 3_705_000)
        assertEquals(0.0, t.meters, 0.1)
    }

    @Test fun survivesRestart() {
        val t = TripMeter(homeLat, homeLon)
        t.add(north(1000.0), homeLon, 5f, 0)
        t.add(north(2000.0), homeLon, 5f, 60_000)
        val back = TripMeter.fromJson(t.toJson(), homeLat, homeLon)
        assertEquals(t.meters, back.meters, 0.01)
        assertTrue(back.leftHome)
        back.add(north(3000.0), homeLon, 5f, 120_000)
        assertEquals(2000.0, back.meters, 5.0)
        // A fresh meter (no fix yet) saves without error too.
        TripMeter.fromJson(TripMeter(homeLat, homeLon).toJson(), homeLat, homeLon)
    }
}
