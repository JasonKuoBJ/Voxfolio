package com.jasonkuo.dailyrecorder.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer

class Mp4ChaptersTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.writeInt(8 + payload.size)
            d.write(type.toByteArray(Charsets.US_ASCII))
            d.write(payload)
        }
        return out.toByteArray()
    }

    private fun buildMinimalMp4(): File {
        val ftyp = box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A mp42isom".toByteArray(Charsets.US_ASCII))
        val mdat = box("mdat", ByteArray(64) { 0x11 })

        // Minimal v0 mvhd (100 bytes payload): timescale=1000, duration=5000, nextTrackId=2
        val mvhdPayload = ByteBuffer.allocate(100).apply {
            putInt(0) // version + flags
            putInt(0) // creation
            putInt(0) // modification
            putInt(1000) // timescale
            putInt(5000) // duration
            putInt(0x00010000) // rate
            putShort(0x0100) // volume
            position(96)
            putInt(2) // nextTrackId
        }.array()
        val mvhd = box("mvhd", mvhdPayload)

        // Minimal audio trak with tkhd
        val tkhdPayload = ByteBuffer.allocate(84).apply {
            putInt(0x00000003) // version 0, flags
            putInt(0); putInt(0)
            putInt(1) // trackId = 1
            putInt(0)
            putInt(5000) // duration
        }.array()
        val trak = box("trak", box("tkhd", tkhdPayload))
        val moov = box("moov", mvhd + trak)

        val file = tmp.newFile("sample.m4a")
        file.writeBytes(ftyp + mdat + moov)
        return file
    }

    @Test
    fun writeChapters_embedsBothQuickTimeAndNeroChapters() {
        val file = buildMinimalMp4()
        val chapters = listOf(
            AudioChapter("开场白", 0L, 2000L),
            AudioChapter("Chapter 2 - Main", 2000L, 3000L),
        )

        Mp4Chapters.writeChapters(file, chapters)

        val bytes = file.readBytes()
        val asLatin1 = String(bytes, Charsets.ISO_8859_1)
        val asUtf8 = String(bytes, Charsets.UTF_8)

        assertTrue("Missing tref box", asLatin1.contains("tref"))
        assertTrue("Missing chap box", asLatin1.contains("chap"))
        assertTrue("Missing chpl box", asLatin1.contains("chpl"))
        assertTrue("Missing text handler", asLatin1.contains("text"))
        assertTrue("Missing Chinese chapter title", asUtf8.contains("开场白"))
        assertTrue("Missing English chapter title", asUtf8.contains("Chapter 2 - Main"))

        val parsed = Mp4Chapters.readChapters(file)
        assertEquals(2, parsed.size)
        assertEquals("开场白", parsed[0].title)
        assertEquals(0L, parsed[0].startMs)
        assertEquals("Chapter 2 - Main", parsed[1].title)
        assertEquals(2000L, parsed[1].startMs)
    }
}
