package com.bsippel.yamaha.core

import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * A pretend Yamaha receiver on localhost, speaking the MusicCast API, the XML API, or both, with
 * speaker levels at a configurable XML path. Records every request.
 */
class FakeReceiver(
    val yxc: Boolean = true,
    val xml: Boolean = true,
    /** Where the XML API keeps speaker levels; null for "not at all". */
    val levelPath: List<String>? = listOf("System", "Speaker_Preout", "Pattern_1", "Lvl"),
    /** Whether desc.xml mentions [levelPath]. */
    val descListsLevels: Boolean = true,
    /** Paths that answer a GET with levels but refuse changes. */
    val readOnlyLevelPaths: List<List<String>> = emptyList(),
    /** Refuses one-channel level changes and only takes all channels in one request. */
    val levelsAllAtOnceOnly: Boolean = false,
) : AutoCloseable {
    var power = false
    var volume = 80          // MusicCast units, 0.5 dB each from -80.5 dB
    var mute = false
    var input = "hdmi1"
    var program = "straight"
    var pureDirect = true
    var dialogue = 0
    var bass = 0
    var treble = 0
    val levels = linkedMapOf(
        "Front_L" to 0.0, "Front_R" to 0.5, "Center" to -1.5,
        "Sur_L" to 2.0, "Sur_R" to 2.0, "Subwoofer_1" to -3.0,
    )
    val requests = mutableListOf<String>()

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val host get() = "127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { s.use { serve(it) } }
            }
        }
    }

    override fun close() = server.close()

    /** Just enough HTTP/1.1: one request per connection. */
    private fun serve(s: Socket) {
        val input = s.getInputStream().buffered()
        fun line(): String {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) break
                if (c != '\r'.code) sb.append(c.toChar())
            }
            return sb.toString()
        }
        val (method, target) = line().split(' ').let { it[0] to it[1] }
        var length = 0
        while (true) {
            val h = line()
            if (h.isEmpty()) break
            if (h.lowercase().startsWith("content-length:")) length = h.substringAfter(':').trim().toInt()
        }
        val body = String(input.readNBytes(length), Charsets.UTF_8)
        val (code, reply) = handle(method, URI(target), body)
        val bytes = reply.toByteArray()
        val out = s.getOutputStream()
        out.write("HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun volumeDb() = -80.5 + volume * 0.5

    @Synchronized
    private fun handle(method: String, uri: URI, body: String): Pair<Int, String> {
        val path = uri.path
        requests += if (body.isEmpty()) "$method $uri" else "$method $path $body"
        return when {
            path.startsWith("/YamahaExtendedControl/v1/") && yxc ->
                200 to yxcReply(path.removePrefix("/YamahaExtendedControl/v1/"), query(uri.rawQuery))
            path == "/YamahaRemoteControl/desc.xml" && xml -> 200 to desc()
            path == "/YamahaRemoteControl/ctrl" && xml && method == "POST" -> 200 to xmlReply(body)
            else -> 404 to "not found"
        }
    }

    private fun query(q: String?) = q?.split('&')?.filter { '=' in it }?.associate {
        val (k, v) = it.split('=', limit = 2)
        k to URLDecoder.decode(v, "UTF-8")
    } ?: emptyMap()

    // ------------------------------------------------------------------ MusicCast

    private fun ok() = JSONObject().put("response_code", 0)

    private fun yxcReply(p: String, q: Map<String, String>): String = when (p) {
        "system/getDeviceInfo" -> ok().put("model_name", "RX-V681").put("system_version", 2.75)
        "system/getFeatures" -> ok().put("zone", JSONArray().put(JSONObject()
            .put("id", "main")
            .put("func_list", JSONArray(listOf("power", "volume", "mute", "sound_program", "pure_direct",
                "tone_control", "dialogue_level")))
            .put("input_list", JSONArray(listOf("hdmi1", "hdmi2", "av1", "tuner", "bluetooth", "net_radio")))
            .put("sound_program_list", JSONArray(listOf("munich", "standard", "sci-fi", "2ch_stereo",
                "7ch_stereo", "surr_decoder", "straight")))
            .put("range_step", JSONArray()
                .put(JSONObject().put("id", "volume").put("min", 0).put("max", 161).put("step", 1))
                .put(JSONObject().put("id", "tone_control").put("min", -12).put("max", 12).put("step", 1))
                .put(JSONObject().put("id", "dialogue_level").put("min", 0).put("max", 3).put("step", 1)))))
        "main/getStatus" -> ok().put("power", if (power) "on" else "standby").put("volume", volume)
            .put("mute", mute).put("input", input).put("sound_program", program).put("pure_direct", pureDirect)
            .put("dialogue_level", dialogue)
            .put("tone_control", JSONObject().put("mode", "manual").put("bass", bass).put("treble", treble))
        "main/setPower" -> { power = q["power"] == "on"; ok() }
        "main/setVolume" -> { volume = q.getValue("volume").toInt(); ok() }
        "main/setMute" -> { mute = q["enable"] == "true"; ok() }
        "main/setInput" -> { input = q.getValue("input"); ok() }
        "main/setSoundProgram" -> { program = q.getValue("program"); ok() }
        "main/setPureDirect" -> { pureDirect = q["enable"] == "true"; ok() }
        "main/setDialogueLevel" -> { dialogue = q.getValue("value").toInt(); ok() }
        "main/setToneControl" -> { bass = q.getValue("bass").toInt(); treble = q.getValue("treble").toInt(); ok() }
        else -> JSONObject().put("response_code", 3)
    }.toString()

    // ------------------------------------------------------------------ XML

    private fun desc() = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?><Unit_Description Version=\"1.2\" Unit_Name=\"RX-V681\">")
        append("<Menu Func=\"Unit\" YNC_Tag=\"Main_Zone\"><Cmd_List>")
        append("<Define ID=\"P1\">Main_Zone,Power_Control,Power</Define>")
        append("<Define ID=\"P2\">Main_Zone,Surround,Program_Sel,Current,Sound_Program</Define>")
        append("</Cmd_List></Menu>")
        append("<Menu>2ch Stereo 7ch Stereo Surround Decoder Standard Sci-Fi</Menu>")
        if (descListsLevels && levelPath != null) {
            append("<Menu Func=\"Unit\" YNC_Tag=\"System\"><Cmd_List><Define ID=\"P9\">")
            append(levelPath.joinToString(",") + ",Front_L")
            append("</Define></Cmd_List></Menu>")
        }
        append("</Unit_Description>")
    }

    private fun rsp(cmd: String, rc: Int, inner: String = "") = "<YAMAHA_AV rsp=\"$cmd\" RC=\"$rc\">$inner</YAMAHA_AV>"

    private fun wrap(path: List<String>, inner: String) =
        path.joinToString("") { "<$it>" } + inner + path.reversed().joinToString("") { "</$it>" }

    private fun lvl(db: Double) = "<Val>${Math.round(db * 10)}</Val><Exp>1</Exp><Unit>dB</Unit>"

    private fun xmlReply(body: String): String {
        val root = Ync.parse(body)
        val cmd = root.getAttribute("cmd")
        // Walk down single-child elements: that's the command's path; the last one holds the value.
        val path = mutableListOf<String>()
        var el: Element = root
        while (true) {
            val kids = Ync.children(el)
            if (kids.size != 1) break
            el = kids[0]
            path += el.tagName
        }
        val value = el.textContent.trim()
        val levelsAt = levelPath?.takeIf { path.take(it.size) == it }
            ?: readOnlyLevelPaths.firstOrNull { path.take(it.size) == it }

        if (cmd == "GET") {
            return when {
                path == listOf("Main_Zone", "Basic_Status") -> rsp("GET", 0, wrap(path,
                    wrap(listOf("Power_Control", "Power"), if (power) "On" else "Standby") +
                        "<Volume><Lvl>${lvl(volumeDb())}</Lvl><Mute>${if (mute) "On" else "Off"}</Mute></Volume>" +
                        wrap(listOf("Input", "Input_Sel"), input.uppercase()) +
                        "<Surround><Program_Sel><Current><Straight>${if (program == "straight") "On" else "Off"}</Straight>" +
                        "<Sound_Program>${Programs.xmlName(program)}</Sound_Program></Current></Program_Sel></Surround>"))
                path == listOf("Main_Zone", "Input", "Input_Sel_Item") -> rsp("GET", 0, wrap(path,
                    "<Item_1><Param>HDMI1</Param></Item_1><Item_2><Param>TUNER</Param></Item_2>"))
                levelsAt != null && path == levelsAt -> rsp("GET", 0, wrap(path,
                    levels.entries.joinToString("") { (k, v) -> "<$k>${lvl(v)}</$k>" }))
                else -> rsp("GET", 2)
            }
        }
        // PUT
        when {
            levelPath != null && path == levelPath -> {
                // Several channels in one request.
                for (ch in Ync.children(el)) {
                    if (ch.tagName !in levels) return rsp("PUT", 4)
                    levels[ch.tagName] = Ync.levelOf(ch) ?: return rsp("PUT", 4)
                }
            }
            levelsAllAtOnceOnly && levelPath != null && path.take(levelPath.size) == levelPath -> return rsp("PUT", 3)
            levelPath != null && path.size == levelPath.size + 1 && path.take(levelPath.size) == levelPath &&
                path.last() in levels -> {
                val v = Ync.levelOf(el) ?: return rsp("PUT", 4)
                levels[path.last()] = v
            }
            path == listOf("Main_Zone", "Power_Control", "Power") -> power = value == "On"
            path == listOf("Main_Zone", "Volume", "Lvl") -> volume = ((Ync.levelOf(el)!! + 80.5) / 0.5).toInt()
            path == listOf("Main_Zone", "Volume", "Mute") -> mute = value == "On"
            path == listOf("Main_Zone", "Input", "Input_Sel") -> input = value.lowercase()
            path == listOf("Main_Zone", "Surround", "Program_Sel", "Current", "Straight") ->
                if (value == "On") program = "straight"
            path == listOf("Main_Zone", "Surround", "Program_Sel", "Current", "Sound_Program") ->
                program = Programs.idForXml(value)
            else -> return rsp("PUT", 3)
        }
        return rsp("PUT", 0)
    }
}
