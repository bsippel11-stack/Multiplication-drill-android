package com.sippel.invoice

import android.telephony.TelephonyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallsTest {
    @Test fun findsThePastCustomerOrTheContact() {
        val old = Job(created = 1, invoice = Invoice(name = "Jane Smith", phone = "815-555-1212", street = "12 Oak St", city = "Cary"))
        val newer = Job(created = 2, invoice = Invoice(name = "Jane Smith", phone = "(815) 555-1212", street = "40 Elm Ave", city = "Cary"))
        val f = Calls.lookUp(listOf(old, newer, Job(invoice = Invoice(name = "Bob", phone = "847-555-0000"))), "+18155551212") { null }!!
        assertEquals("Jane Smith", f.name)
        assertEquals("40 Elm Ave", f.from!!.street)
        assertEquals(Calls.Found("Mike (contact)", null), Calls.lookUp(emptyList(), "8475559999") { "Mike (contact)" })
        assertNull(Calls.lookUp(emptyList(), "8475559999") { null })
    }

    @Test fun remembersTheCallerAndForgetsOnANewCall() {
        val c = RuntimeEnvironment.getApplication()
        val phone = org.robolectric.Shadows.shadowOf(c.getSystemService(TelephonyManager::class.java))
        phone.setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        // Ringing, sent twice: without and with the number.
        Calls.heard(c, TelephonyManager.EXTRA_STATE_RINGING, null, now = 1000)
        Calls.heard(c, TelephonyManager.EXTRA_STATE_RINGING, "+18155551212", now = 1000)
        Calls.heard(c, TelephonyManager.EXTRA_STATE_OFFHOOK, null, now = 2000)
        assertEquals("+18155551212", Calls.current(c, now = 60_000)?.number)
        assertEquals(true, Calls.current(c, now = 60_000)?.onCall)
        // Hung up: offered for half an hour.
        phone.setCallState(TelephonyManager.CALL_STATE_IDLE)
        Calls.heard(c, TelephonyManager.EXTRA_STATE_IDLE, null, now = 100_000)
        assertEquals(false, Calls.current(c, now = 200_000)?.onCall)
        assertNull(Calls.current(c, now = 100_000 + Calls.RECENT_MS + 1))
        // A new call whose number isn't shared: the last caller isn't shown.
        phone.setCallState(TelephonyManager.CALL_STATE_OFFHOOK)
        Calls.heard(c, TelephonyManager.EXTRA_STATE_OFFHOOK, null, now = 300_000)
        assertNull(Calls.current(c, now = 301_000))
        assertEquals("815-555-1212", TextParse.formatPhone("+18155551212"))
    }
}
