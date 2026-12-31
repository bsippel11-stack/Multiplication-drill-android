package com.bsippel.sonos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SonosTest {

    @Test fun readsRoomNameAndModelFromDescription() {
        val xml = """
            <root><device>
              <deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType>
              <friendlyName>192.168.1.9 - Sonos One</friendlyName>
              <manufacturer>Sonos, Inc.</manufacturer>
              <modelName>Sonos One</modelName>
              <roomName>Kitchen</roomName>
              <displayName>One</displayName>
              <UDN>uuid:RINCON_ABC123</UDN>
            </device></root>
        """.trimIndent()
        assertEquals("Kitchen", Sonos.tag(xml, "roomName"))
        assertEquals("Sonos, Inc.", Sonos.tag(xml, "manufacturer"))
        assertEquals("uuid:RINCON_ABC123", Sonos.tag(xml, "UDN"))
    }

    @Test fun tagHandlesAttributesAndMissing() {
        assertEquals("Den", Sonos.tag("<roomName xml:lang=\"en\">Den</roomName>", "roomName"))
        assertNull(Sonos.tag("<a>x</a>", "roomName"))
    }

    @Test fun readsLocationHeaderFromSsdpReply() {
        val reply = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\n" +
            "LOCATION: http://192.168.1.9:1400/xml/device_description.xml\r\nST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n"
        assertEquals("http://192.168.1.9:1400/xml/device_description.xml", Sonos.headerValue(reply, "location"))
        assertNull(Sonos.headerValue(reply, "server"))
    }

    @Test fun speakerLabelFallsBackToIp() {
        assertEquals("Kitchen", Speaker("Kitchen", "Sonos One", "192.168.1.9", "u").label())
        assertEquals("192.168.1.9", Speaker("", "Sonos One", "192.168.1.9", "u").label())
    }

    @Test fun toneIsAValidWavWithData() {
        val wav = Tone.wav(1)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        // 1 second, mono, 16-bit, 44100 Hz => 44100*2 bytes of PCM, plus the 44-byte header.
        assertEquals(44 + 44100 * 2, wav.size)
        assertTrue("header declares the data length", wav.size > 44)
    }

    @Test fun streamingHeaderIsWavWithNoFixedLength() {
        val h = Tone.streamingHeader(44100, 2, 16)
        assertEquals("RIFF", String(h, 0, 4, Charsets.US_ASCII))
        assertEquals("data", String(h, 36, 4, Charsets.US_ASCII))
        assertEquals(44, h.size)
    }
}
