package com.sippel.invoice

import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

/** Address and mileage lookups through Geoapify, the same service and key the web page uses. */
object Geo {
    const val KEY = "f371a1a8660b49958b2ceb50f031656e"
    /** Where mileage is measured to, as on the web page (the shop). */
    const val SHOP_LAT = 42.22915214285841
    const val SHOP_LON = -88.3536583571264
    private const val METERS_PER_MILE = 1609.344

    data class Address(val street: String, val city: String, val state: String, val zip: String)

    fun reverseUrl(lat: Double, lon: Double, base: String = "https://api.geoapify.com") =
        "$base/v1/geocode/reverse?lat=$lat&lon=$lon&format=json&apiKey=$KEY"

    fun routeUrl(lat: Double, lon: Double, base: String = "https://api.geoapify.com") =
        "$base/v1/routing?waypoints=$lat,$lon%7C$SHOP_LAT,$SHOP_LON&mode=drive&units=imperial&apiKey=$KEY"

    fun parseAddress(json: String): Address? {
        val r = JSONObject(json).optJSONArray("results")?.optJSONObject(0) ?: return null
        val street = listOf(r.optString("housenumber"), r.optString("street"))
            .filter { it.isNotBlank() }.joinToString(" ")
        val state = r.optString("state_code").ifBlank { r.optString("state") }.uppercase()
            .let { if (it.length == 2) it else r.optString("state") }
        return Address(street, r.optString("city"), state, r.optString("postcode"))
    }

    /** One-way driving miles to the shop, to one decimal place. */
    fun parseMiles(json: String): String? {
        val p = JSONObject(json).optJSONArray("features")?.optJSONObject(0)
            ?.optJSONObject("properties") ?: return null
        if (!p.has("distance")) return null
        var d = p.getDouble("distance")
        if (p.optString("distance_units", "meters").lowercase() != "miles") d /= METERS_PER_MILE
        return BigDecimal(d).setScale(1, RoundingMode.HALF_UP).toPlainString()
    }
}
