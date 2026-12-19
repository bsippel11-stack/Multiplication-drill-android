package com.bsippel.yamaha.core

import org.w3c.dom.Element
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow
import kotlin.math.roundToInt

class YncException(val rc: String, what: String) : IOException("XML API answered RC=$rc to $what")

/**
 * The older Yamaha XML API ("YNC"): XML POSTed to /YamahaRemoteControl/ctrl, such as
 * `<YAMAHA_AV cmd="GET"><Main_Zone><Basic_Status>GetParam</Basic_Status></Main_Zone></YAMAHA_AV>`.
 * The reply carries RC="0" on success. It reaches settings MusicCast doesn't, such as speaker levels.
 */
class Ync(private val http: Http, private val host: String) {
    private val ctrl = "http://$host/YamahaRemoteControl/ctrl"

    /** The receiver's own list of what the XML API accepts. */
    fun description(): String = http.get("http://$host/YamahaRemoteControl/desc.xml")

    /** Sends [inner] wrapped in [path] and returns the reply's element at [path]. */
    fun send(cmd: String, path: List<String>, inner: String): Element {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><YAMAHA_AV cmd=\"$cmd\">" +
            path.joinToString("") { "<$it>" } + inner + path.reversed().joinToString("") { "</$it>" } + "</YAMAHA_AV>"
        val root = parse(http.post(ctrl, body, "text/xml; charset=utf-8"))
        val rc = root.getAttribute("RC")
        if (rc != "0") throw YncException(rc.ifEmpty { "?" }, "$cmd ${path.joinToString(",")}")
        return if (cmd == "GET") find(root, path) ?: throw YncException("missing", path.joinToString(",")) else root
    }

    fun get(path: List<String>) = send("GET", path, "GetParam")

    fun put(path: List<String>, inner: String) {
        send("PUT", path, inner)
    }

    // ------------------------------------------------------------------ speaker levels

    /** Channel tag -> dB, for every child of [path] that holds a level. */
    fun levels(path: List<String>): Map<String, Double> {
        val el = get(path)
        val out = linkedMapOf<String, Double>()
        for (child in children(el)) {
            levelOf(child)?.let { out[child.tagName] = it }
        }
        return out
    }

    fun setLevel(path: List<String>, channel: String, db: Double) {
        put(path + channel, levelXml(db))
    }

    /** All the levels in one request, for receivers that won't take one channel at a time. */
    fun setLevels(path: List<String>, levels: Map<String, Double>) {
        put(path, levels.entries.joinToString("") { (ch, db) -> "<$ch>${levelXml(db)}</$ch>" })
    }

    // ------------------------------------------------------------------ main zone

    fun basicStatus(): Status {
        val s = get(listOf("Main_Zone", "Basic_Status"))
        val straight = text(s, "Surround", "Program_Sel", "Current", "Straight") == "On"
        val program = text(s, "Surround", "Program_Sel", "Current", "Sound_Program")
        val vol = find(s, listOf("Volume", "Lvl"))?.let { levelOf(it) }
        return Status(
            power = text(s, "Power_Control", "Power") == "On",
            volume = vol,
            volumeDb = vol,
            mute = text(s, "Volume", "Mute") == "On",
            input = text(s, "Input", "Input_Sel"),
            program = if (straight) "straight" else program?.let { Programs.idForXml(it) },
        )
    }

    fun inputs(): List<String> {
        val el = get(listOf("Main_Zone", "Input", "Input_Sel_Item"))
        return children(el).mapNotNull { item -> text(item, "Param") }.distinct()
    }

    fun setPower(on: Boolean) = put(listOf("Main_Zone", "Power_Control", "Power"), if (on) "On" else "Standby")

    fun setVolumeDb(db: Double) = put(listOf("Main_Zone", "Volume", "Lvl"), levelXml(db))

    fun setMute(on: Boolean) = put(listOf("Main_Zone", "Volume", "Mute"), if (on) "On" else "Off")

    fun setInput(input: String) = put(listOf("Main_Zone", "Input", "Input_Sel"), esc(input))

    fun setProgram(id: String) {
        val current = listOf("Main_Zone", "Surround", "Program_Sel", "Current")
        if (id == "straight") {
            put(current + "Straight", "On")
        } else {
            put(current + "Straight", "Off")
            put(current + "Sound_Program", esc(Programs.xmlName(id)))
        }
    }

    companion object {
        /** Paths to try for speaker levels, after any desc.xml mentions. */
        val LEVEL_PATHS = listOf(
            listOf("System", "Speaker_Preout", "Pattern_1", "Lvl"),
            listOf("System", "Speaker_Preout", "Lvl"),
            listOf("System", "Speaker_Preout", "Pattern_1", "Level"),
            listOf("System", "Speaker", "Pattern_1", "Lvl"),
            listOf("System", "Speaker", "Lvl"),
            listOf("System", "Speaker_Setup", "Lvl"),
            listOf("Main_Zone", "Speaker_Preout", "Lvl"),
        )

        private val levelWord = Regex("^(lvl|level|levels|ch_level|channel_level)$", RegexOption.IGNORE_CASE)
        private val speakerWord = Regex("speaker|spk|preout", RegexOption.IGNORE_CASE)

        /**
         * Speaker-level paths mentioned in desc.xml. Its <Define> entries hold comma-separated paths
         * such as "System,Speaker_Preout,Pattern_1,Lvl" (sometimes down to one channel).
         */
        fun levelPathsIn(desc: String): List<List<String>> {
            val out = linkedSetOf<List<String>>()
            for (m in Regex("<Define[^>]*>([^<]+)</Define>").findAll(desc)) {
                val parts = m.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val lvl = parts.indexOfFirst { levelWord.matches(it) }
                if (lvl > 0 && parts.subList(0, lvl).any { speakerWord.containsMatchIn(it) }) {
                    out += parts.subList(0, lvl + 1)
                }
            }
            return out.toList()
        }

        fun levelXml(db: Double) = "<Val>${(db * 10).roundToInt()}</Val><Exp>1</Exp><Unit>dB</Unit>"

        /** Reads <Val>-15</Val><Exp>1</Exp> as -1.5. */
        fun levelOf(el: Element): Double? {
            val v = text(el, "Val")?.toDoubleOrNull() ?: return null
            val exp = text(el, "Exp")?.toIntOrNull() ?: 0
            return v / 10.0.pow(exp)
        }

        fun parse(xml: String): Element {
            val f = DocumentBuilderFactory.newInstance()
            runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { f.isExpandEntityReferences = false }
            return f.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8)).documentElement
        }

        fun children(el: Element): List<Element> {
            val nodes = el.childNodes
            return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
        }

        fun find(from: Element, path: List<String>): Element? {
            var el = from
            for (name in path) el = children(el).firstOrNull { it.tagName == name } ?: return null
            return el
        }

        fun text(from: Element, vararg path: String) = find(from, path.toList())?.textContent?.trim()

        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}
