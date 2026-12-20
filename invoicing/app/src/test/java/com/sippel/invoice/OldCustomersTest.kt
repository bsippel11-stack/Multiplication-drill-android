package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class OldCustomersTest {
    @Test fun webToolColumns() {
        // The old web form's field names.
        val c = Customer.fromRow(mapOf("Name" to "TIM SUGHROUE", "Phone" to "8475550100", "Street" to "431 Mahogany Drive",
            "City" to "Algonquin", "State" to "IL", "ZipCode" to "60102", "Amount" to "1859"))
        assertEquals(Customer("Tim Sughroue", "847-555-0100", "431 Mahogany Drive", "Algonquin", "IL", "60102"), c)
    }

    @Test fun otherColumnNames() {
        assertEquals(Customer("Mary Jones", "815-555-1212", "12 Main St", "Cary", "IL", "60013"),
            Customer.fromRow(mapOf("First Name" to "Mary", "Last Name" to "Jones", "Cell" to "(815) 555-1212",
                "Address" to "12 Main St, Cary, IL 60013", "Email" to "m@x.com")))
        assertEquals(Customer("Bob Smith", "", "5 Oak Ln", "Crystal Lake", "IL", "60014"),
            Customer.fromRow(mapOf("Customer Name" to "Bob Smith", "Street Address" to "5 Oak Ln",
                "City, State, Zip" to "Crystal Lake, IL 60014", "Invoice Number" to "77")))
        assertEquals("McDonald", Customer.fromRow(mapOf("Customer" to "McDonald"))!!.name)
        assertNull(Customer.fromRow(mapOf("Phone" to "8155551212")))
    }

    @Test fun duplicatesAcrossYearsMerge() {
        val rows2023 = listOf(
            Customer("Tim Sughroue", "", "431 Mahogany Drive", "Algonquin", "IL", "60102"),
            Customer("Mary Jones", "815-555-1212", "12 Main St", "Cary", "IL", ""),
        )
        val rows2024 = listOf(
            Customer("tim  sughroue.", "847-555-0100", "", "", "", ""),        // same name, different spacing/case
            Customer("Mary Jones", "815-555-1212", "12 Main St", "Cary", "IL", "60013"),
            Customer("Timothy Sughroue", "(847) 555-0100", "", "", "", ""),     // same phone
            Customer("Bob Smith", "", "5 Oak Ln", "Crystal Lake", "IL", "60014"),
        )
        val out = Customer.dedupe(rows2023 + rows2024).sortedBy { it.name }
        assertEquals(3, out.size)
        assertEquals(Customer("Bob Smith", "", "5 Oak Ln", "Crystal Lake", "IL", "60014"), out[0])
        assertEquals(Customer("Mary Jones", "815-555-1212", "12 Main St", "Cary", "IL", "60013"), out[1])
        val tim = out[2]
        assertEquals("847-555-0100", tim.phone)
        assertEquals("431 Mahogany Drive", tim.street)
        assertEquals("60102", tim.zip)
    }

    @Test fun headerAndTotalRowsSkipped() {
        assertNull(Customer.fromRow(mapOf("Name" to "Name", "Phone" to "Phone")))
        assertNull(Customer.fromRow(mapOf("Customer" to "TOTAL", "Amount" to "50000")))
    }

    @Test fun importKeepsOnePerNameAndMapPositions() {
        val f = File.createTempFile("data", ".json").also { it.delete() }
        val s = Store.at(f)
        assertEquals(2, s.setCustomers(listOf(Customer("Tim", street = "1 A St"), Customer("tim", "847-555-0100", "1 A St", "Algonquin"),
            Customer("Mary"))))
        val tim = s.customers().first { it.key == "tim" }
        assertEquals("847-555-0100", tim.phone)
        s.placeCustomer(tim, 42.0, -88.0)
        s.setCustomers(listOf(Customer("Tim", "847-555-0100", "1 A St", "Algonquin")))
        assertEquals(42.0, Store.at(f).customers().single().lat, 0.0)
        f.delete()
    }
}
