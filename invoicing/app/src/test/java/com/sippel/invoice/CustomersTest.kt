package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class CustomersTest {
    private val jane1 = Job(id = "j1", created = 100, number = "12012026-01", pdfAt = 1,
        invoice = Invoice(name = "Jane Smith", phone = "815-555-1212", street = "12 Oak St", city = "Cary",
            items = listOf(Item("Water heater install", "1800")), paid = true))
    private val jane2 = Job(id = "j2", created = 300, number = "12182026-02", pdfAt = 2,
        invoice = Invoice(name = "jane smith.", phone = "(815) 555-1212", items = listOf(Item("Sump pump", "650"))))
    // Same phone, name typed differently: still Jane.
    private val jane3 = Job(id = "j3", created = 400, invoice = Invoice(kind = Invoice.KINDS[0], name = "J. Smith", phone = "+1 815 555 1212",
        items = listOf(Item("Softener quote", "2200"))))
    private val bob = Job(id = "b1", created = 200, invoice = Invoice(name = "Bob Lee", phone = "847-555-0000", street = "9 Pine Rd"))
    private val oldOnly = Customer("Mary Jones", "630-555-7777", "5 Elm Ct", "Algonquin")
    private val oldJane = Customer("Jane Smith", "", "12 Oak St", "Cary")

    @Test fun onePersonPerNameOrPhone() {
        val all = Customers.profiles(listOf(jane1, jane2, jane3, bob), listOf(oldOnly, oldJane))
        assertEquals(3, all.size)
        val jane = Customers.find(all, "j1")!!
        assertEquals(listOf("j3", "j2", "j1"), jane.jobs.map { it.id })
        assertEquals("12 Oak St", jane.street) // the newest job with a street
        assertTrue(jane.old != null)
        assertEquals(BigDecimal("2450"), jane.billed.stripTrailingZeros().let { BigDecimal(it.toPlainString()) })
        assertEquals(0, BigDecimal("1800").compareTo(jane.paid))
        assertEquals(0, BigDecimal("650").compareTo(jane.owed))
        assertEquals(1, jane.openQuotes.size)
        assertEquals("Mary Jones", Customers.find(all, "old:Mary Jones")!!.name)
    }

    @Test fun searchByAnything() {
        val all = Customers.profiles(listOf(jane1, jane2, jane3, bob), listOf(oldOnly))
        fun names(q: String) = Customers.search(all, q).map { it.name }
        assertEquals(listOf("J. Smith"), names("1212"))          // last 4 of the phone (newest job's name shown)
        assertEquals(listOf("J. Smith"), names("8155551212"))
        assertEquals(listOf("J. Smith"), names("sump"))          // the work
        assertEquals(listOf("J. Smith"), names("12182026"))      // job number
        assertEquals(listOf("Bob Lee"), names("pine"))           // street
        assertEquals(listOf("Mary Jones"), names("mary elm"))    // every word must match
        assertEquals(listOf("J. Smith", "Bob Lee", "Mary Jones"), names(""))  // newest first
    }

    @Test fun sameHouseIsTheSameCustomer() {
        val a = Job(id = "a", created = 1, invoice = Invoice(name = "Tom Hill", phone = "815-555-0001", street = "431 Mahogany Drive"))
        val b = Job(id = "b", created = 2, invoice = Invoice(name = "Sue Hill", phone = "815-555-0002", street = "431 mahogany dr."))
        val c = Job(id = "c", created = 3, invoice = Invoice(name = "Al Park", street = "433 Mahogany Dr"))
        val all = Customers.profiles(listOf(a, b, c), emptyList())
        assertEquals(2, all.size)
        val hills = Customers.find(all, "a")!!
        assertEquals(listOf("Sue Hill", "Tom Hill"), hills.names)
        assertEquals(listOf("Sue Hill"), Customers.search(all, "tom").map { it.name })   // found by an older name
        assertEquals(listOf("Sue Hill"), Customers.search(all, "0001").map { it.name })  // or an older phone
        assertEquals("431 mahogany dr", Customers.addressKey("431 Mahogany Drive"))
        assertEquals(null, Customers.addressKey("Mahogany Drive"))
    }
}

class ExpenseTest {
    @org.junit.Test fun partsCostAddsUp() {
        org.junit.Assert.assertEquals("1157.25", Invoice.addExpense("", "1157.25"))
        org.junit.Assert.assertEquals("1469.65", Invoice.addExpense("1157.25", "312.40"))
        org.junit.Assert.assertEquals("1469.65", Invoice.addExpense("$1,157.25", "312.4"))
        org.junit.Assert.assertEquals("gas run + $12.35", Invoice.addExpense("gas run", "12.35"))
        org.junit.Assert.assertEquals("40", Invoice.addExpense("40", "oops"))
    }
}
