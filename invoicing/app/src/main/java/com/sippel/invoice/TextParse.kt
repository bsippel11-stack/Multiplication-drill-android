package com.sippel.invoice

import java.net.URLDecoder

/** Who and where, pulled out of a text message or a tapped address. */
data class Lead(
    val name: String = "",
    val phone: String = "",
    val street: String = "",
    val city: String = "",
    val state: String = "",
    val zip: String = "",
    /** Where the address is on the map, once looked up (0 = not known). */
    val lat: Double = 0.0,
    val lon: Double = 0.0,
) {
    fun hasAddress() = street.isNotBlank()
    fun address(): String = listOf(street, listOf(city, listOf(state, zip).filter { it.isNotBlank() }.joinToString(" "))
        .filter { it.isNotBlank() }.joinToString(", ")).filter { it.isNotBlank() }.joinToString(", ")
}

object TextParse {

    private const val SUFFIX = "(?:Street|St|Avenue|Ave|Av|Road|Rd|Drive|Dr|Lane|Ln|Court|Ct|Boulevard|Blvd|Way|" +
        "Place|Pl|Circle|Cir|Terrace|Ter|Parkway|Pkwy|Highway|Hwy|Trail|Trl|Run|Path|Square|Sq|Loop|Crossing|Xing|" +
        "Pass|Point|Pt|Ridge|Cove|Row|Alley|Pike|Glen|Bend|Commons|Green|Heights|Hts|Hill|Walk|Close)"

    private val STREET = Regex(
        "(?i)\\b(\\d{1,6}[A-Z]?)\\s+" +
            "((?:(?:N|S|E|W|NE|NW|SE|SW|North|South|East|West)\\.?\\s+)?" +
            "(?:(?:Route|Rte|Rt|Highway|Hwy|US|IL|State Route)\\s*-?\\s*\\d+[A-Z]?" +
            "|[A-Za-z0-9'.-]+(?:\\s+[A-Za-z0-9'.-]+){0,3}?\\s+$SUFFIX\\b\\.?)" +
            "(?:\\s+(?:N|S|E|W|NE|NW|SE|SW)\\b\\.?)?" +
            "(?:\\s*,?\\s*(?:Apt|Apartment|Unit|Suite|Ste|#)\\.?\\s*#?[A-Za-z0-9-]+)?)"
    )

    private val STATE_CODES = ("AL AK AZ AR CA CO CT DE FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ " +
        "NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY DC").split(" ")
    private val STATE_NAMES = listOf("Alabama", "Alaska", "Arizona", "Arkansas", "California", "Colorado", "Connecticut",
        "Delaware", "Florida", "Georgia", "Hawaii", "Idaho", "Illinois", "Indiana", "Iowa", "Kansas", "Kentucky",
        "Louisiana", "Maine", "Maryland", "Massachusetts", "Michigan", "Minnesota", "Mississippi", "Missouri", "Montana",
        "Nebraska", "Nevada", "New Hampshire", "New Jersey", "New Mexico", "New York", "North Carolina", "North Dakota",
        "Ohio", "Oklahoma", "Oregon", "Pennsylvania", "Rhode Island", "South Carolina", "South Dakota", "Tennessee",
        "Texas", "Utah", "Vermont", "Virginia", "Washington", "West Virginia", "Wisconsin", "Wyoming")
    private val STATE = "(${STATE_CODES.joinToString("|")}|(?i:${STATE_NAMES.joinToString("|")}))"

    private val CITY_STATE = Regex("^\\s*,?\\s*([A-Za-z][A-Za-z .'-]{1,30}?)\\s*,?\\s+$STATE\\b\\.?(?:\\s*,?\\s*(\\d{5})(?:-\\d{4})?)?")
    private val CITY_ZIP = Regex("^\\s*,?\\s*([A-Za-z][A-Za-z .'-]{1,30}?)\\s*,?\\s+(\\d{5})(?:-\\d{4})?\\b")
    private val CITY_ALONE = Regex("^\\s*,\\s*([A-Za-z][A-Za-z .'-]{1,30}?)\\s*(?:$|[,.!?\\n])")
    private val ZIP_ALONE = Regex("^\\s*,?\\s*(\\d{5})(?:-\\d{4})?\\b")

    private val PHONE = Regex("(?<![\\d-])(?:\\+?1[\\s.-]?)?\\(?([2-9]\\d{2})\\)?[\\s.-]?(\\d{3})[\\s.-]?(\\d{4})(?![\\d-])")
    /** The business's own number (on the logo), never a customer's. */
    private const val OWN_NUMBER = "8474360414"

