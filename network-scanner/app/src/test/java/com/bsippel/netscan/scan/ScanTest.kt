package com.bsippel.netscan.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress

class ScanTest {

    // ---------------------------------------------------------------- DNS

    /** Builds an mDNS response like a Chromecast sends, using name compression. */
    private fun chromecastResponse(): ByteArray {
        val out = ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v and 0xff)
        fun u16(v: Int) { u8(v shr 8); u8(v) }
        fun u32(v: Int) { u16(v ushr 16); u16(v) }
        fun labels(vararg l: String) { l.forEach { val b = it.toByteArray(); u8(b.size); out.write(b) } }
        fun pointer(offset: Int) = u16(0xc000 or offset)

        u16(0); u16(0x8400); u16(0); u16(1); u16(0); u16(3)
        // Answer: _googlecast._tcp.local PTR "Living Room TV._googlecast._tcp.local"
        val typeOffset = out.size()
        labels("_googlecast", "_tcp", "local"); u8(0)
        u16(Dns.PTR); u16(1); u32(120)
        val instRd = ByteArrayOutputStream()
        val inst = "Living Room TV".toByteArray()
        instRd.write(inst.size); instRd.write(inst)
        u16(instRd.size() + 2)
        val instanceOffset = out.size()
        out.write(instRd.toByteArray()); pointer(typeOffset)
        // SRV: instance -> port 8009, target "abc123.local"
        pointer(instanceOffset); u16(Dns.SRV); u16(0x8001); u32(120)
        val target = "abc123".toByteArray()
        u16(6 + 1 + target.size + 2)
        u16(0); u16(0); u16(8009)
        val targetOffset = out.size()
        u8(target.size); out.write(target); pointer(typeOffset + 1 + "_googlecast".length + 1 + "_tcp".length)
        // TXT
        pointer(instanceOffset); u16(Dns.TXT); u16(0x8001); u32(120)
        val txt = listOf("md=Chromecast", "fn=Living Room TV", "id=xyz").map { it.toByteArray() }
        u16(txt.sumOf { it.size + 1 })
        txt.forEach { u8(it.size); out.write(it) }
        // A: abc123.local -> 192.168.1.23
        pointer(targetOffset); u16(Dns.A); u16(0x8001); u32(120); u16(4)
        listOf(192, 168, 1, 23).forEach { u8(it) }
        return out.toByteArray()
    }

    @Test fun parsesCompressedResponse() {
        val recs = Dns.parse(chromecastResponse())
        assertEquals(4, recs.size)
        assertEquals("Living Room TV._googlecast._tcp.local", recs[0].data)
        assertEquals(Dns.Srv(8009, "abc123.local"), recs[1].data)
        assertEquals(mapOf("md" to "Chromecast", "fn" to "Living Room TV", "id" to "xyz"), recs[2].data)
        assertEquals("abc123.local", recs[3].name)
        assertEquals("192.168.1.23", recs[3].data)
    }

    @Test fun malformedPacketsAreIgnored() {
        assertTrue(Dns.parse(byteArrayOf(1, 2, 3)).isEmpty())
        val looping = chromecastResponse().copyOf(40)  // truncated mid-record
        Dns.parse(looping)  // must not throw
    }

    @Test fun queryEncoding() {
        val q = Dns.query(7, listOf("_hap._tcp.local" to Dns.PTR))
        assertEquals(12 + 1 + 4 + 1 + 4 + 1 + 5 + 1 + 4, q.size)
        assertEquals(1, q[5].toInt())                       // one question
        assertEquals(0x80, q[q.size - 2].toInt() and 0xff)  // QU bit set
    }

    @Test fun assemblesServicesByIp() {
        val r = Mdns.Result()
        r.records += Dns.parse(chromecastResponse())
        Mdns.assemble(r)
        assertEquals("Chromecast", r.servicesByIp["192.168.1.23"]!!["_googlecast._tcp"]!!["md"])
        assertEquals(setOf("Living Room TV"), r.instancesByIp["192.168.1.23"])
        assertEquals(setOf("abc123"), r.hostnamesByIp["192.168.1.23"])
    }

    @Test fun splitsInstanceNamesWithDots() {
        assertEquals("Mr. Smith's iPad" to "_airplay._tcp", Mdns.splitInstance("Mr. Smith's iPad._airplay._tcp.local"))
        assertNull(Mdns.splitInstance("abc.local"))
    }

    // ---------------------------------------------------------------- SSDP

    @Test fun parsesUpnp() {
        val headers = Ssdp.parseHeaders("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.40:8060/\r\nSERVER: Roku/12.0 UPnP/1.0\r\n\r\n")
        assertEquals("http://192.168.1.40:8060/", headers["location"])
        val xml = """<?xml version="1.0"?><root><specVersion><major>1</major></specVersion>
            <device><deviceType>urn:roku-com:device:player:1-0</deviceType>
            <friendlyName>Kids &amp; Family Roku</friendlyName><manufacturer>Roku</manufacturer>
            <modelName>Roku Express</modelName><serviceList/></device></root>"""
        val info = Ssdp.parseDescription(xml, headers["server"])
        assertEquals("Kids & Family Roku", info.friendlyName)
        assertEquals("Roku Express", info.modelName)
    }

    // ---------------------------------------------------------------- classify

    private fun classified(ip: String = "192.168.1.50", setup: Device.() -> Unit) = Device(ip).apply(setup).also { Classifier.classify(it) }

    @Test fun classifiesCommonDevices() {
        classified { services["_googlecast._tcp"] = mapOf("md" to "Chromecast", "fn" to "Living Room TV") }.run {
            assertEquals(Category.TV, category); assertEquals("Living Room TV", name); assertEquals("Google", make)
        }
        classified { services["_googlecast._tcp"] = mapOf("md" to "Google Nest Mini", "fn" to "Kitchen") }.run {
            assertEquals(Category.SPEAKER, category)
        }
        classified { services["_companion-link._tcp"] = mapOf("rpmd" to "iPhone15,2") }.run {
            assertEquals(Category.PHONE, category); assertEquals("iPhone (iPhone15,2)", model)
        }
        classified { services["_ipp._tcp"] = mapOf("ty" to "HP OfficeJet Pro 9010") }.run {
            assertEquals(Category.PRINTER, category); assertEquals("HP OfficeJet Pro 9010", model)
        }
        classified { upnp += UpnpInfo("Kids Roku", "Roku, Inc.", "Roku Express", null, "urn:roku-com:device:player:1-0", null) }.run {
            assertEquals(Category.TV, category); assertEquals("Roku", make)
        }
        classified { upnp += UpnpInfo("PS5-123", "Sony Interactive Entertainment", "PlayStation 5", null, null, null) }.run {
            assertEquals(Category.GAMING, category)
        }
        classified { hostnames += "Galaxy-S23.lan" }.run { assertEquals(Category.PHONE, category) }
        classified { openPorts += 554 }.run { assertEquals(Category.CAMERA, category) }
        classified { openPorts += 80 }.run { assertEquals(Category.UNKNOWN, category) }
        classified { isGateway = true; upnp += UpnpInfo("Router", "NETGEAR, Inc.", "RAX50", null, "urn:schemas-upnp-org:device:InternetGatewayDevice:1", null) }.run {
            assertEquals(Category.ROUTER, category); assertEquals("NETGEAR", make)
        }
    }

    @Test fun userLabelWinsForName() {
        classified { openPorts += 80; label = "Ring doorbell" }.run { assertEquals("Ring doorbell", name) }
    }

    // ---------------------------------------------------------------- report

    private fun result(): ScanResult {
        val tv = classified("192.168.1.23") {
            services["_googlecast._tcp"] = mapOf("md" to "Chromecast", "fn" to "Emma's TV"); hostnames += "emmas-tv"
        }
        val unknown = classified("192.168.1.99") { openPorts += 80 }
        return ScanResult(listOf(tv, unknown), "192.168.1.0/24", "192.168.1.1", listOf("192.168.1.1"), 0L, 21)
    }

    @Test fun reportShowsDevicesAndPrompt() {
        val text = Report.build(result(), hideNames = false)
        assertTrue(text.contains(Report.PROMPT))
        assertTrue(text.contains("## 📺 TVs & streaming (1)"))
        assertTrue(text.contains("**Emma's TV**: Google Chromecast · 192.168.1.23"))
        assertTrue(text.contains("Supports: Google Cast"))
        assertTrue(text.contains("Open ports: 80 (web)"))
    }

    @Test fun hidingNamesRemovesThem() {
        val text = Report.build(result(), hideNames = true)
        assertFalse(text.contains("Emma"))
        assertFalse(text.contains("emmas-tv"))
        assertTrue(text.contains("**Google Chromecast #1**"))
    }

    // ---------------------------------------------------------------- sweep

    @Test fun subnetMath() {
        val local = InetAddress.getByName("192.168.1.57")
        val hosts = Sweep.hosts(local, 24)
        assertEquals(254, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertEquals("192.168.1.0/24", Sweep.subnetLabel(local, 24))
        assertEquals(1022, Sweep.hosts(InetAddress.getByName("10.0.5.9"), 16).size) // capped at /22
    }
}
