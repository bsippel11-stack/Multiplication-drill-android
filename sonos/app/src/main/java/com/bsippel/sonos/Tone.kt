package com.bsippel.sonos

import java.io.ByteArrayOutputStream

/** Makes WAV audio in memory: a locating tone, and the header for a never-ending live stream. */
object Tone {
    const val RATE = 44100

    /** A ~6s locating "beep-boop" as a 16-bit mono WAV, loud enough to find across a room. */
    fun wav(seconds: Int = 6): ByteArray {
        val n = RATE * seconds
        val pcm = ByteArray(n * 2)
        var idx = 0
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val phase = t % 0.8                       // a double-beep every 0.8s
            val freq = when {
                phase < 0.18 -> 880.0
                phase in 0.30..0.48 -> 1320.0
                else -> 0.0
            }
            val amp = if (freq == 0.0) 0.0 else 0.4
            val s = (Math.sin(2 * Math.PI * freq * t) * amp * Short.MAX_VALUE).toInt()
            pcm[idx++] = (s and 0xff).toByte()
            pcm[idx++] = ((s shr 8) and 0xff).toByte()
        }
        return wav(pcm, RATE, 1, 16)
    }

    /** Wraps finished PCM in a complete WAV (RIFF) container. */
    fun wav(pcm: ByteArray, rate: Int, channels: Int, bits: Int): ByteArray {
        val out = ByteArrayOutputStream()
        header(out, rate, channels, bits, pcm.size)
        out.write(pcm)
        return out.toByteArray()
    }

    /** A WAV header with a maximal data length, for a live stream whose size isn't known in advance. */
    fun streamingHeader(rate: Int, channels: Int, bits: Int): ByteArray {
        val out = ByteArrayOutputStream()
        header(out, rate, channels, bits, 0x7FFFFFFF - 44)
        return out.toByteArray()
    }

    private fun header(out: ByteArrayOutputStream, rate: Int, channels: Int, bits: Int, dataLen: Int) {
        val byteRate = rate * channels * bits / 8
        val block = channels * bits / 8
        fun str(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun le16(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff) }
        fun le32(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff); out.write((v shr 16) and 0xff); out.write((v shr 24) and 0xff) }
        str("RIFF"); le32(36 + dataLen); str("WAVE")
        str("fmt "); le32(16); le16(1); le16(channels); le32(rate); le32(byteRate); le16(block); le16(bits)
        str("data"); le32(dataLen)
    }
}
