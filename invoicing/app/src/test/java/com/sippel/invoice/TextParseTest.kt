package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextParseTest {

    @Test fun fullTextMessage() {
        val l = TextParse.parse("Hi Brett, this is Tim Sughroue. Sump pump quit, can you come by 431 Mahogany Drive, Algonquin IL 60102? My cell is (847) 555-0100")
        assertEquals("Tim Sughroue", l.name)
        assertEquals("847-555-0100", l.phone)
        assertEquals("431 Mahogany Drive", l.street)
        assertEquals("Algonquin", l.city)
        assertEquals("IL", l.state)
        assertEquals("60102", l.zip)
    }

    @Test fun addressShapes() {
        fun a(s: String) = TextParse.address(s)
        assertEquals(Lead(street = "890 Broadway Ave", city = "Village of Lakewood", state = "IL", zip = "60014"),
            a("890 Broadway Ave, Village of Lakewood, IL 60014"))
        assertEquals(Lead(street = "12 N. Main St", city = "Crystal Lake"), a("We're at 12 N. Main St, Crystal Lake."))
        assertEquals(Lead(street = "5110 Route 14"), a("5110 Route 14 by the gas station"))
        assertEquals(Lead(street = "77 Oak Ln Apt 4B", city = "Cary", zip = "60013"), a("77 Oak Ln Apt 4B Cary 60013"))
        assertEquals(Lead(street = "431 Mahogany Drive"), a("431 Mahogany Drive tomorrow at 3 works"))
        assertEquals(Lead(street = "3 Lake Shore Dr", city = "Naples", state = "Florida"), a("3 Lake Shore Dr Naples Florida"))
        assertNull(a("Can you come Tuesday at 10?"))
        assertNull(a("It's been leaking for 3 days"))
    }

    @Test fun names() {
        assertEquals("Mary Jones", TextParse.name("Hello it's Mary Jones from church"))
        assertEquals("Bob", TextParse.name("Water heater is leaking.\nThanks,\nBob"))
        assertEquals("Sam Lee", TextParse.name("Name: Sam Lee"))
        assertEquals("Jen", TextParse.name("Come by 12 Main St\n- Jen"))
        assertNull(TextParse.name("I'm having a leak under the sink"))
        assertNull(TextParse.name("I'm Home after 5"))
    }

    @Test fun phones() {
        assertEquals("815-555-1212", TextParse.phone("call 815.555.1212 please"))
        assertEquals("815-555-1212", TextParse.phone("+1 815 555 1212"))
        assertEquals("815-555-1212", TextParse.phone("my number 847.436.0414 or 8155551212"))
        assertNull(TextParse.phone("order 12345678901234"))
        assertEquals("847-555-0100", TextParse.formatPhone("+18475550100"))
        assertEquals("Verizon", TextParse.formatPhone("Verizon"))
    }

    @Test fun tappedAddress() {
        assertEquals("431 Mahogany Drive, Algonquin, IL", TextParse.fromGeo("geo:0,0?q=431+Mahogany+Drive%2C+Algonquin%2C+IL"))
        assertEquals("12 Main St", TextParse.fromGeo("geo:0,0?q=12%20Main%20St(Home)"))
        assertEquals("42.1,-88.2", TextParse.fromGeo("geo:42.1,-88.2"))
        assertNull(TextParse.fromGeo("https://maps.google.com"))
        assertEquals("431" to "Mahogany", TextParse.searchKey("431 Mahogany Drive"))
        assertEquals("12" to "Main", TextParse.searchKey("12 N. Main St"))
    }
}
