package com.bsippel.thermo

import io.airlift.compress.zstd.ZstdDecompressor
import org.json.JSONArray
import org.json.JSONObject

/**
 * ThermoMaven's local Bluetooth protocol — pure codec, no Android/BLE here (BleCapture does the GATT I/O).
 *
 * The base is an ESP32 running Espressif's BluFi, reused as a plain message pipe. Over GATT service
 * 0xFFFF it takes commands on ff01 (write) and answers on ff02 (notify). Each message is a small
 * zstd-compressed JSON object wrapped in a CRC'd envelope, split into BluFi frames.
 *
 * Worked out by the searly project on the G1 (model WT10) and confirmed by a capture to match this
 * G2 (model WT07) base's GATT exactly (service 0xFFFF, ff01 write, ff02 notify). The wire format is
 * verified byte-for-byte against searly's hardware-derived fixtures in BlufiTest.
 *
 *   frame:    | type u8 | frame_ctrl u8 | seq u8 | len u8 | data[len] |      (type 0x4D = custom data)
 *   envelope: AA AA | comp_len u16 | raw_len u16 | zstd(json) | crc_a u16 | crc_b u16   (all little-endian)
 *             crc_a over (comp_len .. end of zstd), crc_b over the JSON bytes; both CRC-16/XMODEM.
 */
object Blufi {
    /** BluFi data frame, subtype 19 "custom data" — the only type the base uses. */
    const val CUSTOM = (19 shl 2) or 1          // 0x4D
    private const val FC_FRAG = 0x10            // frame_ctrl: more fragments follow

    /** Model code of this base (G2). The G1 fixtures use "WT10"; live commands use the real model. */
    const val MODEL = "WT07"

    // ----------------------------------------------------------------- CRC-16/XMODEM (poly 0x1021, init 0)

    fun crc16(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
        var crc = 0
        for (i in from until to) {
            crc = crc xor ((bytes[i].toInt() and 0xff) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xffff else (crc shl 1) and 0xffff
            }
        }
        return crc
    }

    // ----------------------------------------------------------------- zstd

    /**
     * A zstd frame holding one *uncompressed* block: magic, frame header 0xA0 (single segment, u32
     * content size), block header (len<<3 | last). The base accepts it, so we never need a compressor.
     */
    fun zstdRaw(data: ByteArray): ByteArray {
        val out = ByteArray(12 + data.size)
        out[0] = 0x28; out[1] = 0xb5.toByte(); out[2] = 0x2f; out[3] = 0xfd.toByte(); out[4] = 0xa0.toByte()
        putU32(out, 5, data.size)
        val header = (data.size shl 3) or 1
        out[9] = (header and 0xff).toByte(); out[10] = ((header ushr 8) and 0xff).toByte(); out[11] = ((header ushr 16) and 0xff).toByte()
        System.arraycopy(data, 0, out, 12, data.size)
        return out
    }

    // ----------------------------------------------------------------- envelope

    /** Wrap one JSON string in the envelope, ready to split into frames. */
    fun pack(json: String): ByteArray {
        val raw = json.toByteArray(Charsets.UTF_8)
        val comp = zstdRaw(raw)
        require(comp.size <= 0xffff) { "message too large: ${raw.size} bytes of JSON" }
        val out = ByteArray(10 + comp.size)
        out[0] = 0xaa.toByte(); out[1] = 0xaa.toByte()
        putU16(out, 2, comp.size); putU16(out, 4, raw.size)
        System.arraycopy(comp, 0, out, 6, comp.size)
        putU16(out, 6 + comp.size, crc16(out, 2, 6 + comp.size))
        putU16(out, 8 + comp.size, crc16(raw))
        return out
    }

    /** Decode one reassembled payload to its JSON text, or null on bad magic, truncation, CRC or zstd error. */
    fun unpack(p: ByteArray): String? {
        if (p.size < 10 || p[0] != 0xaa.toByte() || p[1] != 0xaa.toByte()) return null
        val clen = u16(p, 2); val rlen = u16(p, 4)
        if (p.size < 10 + clen) return null
        val raw = try {
            val dst = ByteArray(rlen)
            // zstd frame is the comp bytes after the 4-byte comp_len/raw_len header: p[6 until 6+clen].
            val n = ZstdDecompressor().decompress(p, 6, clen, dst, 0, rlen)
            if (n != rlen) return null
            dst
        } catch (e: Throwable) {
            return null
        }
        if (u16(p, 6 + clen) != crc16(p, 2, 6 + clen)) return null
        if (u16(p, 8 + clen) != crc16(raw)) return null
        return String(raw, Charsets.UTF_8)
    }

    // ----------------------------------------------------------------- framing

