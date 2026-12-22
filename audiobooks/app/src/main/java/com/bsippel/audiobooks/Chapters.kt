package com.bsippel.audiobooks

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

/**
 * Reads the chapter list stored in an audiobook file, without loading the (often huge) file:
 * - .m4b/.m4a: the QuickTime chapter track (what iTunes, Audible converters and ffmpeg write),
 *   else the Nero "chpl" list;
 * - .mp3: ID3v2 CHAP frames.
 * Times are ms from the start of the file. An empty list if the file has none.
 */
object Chapters {
    data class Mark(val title: String, val startMs: Long)

    fun read(f: File): List<Mark> = runCatching {
        RandomAccessFile(f, "r").use { r ->
            val head = ByteArray(4).also { r.readFully(it) }
            r.seek(0)
            if (String(head, 0, 3, Charsets.ISO_8859_1) == "ID3") id3(r) else mp4(r)
        }
    }.getOrDefault(emptyList()).sortedBy { it.startMs }

    // ---------- MP4 ----------

    private class Box(val type: String, val start: Long, val body: Long, val end: Long)

    private fun boxes(r: RandomAccessFile, from: Long, to: Long): List<Box> {
        val out = mutableListOf<Box>()
        var p = from
        while (p + 8 <= to) {
            r.seek(p)
            var size = r.readInt().toLong() and 0xffffffffL
            val type = ByteArray(4).also { r.readFully(it) }.toString(Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) { size = r.readLong(); header = 16 }
            else if (size == 0L) size = to - p
            if (size < header || p + size > to) break
            out += Box(type, p, p + header, p + size)
            p += size
        }
        return out
    }

    private fun child(r: RandomAccessFile, b: Box, type: String) = boxes(r, b.body, b.end).firstOrNull { it.type == type }
    private fun path(r: RandomAccessFile, b: Box, vararg types: String): Box? {
        var cur: Box = b
        for (t in types) cur = child(r, cur, t) ?: return null
        return cur
    }

    private fun mp4(r: RandomAccessFile): List<Mark> {
        val moov = boxes(r, 0, r.length()).firstOrNull { it.type == "moov" } ?: return emptyList()
        val inside = boxes(r, moov.body, moov.end)
        val traks = inside.filter { it.type == "trak" }
        // Track ids that other tracks name as their chapters.
        val chapterIds = mutableSetOf<Int>()
        val idOf = mutableMapOf<Int, Box>()
        for (t in traks) {
            path(r, t, "tkhd")?.let { h ->
                r.seek(h.body); val version = r.readUnsignedByte(); r.skipBytes(3)
                r.skipBytes(if (version == 1) 16 else 8)
                idOf[r.readInt()] = t
            }
            path(r, t, "tref", "chap")?.let { c ->
                r.seek(c.body)
                repeat(((c.end - c.body) / 4).toInt()) { chapterIds += r.readInt() }
            }
        }
        val fromTrack = chapterIds.firstNotNullOfOrNull { id -> idOf[id]?.let { textTrack(r, it) }?.takeIf { it.isNotEmpty() } }
        if (fromTrack != null) return fromTrack
        val chpl = inside.firstOrNull { it.type == "udta" }?.let { child(r, it, "chpl") } ?: return emptyList()
        return chpl(r, chpl)
    }

    private fun chpl(r: RandomAccessFile, b: Box): List<Mark> {
        r.seek(b.body)
        val version = r.readUnsignedByte(); r.skipBytes(3)
        if (version != 0) r.skipBytes(4)
        val n = r.readUnsignedByte()
        val out = mutableListOf<Mark>()
        repeat(n) {
            if (r.filePointer + 9 > b.end) return out
            val start = r.readLong() / 10_000 // 100 ns units → ms
            val len = r.readUnsignedByte()
            val text = ByteArray(len).also { r.readFully(it) }.toString(Charsets.UTF_8)
            out += Mark(text.trim(), start)
        }
        return out
    }

