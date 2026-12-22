package com.bsippel.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanTest {
    private val root = "downloads/rtorrent"
    private val old = 1_700_000_000L
    private val now = old + 3600
    private fun f(p: String, size: Long = 1000, t: Long = old) = RemoteFile("$root/$p", size, t)

    // Like the seedbox: loose files, a folder per book, an author's folder, a series pack, rtorrent's .meta files.
    private val server = listOf(
        f("Kade Harmon - Runesmith's Awakening.m4b"),
        f("Kade Harmon - Runesmith's Awakening.m4b.meta", 50),
        f("The Traveler.mp3"),
        f("The War Game 6 - August Aird.m4b"),
        f("August Aird - The War Game, Book 5/The War Game 5.m4b"),
        f("August Aird - The War Game, Book 5/cover.jpg", 90_000),
        f("G.D. Brooks/Book One.m4b"),
        f("G.D. Brooks/Book Two.m4b"),
        f("The Sovereign-Verse Universe/Book 1 - The First/01.mp3"),
        f("The Sovereign-Verse Universe/Book 1 - The First/02.mp3"),
        f("The Sovereign-Verse Universe/Book 1 - The First/10.mp3"),
        f("The Sovereign-Verse Universe/Book 2 - The Second/CD 1/a.mp3"),
        f("The Sovereign-Verse Universe/Book 2 - The Second/CD 2/a.mp3"),
        f("Some Movie/movie.mkv"),
    )

    @Test fun findsEachBook() {
        val (books, busy) = Scan.books(root, server, now)
        assertTrue(busy.isEmpty())
        val byPath = books.associateBy { it.path.removePrefix("$root/") }
        assertEquals(setOf(
            "Kade Harmon - Runesmith's Awakening.m4b", "The Traveler.mp3", "The War Game 6 - August Aird.m4b",
            "August Aird - The War Game, Book 5", "G.D. Brooks/Book One.m4b", "G.D. Brooks/Book Two.m4b",
            "The Sovereign-Verse Universe/Book 1 - The First", "The Sovereign-Verse Universe/Book 2 - The Second",
        ), byPath.keys)
        // A folder book deletes as a folder, and its picture comes along.
        val wg5 = byPath.getValue("August Aird - The War Game, Book 5")
        assertTrue(wg5.isDir)
        assertEquals("$root/August Aird - The War Game, Book 5/cover.jpg", wg5.picture?.path)
        // Files of a pack are their own books (Delete removes only that file).
        assertFalse(byPath.getValue("G.D. Brooks/Book One.m4b").isDir)
        assertEquals("G.D. Brooks", byPath.getValue("G.D. Brooks/Book One.m4b").guess.author)
        // mp3 parts in order (2 before 10); CD folders are one book.
        assertEquals(listOf("01.mp3", "02.mp3", "10.mp3"), byPath.getValue("The Sovereign-Verse Universe/Book 1 - The First").files.map { Scan.name(it.path) })
        assertEquals(2, byPath.getValue("The Sovereign-Verse Universe/Book 2 - The Second").files.size)
    }

    @Test fun waitsForFilesStillDownloading() {
        val (books, busy) = Scan.books(root, listOf(f("New - Book.m4b", t = now - 60), f("Old - Book.m4b")), now)
        assertEquals(listOf("Old - Book.m4b"), books.map { Scan.name(it.path) })
        assertEquals(listOf("New - Book.m4b"), busy.map { Scan.name(it.path) })
    }

    @Test fun idsAreStable() {
        assertEquals(Scan.id("$root/a.m4b"), Scan.id("$root/a.m4b"))
        assertFalse(Scan.id("$root/a.m4b") == Scan.id("$root/b.m4b"))
    }

    @Test fun guessesFromNames() {
        Names.guess("August Aird - The War Game, Book 5", null).let {
            assertEquals("August Aird", it.author); assertEquals("The War Game", it.series); assertEquals("5", it.number)
        }
        Names.guess("The War Game 6 - August Aird.m4b", null).let {
            assertEquals("August Aird", it.author); assertEquals("The War Game 6", it.title)
            assertEquals("The War Game", it.series); assertEquals("6", it.number)
        }
        Names.guess("Kade Harmon - Runesmith's Awakening.m4b", null).let {
            assertEquals("Kade Harmon", it.author); assertEquals("Runesmith's Awakening", it.title); assertEquals("", it.series)
        }
        assertEquals("The Traveler", Names.guess("The Traveler.mp3", null).title)
        assertEquals("Mark Twain", Names.guess("Tom Sawyer [Unabridged] (2019).m4b", "Mark Twain").author)
        assertEquals("Tom Sawyer", Names.guess("Tom Sawyer [Unabridged] (2019).m4b", null).title)
        assertTrue(Names.looksLikePerson("G.D. Brooks"))
        assertFalse(Names.looksLikePerson("The Sovereign-Verse Universe"))
    }
}

class SettingsTest {
    @org.junit.Test fun pastedPasswordLosesStraySpaces() {
        org.junit.Assert.assertEquals("pa ss", Settings.clean(" pa ss \n"))
        org.junit.Assert.assertEquals("abc", Settings.clean("\u200Babc\u00A0"))
    }
}
