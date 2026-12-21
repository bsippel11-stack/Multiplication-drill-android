package com.sippel.invoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StockTest {
    private fun s(schema: String, vararg hits: String) = Parts.stock(schema, hits.toList())

    @Test fun readsWhatThePageSays() {
        val inStock = s("instock", "12 in stock at Crystal Lake")
        assertEquals(Parts.StockState.IN_STOCK, inStock.state)
        assertEquals(12, inStock.qty)
        assertEquals("Crystal Lake", inStock.where)
        assertFalse(inStock.bad)

        assertEquals(Parts.StockState.LIMITED, s("", "3 in stock at Algonquin", "Limited stock").state)
        assertTrue(s("", "Out of Stock at Crystal Lake").bad)
        assertTrue(s("outofstock").bad)
        assertTrue(s("", "0 in stock at Crystal Lake").bad)
        val gone = s("instock", "This item is unavailable")
        assertEquals(Parts.StockState.DISCONTINUED, gone.state)
        assertTrue(gone.text().contains("Discontinued"))
        assertEquals(Parts.StockState.DISCONTINUED, s("https://schema.org/Discontinued".substringAfterLast('/').lowercase()).state)
        assertEquals(Parts.StockState.UNKNOWN, s("instock").state)
    }

    @Test fun parsesTheScriptAnswer() {
        val raw = org.json.JSONObject.quote("""{"schema":"https://schema.org/InStock","hits":["7 in stock at Crystal Lake"]}""")
        assertEquals(7, Parts.parseStock(raw).qty)
        assertEquals(Parts.StockState.UNKNOWN, Parts.parseStock("null").state)
    }

    @Test fun readsTheStoreCookie() {
        val v = java.net.URLEncoder.encode("""{"WORKFLOW":"LOC_HISTORY_BY_IP","THD_FORCE_LOC":"1","THD_LOCSTORE":"1913+Crystal Lake - Crystal Lake, IL+","THD_STRFINDERZIP":"60014"}""", "UTF-8")
        assertEquals("#1913 Crystal Lake, IL" to "60014", Parts.homeDepotStore("AKA_A2=A; THD_LOCALIZER=$v; other=1"))
        assertEquals(null, Parts.homeDepotStore("other=1"))
    }
}
