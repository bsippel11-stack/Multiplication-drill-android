package com.bsippel.yamaha.core

import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

class YxcException(val code: Int, path: String) : IOException("MusicCast API answered response_code $code to $path")

/**
 * Yamaha Extended Control (the MusicCast API): GET requests under /YamahaExtendedControl/v1/
 * that answer JSON with "response_code": 0 on success.
 */
class Yxc(private val http: Http, host: String) {
    private val base = "http://$host/YamahaExtendedControl/v1/"

    fun call(path: String, vararg params: Pair<String, Any>): JSONObject {
        val query = params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v.toString(), "UTF-8")}" }
        val url = base + path + if (query.isEmpty()) "" else "?$query"
        val json = JSONObject(http.get(url))
        val code = json.optInt("response_code", -1)
        if (code != 0) throw YxcException(code, path)
        return json
    }

    fun deviceInfo() = call("system/getDeviceInfo")
    fun features() = call("system/getFeatures")
    fun status(zone: String = "main") = call("$zone/getStatus")

    fun setPower(on: Boolean) = call("main/setPower", "power" to if (on) "on" else "standby")
    fun setVolume(v: Int) = call("main/setVolume", "volume" to v)
    fun setMute(on: Boolean) = call("main/setMute", "enable" to on)
    fun setInput(input: String) = call("main/setInput", "input" to input)
    fun setProgram(program: String) = call("main/setSoundProgram", "program" to program)
    fun setPureDirect(on: Boolean) = call("main/setPureDirect", "enable" to on)
    fun setSubwoofer(v: Int) = call("main/setSubwooferVolume", "volume" to v)
    fun setDialogue(v: Int) = call("main/setDialogueLevel", "value" to v)
    fun setTone(bass: Int, treble: Int) =
        call("main/setToneControl", "mode" to "manual", "bass" to bass, "treble" to treble)

    companion object {
        /** The main zone's entry in getFeatures. */
        fun mainZone(features: JSONObject): JSONObject? {
            val zones = features.optJSONArray("zone") ?: return null
            return (0 until zones.length()).map { zones.getJSONObject(it) }.firstOrNull { it.optString("id") == "main" }
        }

        fun strings(o: JSONObject?, key: String): List<String> {
            val a = o?.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).map { a.getString(it) }
        }

        fun range(zone: JSONObject?, id: String): Range? {
            val a = zone?.optJSONArray("range_step") ?: return null
            for (i in 0 until a.length()) {
                val r = a.getJSONObject(i)
                if (r.optString("id") == id) return Range(r.getDouble("min"), r.getDouble("max"), r.optDouble("step", 1.0))
            }
            return null
        }

        fun parseStatus(s: JSONObject): Status {
            val actual = s.optJSONObject("actual_volume")
            return Status(
                power = s.optString("power") == "on",
                volume = if (s.has("volume")) s.getDouble("volume") else null,
                volumeDb = actual?.takeIf { it.optString("mode") == "db" }?.optDouble("value"),
                mute = s.optBoolean("mute"),
                input = s.optString("input").ifEmpty { null },
                program = s.optString("sound_program").ifEmpty { null },
            )
        }
    }
}
