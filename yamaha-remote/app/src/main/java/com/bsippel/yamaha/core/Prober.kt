package com.bsippel.yamaha.core

import org.json.JSONObject

/**
 * Setup: tries every known way of controlling the receiver and keeps the best one for each job.
 *
 * - Power, volume, input, sound program: MusicCast API first, XML API if that's missing.
 * - Speaker levels: only the XML API has them, at a path that varies by model, so it tries the
 *   paths desc.xml mentions and then the known ones, and proves each by writing a level back
 *   unchanged. Without them, it falls back to what MusicCast offers: subwoofer and dialogue level.
 */
class Prober(private val http: Http, private val host: String, private val progress: (Check) -> Unit = {}) {

    private val checks = mutableListOf<Check>()

    private fun check(ok: Boolean, text: String) {
        val c = Check(ok, text)
        checks += c
        progress(c)
    }

    private fun <T> attempt(what: String, block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        check(false, "$what: ${reason(e)}")
        null
    }

    /** Returns null (with [checks] saying why) when the receiver can't be controlled at all. */
    fun run(): Pair<Capabilities?, List<Check>> {
        val yxc = Yxc(http, host)
        val ync = Ync(http, host)

        // ---- MusicCast API
        val info = attempt("MusicCast API") { yxc.deviceInfo() }
        var features: JSONObject? = null
        if (info != null) {
            check(true, "MusicCast API answers (${info.optString("model_name", "unknown model")}, " +
                "firmware ${info.optString("system_version", "?")})")
            features = attempt("MusicCast feature list") { yxc.features() }
            if (features != null) check(true, "MusicCast feature list read")
            attempt("MusicCast status") { yxc.status() }?.let { check(true, "MusicCast status read") }
        }
        val zone = features?.let { Yxc.mainZone(it) }
        val funcs = Yxc.strings(zone, "func_list")

        // ---- XML API
        val desc = try {
            ync.description().also { check(true, "XML API description (desc.xml) found") }
        } catch (e: Exception) {
            check(false, "XML API description (desc.xml): ${reason(e)}"); null
        }
        val yncStatus = attempt("XML API") { ync.basicStatus() }
        if (yncStatus != null) check(true, "XML API answers")
        val xmlName = desc?.let { Regex("Unit_Name=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }

        val control = when {
            info != null -> Method.YXC
            yncStatus != null -> Method.YNC
            else -> {
                check(false, "No way of talking to the receiver at $host worked")
                return null to checks
            }
        }

        // ---- Speaker levels (XML API)
        var levelPath: List<String>? = null
        var levels: Map<String, Double> = emptyMap()
        var writeAll = false
        if (yncStatus != null) {
            val fromDesc = desc?.let { Ync.levelPathsIn(it) } ?: emptyList()
            if (desc != null) {
                check(fromDesc.isNotEmpty(), if (fromDesc.isNotEmpty())
                    "desc.xml lists speaker levels at ${fromDesc.joinToString(" / ") { it.joinToString(",") }}"
                else "desc.xml doesn't mention speaker levels")
            }
            for (path in (fromDesc + Ync.LEVEL_PATHS).distinct()) {
                val name = path.joinToString(",")
                val found = try {
                    ync.levels(path)
                } catch (e: Exception) {
                    check(false, "Speaker levels at $name: ${reason(e)}"); continue
                }
                if (found.size < 2) {
                    check(false, "Speaker levels at $name: only ${found.size} channel(s)"); continue
                }
                check(true, "Speaker levels read at $name: " +
                    found.entries.joinToString { "${Channels.label(it.key)} ${formatDb(it.value)}" })
                // Prove it can be changed, by writing the levels back as they are: one channel,
                // then (if refused) all of them in one request.
                val (ch, v) = found.entries.first()
                val single = try {
                    ync.setLevel(path, ch, v); null
                } catch (e: Exception) {
                    reason(e)
                }
                if (single != null) {
                    check(false, "Changing one speaker at a time at $name: $single")
                    try {
                        ync.setLevels(path, found)
                        writeAll = true
                        check(true, "Changing all speakers in one request at $name works")
                    } catch (e: Exception) {
                        check(false, "Changing all speakers in one request at $name: ${reason(e)}"); continue
                    }
                }
                check(true, "Speaker levels can be read and changed at $name " +
                    "(${found.keys.joinToString { Channels.label(it) }})")
                levelPath = path
                levels = found
                break
            }
        }

        // ---- What MusicCast can adjust
        val subwoofer = Yxc.range(zone, "subwoofer_volume")?.takeIf { "subwoofer_volume" in funcs }
        val dialogue = Yxc.range(zone, "dialogue_level")?.takeIf { "dialogue_level" in funcs }
        val tone = (Yxc.range(zone, "tone_control") ?: Range(-12.0, 12.0, 1.0)).takeIf { "tone_control" in funcs }
        if (info != null) {
            check(subwoofer != null, "MusicCast subwoofer trim" + if (subwoofer != null) "" else ": not offered")
            check(dialogue != null, "MusicCast dialogue level" + if (dialogue != null) "" else ": not offered")
            check(tone != null, "MusicCast bass and treble" + if (tone != null) "" else ": not offered")
        }

        // ---- Programs and inputs
        val programs = when {
            control == Method.YXC -> Yxc.strings(zone, "sound_program_list")
            desc != null -> Programs.inXmlDescription(desc)
            else -> emptyList()
        }.ifEmpty { listOf("2ch_stereo", "straight", "surr_decoder") }
        val inputs = if (control == Method.YXC) Yxc.strings(zone, "input_list")
            else attempt("XML API input list") { ync.inputs() } ?: emptyList()
        val volume = if (control == Method.YXC) Yxc.range(zone, "volume") else Range(-80.5, 16.5, 0.5)

        check(true, "Chosen: ${control.title} for power, volume, inputs and sound modes")
        check(levelPath != null, if (levelPath != null) "Chosen: XML API for per-speaker levels"
            else "Per-speaker levels aren't reachable over Wi-Fi; using " +
                (listOfNotNull("subwoofer".takeIf { subwoofer != null }, "dialogue".takeIf { dialogue != null })
                    .joinToString(" and ").ifEmpty { "no" }) + " adjustments instead")

        val caps = Capabilities(
            host = host,
            name = info?.optString("model_name")?.ifEmpty { null } ?: xmlName ?: "Yamaha receiver",
            control = control,
            programs = programs,
            inputs = inputs,
            volume = volume,
            levelPath = levelPath,
            channels = levels.keys.sortedBy { Channels.order(it) },
            levelWriteAll = writeAll,
            levelRange = Capabilities.DEFAULT_LEVEL_RANGE,
            calibrated = levels,
            subwoofer = subwoofer,
            dialogue = dialogue,
            tone = tone,
            pureDirect = "pure_direct" in funcs,
            checks = checks.toList(),
        )
        return caps to checks
    }

    companion object {
        fun reason(e: Exception): String = when (e) {
            is HttpStatusException -> if (e.code == 404) "not on this receiver" else "HTTP ${e.code}"
            is YxcException -> "refused (code ${e.code})"
            is YncException -> "refused (RC ${e.rc})"
            is java.net.SocketTimeoutException -> "no answer"
            is java.net.ConnectException -> "connection refused"
            is org.json.JSONException, is org.xml.sax.SAXException -> "unexpected reply"
            else -> e.message ?: e.javaClass.simpleName
        }

        /** Starting settings for each button: the receiver's own calibrated levels, sensible sound modes. */
        fun defaultProfiles(c: Capabilities): Map<Mode, Profile> {
            val base = Profile(
                levels = c.calibrated,
                // With per-speaker levels the subwoofer is one of the channels; one control is enough.
                subwoofer = c.subwoofer?.takeIf { !c.perSpeaker }?.let { 0.0.coerceIn(it.min, it.max) },
                dialogue = c.dialogue?.takeIf { !c.perSpeaker }?.let { 0.0.coerceIn(it.min, it.max) },
                // Tone is left as the receiver has it: the buttons are about speaker levels.
            )
            return mapOf(
                Mode.MUSIC to base.copy(program = Programs.defaultMusic(c.programs)),
                Mode.MOVIE to base.copy(program = Programs.defaultMovie(c.programs)),
            )
        }
    }
}
