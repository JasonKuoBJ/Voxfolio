package com.jasonkuo.dailyrecorder.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

class WavFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun createSineWav(
        name: String,
        sampleRate: Int,
        channels: Int,
        durationMs: Int,
        amplitude: Double = 0.5,
        declaredDataSizeOverride: Long? = null,
    ): File {
        val frames = sampleRate * durationMs / 1000
        val dataSize = frames.toLong() * channels * 2
        val pcm = ByteBuffer.allocate(dataSize.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val sample = (sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 32767.0 * amplitude).toInt().toShort()
            repeat(channels) { pcm.putShort(sample) }
        }
        val file = tmp.newFile(name)
        FileOutputStream(file).use { out ->
            out.write(WavFile.header(sampleRate, channels, 16, declaredDataSizeOverride ?: dataSize))
            out.write(pcm.array())
        }
        return file
    }

    @Test
    fun headerAndReadInfo_roundTrip() {
        val wav = createSineWav("mono.wav", sampleRate = 16_000, channels = 1, durationMs = 1000)
        val info = WavFile.readInfo(wav)
        assertNotNull(info)
        info!!
        assertTrue(info.isPcm16)
        assertEquals(16_000, info.sampleRate)
        assertEquals(1, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertEquals(1000L, info.durationMs)
    }

    @Test
    fun repairIfNeeded_fixesZeroDeclaredSize() {
        val wav = createSineWav(
            "broken.wav",
            sampleRate = 48_000,
            channels = 2,
            durationMs = 500,
            declaredDataSizeOverride = 0L,
        )
        WavFile.repairIfNeeded(wav)
        val info = WavFile.readInfo(wav)!!
        assertEquals(info.dataSize, info.declaredDataSize)
        assertEquals(500L, info.durationMs)
    }

    @Test
    fun trim_extractsExpectedDuration() {
        val src = createSineWav("src.wav", sampleRate = 16_000, channels = 1, durationMs = 2000)
        val dst = File(tmp.root, "trimmed.wav")
        WavFile.trim(src, dst, startMs = 500, endMs = 1500)

        val info = WavFile.readInfo(dst)!!
        assertEquals(16_000, info.sampleRate)
        assertEquals(1, info.channels)
        assertTrue("Expected ~1000ms, got ${info.durationMs}", info.durationMs in 990L..1010L)
    }

    @Test
    fun concat_resamplesMixedRatesAndChannels() {
        val mono16k = createSineWav("a.wav", sampleRate = 16_000, channels = 1, durationMs = 500)
        val stereo48k = createSineWav("b.wav", sampleRate = 48_000, channels = 2, durationMs = 500)
        val dst = File(tmp.root, "merged.wav")

        WavFile.concat(listOf(mono16k, stereo48k), dst)

        val info = WavFile.readInfo(dst)!!
        assertEquals(16_000, info.sampleRate)
        assertEquals(1, info.channels)
        assertTrue("Expected ~1000ms, got ${info.durationMs}", info.durationMs in 980L..1020L)
    }

    @Test
    fun peaks_returnsNormalizedBuckets() {
        val wav = createSineWav("peaks.wav", sampleRate = 16_000, channels = 1, durationMs = 1000)
        val peaks = WavFile.peaks(wav, buckets = 64)
        assertEquals(64, peaks.size)
        assertTrue(peaks.all { it in 0f..1f })
        assertTrue(peaks.max() > 0.9f)
    }
}
