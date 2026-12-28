package com.jasonkuo.dailyrecorder.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioGainTest {

    @Test
    fun dbToLinear_matchesStandardDecibelValues() {
        assertEquals(1.0f, AudioGain.dbToLinear(0f), 0.001f)
        assertEquals(2.0f, AudioGain.dbToLinear(6.0206f), 0.01f)
        assertEquals(4.0f, AudioGain.dbToLinear(12.0412f), 0.02f)
    }

    @Test
    fun applySample_isLinearBelowKneeAndSoftLimitsPeaks() {
        // Below 0.85 * 32768 (~27852): strictly linear
        val quiet = 4000.toShort()
        val boosted = AudioGain.applySample(quiet, 2.0f)
        assertEquals(8000.0, boosted.toDouble(), 2.0)

        // Extreme peak should never wrap or hard-clip to 32767
        val loud = 20000.toShort()
        val limitedPos = AudioGain.applySample(loud, 8.0f)
        val limitedNeg = AudioGain.applySample((-20000).toShort(), 8.0f)
        assertTrue(limitedPos in 28000..32500)
        assertTrue(limitedNeg in -32500..-28000)
        assertEquals(abs(limitedPos.toInt()), abs(limitedNeg.toInt()))
    }

    @Test
    fun applyToPcm16Bytes_amplifiesLittleEndianSamples() {
        val buf = byteArrayOf(
            0xE8.toByte(), 0x03, // +1000
            0x18, 0xFC.toByte(), // -1000
        )
        AudioGain.applyToPcm16Bytes(buf, buf.size, 2.0f)
        val s0 = (((buf[1].toInt()) shl 8) or (buf[0].toInt() and 0xFF)).toShort()
        val s1 = (((buf[3].toInt()) shl 8) or (buf[2].toInt() and 0xFF)).toShort()
        assertEquals(2000.0, s0.toDouble(), 2.0)
        assertEquals(-2000.0, s1.toDouble(), 2.0)
    }
}
