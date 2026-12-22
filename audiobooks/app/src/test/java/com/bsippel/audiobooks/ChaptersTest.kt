package com.bsippel.audiobooks

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

/** Builds small files laid out like real .m4b and .mp3 audiobooks and reads their chapters. */
class ChaptersTest {
    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, b -> a + b }
        val out = ByteArrayOutputStream(); val d = DataOutputStream(out)
        d.writeInt(8 + body.size); d.writeBytes(type); d.write(body)
        return out.toByteArray()
    }
    private fun bytes(f: DataOutputStream.() -> Unit) = ByteArrayOutputStream().also { DataOutputStream(it).f() }.toByteArray()
    private fun file(b: ByteArray, ext: String) = File.createTempFile("chap", ".$ext").apply { writeBytes(b); deleteOnExit() }

    @Test fun neroChapters() {
        val titles = listOf("Opening Credits" to 0L, "Chapter 1" to 15_500L, "Chapter 2" to 3_600_000L)
        val chpl = box("chpl", bytes {
            writeByte(1); writeByte(0); writeShort(0); writeInt(0); writeByte(titles.size)
            titles.forEach { (t, ms) -> writeLong(ms * 10_000); writeByte(t.length); writeBytes(t) }
        })
        val mp4 = box("ftyp", "M4B ".toByteArray()) + box("moov", box("udta", chpl)) + box("mdat", ByteArray(100))
        val got = Chapters.read(file(mp4, "m4b"))
        assertEquals(titles.map { Chapters.Mark(it.first, it.second) }, got)
    }

    @Test fun quickTimeChapterTrack() {
        // Chapter text samples sit in mdat; the text track (id 2) is named by the audio track's tref/chap.
        val texts = listOf("Prologue", "The Storm", "Épilogue")
        val samples = texts.map { t -> val b = t.toByteArray(Charsets.UTF_8); bytes { writeShort(b.size); write(b) } }
        val ftyp = box("ftyp", "M4A ".toByteArray())
        val mdatHeader = 8
        val sampleBytes = samples.fold(ByteArray(0)) { a, b -> a + b }
        val mdat = box("mdat", sampleBytes)
        val firstSample = (ftyp.size + mdatHeader).toLong()

        fun tkhd(id: Int) = box("tkhd", bytes { writeInt(0); writeInt(0); writeInt(0); writeInt(id); writeInt(0) })
        val audio = box("trak", tkhd(1), box("tref", box("chap", bytes { writeInt(2) })))
        val timescale = 1000
        val durations = listOf(60_000, 125_500, 30_000)
        val stbl = box("stbl",
            box("stts", bytes { writeInt(0); writeInt(durations.size); durations.forEach { writeInt(1); writeInt(it) } }),
            box("stsz", bytes { writeInt(0); writeInt(0); writeInt(samples.size); samples.forEach { writeInt(it.size) } }),
            box("stsc", bytes { writeInt(0); writeInt(1); writeInt(1); writeInt(samples.size); writeInt(1) }),
            box("stco", bytes { writeInt(0); writeInt(1); writeInt(firstSample.toInt()) }),
        )
        val mdhd = box("mdhd", bytes { writeInt(0); writeInt(0); writeInt(0); writeInt(timescale); writeInt(215_500) })
        val text = box("trak", tkhd(2), box("mdia", mdhd, box("minf", stbl)))
        val file = ftyp + mdat + box("moov", audio, text)
        val got = Chapters.read(file(file, "m4b"))
        assertEquals(listOf(Chapters.Mark("Prologue", 0), Chapters.Mark("The Storm", 60_000), Chapters.Mark("Épilogue", 185_500)), got)
    }

    private fun syncsafe(v: Int) = ((v shr 21 and 0x7f) shl 24) or ((v shr 14 and 0x7f) shl 16) or ((v shr 7 and 0x7f) shl 8) or (v and 0x7f)

    @Test fun mp3ChapFrames() {
        for (major in listOf(3, 4)) {
            fun frame(id: String, body: ByteArray) = bytes {
                writeBytes(id); writeInt(if (major == 4) syncsafe(body.size) else body.size); writeShort(0); write(body)
            }
            fun chap(el: String, start: Int, end: Int, title: String) = frame("CHAP", bytes {
                writeBytes(el); writeByte(0); writeInt(start); writeInt(end); writeInt(-1); writeInt(-1)
                write(frame("TIT2", bytes { writeByte(3); write(title.toByteArray(Charsets.UTF_8)) }))
            })
            val frames = frame("TIT2", bytes { writeByte(0); writeBytes("Whole Book") }) +
                chap("ch1", 90_000, 200_000, "Two") + chap("ch0", 0, 90_000, "One")
            val tag = bytes { writeBytes("ID3"); writeByte(major); writeByte(0); writeByte(0); writeInt(syncsafe(frames.size)); write(frames) }
            val got = Chapters.read(file(tag + ByteArray(500), "mp3"))
            assertEquals("ID3v2.$major", listOf(Chapters.Mark("One", 0), Chapters.Mark("Two", 90_000)), got)
        }
    }

    @Test fun noChaptersIsEmpty() {
        assertEquals(emptyList<Chapters.Mark>(), Chapters.read(file(ByteArray(2000) { 0x55 }, "mp3")))
        assertEquals(emptyList<Chapters.Mark>(), Chapters.read(file(box("ftyp", "M4B ".toByteArray()), "m4b")))
    }
}
