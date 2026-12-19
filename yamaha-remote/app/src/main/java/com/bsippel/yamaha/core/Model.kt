package com.bsippel.yamaha.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

enum class Mode(val title: String, val subtitle: String) {
    // The names stay MUSIC and MOVIE: saved settings are stored under them.
    MUSIC("Stereo", "For music and YouTube"),
    MOVIE("Surround", "For movies and TV"),
}

/** Which protocol does a job. */
enum class Method(val title: String) {
    YXC("MusicCast API (Yamaha Extended Control)"),
    YNC("Yamaha XML API"),
}

/** A setting with a numeric range, as the receiver reports it. */
data class Range(val min: Double, val max: Double, val step: Double) {
    fun clamp(v: Double): Double {
        val stepped = if (step > 0) min + ((v - min) / step).roundToInt() * step else v
        return stepped.coerceIn(min, max)
    }

    fun toJson() = JSONObject().put("min", min).put("max", max).put("step", step)

    companion object {
        fun fromJson(o: JSONObject?) = o?.let { Range(it.getDouble("min"), it.getDouble("max"), it.getDouble("step")) }
    }
}

/** Names for the speaker channels the receiver reports, whatever spelling it uses. */
object Channels {
    private val known = listOf(
        listOf("frontl", "frontleft", "fl") to "Front Left",
        listOf("frontr", "frontright", "fr") to "Front Right",
        listOf("center", "centre", "c", "ctr") to "Center",
        listOf("surl", "surroundl", "surroundleft", "sl", "surrl") to "Surround Left",
        listOf("surr", "surroundr", "surroundright", "sr", "surrr") to "Surround Right",
        listOf("surback", "surroundback", "sb") to "Surround Back",
        listOf("surbackl", "surroundbackl", "surroundbackleft", "sbl") to "Surround Back Left",
        listOf("surbackr", "surroundbackr", "surroundbackright", "sbr") to "Surround Back Right",
        listOf("frontpresencel", "presencel", "fpl", "frontheightl", "heightl") to "Front Presence Left",
        listOf("frontpresencer", "presencer", "fpr", "frontheightr", "heightr") to "Front Presence Right",
        listOf("subwoofer", "subwoofer1", "sw", "sw1", "swfr", "sub", "sub1") to "Subwoofer",
        listOf("subwoofer2", "sw2", "sub2") to "Subwoofer 2",
    )

    private fun norm(tag: String) = tag.lowercase().filter { it.isLetterOrDigit() }

    fun label(tag: String): String {
        val n = norm(tag)
        return known.firstOrNull { n in it.first }?.second ?: tag.replace('_', ' ')
    }

    /** Sort key: front, center, surrounds, then subwoofers, unknown ones last. */
    fun order(tag: String): Int {
        val n = norm(tag)
        val i = known.indexOfFirst { n in it.first }
        return if (i < 0) 100 else i
    }

    fun isSubwoofer(tag: String) = order(tag) in 10..11

    /**
     * Surround back and front presence: hidden from the Adjust screen (a 5.1 setup doesn't use
     * them). Their levels are still kept as the receiver has them.
     */
    fun isExtra(tag: String) = order(tag) in 5..9
}

/** Sound programs, by their MusicCast id, with the XML API's name and a plain-English label. */
object Programs {
    private data class P(val id: String, val xml: String?, val label: String)

    private val all = listOf(
        P("2ch_stereo", "2ch Stereo", "Stereo (front speakers)"),
        P("all_ch_stereo", "All-Ch Stereo", "Stereo on all speakers (fills a big room)"),
        P("7ch_stereo", "7ch Stereo", "Stereo on all speakers (fills a big room)"),
        P("9ch_stereo", "9ch Stereo", "Stereo on all speakers (fills a big room)"),
        P("5ch_stereo", "5ch Stereo", "Stereo on all speakers (fills a big room)"),
        P("straight", null, "Straight (plays the source as it is)"),
        P("surr_decoder", "Surround Decoder", "Surround (turns stereo into surround too)"),
        P("standard", "Standard", "Movie: Standard"),
        P("spectacle", "Spectacle", "Movie: Spectacle"),
        P("sci-fi", "Sci-Fi", "Movie: Sci-Fi"),
        P("adventure", "Adventure", "Movie: Adventure"),
        P("drama", "Drama", "Movie: Drama"),
        P("mono_movie", "Mono Movie", "Movie: Mono Movie"),
        P("enhanced", "Enhanced", "Enhanced"),
        P("sports", "Sports", "Sports"),
        P("action_game", "Action Game", "Game: Action"),
        P("roleplaying_game", "Roleplaying Game", "Game: Roleplaying"),
        P("music_video", "Music Video", "Music Video"),
        P("munich", "Hall in Munich", "Concert hall: Munich"),
        P("vienna", "Hall in Vienna", "Concert hall: Vienna"),
        P("chamber", "Chamber", "Chamber"),
        P("cellar_club", "Cellar Club", "Club: Cellar Club"),
        P("roxy_theatre", "The Roxy Theatre", "Club: The Roxy Theatre"),
        P("bottom_line", "The Bottom Line", "Club: The Bottom Line"),
    )

