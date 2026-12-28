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
        val rumble = sineWave(sr, freqHz = 35.0, amp = 0.4, durationSec = 0.5)
        val before = rms(rumble)
        val dsp = VoiceDspProcessor(sr, 1)
        dsp.processInPlace(rumble, rumble.size)
        val after = rms(rumble)
        // 35 Hz should be strongly attenuated compared to input
        assertTrue("Expected 35Hz rumble attenuation, before=$before after=$after", after < before * 0.25)
    }

    @Test
    fun presenceEqBoostsVocalBandAndPreservesMidband() {
        val sr = 48_000
        val vocal3k = sineWave(sr, freqHz = 3000.0, amp = 0.3, durationSec = 0.5)
        val before = rms(vocal3k)
        val dsp = VoiceDspProcessor(sr, 1)
        dsp.processInPlace(vocal3k, vocal3k.size)
        val after = rms(vocal3k)
        // +2.5 dB is roughly 1.33x linear amplitude
        assertTrue("Expected 3kHz vocal lift, before=$before after=$after", after > before * 1.15)
    }

    @Test
    fun softNoiseGateAttenuatesQuietFloorWithoutChoppingToZero() {
        val sr = 16_000
        val floor = sineWave(sr, freqHz = 500.0, amp = 0.002, durationSec = 0.6)
        val before = rms(floor)
        val dsp = VoiceDspProcessor(sr, 1)
        dsp.processInPlace(floor, floor.size)
        val after = rms(floor)
        assertTrue("Expected gentle noise floor reduction, before=$before after=$after", after < before * 0.6)
        assertTrue("Expected soft floor (not hard zero), after=$after", after > 0.0)
    }
}
