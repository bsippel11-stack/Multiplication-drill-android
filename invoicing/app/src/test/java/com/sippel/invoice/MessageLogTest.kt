package com.sippel.invoice

import android.app.Notification
import android.app.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessageLogTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun chatTextNotification() {
        val me = Person.Builder().setName("Me").build()
        val tim = Person.Builder().setName("+1 847-555-0100").setUri("tel:+18475550100").build()
        val n = Notification.Builder(app, "x").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setStyle(Notification.MessagingStyle(me)
                .addMessage("Sump pump quit. 431 Mahogany Dr", 1000L, tim)
                .addMessage("On my way", 2000L, null as Person?))
            .build()
        val msgs = MessageLog.extract(n)
        assertEquals(1, msgs.size)
        assertEquals("tel:+18475550100", msgs[0].uri)
        assertEquals("Sump pump quit. 431 Mahogany Dr", msgs[0].text)
    }

    @Test fun plainNotification() {
        val n = Notification.Builder(app, "x").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Mary Jones").setContentText("Can you come by 12 Main St, Cary?").build()
        val msgs = MessageLog.extract(n, 5)
        assertEquals(listOf(Msg(5, "Mary Jones", "", "Can you come by 12 Main St, Cary?")), msgs)
    }

    @Test fun keepsAndDedupes() {
        val log = MessageLog.get(app)
        val now = System.currentTimeMillis()
        log.add(listOf(Msg(now, "Tim", "", "431 Mahogany Dr"), Msg(now, "Tim", "", "431 Mahogany Dr"), Msg(now - 40L * 86_400_000, "Old", "", "x")))
        log.add(listOf(Msg(now + 1, "Bob", "", "Hi")))
        assertEquals(listOf("Bob", "Tim"), log.all().map { it.sender })
        assertFalse(MessageLog.enabled(app))
    }

    @Test fun matchingStreets() {
        assertTrue(TextParse.sameStreet("431 Mahogany Dr.", "431 mahogany drive"))
        assertFalse(TextParse.sameStreet("431 Mahogany Dr", "413 Mahogany Dr"))
        assertTrue(TextParse.mentions("Hi! Can you come to 431 Mahogany Drive tomorrow", "431 Mahogany Dr"))
        assertFalse(TextParse.mentions("Call me at 431-555-1212", "431 Mahogany Dr"))
        assertTrue(Geo.searchUrl("431 Mahogany Dr", 42.2, -88.3).contains("text=431%20Mahogany%20Dr&"))
    }
}