    fun label(id: String) = all.firstOrNull { it.id == id }?.label
        ?: id.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /** XML API name, or null for Straight (a separate switch there). */
    fun xmlName(id: String) = all.firstOrNull { it.id == id }?.xml
        ?: id.replace('_', ' ').split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    fun idForXml(xmlName: String) = all.firstOrNull { it.xml.equals(xmlName, ignoreCase = true) }?.id
        ?: xmlName.lowercase().replace(' ', '_')

    /** The ids the XML API probably knows, by looking for their names in desc.xml. */
    fun inXmlDescription(desc: String) = all.filter { it.xml == null || desc.contains(it.xml) }.map { it.id }

    private val stereoPicks = listOf("2ch_stereo")
    private val bigRoomStereo = listOf("all_ch_stereo", "9ch_stereo", "7ch_stereo", "5ch_stereo")
    private val moviePicks = listOf("surr_decoder", "straight", "standard")

    fun defaultMusic(supported: List<String>) = stereoPicks.firstOrNull { it in supported }
        ?: bigRoomStereo.firstOrNull { it in supported } ?: supported.firstOrNull()

    fun bigRoomStereo(supported: List<String>) = bigRoomStereo.firstOrNull { it in supported }

    fun defaultMovie(supported: List<String>) = moviePicks.firstOrNull { it in supported } ?: supported.firstOrNull()

    private val forStereo = listOf("2ch_stereo", "all_ch_stereo", "9ch_stereo", "7ch_stereo", "5ch_stereo", "straight",
        "munich", "vienna", "chamber", "cellar_club", "roxy_theatre", "bottom_line", "music_video")
    private val forSurround = listOf("surr_decoder", "straight", "standard", "spectacle", "sci-fi", "adventure",
        "drama", "mono_movie", "sports")

    /** The sound modes that fit a button, in a sensible order: music ones for Stereo, movie ones for Surround. */
    fun forMode(mode: Mode, supported: List<String>): List<String> =
        forMenu((if (mode == Mode.MUSIC) forStereo else forSurround).filter { it in supported })

    /** Every stereo flavour reads the same to a person, so show only one "all speakers" entry. */
    fun forMenu(supported: List<String>): List<String> {
        val big = bigRoomStereo(supported)
        return supported.filter { it !in bigRoomStereo || it == big }
    }
}

/** What one button (Music or Movie) sets on the receiver. Null means "leave as it is". */
data class Profile(
    val program: String? = null,
    val input: String? = null,
    val levels: Map<String, Double> = emptyMap(),
    val subwoofer: Double? = null,
    val dialogue: Double? = null,
    val bass: Double? = null,
    val treble: Double? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        program?.let { put("program", it) }
        input?.let { put("input", it) }
        put("levels", JSONObject().apply { levels.forEach { (k, v) -> put(k, v) } })
        subwoofer?.let { put("subwoofer", it) }
        dialogue?.let { put("dialogue", it) }
        bass?.let { put("bass", it) }
        treble?.let { put("treble", it) }
    }

    companion object {
        fun fromJson(o: JSONObject): Profile {
            val lv = o.optJSONObject("levels")
            val levels = lv?.keys()?.asSequence()?.associateWith { lv.getDouble(it) } ?: emptyMap()
            fun d(k: String) = if (o.has(k)) o.getDouble(k) else null
            fun s(k: String) = if (o.has(k)) o.getString(k) else null
            return Profile(s("program"), s("input"), levels, d("subwoofer"), d("dialogue"), d("bass"), d("treble"))
        }
    }
}