    private fun textTrack(r: RandomAccessFile, trak: Box): List<Mark> {
        val mdia = child(r, trak, "mdia") ?: return emptyList()
        val mdhd = child(r, mdia, "mdhd") ?: return emptyList()
        r.seek(mdhd.body); val v = r.readUnsignedByte(); r.skipBytes(3)
        r.skipBytes(if (v == 1) 16 else 8)
        val timescale = (r.readInt().toLong() and 0xffffffffL).takeIf { it > 0 } ?: return emptyList()
        val stbl = path(r, mdia, "minf", "stbl") ?: return emptyList()
        val kids = boxes(r, stbl.body, stbl.end).associateBy { it.type }

        val durations = mutableListOf<Long>()
        kids["stts"]?.let { b ->
            r.seek(b.body + 4); val n = r.readInt()
            repeat(n) { val count = r.readInt(); val delta = r.readInt().toLong() and 0xffffffffL; repeat(count.coerceAtMost(10_000)) { durations += delta } }
        } ?: return emptyList()
        val sizes = mutableListOf<Int>()
        kids["stsz"]?.let { b ->
            r.seek(b.body + 4); val fixed = r.readInt(); val n = r.readInt().coerceAtMost(10_000)
            repeat(n) { sizes += if (fixed != 0) fixed else r.readInt() }
        } ?: return emptyList()
        val chunks = mutableListOf<Long>()
        (kids["stco"] ?: kids["co64"])?.let { b ->
            r.seek(b.body + 4); val n = r.readInt().coerceAtMost(10_000)
            repeat(n) { chunks += if (b.type == "co64") r.readLong() else r.readInt().toLong() and 0xffffffffL }
        } ?: return emptyList()
        val runs = mutableListOf<Pair<Int, Int>>() // first chunk (1-based), samples per chunk
        kids["stsc"]?.let { b ->
            r.seek(b.body + 4); val n = r.readInt()
            repeat(n) { val first = r.readInt(); val per = r.readInt(); r.readInt(); runs += first to per }
        }
        if (runs.isEmpty()) runs += 1 to 1

        // Where each sample is in the file.
        val offsets = mutableListOf<Long>()
        for ((ci, chunkStart) in chunks.withIndex()) {
            val chunkNo = ci + 1
            val per = runs.last { it.first <= chunkNo }.second
            var p = chunkStart
            repeat(per) {
                val s = offsets.size
                if (s >= sizes.size) return@repeat
                offsets += p; p += sizes[s]
            }
        }
        val out = mutableListOf<Mark>()
        var t = 0L
        for (i in 0 until minOf(offsets.size, sizes.size)) {
            r.seek(offsets[i])
            val len = r.readUnsignedShort().coerceAtMost(sizes[i] - 2).coerceAtLeast(0)
            val bytes = ByteArray(len).also { r.readFully(it) }
            val text = if (len >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) String(bytes, Charsets.UTF_16)
                else String(bytes, Charsets.UTF_8)
            out += Mark(text.trim(), t * 1000 / timescale)
            t += durations.getOrElse(i) { 0 }
        }
        return out
    }

    // ---------- MP3 (ID3v2 CHAP) ----------

    private fun id3(r: RandomAccessFile): List<Mark> {
        r.seek(3)
        val major = r.readUnsignedByte(); r.readUnsignedByte()
        val flags = r.readUnsignedByte()
        val size = syncsafe(r.readInt())
        val end = 10L + size
        var p = 10L
        if (flags and 0x40 != 0) { // extended header
            r.seek(p); val ext = r.readInt(); p += if (major == 4) syncsafe(ext) else ext + 4
        }
        return frames(r, p, end, major).filter { it.first == "CHAP" }.mapNotNull { (_, at, len) -> chap(r, at, len, major) }
    }

    private fun syncsafe(v: Int) = (v and 0x7f) or ((v shr 8 and 0x7f) shl 7) or ((v shr 16 and 0x7f) shl 14) or ((v shr 24 and 0x7f) shl 21)

    /** (id, body start, body length) of each frame between [from] and [to]. */
    private fun frames(r: RandomAccessFile, from: Long, to: Long, major: Int): List<Triple<String, Long, Int>> {
        val out = mutableListOf<Triple<String, Long, Int>>()
        var p = from
        while (p + 10 <= to) {
            r.seek(p)
            val id = ByteArray(4).also { r.readFully(it) }.toString(Charsets.ISO_8859_1)
            if (id[0] == '\u0000' || !id.all { it.isLetterOrDigit() }) break
            val raw = r.readInt()
            val len = if (major == 4) syncsafe(raw) else raw
            r.skipBytes(2)
            if (len < 0 || p + 10 + len > to) break
            out += Triple(id, p + 10, len)
            p += 10 + len
        }
        return out
    }

    private fun chap(r: RandomAccessFile, at: Long, len: Int, major: Int): Mark? {
        r.seek(at)
        val body = ByteArray(len).also { r.readFully(it) }
        val zero = body.indexOf(0)
        if (zero < 0 || zero + 17 > len) return null
        fun int(i: Int) = ((body[i].toInt() and 0xff) shl 24) or ((body[i + 1].toInt() and 0xff) shl 16) or
            ((body[i + 2].toInt() and 0xff) shl 8) or (body[i + 3].toInt() and 0xff)
        val start = int(zero + 1).toLong() and 0xffffffffL
        val subStart = at + zero + 17
        val title = frames(r, subStart, at + len, major).firstOrNull { it.first == "TIT2" }?.let { (_, a, l) ->
            r.seek(a); val b = ByteArray(l).also { r.readFully(it) }; text(b)
        }.orEmpty()
        return Mark(title, start)
    }

    /** An ID3 text frame body: encoding byte, then the text. */
    fun text(b: ByteArray): String {
        if (b.isEmpty()) return ""
        val cs: Charset = when (b[0].toInt()) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        return String(b, 1, b.size - 1, cs).trim('\u0000', ' ', '\uFEFF')
    }
}
