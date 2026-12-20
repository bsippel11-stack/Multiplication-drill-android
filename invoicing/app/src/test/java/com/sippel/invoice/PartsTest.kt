package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartsTest {

    private fun answers(vararg p: Pair<String, String>) = mutableMapOf(*p)

    @Test fun waterHeaterAsksVentingOnlyForGas() {
        val wh = Parts.WATER_HEATER
        val a = answers("Brand" to "Rheem", "Size" to "50 gal", "Gas or electric" to "Electric")
        assertNull(wh.next(a))
        a["Gas or electric"] = "Gas"
        assertEquals("Venting", wh.next(a)?.title)
        a["Venting"] = "Power vent"
        assertNull(wh.next(a))
    }

    @Test fun waterHeaterPartsAndStores() {
        val wh = Parts.WATER_HEATER
        val gas = answers("Brand" to "Bradford White", "Size" to "40 gal", "Gas or electric" to "Gas", "Venting" to "Atmospheric")
        val parts = wh.parts(gas)
        assertEquals(3, parts.size)
        assertEquals(Parts.Shop.FERGUSON, parts[0].shop)
        assertEquals("Bradford White 40 gal gas, atmospheric water heater", parts[0].name)
        assertEquals("Bradford White 40 gallon gas atmospheric vent water heater", parts[0].query)
        assertEquals(2, parts[1].qty)
        assertTrue(parts[1].name.contains("ProPress dielectric"))
        assertTrue(parts[2].name.contains("5 ft"))
        // Electric: same fittings, no venting in the key, Rheem at Home Depot.
        val el = answers("Brand" to "Rheem", "Size" to "50 gal", "Gas or electric" to "Electric", "Venting" to "Power vent")
        assertEquals("Water heater|Rheem|50 gal|Electric", wh.key(el))
        assertEquals(Parts.Shop.HOME_DEPOT, wh.parts(el)[0].shop)
        assertEquals(3, wh.parts(el).size)
    }

    @Test fun sumpPumpAndDisposal() {
        val sp = Parts.SUMP_PUMP.parts(answers("Horsepower" to "1/3 HP"))
        assertEquals(Parts.Shop.FERGUSON, sp[0].shop)
        assertEquals("Zoeller 1/3 HP sump pump", sp[0].name)
        assertEquals(4, sp.size)
        assertTrue(sp.any { "PVC pipe, 10 ft" in it.name } && sp.any { "male" in it.name } && sp.any { "check valve" in it.name })
        val gd = Parts.DISPOSAL.parts(answers("Horsepower" to "3/4 HP"))
        assertEquals(1, gd.size)
        assertEquals(Parts.Shop.HOME_DEPOT, gd[0].shop)
        assertTrue(gd[0].name.startsWith("InSinkErator"))
    }

    @Test fun totalsWithTax() {
        val p = { name: String, qty: Int, each: Double -> Parts.Priced(Parts.Part(name, name, qty, name, null), each, "", null) }
        val t = Parts.totals(listOf(p("WH", 1, 1000.0), p("Dielectric", 2, 25.5), p("Copper", 1, 30.0)), 7.0)
        assertEquals(1081.0, t.subtotal, 0.001)
        assertEquals(75.67, t.tax, 0.001)
        assertEquals(1156.67, t.total, 0.001)
        assertEquals("$1,156.67", Parts.money(t.total))
        assertEquals(7.25, Parts.taxRate("7.25%")!!, 0.0)
        assertNull(Parts.taxRate("abc"))
    }

    @Test fun readsWhatThePageScriptFound() {
        val f = Parts.parseFound("\"{\\\"title\\\":\\\"Rheem 50 Gal\\\",\\\"url\\\":\\\"https://x\\\",\\\"price\\\":849,\\\"guess\\\":null}\"")!!
        assertEquals(849.0, f.price!!, 0.0)
        assertEquals("Rheem 50 Gal", f.title)
        assertNull(f.guess)
        val g = Parts.parseFound("\"{\\\"title\\\":\\\"\\\",\\\"price\\\":null,\\\"guess\\\":12.5}\"")!!
        assertNull(g.price)
        assertEquals(12.5, g.guess!!, 0.0)
        assertNull(Parts.parseFound("null"))
    }

    @Test fun searchUrlsAndMatching() {
        assertEquals("https://www.homedepot.com/s/3%2F4%20in.%20copper", Parts.Shop.HOME_DEPOT.searchUrl("3/4 in. copper"))
        assertTrue(Parts.Shop.FERGUSON.searchUrl("Zoeller sump").startsWith("https://www.ferguson.com/search/?q=Zoeller+sump"))
        val l = Parts.Link("u", "Charlotte Pipe 1-1/2 in. x 10 ft. PVC", Parts.Shop.HOME_DEPOT, 12.0, 0, "1-1/2\" PVC pipe, 10 ft")
        assertTrue(Parts.matches("k", l, "pvc 1-1/2"))
        assertTrue(Parts.matches("k", l, "home depot"))
        assertFalse(Parts.matches("k", l, "copper"))
        assertEquals(Parts.Shop.FERGUSON, Parts.shopOf("https://www.ferguson.com/product/x"))
    }
}