    /**
     * Split one envelope into BluFi frames numbered from [seq]. Non-final fragments carry a u16
     * "total length" prefix, so [chunk] is at most 253 (len is one byte). Returns the frames and the
     * next seq to use. Over BLE pass chunk = min(253, mtu - 3 - 6) so a fragment fits one ATT write.
     */
    fun frames(seq: Int, data: ByteArray, chunk: Int = 253): Pair<List<ByteArray>, Int> {
        require(chunk in 1..253) { "chunk $chunk out of 1..253" }
        val out = ArrayList<ByteArray>()
        var s = seq
        var d = data
        while (true) {
            val last = d.size <= chunk
            val n = if (last) d.size else chunk + 2
            val frame = ByteArray(4 + n)
            frame[0] = CUSTOM.toByte(); frame[1] = (if (last) 0 else FC_FRAG).toByte()
            frame[2] = (s and 0xff).toByte(); frame[3] = n.toByte()
            if (last) {
                System.arraycopy(d, 0, frame, 4, d.size)
            } else {
                frame[4] = (d.size and 0xff).toByte(); frame[5] = ((d.size ushr 8) and 0xff).toByte()
                System.arraycopy(d, 0, frame, 6, chunk)
            }
            out.add(frame); s++
            if (last) return out to s
            d = d.copyOfRange(chunk, d.size)
        }
    }

    /** Joins ff02 notification fragments back into payloads. Make a new one per connection. */
    class Reassembler {
        private val parts = ArrayList<ByteArray>()

        /** Feed one notification; returns the full payload once its last fragment arrives, else null. */
        fun push(frame: ByteArray): ByteArray? {
            if (frame.size < 4) { parts.clear(); return null }
            val type = frame[0].toInt() and 0xff
            val fc = frame[1].toInt() and 0xff
            val n = frame[3].toInt() and 0xff
            if (frame.size < 4 + n) { parts.clear(); return null }   // short frame: drop and resync
            val payload = frame.copyOfRange(4, 4 + n)
            if (fc and FC_FRAG != 0) { parts.add(payload.copyOfRange(2, payload.size)); return null }
            val all = ArrayList(parts).apply { add(payload) }
            parts.clear()
            if (type != CUSTOM) return null
            val full = ByteArray(all.sumOf { it.size })
            var off = 0
            for (pt in all) { System.arraycopy(pt, 0, full, off, pt.size); off += pt.size }
            return full
        }

        fun reset() = parts.clear()
    }

    // ----------------------------------------------------------------- messages

    /** Build one command's JSON. Key order doesn't matter to the base (it reparses); CRC is over these exact bytes. */
    fun command(cmdType: String, cmdData: JSONObject, cmdId: String, cmdSeqNo: Int, deviceId: String, nowMs: Long): String =
        JSONObject()
            .put("cmdId", cmdId)
            .put("cmdSeqNo", cmdSeqNo)
            .put("cmdType", cmdType)
            .put("cmdData", cmdData)
            .put("deviceId", deviceId)
            .put("deviceType", MODEL)
            .put("protocol", "BT")
            .put("serverTime", nowMs)
            .put("serverTimeSecond", nowMs / 1000)
            .toString()

    /** cmdData for BT:apply:trust. mode "pair" (envelope deviceId "") needs the OK button on the base; "direct" is instant. */
    fun trust(userId: String, mode: String): JSONObject =
        JSONObject()
            .put("userId", userId)
            .put("deviceModel", "probity")
            .put("mode", mode)
            .put("lengthUnit", "cm")
            .put("temperatureUnit", "F")
            .put("weightUnit", "g")

    /** A one-line, human-readable summary of a decoded message, for the diagnostics log. Null if it can't be read. */
    fun summarize(json: String): String? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val type = o.optString("cmdType")
        val data = o.optJSONObject("cmdData")
        if (type.endsWith(":status:report") && data != null) {
            val probes = data.optJSONArray("probes") ?: JSONArray()
            val parts = ArrayList<String>()
            for (i in 0 until probes.length()) {
                val p = probes.optJSONObject(i) ?: continue
                val color = p.optString("probeColor", "probe")
                val state = p.optString("cookingState", "?")
                parts += if (p.has("curTemperature"))
                    "$color $state ${"%.1f".format(p.optInt("curTemperature") / 10.0)}°F " +
                        "ambient ${"%.1f".format(p.optInt("curAmbientTemperature") / 10.0)}°F bat ${p.opt("batteryValue")}%"
                else "$color $state (docked)"
            }
            return "STATUS base bat ${data.opt("batteryValue")}% · " + parts.joinToString(" · ").ifEmpty { "no probes" }
        }
        if (type == "device:cmd:receipt" && data != null) {
            val result = data.optString("executeResult", "?")
            val err = if (data.has("cmdError")) " cmdError ${data.optInt("cmdError")}" else ""
            return "RECEIPT ${data.optString("cmdType")} → $result$err"
        }
        return if (type.isNotEmpty()) "MSG $type" else null
    }

    // ----------------------------------------------------------------- little-endian helpers

    private fun putU16(b: ByteArray, off: Int, v: Int) { b[off] = (v and 0xff).toByte(); b[off + 1] = ((v ushr 8) and 0xff).toByte() }
    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xff).toByte(); b[off + 1] = ((v ushr 8) and 0xff).toByte()
        b[off + 2] = ((v ushr 16) and 0xff).toByte(); b[off + 3] = ((v ushr 24) and 0xff).toByte()
    }
    private fun u16(b: ByteArray, off: Int): Int = (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8)
}
