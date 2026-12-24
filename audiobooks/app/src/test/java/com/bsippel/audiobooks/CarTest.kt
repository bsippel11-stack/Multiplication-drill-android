package com.bsippel.audiobooks

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.media3.session.MediaConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarTest {
    private fun book(id: String, title: String, series: String = "", n: String = "", pos: Long = 0, played: Long = 0, ready: Boolean = true) =
        Book(id, "x/$id", false, listOf(BookFile("x/$id.m4b", 10, "$id.m4b", 100_000)), title, "Kade Harmon", series = series,
            seriesNumber = n, positionMs = pos, lastPlayed = played, status = if (ready) Status.READY else Status.SERVER)

    private val books = listOf(
        book("w1", "The War Game", "War Game", "1", pos = 100_000, played = 1, ).copy(finished = true, positionMs = 0),
        book("w2", "The War Game 2", "War Game", "2", pos = 50_000, played = 5),
        book("h1", "Hero Game", "Hero Game", "1", pos = 10_000, played = 9),
        book("r1", "Runesmith's Awakening"),
        book("s1", "Still on the seedbox", ready = false),
    )

    @Test fun theCarSeesTheLibrary() {
        val ids = { parent: String -> CarLibrary.children(parent, books, "w2") { null }!!.map { it.mediaId } }
        assertEquals(listOf("continue", "series", "all"), ids("root"))
        // The book playing first, then the most recent; new books after; nothing still on the seedbox.
        assertEquals(listOf("book:w2", "book:h1", "book:r1"), ids("continue"))
        assertEquals(listOf("shelf:Hero Game", "shelf:War Game"), ids("series"))
        assertEquals(listOf("book:w1", "book:w2"), ids("shelf:War Game"))
        assertEquals(4, ids("all").size)
        assertNull(CarLibrary.children("nope", books, "") { null })

        val half = CarLibrary.book(books[1], null).mediaMetadata
        assertTrue(half.isPlayable == true)
        assertEquals(MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED, half.extras!!.getInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS))
        assertEquals(0.5, half.extras!!.getDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE), 0.001)
        assertEquals("w2", CarLibrary.bookId("book:w2")); assertEquals("w2", CarLibrary.bookId("w2/0"))

        // "Hey Google, play the war game 2 on Audiobooks"
        assertEquals("w2", CarLibrary.search("play the war game 2", books).first().id)
        assertEquals(listOf("r1"), CarLibrary.search("runesmith", books).map { it.id })
        assertTrue(CarLibrary.search("seedbox", books).isEmpty())
    }

    @Test fun androidAutoCanFindTheApp() {
        val app = RuntimeEnvironment.getApplication()
        val pm = app.packageManager
        val info = pm.getApplicationInfo(app.packageName, PackageManager.GET_META_DATA)
        assertTrue(info.metaData.containsKey("com.google.android.gms.car.application"))
        val found = pm.queryIntentServices(Intent("android.media.browse.MediaBrowserService").setPackage(app.packageName), 0)
        assertEquals(ComponentName(app, PlayerService::class.java).className, found.single().serviceInfo.name)
        assertNotNull(pm.resolveContentProvider("${app.packageName}.covers", 0))
    }

    @Test fun theCarLogShowsWhoAsked() {
        val app = RuntimeEnvironment.getApplication()
        CarLog.clear(app)
        assertTrue(CarLog.report(app).contains("never asked"))
        CarLog.add(app, "library root for ${CarLog.AUTO}")
        val r = CarLog.report(app)
        assertTrue(r.contains("did connect")); assertTrue(r.contains("library root for com.google.android.projection.gearhead"))
    }
}
