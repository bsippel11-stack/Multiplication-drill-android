package com.bsippel.thermo

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the Bluetooth codec byte-for-byte against searly's hardware-derived fixtures (captured
 * from a real WT10 base). If these pass, the framing/CRC/zstd/envelope match what the base speaks,
 * so only the live GATT round-trip (write ff01, read ff02) remains to confirm on the WT07.
 */
class BlufiTest {
    private val fixtures: JSONObject =
        JSONObject(javaClass.getResourceAsStream("/blufi_fixtures.json")!!.readBytes().decodeToString())

    private fun hex(s: String) = ByteArray(s.length / 2) { ((s[it * 2].digitToInt(16) shl 4) or s[it * 2 + 1].digitToInt(16)).toByte() }

    @Test fun crc16KnownCheckValue() {
        // CRC-16/XMODEM check value for the ASCII string "123456789" is 0x31C3.
        assertEquals(0x31C3, Blufi.crc16("123456789".toByteArray()))
    }

    @Test fun packRoundTripsEachFixtureByteForByte() {
        for (name in listOf("command", "long")) {
            val packed = hex(fixtures.getJSONObject(name).getString("packed"))
            // Decode the real envelope back to its exact JSON, then re-pack and expect the same bytes.
            val json = Blufi.unpack(packed)
            assertTrue("$name should decode", json != null)
            assertArrayEquals("$name: re-pack must match the device bytes", packed, Blufi.pack(json!!))
        }
    }

    @Test fun framingMatchesFixtures() {
        for (name in listOf("command", "long")) {
            val fx = fixtures.getJSONObject(name)
            val packed = hex(fx.getString("packed"))
            val expected = fx.getJSONArray("frames")
            val startSeq = hex(expected.getString(0))[2].toInt() and 0xff   // the fixture's first frame's seq byte
            val (got, nextSeq) = Blufi.frames(startSeq, packed, 253)
            assertEquals("$name: frame count", expected.length(), got.size)
            assertEquals("$name: next seq", startSeq + expected.length(), nextSeq)
            for (i in got.indices) assertArrayEquals("$name frame $i", hex(expected.getString(i)), got[i])
        }
    }

    @Test fun reassemblerRebuildsThenDecodes() {
        for (name in listOf("command", "long")) {
            val fx = fixtures.getJSONObject(name)
            val frames = fx.getJSONArray("frames")
            val r = Blufi.Reassembler()
            var out: ByteArray? = null
            for (i in 0 until frames.length()) out = r.push(hex(frames.getString(i)))
            assertArrayEquals("$name: reassembled payload", hex(fx.getString("packed")), out)
            assertTrue("$name: decodes", Blufi.unpack(out!!) != null)
        }
    }

    @Test fun unpackRejectsCorruption() {
        val packed = hex(fixtures.getJSONObject("command").getString("packed"))
        val bad = packed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }  // flip a CRC byte
        assertNull(Blufi.unpack(bad))
        assertNull(Blufi.unpack(byteArrayOf(0, 1, 2)))  // too short / bad magic
    }

    @Test fun commandIsValidAndSelfConsistent() {
        // A command we build must survive its own pack/unpack and carry the fields the base expects.
        val json = Blufi.command("WT07:status:request", JSONObject(), "abc123", 1, "342242604968378370", 1700000000000L)
        val round = Blufi.unpack(Blufi.pack(json))!!
        val o = JSONObject(round)
        assertEquals("WT07", o.getString("deviceType"))
        assertEquals("BT", o.getString("protocol"))
        assertEquals("342242604968378370", o.getString("deviceId"))
        assertEquals(1700000000L, o.getLong("serverTimeSecond"))
    }

    @Test fun summarizeReadsAStatusReport() {
        val probe = JSONObject().put("probeColor", "probe1").put("cookingState", "cooking")
            .put("curTemperature", 839).put("curAmbientTemperature", 698).put("batteryValue", 100)
        val data = JSONObject().put("batteryValue", 70).put("probes", listOf(probe).let { org.json.JSONArray(it) })
        val msg = Blufi.command("WT07:status:report", data, "id", 1, "d", 0L)
        val s = Blufi.summarize(msg)!!
        assertTrue(s, s.contains("83.9°F"))
        assertTrue(s, s.contains("probe1 cooking"))
    }
}
