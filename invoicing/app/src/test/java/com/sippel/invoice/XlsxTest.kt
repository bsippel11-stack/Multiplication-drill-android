package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XlsxTest {
    private fun file() = javaClass.classLoader!!.getResourceAsStream("old-tracker.xlsx")!!

    @Test fun readsEveryTab() {
        val tabs = Xlsx.read(file())
        assertEquals(listOf("2023", "2024", "Notes"), tabs.keys.toList())
        val y23 = tabs.getValue("2023")
        assertEquals(listOf("Date", "Name", "Phone", "Street", "City", "State", "ZipCode", "Amount"), y23[1])
        assertEquals("60102", y23[2][6])
        assertEquals("8155551212", y23[3][2])
    }

    @Test fun customersFromAllTabsMerged() {
        val (rows, read) = Xlsx.customersFromFile(file(), "old-tracker.xlsx")
        assertEquals("2023 (2), 2024 (3), Notes (0)", read)
        val out = Customer.dedupe(rows).sortedBy { it.name }
        assertEquals(listOf("Bob Smith", "Mary Jones", "Timothy Sughroue"), out.map { it.name })
        val tim = out[2]
        assertEquals("847-555-0100", tim.phone)
        assertEquals("Algonquin", tim.city)
        assertEquals("60102", tim.zip)
        assertTrue(tim.street.startsWith("431 Mahogany"))
        assertEquals(Customer("Bob Smith", "847-555-2222", "5 Oak Ln", "Crystal Lake", "IL", "60014"), out[0])
        assertEquals("815-555-1212", out[1].phone)
    }

    @Test fun titleRowAboveHeadings() {
        val rows = listOf(listOf("Customer list 2023"), listOf(), listOf("Name", "Phone"), listOf("Mary Jones", "8155551212"))
        assertEquals(listOf("Mary Jones"), Xlsx.customers(rows).map { it.name })
    }

    @Test fun csv() {
        val rows = Xlsx.csv("Name,Phone,Address\r\n\"Smith, Bob\",8475552222,\"5 Oak Ln, Crystal Lake, IL 60014\"\n")
        assertEquals(listOf("Smith, Bob", "8475552222", "5 Oak Ln, Crystal Lake, IL 60014"), rows[1])
        val (list, read) = Xlsx.customersFromFile("Name,Phone\nMary Jones,8155551212\n".byteInputStream(), "old.csv")
        assertEquals("old (1)", read)
        assertEquals("815-555-1212", list.single().phone)
    }
}
