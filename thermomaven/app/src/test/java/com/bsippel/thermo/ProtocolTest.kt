package com.bsippel.thermo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private val headers = mapOf(
        "x-token" to "none", "x-appId" to "ap4060eff28137181bd", "x-appVersion" to "1906",
        "x-deviceSn" to "abc", "x-lang" to "en_US", "x-nonce" to "n1", "x-region" to "US",
        "x-timestamp" to "1700000000000",
    )

    @Test fun signMatchesTheReferenceImplementation() {
        // Expected values computed with the community Python clients' formula.
        assertEquals("17b71bc2b895bfb2ce85440a47befbc4", ThermoMaven.sign(headers, """{"a":1}"""))
        assertEquals("3cd896ca034983d8822682e049d7831b", ThermoMaven.sign(headers, ""))
    }

    private val g2 = Device("dev1", "WT07", "Grill", true, 80, emptyList())

    private fun probe(state: String, uuid: String? = "cook1", client: String? = "device") =
        Probe("probe2", null, state, "smart", uuid, client, 1300, 900, 700, 90, null)

    @Test fun changingARunningCookKeepsItsUuidAndOrigin() {
        val cmd = ThermoMaven.targetCommand(g2, probe("cooking"), 1650)
        assertEquals("WT07:cooking:action", cmd.getString("cmdType"))
        assertEquals("dev1", cmd.getString("deviceId"))
        val data = cmd.getJSONObject("cmdData")
        assertEquals("probe2", data.getString("probeColor"))
        assertEquals(1, data.getInt("cookingAction"))
        assertEquals("cook1", data.getString("cookUuid"))
        assertEquals("smart", data.getString("cookingMode"))
        assertEquals("device", data.getString("startClient"))
        assertTrue(data.isNull("cookingData"))
        assertEquals(1650, data.getJSONArray("setParams").getJSONObject(0).getInt("setTemperature"))
    }

    @Test fun startingACookMakesANewManualCook() {
        val data = ThermoMaven.targetCommand(g2, probe("standby"), 1750).getJSONObject("cmdData")
        assertNotEquals("cook1", data.getString("cookUuid"))
        assertEquals("manual", data.getString("cookingMode"))
        assertEquals("android", data.getString("startClient"))
        assertEquals("manual", data.getJSONObject("cookingData").getString("dataType"))
    }

    @Test fun parsesTheDeviceListAndStatusReports() {
        val list = JSONObject(
            """{"devices":[{"deviceId":"d9","deviceModel":"WT07","deviceName":"G2",
               "subTopics":["device/WT07/d9/pub"],
               "lastStatusCmd":{"cmdData":{"globalStatus":"online","batteryValue":55,
                 "probes":[{"probeColor":"probe1","cookingState":"charged","setParams":[{"setTemperature":2000}]}]}}}]}""",
        )
        val (device, topics) = Device.parseList(list).single()
        assertEquals(listOf("device/WT07/d9/pub"), topics)
        assertEquals(2, device.probes.size) // the G2's second probe still gets a card
        assertTrue(device.probes[0].isDocked)
        assertEquals(2000, device.probes[0].target)

        val updated = device.withStatus(
            JSONObject(
                """{"globalStatus":"online","probes":[{"probeColor":"probe2","cookingState":"cooking",
                   "cookUuid":"u2","curTemperature":1421,"setParams":[{"setTemperature":1650}]}]}""",
            ),
        )
        assertEquals(1421, updated.probes[1].current)
        assertTrue(updated.probes[1].isCooking)
        assertTrue(updated.probes[0].isDocked) // untouched by a report that left it out
        assertEquals(55, updated.battery)
    }

    @Test fun temperatureConversions() {
        assertEquals(165, Temp.display(1650, celsius = false))
        assertEquals(74, Temp.display(1650, celsius = true))
        assertEquals(1652, Temp.toTenthsF(74, celsius = true))
    }

    @Test fun ovenCookSettingMatchesGehomesdk() {
        // gehomesdk encodes Bake (1) at 350 °F as 01 015e and five empty 2-byte fields.
        assertEquals("01015e00000000000000000000", Ge.cookSetting(1, 350))
        assertEquals("9e0190" + "0000".repeat(5), Ge.cookSetting(Ge.Mode.AIR_FRY.code, 400))
        assertEquals(1 to 350, Ge.parseCookSetting("01015e00000000000000000000"))
        assertEquals(0 to 0, Ge.parseCookSetting(Ge.OFF))
        assertEquals("Preheating", Ge.stateText("01"))
        assertEquals("Air frying", Ge.stateText("5a"))
    }

    @Test fun setErdFrameShape() {
        val f = Ge.setErdFrame("user1", "D828C9AAAAAA", Ge.ERD_COOK_MODE, Ge.cookSetting(1, 350))
        assertEquals("websocket#api", f.getString("kind"))
        assertEquals("/v1/appliance/D828C9AAAAAA/erd/0x5100", f.getString("path"))
        assertEquals("api.brillion.geappliances.com", f.getString("host"))
        val body = f.getJSONObject("body")
        assertEquals("appliance#erdListEntry", body.getString("kind"))
        assertEquals("01015e00000000000000000000", body.getString("value"))
        assertFalse(Ge.authorizeUrl().contains("brillion.4e61://")) // the redirect is URL-encoded
    }
}
