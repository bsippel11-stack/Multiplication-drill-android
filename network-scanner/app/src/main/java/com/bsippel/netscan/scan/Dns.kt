package com.bsippel.netscan.scan

import java.io.ByteArrayOutputStream

/** Minimal DNS message encoder/decoder, enough for multicast DNS (Bonjour). */
object Dns {
    const val A = 1
    const val PTR = 12
    const val TXT = 16
    const val AAAA = 28
    const val SRV = 33

    data class Srv(val port: Int, val target: String)

    data class Record(val name: String, val type: Int, val data: Any)

    /**
     * A query. With [unicastResponse] the "QU" bit asks responders to answer
     * straight to us, which is also what they do anyway when the query comes
     * from a port other than 5353 (RFC 6762 "legacy unicast").
     */
    fun query(id: Int, questions: List<Pair<String, Int>>, unicastResponse: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write((v shr 8) and 0xff); out.write(v and 0xff) }
        u16(id); u16(0); u16(questions.size); u16(0); u16(0); u16(0)
        for ((name, type) in questions) {
            writeName(out, name)
            u16(type)
            u16(if (unicastResponse) 0x8001 else 0x0001)
        }
        return out.toByteArray()
    }

    private fun writeName(out: ByteArrayOutputStream, name: String) {
        for (label in name.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..63) { "bad label in $name" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
    }

    /** All answer, authority and additional records. Malformed packets give an empty list. */
    fun parse(buf: ByteArray, len: Int = buf.size): List<Record> = try {
        Reader(buf, len).records()
    } catch (e: Exception) {
        emptyList()
    }

    private class Reader(val b: ByteArray, val len: Int) {
        var pos = 0

        fun u8(): Int { check(pos < len); return b[pos++].toInt() and 0xff }
        fun u16() = (u8() shl 8) or u8()
        fun u32() = (u16().toLong() shl 16) or u16().toLong()

        fun name(): String {
            val labels = mutableListOf<String>()
            var p = pos
            var jumped = false
            var hops = 0
            while (true) {
                check(p < len)
                val l = b[p].toInt() and 0xff
                when {
                    l == 0 -> { p++; break }
                    l and 0xc0 == 0xc0 -> {
                        check(p + 1 < len && ++hops < 32)
                        val target = ((l and 0x3f) shl 8) or (b[p + 1].toInt() and 0xff)
                        if (!jumped) pos = p + 2
                        jumped = true
                        p = target
                    }
                    else -> {
                        check(p + 1 + l <= len)
                        labels += String(b, p + 1, l, Charsets.UTF_8)
                        p += 1 + l
                    }
                }
            }
            if (!jumped) pos = p
            return labels.joinToString(".")
        }

        fun records(): List<Record> {
            u16() // id
            u16() // flags
            val qd = u16(); val an = u16(); val ns = u16(); val ar = u16()
            repeat(qd) { name(); u16(); u16() }
            val out = mutableListOf<Record>()
            repeat(an + ns + ar) {
                val name = name()
                val type = u16()
                u16() // class
                u32() // ttl
                val rdLen = u16()
                val start = pos
                check(start + rdLen <= len)
                val data: Any? = when (type) {
                    PTR -> name()
                    SRV -> { u16(); u16(); val port = u16(); Srv(port, name()) }
                    TXT -> txt(start, rdLen)
                    A -> if (rdLen == 4) (0 until 4).joinToString(".") { (b[start + it].toInt() and 0xff).toString() } else null
                    else -> null
                }
                pos = start + rdLen
                if (data != null) out += Record(name, type, data)
            }
            return out
        }

        fun txt(start: Int, rdLen: Int): Map<String, String> {
            val map = linkedMapOf<String, String>()
            var p = start
            while (p < start + rdLen) {
                val l = b[p].toInt() and 0xff
                if (l > 0 && p + 1 + l <= start + rdLen) {
                    val s = String(b, p + 1, l, Charsets.UTF_8)
                    val eq = s.indexOf('=')
                    if (eq > 0) map[s.substring(0, eq).lowercase()] = s.substring(eq + 1)
                    else if (eq < 0) map[s.lowercase()] = ""
                }
                p += 1 + l
            }
            return map
        }
    }
}
