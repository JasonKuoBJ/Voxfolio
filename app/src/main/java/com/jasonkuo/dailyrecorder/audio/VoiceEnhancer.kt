package com.jasonkuo.dailyrecorder.audio

import android.media.audiofx.AutomaticGainControl
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 录音人声增强与降噪工具：
 * 1. 避免叠加激进的系统通话降噪（容易在增益后产生空洞、金属味/水声）；仅在未手动增益时挂载轻量 AGC；
 * 2. 温暖自然的播音风实时 DSP：75 Hz 低切去嗡 + 200 Hz 胸腔厚实度微补 + 2.8 kHz 清晰度轻提 + 温和底噪门限。
 */
object VoiceEnhancer {

    /** 仅在标准增益时挂载轻量自动增益；手动增益时避免 AGC 反向拉扯底噪产生空洞感。 */
    fun attachSystemEffects(audioSessionId: Int, enableAgc: Boolean = true): AutoCloseable {
        var agc: AutomaticGainControl? = null
        if (enableAgc) {
            runCatching {
                if (AutomaticGainControl.isAvailable()) {
                    agc = AutomaticGainControl.create(audioSessionId)?.apply { enabled = true }
                }
            }
        }
        return AutoCloseable {
            runCatching { agc?.enabled = false }
            runCatching { agc?.release() }
        }
    }
}

/**
 * 零分配、低延迟的实时人声 DSP 处理器（逐帧原地处理 16-bit PCM）：
 * - 二阶 Butterworth 高通滤波（75 Hz）：滤除空调低频嗡声与桌面震动，同时完整保留人声低频厚度；
 * - 温暖低中频微补（200 Hz, +1.8 dB, Q=0.8）：补偿增益后人声发薄、空洞的问题，让声音更饱满贴耳；
 * - 柔和人声清晰度（2800 Hz, +1.5 dB, Q=0.9）：适度提升吐字清晰度而不发刺；
 * - 轻柔底噪门限：停顿间隙最多平滑压低约 6 dB，自然无抽吸感。
 */
class VoiceDspProcessor(
    sampleRate: Int,
    private val channels: Int,
) {
    private val ch = channels.coerceIn(1, 2)
    private val hpf = Array(ch) { Biquad.highPass(sampleRate, cutoffHz = 75.0) }
    private val warmthEq = Array(ch) { Biquad.peakingEq(sampleRate, centerHz = 200.0, q = 0.8, gainDb = 1.8) }
    private val presenceEq = if (sampleRate >= 12_000) {
        Array(ch) { Biquad.peakingEq(sampleRate, centerHz = 2800.0, q = 0.9, gainDb = 1.5) }
    } else null

    // 轻柔底噪门限：阈值约 -48 dBFS，停顿底噪最多衰减至 0.50（约 -6 dB），避免空洞抽吸
    private val gateThreshold = 0.0040f
    private val gateFloor = 0.50f
    private val attackCoeff = exp(-1.0 / (sampleRate * 0.010)).toFloat()
    private val releaseCoeff = exp(-1.0 / (sampleRate * 0.220)).toFloat()
    private var env = 0f
    private var gateGain = 1f

    fun processInPlace(samples: ShortArray, count: Int) {
        val n = count.coerceAtMost(samples.size)
        if (n <= 0) return

        var i = 0
        while (i < n) {
            val c = i % ch
            var x = samples[i].toDouble() / 32768.0
            x = hpf[c].process(x)
            x = warmthEq[c].process(x)
            presenceEq?.let { x = it[c].process(x) }

            val absX = if (x < 0.0) -x.toFloat() else x.toFloat()
            env = if (absX > env) {
                attackCoeff * env + (1f - attackCoeff) * absX
            } else {
                releaseCoeff * env + (1f - releaseCoeff) * absX
            }
            val targetGate = if (env >= gateThreshold) {
                1.0f
            } else {
                val ratio = (env / gateThreshold).coerceIn(0f, 1f)
                gateFloor + (1f - gateFloor) * ratio * ratio
            }
            gateGain = if (targetGate > gateGain) {
                0.85f * gateGain + 0.15f * targetGate
            } else {
                0.996f * gateGain + 0.004f * targetGate
            }

            val out = (x * gateGain * 32767.0).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            samples[i] = out
            i++
        }
    }

    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double,
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            fun highPass(sampleRate: Int, cutoffHz: Double): Biquad {
                val w0 = 2.0 * PI * cutoffHz / sampleRate.coerceAtLeast(8000)
                val cosW0 = cos(w0)
                val alpha = sin(w0) / sqrt(2.0) // Butterworth Q = 0.7071
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 + cosW0) / 2.0) / a0,
                    b1 = (-(1.0 + cosW0)) / a0,
                    b2 = ((1.0 + cosW0) / 2.0) / a0,
                    a1 = (-2.0 * cosW0) / a0,
                    a2 = (1.0 - alpha) / a0,
                )
            }

            fun peakingEq(sampleRate: Int, centerHz: Double, q: Double, gainDb: Double): Biquad {
                val a = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * centerHz / sampleRate.coerceAtLeast(8000)
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha / a
                return Biquad(
                    b0 = (1.0 + alpha * a) / a0,
                    b1 = (-2.0 * cosW0) / a0,
                    b2 = (1.0 - alpha * a) / a0,
                    a1 = (-2.0 * cosW0) / a0,
                    a2 = (1.0 - alpha / a) / a0,
                )
            }
        }
    }
}
