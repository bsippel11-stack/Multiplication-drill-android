package com.bsippel.audiobooks

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLogicTest {
    @Test fun sleepTimerFadesAndStops() {
        val t = SleepTimer()
        t.start(60_000)
        assertEquals(1f, t.volume)
        assertFalse(t.tick(30_000))
        assertEquals(1f, t.volume)              // 30 s left: fade starts
        assertFalse(t.tick(15_000))
        assertEquals(0.5f, t.volume, 0.01f)     // halfway down
        t.reset()                               // flip the phone
        assertEquals(60_000, t.leftMs)
        assertEquals(1f, t.volume)              // full volume again
        assertFalse(t.tick(59_000))
        assertTrue(t.tick(1_000))               // ran out: stop
        assertFalse(t.running)
        assertEquals(1f, t.volume)
    }

    @Test fun automaticHoursAcrossMidnight() {
        val nine = 21 * 60; val six = 6 * 60
        assertTrue(SleepTimer.inWindow(22 * 60, nine, six))
        assertTrue(SleepTimer.inWindow(2 * 60, nine, six))
        assertFalse(SleepTimer.inWindow(12 * 60, nine, six))
        assertFalse(SleepTimer.inWindow(six, nine, six))
        assertTrue(SleepTimer.inWindow(13 * 60, 12 * 60, 14 * 60))
        assertEquals("9:00 PM", SleepTimer.clock(nine))
        assertEquals("12:30 AM", SleepTimer.clock(30))
    }

    @Test fun flipNeedsAWholeTurn() {
        val f = FlipDetector()
        var t = 0L
        fun hold(z: Float, ms: Long = 600): Boolean { var hit = false; repeat((ms / 50).toInt()) { t += 50; if (f.feed(z, t)) hit = true }; return hit }
        assertFalse(hold(9.8f))      // lying face up: the starting side
        assertFalse(hold(3f))        // picked up / tilted
        assertFalse(hold(9.8f))      // put back the same way
        assertTrue(hold(-9.8f))      // turned over
        assertFalse(hold(-9.8f))     // stays over
        assertFalse(hold(-9.8f, 100) || hold(9.8f, 200)) // a quick wobble isn't a flip
        assertTrue(hold(9.8f))       // turned back
    }

    private fun book() = Book("id", "p", false, listOf(BookFile("a", 1, "001.mp3", 60_000), BookFile("b", 1, "002.mp3", 30_000)),
        "T", chapters = listOf(Chapter("One", 0), Chapter("Two", 45_000), Chapter("Three", 60_000)))

    @Test fun placesInTheBook() {
        val b = book()
        assertEquals(90_000, b.durationMs)
        assertEquals(0 to 10_000L, b.locate(10_000))
        assertEquals(1 to 5_000L, b.locate(65_000))
        assertEquals(1 to 30_000L, b.locate(999_999))
        assertEquals(60_000, b.fileStart(1))
        assertEquals(1, b.chapterAt(50_000))
        assertEquals(2, b.chapterAt(89_000))
        assertEquals(60_000, b.chapterEnd(1))
        assertEquals(90_000, b.chapterEnd(2))
    }

    @Test fun savesAndLoads() {
        val b = book().copy(series = "S", seriesNumber = "2", positionMs = 1234, status = Status.READY, summary = "Line 1\n\nLine 2")
        assertEquals(b.copy(added = 0), Book.from(JSONObject(b.json().toString())).copy(added = 0))
    }

    @Test fun shelvesBySeries() {
        val a = book().copy(id = "1", title = "Third", series = "The War Game", seriesNumber = "10")
        val c = book().copy(id = "2", title = "First", series = "the war game ", seriesNumber = "2")
        val d = book().copy(id = "3", title = "The Traveler")
        val e = book().copy(id = "4", title = "Alone")
        val shelves = Shelves.group(listOf(a, c, d, e))
        assertEquals(listOf("the war game", "books"), shelves.map { it.name.trim().lowercase() })
        assertEquals(listOf("First", "Third"), shelves[0].books.map { it.title })
        assertEquals(listOf("Alone", "The Traveler"), shelves[1].books.map { it.title })
    }

    @Test fun similarSeriesNamesShareAShelf() {
        fun bk(id: String, series: String, n: String, author: String = "August Aird") =
            Book(id, id, false, emptyList(), "T$id", author = author, series = series, seriesNumber = n, status = Status.READY)
        val shelves = Shelves.group(listOf(
            bk("1", "The War Game", "4"),
            bk("2", "The War Game: A LitRPG Space Adventure", "1"),
            bk("3", "War Game Series", "2"),
            bk("4", "The Hero Game", "5"),
            bk("5", "The War Game", "3", author = "Someone Else"),
            bk("6", "The Runeforge Chronicles", "1", author = "Kade Harmon"),
            bk("7", "Runeforge", "2", author = "Kade Harmon"),
        ))
        val names = shelves.map { it.name to it.books.map { b -> b.id } }
        org.junit.Assert.assertEquals(listOf(
            "The Hero Game" to listOf("4"),
            "The Runeforge Chronicles" to listOf("6", "7"),
            "The War Game" to listOf("2", "3", "1"),
            "The War Game" to listOf("5"),
        ), names)
        org.junit.Assert.assertEquals("war game", Shelves.core("The War Game: A LitRPG Space Adventure"))
        org.junit.Assert.assertEquals("war game", Shelves.core("The War Game, Book 4"))
    }

    @Test fun seriesPickedByHandJoinsThatShelf() {
        fun bk(id: String, series: String, author: String, fixed: Boolean = false) =
            Book(id, id, false, emptyList(), "T$id", author = author, series = series, seriesNumber = id, status = Status.READY, seriesFixed = fixed)
        // Different authors normally keep two "The War Game" series apart; a hand-picked one joins.
        val shelves = Shelves.group(listOf(bk("1", "The War Game", "August Aird"), bk("2", "The War Game", "A. Aird", fixed = true)))
        org.junit.Assert.assertEquals(1, shelves.size)
        org.junit.Assert.assertEquals(listOf(SeriesFix.NEW, SeriesFix.NONE, "The War Game"), SeriesFix.options(listOf(bk("1", "The War Game", "x"))))
        val b = bk("3", "Old", "x", fixed = true)
        org.junit.Assert.assertTrue(Book.from(b.json()).seriesFixed)
    }

    /** A title typed in Correct title & series sticks, and lookups leave it alone. */
    @Test fun typedTitleIsKept() {
        val b = Book("1", "x", false, emptyList(), "Runesmiths Awakenin", titleFixed = true)
        org.junit.Assert.assertTrue(Book.from(b.json()).titleFixed)
        org.junit.Assert.assertFalse(Book.from(Book("2", "x", false, emptyList(), "T").json()).titleFixed)
    }
}
