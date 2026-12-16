package com.bsippel.netscan.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/** Runs the real scanner against 127.0.0.0/30 with a fake printer listening on port 9100. */
class LoopbackScanTest {
    @Test fun findsFakePrinterOnLoopback() {
        val printer = ServerSocket()
        printer.bind(InetSocketAddress("127.0.0.2", 9100))
        try {
            val env = object : NetEnv {
                override val localAddress = InetAddress.getByName("127.0.0.1") as Inet4Address
                override val prefixLength = 30
                override val gateway: String? = null
                override val dnsServers = emptyList<String>()
            }
            val steps = mutableListOf<String>()
            val result = Scanner(env).run { msg, _ -> steps += msg }
            val p = result.devices.first { it.ip == "127.0.0.2" }
            assertTrue(9100 in p.openPorts)
            assertEquals(Category.PRINTER, p.category)
            assertTrue(result.devices.first { it.ip == "127.0.0.1" }.isThisPhone)
            assertEquals("Done", steps.last())
            println(Report.build(result, hideNames = false))
        } finally {
            printer.close()
        }
    }
}
