package com.bsippel.yamaha.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Drives the receiver with the methods setup chose. Blocking calls: run them off the main thread,
 * one at a time.
 */
class Controller(http: Http, val caps: Capabilities, private val sleep: (Long) -> Unit = { Thread.sleep(it) }) {
    private val yxc = Yxc(http, caps.host)
    private val ync = Ync(http, caps.host)
    private val yncVolume = Range(-80.5, 16.5, 0.5)

    @Volatile
    var last: Status? = null
        private set

    fun status(): Status = (if (caps.control == Method.YXC) Yxc.parseStatus(yxc.status()) else ync.basicStatus())
        .also { last = it }

    fun setPower(on: Boolean) {
        if (caps.control == Method.YXC) yxc.setPower(on) else ync.setPower(on)
        last = last?.copy(power = on)
    }

    /** One press of volume up or down: about 1 dB. */
    fun stepVolume(up: Boolean) {
        val s = last ?: status()
        val sign = if (up) 1 else -1
        if (caps.control == Method.YXC) {
            val r = caps.volume ?: Range(0.0, 161.0, 1.0)
            val cur = s.volume ?: return
            val next = r.clamp(cur + sign * 2 * r.step)
            yxc.setVolume(next.roundToInt())
            // Shown until the next status read; RX-V receivers move 0.5 dB per step.
            last = s.copy(volume = next, volumeDb = s.volumeDb?.let { it + (next - cur) / r.step * 0.5 })
        } else {
            val cur = s.volumeDb ?: return
            val next = yncVolume.clamp(cur + sign * 1.0)
            ync.setVolumeDb(next)
            last = s.copy(volume = next, volumeDb = next)
        }
    }

    fun setMute(on: Boolean) {
        if (caps.control == Method.YXC) yxc.setMute(on) else ync.setMute(on)
        last = last?.copy(mute = on)
    }

    fun setProgram(id: String) {
        if (caps.control == Method.YXC) yxc.setProgram(id) else ync.setProgram(id)
    }

    fun setInput(id: String) {
        if (caps.control == Method.YXC) yxc.setInput(id) else ync.setInput(id)
    }

    fun readLevels(): Map<String, Double> = caps.levelPath?.let { ync.levels(it) } ?: emptyMap()

    fun setLevel(channel: String, db: Double) {
        val path = caps.levelPath ?: return
        if (caps.levelWriteAll) ync.setLevels(path, readLevels() + (channel to caps.levelRange.clamp(db)))
        else ync.setLevel(path, channel, caps.levelRange.clamp(db))
    }

    fun setSubwoofer(v: Double) {
        caps.subwoofer?.let { yxc.setSubwoofer(it.clamp(v).roundToInt()) }
    }

    fun setDialogue(v: Double) {
        caps.dialogue?.let { yxc.setDialogue(it.clamp(v).roundToInt()) }
    }

    fun setTone(bass: Double, treble: Double) {
        caps.tone?.let { yxc.setTone(it.clamp(bass).roundToInt(), it.clamp(treble).roundToInt()) }
    }

    /**
     * Puts the receiver into [p]: power on, input, sound mode, then every speaker level and
     * adjustment. Keeps going past a step that fails; returns what failed, in plain words.
     */
    fun apply(p: Profile): List<String> {
        val failed = mutableListOf<String>()
        fun step(what: String, block: () -> Unit) {
            try {
                block()
            } catch (e: Exception) {
                failed += "$what (${Prober.reason(e)})"
            }
        }

        step("turn on") {
            if (!status().power) {
                setPower(true)
                // The receiver ignores some commands while it starts up.
                for (i in 0 until 10) {
                    sleep(500)
                    if (runCatching { status().power }.getOrDefault(false)) break
                }
            }
        }
        if (caps.pureDirect) runCatching { yxc.setPureDirect(false) }  // Pure Direct bypasses sound modes and levels
        p.input?.let { input ->
            step("switch input") {
                if (last?.input != input) {
                    setInput(input)
                    sleep(400)  // the receiver recalls the input's own sound mode; set ours after that
                }
            }
        }
        p.program?.let { step("set sound mode") { setProgram(it) } }

        if (caps.perSpeaker && p.levels.isNotEmpty()) {
            step("set speaker levels") {
                val now = readLevels()
                val changed = caps.channels.filter { ch ->
                    val want = p.levels[ch] ?: return@filter false
                    val have = now[ch]
                    have == null || abs(have - want) > 0.01
                }
                if (caps.levelWriteAll) {
                    if (changed.isNotEmpty()) {
                        ync.setLevels(caps.levelPath!!, now + changed.associateWith { caps.levelRange.clamp(p.levels.getValue(it)) })
                    }
                } else changed.forEach { setLevel(it, p.levels.getValue(it)) }
            }
        }
        p.subwoofer?.let { step("set subwoofer") { setSubwoofer(it) } }
        p.dialogue?.let { step("set dialogue level") { setDialogue(it) } }
        if (p.bass != null || p.treble != null) step("set bass and treble") { setTone(p.bass ?: 0.0, p.treble ?: 0.0) }
        runCatching { status() }
        return failed
    }
}
