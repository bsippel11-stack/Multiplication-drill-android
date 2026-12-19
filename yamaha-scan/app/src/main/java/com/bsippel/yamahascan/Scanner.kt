package com.bsippel.yamahascan

import com.bsippel.yamaha.core.Http
import com.bsippel.yamaha.core.Prober
import com.bsippel.yamaha.core.Ync
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Reads everything a Yamaha receiver offers over the network, by every known way, and writes a
 * plain-text report. Read-only, except the speaker-level check, which writes a level back
 * unchanged to see whether it can be changed.
 */
class Scanner(
    private val http: Http,
    private val host: String,
    /** The receiver's UPnP description address, when the search found one. */
    private val upnpLocation: String? = null,
    private val ynca: Boolean = true,
    /** Longest the slow steps may take, in ms: reading every XML value, and YNCA. */
    private val xmlValuesBudgetMs: Long = 120_000,
    private val yncaBudgetMs: Long = 30_000,
    /** Step name and percent done (0–100). */
    private val progress: (String, Int) -> Unit = { _, _ -> },
) {
    private val out = StringBuilder()
    private val summary: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    private var started = 0L
    private var rawDesc: String? = null
    @Volatile var finished = false
        private set

    private fun h(title: String, percent: Int) {
        progress(title, percent)
        line("\n==================== $title ====================")
    }

    private fun line(s: String) = synchronized(out) { out.append(s).append('\n') }

    /** The report so far: safe to call from another thread while the scan runs. */
    fun snapshot(): String {
        val head = StringBuilder()
        head.append("Yamaha Scan report for $host\n")
        head.append(if (finished) "Finished" else "NOT FINISHED (shared part-way)")
        head.append(" after ${(System.currentTimeMillis() - started) / 1000} s\n\n")
        head.append("SUMMARY\n")
        synchronized(out) {
            summary.forEach { head.append("• ").append(it).append('\n') }
            return head.toString() + out.toString()
        }
    }


    /** Runs each step; a step that fails is noted and the scan goes on. */
    fun run(): String {
        started = System.currentTimeMillis()
        val steps = listOf<Pair<String, () -> Unit>>(
            "MusicCast" to ::musicCast,
            "XML command list" to ::xmlCommands,
            "speaker levels" to ::speakerLevels,
            "UPnP" to ::upnp,
            "web page" to ::webPage,
            "YNCA" to ::yncaPort,
            "XML current values" to ::xmlValues,
        )
        for ((name, step) in steps) {
            try {
                step()
            } catch (e: Throwable) {
                line("$name step stopped: $e")
                summary += "$name: step stopped ($e)"
            }
        }
        rawDesc?.let {
            h("desc.xml as the receiver sent it", 99)
            line(it)
        }
        finished = true
        progress("Done", 100)
        return snapshot()
    }

    // ------------------------------------------------------------------ MusicCast (YXC)

    private fun musicCast() {
        h("MusicCast API (/YamahaExtendedControl/v1)", 2)
        val base = "http://$host/YamahaExtendedControl/v1/"
        fun get(path: String): JSONObject? = try {
            JSONObject(http.get(base + path))
        } catch (e: Exception) {
            line("$path -> ${Prober.reason(e)}"); null
        }

        val info = get("system/getDeviceInfo")
        if (info == null || info.optInt("response_code", -1) != 0) {
            summary += "MusicCast API: not available"
            return
        }
        summary += "MusicCast API: yes (${info.optString("model_name")}, firmware ${info.optString("system_version")}, " +
            "API ${info.optString("api_version")})"

        var answered = 0
        for (path in YXC_READS) {
            val j = get(path) ?: continue
            val code = j.optInt("response_code", -1)
            if (code == 0) {
                answered++
                line("$path -> OK")
                line("  " + j.toString().take(4000))
            } else line("$path -> response_code $code (not supported)")
        }

        // getFeatures says what each zone can change.
        val features = get("system/getFeatures") ?: return
        line("\nWhat MusicCast can CHANGE (from getFeatures func_list):")
        features.optJSONObject("system")?.let { sys ->
            line("  system: ${strings(sys.optJSONArray("func_list"))}")
        }
        val zones = features.optJSONArray("zone")
        for (i in 0 until (zones?.length() ?: 0)) {
            val z = zones!!.getJSONObject(i)
            val funcs = strings(z.optJSONArray("func_list"))
            line("  ${z.optString("id")}: $funcs")
            val ranges = z.optJSONArray("range_step")
            for (r in 0 until (ranges?.length() ?: 0)) {
                val o = ranges!!.getJSONObject(r)
                line("    range ${o.optString("id")}: ${o.opt("min")} to ${o.opt("max")} step ${o.opt("step")}")
            }
            line("    inputs: ${strings(z.optJSONArray("input_list"))}")
            line("    sound programs: ${strings(z.optJSONArray("sound_program_list"))}")
            if (z.optString("id") == "main") {
                summary += "MusicCast can change (main zone): ${funcs.joinToString(", ")}"
            }
        }
        line("($answered read queries answered)")
    }

    // ------------------------------------------------------------------ XML API (YNC)

    private var commands: List<DescXml.Command> = emptyList()
    private var xmlWorks = false

    private fun xmlCommands() {
        h("XML API (/YamahaRemoteControl): command list", 15)
        val ync = Ync(http, host)
        val desc = try {
            ync.description()
        } catch (e: Exception) {
            line("desc.xml -> ${Prober.reason(e)}")
            summary += "XML API description (desc.xml): not available (${Prober.reason(e)})"
            null
        }
        xmlWorks = try {
            ync.get(listOf("Main_Zone", "Basic_Status")); true
        } catch (e: Exception) {
            line("Main_Zone,Basic_Status -> ${Prober.reason(e)}"); false
        }
        summary += "XML API commands: " + if (xmlWorks) "yes" else "no"
        if (desc == null) return
        rawDesc = desc

        line("desc.xml: ${desc.length} characters, unit ${Regex("Unit_Name=\"([^\"]+)\"").find(desc)?.groupValues?.get(1)}")
        commands = runCatching { DescXml.parse(desc) }.getOrElse {
            line("couldn't read desc.xml as XML: ${it.message}"); emptyList()
        }
        summary += "XML API lists ${commands.size} commands, ${commands.count { it.put }} of them changeable"

        line("\nEvery command desc.xml lists (GET = readable, PUT = changeable):")
        for (c in commands) {
            line("  ${c.path.joinToString(",")}  [${listOfNotNull("GET".takeIf { c.get }, "PUT".takeIf { c.put }).joinToString("+")}]" +
                (if (c.funcs.isNotEmpty()) "  func=${c.funcs.joinToString("/")}" else "") +
                (if (c.params.isNotEmpty()) "  values=${c.params.joinToString(" ; ").take(300)}" else ""))
        }

        val interesting = commands.filter { c -> c.path.any { KEYWORDS.containsMatchIn(it) } }
        summary += if (interesting.isNotEmpty())
            "XML API mentions speakers / levels / test tone / YPAO at: " +
                interesting.map { it.path.joinToString(",") }.distinct().take(25).joinToString(" | ")
        else "XML API commands mention no speaker, level, test tone or YPAO"
        // Menu names and titles too, in case the commands are named differently.
        val names = Regex("(?:YNC_Tag|Title_1)=\"([^\"]+)\"").findAll(desc).map { it.groupValues[1] }
            .filter { KEYWORDS.containsMatchIn(it) }.distinct().toList()
        if (names.isNotEmpty()) summary += "desc.xml menu names about speakers / levels: ${names.take(30).joinToString(", ")}"
        val menuNav = commands.filter { c -> c.path.any { it.contains("Cursor") || it.contains("Menu_Control") } }
        summary += "Remote-style menu buttons over XML: " +
            if (menuNav.isEmpty()) "not listed" else menuNav.joinToString(" | ") { it.path.joinToString(",") + " " + it.params.joinToString("/") }.take(400)
    }

    /** Reads the current value of every command; last, as it's slow. */
    private fun xmlValues() {
        h("XML API: current values", 60)
        if (!xmlWorks || commands.isEmpty()) { line("skipped"); return }
        val ync = Ync(http, host)
        // Each path once, plus each command's parent, which often answers for its children.
        val paths = LinkedHashSet<List<String>>()
        for (c in commands) {
            if (c.path.size > 2) paths += c.path.dropLast(1)
            paths += c.path
        }
        val list = paths.take(600)
        val deadline = System.currentTimeMillis() + xmlValuesBudgetMs
        var ok = 0
        for ((i, p) in list.withIndex()) {
            if (System.currentTimeMillis() > deadline) {
                line("(stopped after ${xmlValuesBudgetMs / 1000} s: ${list.size - i} paths not read)")
                break
            }
            progress("XML API: reading setting ${i + 1} of ${list.size}", 60 + 38 * i / list.size)
            try {
                val el = ync.get(p)
                ok++
                line("  ${p.joinToString(",")} = ${flatten(el).take(1500)}")
            } catch (e: Exception) {
                line("  ${p.joinToString(",")} -> ${Prober.reason(e)}")
            }
        }
        line("($ok of ${list.size} paths answered)")
        summary += "XML API current values: $ok of ${list.size} paths answered"
    }

    // ------------------------------------------------------------------ the app's own check

    private fun speakerLevels() {
        h("Speaker levels (the check Stereo Remote runs)", 30)
        val (caps, checks) = Prober(http, host).run()
        checks.forEach { line((if (it.ok) "OK  " else "--  ") + it.text) }
        summary += if (caps?.perSpeaker == true)
            "PER-SPEAKER LEVELS: YES, changeable at ${caps.levelPath!!.joinToString(",")} (${caps.channels.joinToString()})"
        else "PER-SPEAKER LEVELS: not reachable by the known XML paths"
    }

    // ------------------------------------------------------------------ YNCA (TCP 50000)

    private fun yncaPort() {
        h("YNCA (text commands on TCP port 50000)", 45)
        if (!ynca) { line("skipped"); return }
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host.substringBefore(':'), 50000), 3000)
        } catch (e: Exception) {
            line("port 50000 -> ${e.message ?: e.javaClass.simpleName}")
            summary += "YNCA port 50000: closed"
            s.close()
            return
        }
        s.use { sock ->
            sock.soTimeout = 400
            val input = sock.getInputStream()
            val output = sock.getOutputStream()
            val answered = mutableListOf<String>()
            val deadline = System.currentTimeMillis() + yncaBudgetMs
            for ((i, q) in YNCA_QUERIES.withIndex()) {
                if (System.currentTimeMillis() > deadline) {
                    line("(stopped after ${yncaBudgetMs / 1000} s)")
                    break
                }
                progress("YNCA: question ${i + 1} of ${YNCA_QUERIES.size}", 45 + 14 * i / YNCA_QUERIES.size)
                output.write("$q\r\n".toByteArray()); output.flush()
                val reply = StringBuilder()
                val buf = ByteArray(4096)
                // Stop after 1.5 s even if it keeps talking (it also sends status updates).
                val until = System.currentTimeMillis() + 1500
                try {
                    while (System.currentTimeMillis() < until) {
                        val n = input.read(buf)
                        if (n < 0) break
                        reply.append(String(buf, 0, n, Charsets.US_ASCII))
                    }
                } catch (e: SocketTimeoutException) {
                }
                val text = reply.toString().trim().replace("\r\n", " | ")
                line("$q -> ${text.ifEmpty { "(no answer)" }.take(1500)}")
                if (text.isNotEmpty() && !text.contains("@UNDEFINED") && !text.contains("@RESTRICTED")) {
                    answered += q.substringBefore("=")
                }
                Thread.sleep(120) // YNCA wants a pause between commands
            }
            summary += "YNCA port 50000: open; answered ${answered.size} of ${YNCA_QUERIES.size} queries" +
                (if (answered.isNotEmpty()) " (${answered.joinToString(" ")})" else "")
        }
    }

    // ------------------------------------------------------------------ UPnP

    private fun upnp() {
        h("UPnP / DLNA", 38)
        val locations = listOfNotNull(upnpLocation) + UPNP_GUESSES.map { "http://${host.substringBefore(':')}$it" }
        var desc: String? = null
        var where: String? = null
        for (loc in locations.distinct()) {
            desc = runCatching { http.get(loc) }.getOrNull()
            if (desc != null) { where = loc; break }
            line("$loc -> no answer")
        }
        if (desc == null || where == null) {
            summary += "UPnP description: not found"
            return
        }
        line("description at $where")
        val services = Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL).findAll(desc).map { m ->
            fun tag(t: String) = Regex("<$t>\\s*([^<]*?)\\s*</$t>").find(m.groupValues[1])?.groupValues?.get(1) ?: ""
            Triple(tag("serviceType"), tag("controlURL"), tag("SCPDURL"))
        }.toList()
        services.forEach { line("  service ${it.first} control=${it.second}") }
        Regex("<(yamaha:[A-Za-z_]+)>([^<]*)<").findAll(desc).forEach { line("  ${it.groupValues[1]} = ${it.groupValues[2]}") }
        summary += "UPnP services: " + services.joinToString { it.first.substringAfter("service:").substringBefore(":") }

        val rc = services.firstOrNull { it.first.contains("RenderingControl") } ?: return
        val base = where.substringBefore("://") + "://" + where.substringAfter("://").substringBefore("/")
        val control = if (rc.second.startsWith("http")) rc.second else base + "/" + rc.second.trimStart('/')
        val volumes = mutableListOf<String>()
        for (ch in listOf("Master", "LF", "RF", "CF", "LFE", "LS", "RS")) {
            val body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" """ +
                """s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:GetVolume xmlns:u="${rc.first}">""" +
                "<InstanceID>0</InstanceID><Channel>$ch</Channel></u:GetVolume></s:Body></s:Envelope>"
            val reply = runCatching { soap(control, rc.first, "GetVolume", body) }
            val v = reply.getOrNull()?.let { Regex("<CurrentVolume>([^<]*)<").find(it)?.groupValues?.get(1) }
            line("  RenderingControl GetVolume $ch -> ${v ?: reply.exceptionOrNull()?.let { (it as? Exception)?.let(Prober::reason) ?: it.toString() } ?: "no value"}")
            if (v != null) volumes += "$ch=$v"
        }
        summary += "UPnP per-channel volume: " + if (volumes.size > 1) volumes.joinToString() else "no (only ${volumes.joinToString().ifEmpty { "none" }})"
    }

    private fun soap(url: String, service: String, action: String, body: String): String {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            conn.connectTimeout = 3000; conn.readTimeout = 3000
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPACTION", "\"$service#$action\"")
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code >= 400) throw java.io.IOException("HTTP $code ${text.take(200)}")
            return text
        } finally {
            conn.disconnect()
        }
    }

    // ------------------------------------------------------------------ web page

    private fun webPage() {
        h("The receiver's own web page", 42)
        val root = "http://$host/"
        val page = try {
            http.get(root)
        } catch (e: Exception) {
            line("$root -> ${Prober.reason(e)}")
            summary += "Web page: none (${Prober.reason(e)})"
            return
        }
        line("$root: ${page.length} characters, title \"${Regex("<title>([^<]*)</title>", RegexOption.IGNORE_CASE).find(page)?.groupValues?.get(1)}\"")
        val files = Regex("(?:src|href)\\s*=\\s*\"([^\"#]+)\"", RegexOption.IGNORE_CASE).findAll(page)
            .map { it.groupValues[1] }.filter { !it.startsWith("http") || it.contains(host) }.distinct().toList()
        files.forEach { line("  links to $it") }
        val endpoints = LinkedHashSet<String>()
        endpoints += ENDPOINT.findAll(page).map { it.value }
        for (f in files.filter { it.endsWith(".js") || it.endsWith(".html") || it.endsWith(".htm") }.take(15)) {
            val url = if (f.startsWith("http")) f else root + f.trimStart('/')
            val text = runCatching { http.get(url) }.getOrNull() ?: continue
            line("  read $f (${text.length} characters)")
            endpoints += ENDPOINT.findAll(text).map { it.value }
        }
        line("Addresses the page and its scripts use:")
        endpoints.forEach { line("  $it") }
        summary += "Web page: ${files.size} files; uses ${endpoints.size} addresses" +
            (if (endpoints.isNotEmpty()) " (${endpoints.take(8).joinToString()})" else "")
    }

    companion object {
        /** Read-only MusicCast queries (from the published API and community projects). */
        val YXC_READS = listOf(
            "system/getDeviceInfo", "system/getFeatures", "system/getNetworkStatus", "system/getFuncStatus",
            "system/getLocationInfo", "system/getNameText", "system/getStereoPairInfo", "system/getMusicCastTreeInfo",
            "system/getYpaoConfig", "system/getSpeakerSettings", "system/getAdvancedFeatures",
            "main/getStatus", "main/getSoundProgramList", "main/getSignalInfo",
            "zone2/getStatus", "zone2/getSignalInfo",
            "tuner/getPlayInfo", "tuner/getPresetInfo?band=common", "tuner/getPresetInfo?band=fm",
            "netusb/getPlayInfo", "netusb/getPresetInfo", "netusb/getRecentInfo", "netusb/getAccountStatus",
            "netusb/getSettings", "netusb/getMcPlaylistName", "dist/getDistributionInfo", "clock/getSettings",
        )

        /** Read-only YNCA questions; ones the receiver doesn't know answer @UNDEFINED. */
        val YNCA_QUERIES = listOf(
            "@SYS:MODELNAME=?", "@SYS:VERSION=?", "@SYS:INPNAMES=?", "@MAIN:BASIC=?",
            "@MAIN:PWR=?", "@MAIN:VOL=?", "@MAIN:MUTE=?", "@MAIN:INP=?", "@MAIN:SOUNDPRG=?", "@MAIN:STRAIGHT=?",
            "@MAIN:PUREDIRMODE=?", "@MAIN:ENHANCER=?", "@MAIN:SPBASS=?", "@MAIN:SPTREBLE=?", "@MAIN:TONEMODE=?",
            "@MAIN:DIALOGUELVL=?", "@MAIN:DIALOGUELIFT=?", "@MAIN:SWFRTRIM=?", "@MAIN:EXBASS=?",
            "@MAIN:ADAPTIVEDRC=?", "@MAIN:3DCINEMA=?", "@MAIN:SPPATTERN=?", "@MAIN:SLEEP=?", "@MAIN:MAXVOL=?",
            "@MAIN:INITVOLLVL=?", "@MAIN:INITVOLMODE=?", "@MAIN:TWOCHDECODER=?", "@MAIN:SURRDECODERTYPE=?",
            // Guesses at per-speaker level names.
            "@MAIN:SPLVL=?", "@MAIN:SPEAKERLVL=?", "@MAIN:LVLFL=?", "@MAIN:LVLC=?", "@MAIN:FRONTLLVL=?",
            "@MAIN:CENTERLVL=?", "@MAIN:SURLLVL=?", "@MAIN:SWFRLVL=?", "@SYS:SPPATTERN=?", "@SYS:TESTTONE=?",
            "@ZONE2:PWR=?", "@ZONE2:VOL=?",
        )

        val UPNP_GUESSES = listOf(":49154/MediaRenderer/desc.xml", ":8080/MediaRenderer/desc.xml", "/MediaRenderer/desc.xml")

        private val KEYWORDS = Regex("speaker|spk|lvl|level|test|tone|ypao|pattern|preout|trim", RegexOption.IGNORE_CASE)
        private val ENDPOINT = Regex("/(?:YamahaRemoteControl|YamahaExtendedControl|cgi-bin|api)[A-Za-z0-9_./?=&-]*|[A-Za-z0-9_/.-]+\\.cgi")

        private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

        /** "Power_Control/Power=On; Volume/Lvl/Val=-450; …" */
        fun flatten(el: Element, prefix: String = ""): String {
            val kids = Ync.children(el)
            if (kids.isEmpty()) return "${prefix.ifEmpty { el.tagName }}=${el.textContent.trim()}"
            return kids.joinToString("; ") { flatten(it, if (prefix.isEmpty()) it.tagName else "$prefix/${it.tagName}") }
        }
    }
}