/** One line of the setup report: a way of doing something, and whether this receiver allows it. */
data class Check(val ok: Boolean, val text: String)

/** Everything setup learned about the receiver, and the best way found for each job. */
data class Capabilities(
    val host: String,
    val name: String,
    /** Power, volume, input and sound program go through this. */
    val control: Method,
    val programs: List<String>,
    val inputs: List<String>,
    val volume: Range?,
    /** XML path to the per-speaker levels, e.g. [System, Speaker_Preout, Pattern_1, Lvl], or null. */
    val levelPath: List<String>?,
    val channels: List<String>,
    /** The receiver only takes all speaker levels in one request. */
    val levelWriteAll: Boolean = false,
    val levelRange: Range,
    /** The levels found at setup (the receiver's own calibration), for "reset". */
    val calibrated: Map<String, Double>,
    val subwoofer: Range?,
    val dialogue: Range?,
    val tone: Range?,
    val pureDirect: Boolean,
    val checks: List<Check>,
) {
    val perSpeaker get() = levelPath != null && channels.isNotEmpty()

    fun toJson(): JSONObject = JSONObject().apply {
        put("host", host)
        put("name", name)
        put("control", control.name)
        put("programs", JSONArray(programs))
        put("inputs", JSONArray(inputs))
        volume?.let { put("volume", it.toJson()) }
        levelPath?.let { put("levelPath", JSONArray(it)) }
        put("levelWriteAll", levelWriteAll)
        put("channels", JSONArray(channels))
        put("levelRange", levelRange.toJson())
        put("calibrated", JSONObject().apply { calibrated.forEach { (k, v) -> put(k, v) } })
        subwoofer?.let { put("subwoofer", it.toJson()) }
        dialogue?.let { put("dialogue", it.toJson()) }
        tone?.let { put("tone", it.toJson()) }
        put("pureDirect", pureDirect)
        put("checks", JSONArray().apply { checks.forEach { put(JSONObject().put("ok", it.ok).put("text", it.text)) } })
    }

    companion object {
        private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

        fun fromJson(o: JSONObject): Capabilities {
            val cal = o.optJSONObject("calibrated")
            val checks = o.optJSONArray("checks")
            return Capabilities(
                host = o.getString("host"),
                name = o.getString("name"),
                control = Method.valueOf(o.getString("control")),
                programs = strings(o.optJSONArray("programs")),
                inputs = strings(o.optJSONArray("inputs")),
                volume = Range.fromJson(o.optJSONObject("volume")),
                levelPath = o.optJSONArray("levelPath")?.let { strings(it) },
                channels = strings(o.optJSONArray("channels")),
                levelWriteAll = o.optBoolean("levelWriteAll"),
                levelRange = Range.fromJson(o.optJSONObject("levelRange")) ?: DEFAULT_LEVEL_RANGE,
                calibrated = cal?.keys()?.asSequence()?.associateWith { cal.getDouble(it) } ?: emptyMap(),
                subwoofer = Range.fromJson(o.optJSONObject("subwoofer")),
                dialogue = Range.fromJson(o.optJSONObject("dialogue")),
                tone = Range.fromJson(o.optJSONObject("tone")),
                pureDirect = o.optBoolean("pureDirect"),
                checks = (0 until (checks?.length() ?: 0)).map {
                    val c = checks!!.getJSONObject(it)
                    Check(c.getBoolean("ok"), c.getString("text"))
                },
            )
        }

        /** Yamaha's speaker level range on RX-V receivers: -10 to +10 dB in half-dB steps. */
        val DEFAULT_LEVEL_RANGE = Range(-10.0, 10.0, 0.5)
    }
}

/** What the receiver is doing right now. */
data class Status(
    val power: Boolean,
    val volume: Double?,
    val volumeDb: Double?,
    val mute: Boolean,
    val input: String?,
    val program: String?,
)

fun formatDb(v: Double): String {
    val s = if (v == v.toLong().toDouble()) "${v.toLong()}" else String.format(java.util.Locale.US, "%.1f", v)
    return if (v > 0) "+$s dB" else "$s dB"
}
