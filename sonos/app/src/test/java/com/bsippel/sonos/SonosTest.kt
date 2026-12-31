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

    @Test fun topologyListsCoordinatorsAndHidesSatellites() {
        // Family Room (standalone), and a stereo pair named "Living Room" whose right satellite
        // is nested + Invisible — it must not show as its own speaker.
        val blob = """
            <ZoneGroupState><ZoneGroups>
              <ZoneGroup Coordinator="RINCON_FAM" ID="RINCON_FAM:1">
                <ZoneGroupMember UUID="RINCON_FAM" Location="http://10.0.0.10:1400/xml/device_description.xml" ZoneName="Family Room" Invisible="0"/>
              </ZoneGroup>
              <ZoneGroup Coordinator="RINCON_FL" ID="RINCON_FL:2">
                <ZoneGroupMember UUID="RINCON_FL" Location="http://10.0.0.11:1400/xml/device_description.xml" ZoneName="Living Room"><Satellite UUID="RINCON_FR" Location="http://10.0.0.12:1400/xml/device_description.xml" ZoneName="Living Room (R)" Invisible="1"/></ZoneGroupMember>
              </ZoneGroup>
            </ZoneGroups></ZoneGroupState>
        """.trimIndent()
        val z = Sonos.parseTopology(blob)
        assertEquals(listOf("Family Room", "Living Room"), z.map { it.label() })
        assertEquals("10.0.0.10", z[0].ip)
        assertTrue("satellite must not be listed", z.none { it.ip == "10.0.0.12" })
    }

    @Test fun topologyFoldsAGroupToItsCoordinator() {
        // Family Room and Kitchen grouped together → one entry, the coordinator (Family Room).
        val blob = """
            <ZoneGroups><ZoneGroup Coordinator="RINCON_FAM" ID="RINCON_FAM:9">
              <ZoneGroupMember UUID="RINCON_FAM" Location="http://10.0.0.10:1400/xml/device_description.xml" ZoneName="Family Room"/>
              <ZoneGroupMember UUID="RINCON_KIT" Location="http://10.0.0.20:1400/xml/device_description.xml" ZoneName="Kitchen"/>
            </ZoneGroup></ZoneGroups>
        """.trimIndent()
        val z = Sonos.parseTopology(blob)
        assertEquals(1, z.size)
        assertEquals("Family Room", z[0].label())
        assertEquals("10.0.0.10", z[0].ip)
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