/** The commands a receiver's desc.xml lists, and whether each can be read (GET) or changed (PUT). */
object DescXml {
    data class Command(val path: List<String>, var get: Boolean, var put: Boolean, val funcs: MutableSet<String>, val params: MutableList<String>)

    fun parse(desc: String): List<Command> {
        val root = Ync.parse(desc)
        val out = LinkedHashMap<List<String>, Command>()
        fun cmd(path: List<String>) = out.getOrPut(path) { Command(path, false, false, linkedSetOf(), mutableListOf()) }

        // Every element that owns a Cmd_List defines ids (P1, P2…) used by its own Put/Get entries.
        fun walk(el: Element) {
            val list = Ync.children(el).firstOrNull { it.tagName == "Cmd_List" }
            if (list != null) {
                val ids = Ync.children(list).filter { it.tagName == "Define" }
                    .associate { it.getAttribute("ID") to it.textContent.split(',').map(String::trim).filter(String::isNotEmpty) }
                ids.values.forEach { cmd(it) }
                visit(el, ids, ::cmd, own = el)
            }
            Ync.children(el).forEach { walk(it) }
        }
        walk(root)
        return out.values.toList()
    }

    /** Finds the Put and Get entries under [el] (not under a nested Cmd_List owner) and marks their commands. */
    private fun visit(el: Element, ids: Map<String, List<String>>, cmd: (List<String>) -> Command, own: Element) {
        for (child in Ync.children(el)) {
            if (child !== own && Ync.children(child).any { it.tagName == "Cmd_List" }) continue
            val tag = child.tagName
            if (tag.startsWith("Put") || tag.startsWith("Get")) {
                val func = child.getAttribute("Func")
                for (c in descendants(child).filter { it.tagName == "Cmd" }) {
                    val path = ids[c.getAttribute("ID")]
                        ?: c.textContent.trim().takeIf { ',' in it }?.split(',')?.map(String::trim)
                        ?: continue
                    val command = cmd(path)
                    if (tag.startsWith("Put")) command.put = true else command.get = true
                    if (func.isNotEmpty()) command.funcs += func
                    if (tag.startsWith("Put")) {
                        val param = descendants(child).filter { it.tagName.startsWith("Param") }
                            .joinToString(", ") { p -> Ync.children(p).joinToString(" ") { "${it.tagName}:${it.textContent.trim()}" } }
                        val fixed = if (c.getAttribute("Type") == "Fix") c.textContent.trim() else ""
                        listOf(fixed, param).filter { it.isNotEmpty() }.forEach { if (it !in command.params) command.params += it }
                    }
                }
            } else visit(child, ids, cmd, own)
        }
    }

    private fun descendants(el: Element): List<Element> = Ync.children(el).flatMap { listOf(it) + descendants(it) }
}
