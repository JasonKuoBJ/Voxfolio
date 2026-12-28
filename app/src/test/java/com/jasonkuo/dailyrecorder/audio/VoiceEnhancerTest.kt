package com.jasonkuo.dailyrecorder.audio

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class VoiceEnhancerTest {

    private fun sineWave(sampleRate: Int, freqHz: Double, amp: Double, durationSec: Double): ShortArray {
        val n = (sampleRate * durationSec).toInt()
        return ShortArray(n) { i ->
            (sin(2.0 * PI * freqHz * i / sampleRate) * amp * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun rms(samples: ShortArray, skip: Int = samples.size / 4): Double {
        var sum = 0.0
        var count = 0
        for (i in skip until samples.size) {
            val v = samples[i].toDouble() / 32768.0
            sum += v * v
            count++
        }
        return sqrt(sum / count.coerceAtLeast(1))
    }

    @Test
    fun highPassAttenuatesLowFrequencyRumble() {
        val sr = 48_000
        val rumble = sineWave(sr, freqHz = 30.0, amp = 0.4, durationSec = 0.5)
        val before = rms(rumble)
        val dsp = VoiceDspProcessor(sr, 1)
        dsp.processInPlace(rumble, rumble.size)
        val after = rms(rumble)
        // 30 Hz should be strongly attenuated compared to input
        assertTrue("Expected 30Hz rumble attenuation, before=$before after=$after", after < before * 0.30)
    }

    @Test
    fun warmthAndPresenceBoostVocalBandsNaturally() {
        val sr = 48_000
        val vocal200 = sineWave(sr, freqHz = 200.0, amp = 0.3, durationSec = 0.5)
        val before200 = rms(vocal200)
        VoiceDspProcessor(sr, 1).processInPlace(vocal200, vocal200.size)
        val after200 = rms(vocal200)
        assertTrue("Expected 200Hz warmth lift, before=$before200 after=$after200", after200 > before200 * 1.10)

        val vocal2800 = sineWave(sr, freqHz = 2800.0, amp = 0.3, durationSec = 0.5)
        val before2800 = rms(vocal2800)
        VoiceDspProcessor(sr, 1).processInPlace(vocal2800, vocal2800.size)
        val after2800 = rms(vocal2800)
        assertTrue("Expected 2.8kHz clarity lift, before=$before2800 after=$after2800", after2800 > before2800 * 1.10)
    }

    @Test
    fun softNoiseGateAttenuatesQuietFloorWithoutChoppingToZero() {
        val sr = 16_000
        val floor = sineWave(sr, freqHz = 500.0, amp = 0.001, durationSec = 0.6)
        val before = rms(floor)
        val dsp = VoiceDspProcessor(sr, 1)
        dsp.processInPlace(floor, floor.size)
        val after = rms(floor)
        assertTrue("Expected gentle noise floor reduction, before=$before after=$after", after < before * 0.80)
        assertTrue("Expected soft floor (not hard zero), after=$after", after > 0.0)
    }
}