    private const val NAME = "([A-Z][a-zA-Z'-]+(?:[ \\t]+[A-Z][a-zA-Z'-]+){0,2})"
    private val NAME_PATTERNS = listOf(
        Regex("(?i:\\b(?:this is|my name is|name is|it's|it is|i'm|i am)\\s+)$NAME"),
        Regex("(?i:\\bname\\s*[:\\-]\\s*)$NAME"),
        Regex("(?i:\\b(?:thanks|thank you|regards|sincerely)[,!.]?\\s*\\n\\s*)$NAME\\s*$"),
        Regex("(?m)^\\s*[-–—~]\\s*$NAME\\s*$"),
    )
    private val NOT_NAMES = setOf("Here", "Home", "Calling", "Having", "Looking", "Not", "Sorry", "Back", "Just", "Still",
        "Going", "Available", "Free", "Out", "At", "In", "On", "The", "Your", "Sippel", "Brett", "Ok", "Okay", "Good")

    /** "geo:0,0?q=431+Mahogany+Drive,+Algonquin" → "431 Mahogany Drive, Algonquin"; coordinates if that's all there is. */
    fun fromGeo(uri: String): String? {
        if (!uri.startsWith("geo:", ignoreCase = true)) return null
        val body = uri.substring(4)
        val q = body.substringAfter('?', "").split('&')
            .firstOrNull { it.startsWith("q=", ignoreCase = true) }?.substring(2)
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.replace(Regex("\\(.*\\)$"), "")?.trim()
        if (!q.isNullOrBlank()) return q
        val coords = body.substringBefore('?').substringBefore(';')
        return coords.takeIf { it != "0,0" && it.isNotBlank() }
    }

    fun parse(text: String): Lead {
        val address = address(text)
        return (address ?: Lead()).copy(name = name(text).orEmpty(), phone = phone(text).orEmpty())
    }

    fun address(text: String): Lead? {
        val m = STREET.find(text) ?: return null
        val street = m.groupValues[1] + " " + m.groupValues[2].trim().trimEnd(',').replace(Regex("\\s+"), " ")
        val rest = text.substring(m.range.last + 1).lineSequence().firstOrNull().orEmpty()
        CITY_STATE.find(rest)?.let { return Lead(street = street, city = it.groupValues[1].trim(), state = it.groupValues[2], zip = it.groupValues[3]) }
        CITY_ZIP.find(rest)?.let { return Lead(street = street, city = it.groupValues[1].trim(), zip = it.groupValues[2]) }
        CITY_ALONE.find(rest)?.let { return Lead(street = street, city = it.groupValues[1].trim()) }
        ZIP_ALONE.find(rest)?.let { return Lead(street = street, zip = it.groupValues[1]) }
        return Lead(street = street)
    }

    fun phone(text: String): String? = PHONE.findAll(text)
        .map { it.groupValues[1] + it.groupValues[2] + it.groupValues[3] }
        .firstOrNull { it != OWN_NUMBER }?.let(::format)

    /** "+18475550100" → "847-555-0100"; anything else stays as it was. */
    fun formatPhone(raw: String): String {
        val digits = raw.filter { it.isDigit() }.let { if (it.length == 11 && it.startsWith("1")) it.substring(1) else it }
        return if (digits.length == 10) format(digits) else raw
    }

    private fun format(d: String) = "${d.substring(0, 3)}-${d.substring(3, 6)}-${d.substring(6)}"

    fun name(text: String): String? {
        for (p in NAME_PATTERNS) {
            for (m in p.findAll(text)) {
                val words = m.groupValues[1].split(Regex("\\s+")).takeWhile { it !in NOT_NAMES }
                if (words.isNotEmpty()) return words.joinToString(" ")
            }
        }
        return null
    }

    /** True if two streets are the same place ("431 Mahogany Dr." and "431 mahogany drive"). */
    fun sameStreet(a: String, b: String): Boolean {
        val ka = searchKey(a) ?: return false
        val kb = searchKey(b) ?: return false
        return ka.first.equals(kb.first, true) && ka.second.equals(kb.second, true)
    }

    /** Does this text mention this street? */
    fun mentions(text: String, street: String): Boolean {
        val k = searchKey(street) ?: return false
        return Regex("\\b${Regex.escape(k.first)}\\s+(?:\\S+\\s+){0,2}${Regex.escape(k.second)}", RegexOption.IGNORE_CASE)
            .containsMatchIn(text)
    }

    /** Words to look for in a text to find the one this address came from. */
    fun searchKey(street: String): Pair<String, String>? {
        val parts = street.trim().split(Regex("\\s+"))
        if (parts.size < 2 || !parts[0].first().isDigit()) return null
        val word = parts.drop(1).firstOrNull { it.trimEnd('.').length > 2 } ?: parts[1]
        return parts[0] to word.trimEnd('.', ',')
    }
}
