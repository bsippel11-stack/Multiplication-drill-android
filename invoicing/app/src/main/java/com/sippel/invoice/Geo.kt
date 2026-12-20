package com.sippel.invoice

import org.json.JSONObject

/** Address lookups (from where the phone is) through Geoapify, the same service and key the web page uses. */
object Geo {
    const val KEY = "f371a1a8660b49958b2ceb50f031656e"

    data class Address(val street: String, val city: String, val state: String, val zip: String, val lat: Double = 0.0, val lon: Double = 0.0)

    fun reverseUrl(lat: Double, lon: Double, base: String = "https://api.geoapify.com") =
        "$base/v1/geocode/reverse?lat=$lat&lon=$lon&format=json&apiKey=$KEY"

    /** Looks up a typed street (US), preferring matches near [lat], [lon]. */
    fun searchUrl(text: String, lat: Double, lon: Double, base: String = "https://api.geoapify.com") =
        "$base/v1/geocode/search?text=" + java.net.URLEncoder.encode(text, "UTF-8").replace("+", "%20") +
            "&filter=countrycode:us&bias=proximity:$lon,$lat&limit=1&format=json&apiKey=$KEY"

    fun parseAddress(json: String): Address? {
        val r = JSONObject(json).optJSONArray("results")?.optJSONObject(0) ?: return null
        val street = listOf(r.optString("housenumber"), r.optString("street"))
            .filter { it.isNotBlank() }.joinToString(" ")
        val state = r.optString("state_code").ifBlank { r.optString("state") }.uppercase()
            .let { if (it.length == 2) it else r.optString("state") }
        return Address(street, r.optString("city"), state, r.optString("postcode"), r.optDouble("lat", 0.0), r.optDouble("lon", 0.0))
    }
}
