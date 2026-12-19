package com.bsippel.thermo

import org.json.JSONArray
import org.json.JSONObject

/** One probe, as the base station last reported it. Temperatures in tenths of °F. */
data class Probe(
    val color: String,               // "probe1", "probe2"
    val label: String?,              // a name set in the official app
    val state: String,               // cooking, charged, charging, ready, resting, remove, ...
    val cookingMode: String?,
    val cookUuid: String?,
    val startClient: String?,
    val target: Int?,
    val current: Int?,
    val ambient: Int?,
    val battery: Int?,
    val remainingSec: Int?,
) {
    val number: Int get() = color.removePrefix("probe").toIntOrNull() ?: 0
    val isCooking: Boolean get() = state in setOf("cooking", "ready", "remove", "resting", "overheat")
    val isDocked: Boolean get() = state in setOf("charged", "charging")

    val stateText: String
        get() = when (state) {
            "cooking" -> "Cooking"
            "ready" -> "Ready! Take it off"
            "remove" -> "Remove now"
            "resting" -> "Resting"
            "overheat" -> "Too hot!"
            "charged", "charging" -> "In the dock"
            "standby" -> "Out of the dock, not cooking"
            "searching", "lost", "disconnected" -> "Searching for probe"
            "error" -> "Probe error"
            else -> state.replaceFirstChar { it.uppercase() }
        }

    companion object {
        fun parse(o: JSONObject): Probe = Probe(
            color = o.optString("probeColor", "probe?"),
            label = o.optString("probeNotes").takeIf { it.isNotBlank() },
            state = o.optString("cookingState", "unknown"),
            cookingMode = o.optString("cookingMode").takeIf { it.isNotBlank() },
            cookUuid = o.optString("cookUuid").takeIf { it.isNotBlank() },
            startClient = o.optString("startClient").takeIf { it.isNotBlank() },
            target = o.optJSONArray("setParams")?.optJSONObject(0)?.optIntOrNull("setTemperature"),
            current = o.optIntOrNull("curTemperature"),
            ambient = o.optIntOrNull("curAmbientTemperature"),
            battery = o.optIntOrNull("batteryValue"),
            remainingSec = o.optIntOrNull("curRemainedSec"),
        )
    }
}

/** A base station and its probes. */
data class Device(
    val id: String,
    val model: String,               // WT07 for the G2
    val name: String,
    val online: Boolean,
    val battery: Int?,
    val probes: List<Probe>,
) {
    /** Applies a status report's cmdData. */
    fun withStatus(status: JSONObject): Device {
        val reported = status.optJSONArray("probes")?.objects()?.map(Probe::parse) ?: emptyList()
        // Keep probes the report left out; replace the ones it carries.
        val byColor = probes.associateBy { it.color }.toMutableMap()
        reported.forEach { byColor[it.color] = it }
        return copy(
            online = status.optString("globalStatus", if (online) "online" else "offline") == "online",
            battery = status.optIntOrNull("batteryValue") ?: battery,
            probes = byColor.values.sortedBy { it.number },
        )
    }

    companion object {
        /** Number of probes each model has, so a docked probe still gets its card. */
        fun probeCount(model: String) = when (model) {
            "WT02", "WT07" -> 2
            "WT06", "WT09" -> 4
            else -> 1
        }

        /** Devices from a user:device:list message's cmdData. */
        fun parseList(cmdData: JSONObject): List<Pair<Device, List<String>>> =
            cmdData.optJSONArray("devices")?.objects()?.mapNotNull { d ->
                val id = d.optString("deviceId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val model = d.optString("deviceModel", "WT07")
                val blank = (1..probeCount(model)).map {
                    Probe("probe$it", null, "unknown", null, null, null, null, null, null, null, null)
                }
                var device = Device(id, model, d.optString("deviceName", "Thermometer"), true, null, blank)
                d.optJSONObject("lastStatusCmd")?.optJSONObject("cmdData")?.let { device = device.withStatus(it) }
                val topics = d.optJSONArray("subTopics")?.strings() ?: emptyList()
                device to topics
            } ?: emptyList()
    }
}

fun JSONObject.optIntOrNull(key: String): Int? =
    if (has(key) && !isNull(key)) (opt(key) as? Number)?.toInt() ?: optString(key).toIntOrNull() else null

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it) }

/** Display helpers: the API is always tenths of °F; the user picks °F or °C. */
object Temp {
    fun fToC(f: Double) = (f - 32) * 5 / 9
    fun cToF(c: Double) = c * 9 / 5 + 32

    /** Whole degrees in the display unit, from tenths of °F. */
    fun display(tenthsF: Int, celsius: Boolean): Int {
        val f = tenthsF / 10.0
        return Math.round(if (celsius) fToC(f) else f).toInt()
    }

    /** Tenths of °F, from whole degrees in the display unit. */
    fun toTenthsF(degrees: Int, celsius: Boolean): Int =
        Math.round((if (celsius) cToF(degrees.toDouble()) else degrees.toDouble()) * 10).toInt()
}
