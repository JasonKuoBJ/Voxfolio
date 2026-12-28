package com.jasonkuo.dailyrecorder.audio

import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 录音人声增强与降噪工具：
 * 1. 系统硬件前处理：挂载 Android 原生 NoiseSuppressor + AutomaticGainControl；
 * 2. 通用实时人声 DSP：100 Hz 高通去低频嗡声/喷麦 + 3 kHz 人声明亮度微提 + 温和底噪门限。
 */
object VoiceEnhancer {

    /** 挂载系统硬件降噪与自动增益到指定 AudioRecord 会话，返回可安全释放的句柄。 */
    fun attachSystemEffects(audioSessionId: Int): AutoCloseable {
        var ns: NoiseSuppressor? = null
        var agc: AutomaticGainControl? = null
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(audioSessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(audioSessionId)?.apply { enabled = true }
            }
        }
        return AutoCloseable {
            runCatching { ns?.enabled = false }
            runCatching { ns?.release() }
            runCatching { agc?.enabled = false }
            runCatching { agc?.release() }
        }
    }
}

/**
 * 零分配、低延迟的实时人声 DSP 处理器（逐帧原地处理 16-bit PCM）：
 * - 二阶 Butterworth 高通滤波（100 Hz）：去除空调低频嗡声、桌面共振与喷麦气流；
 * - 峰值均衡（3000 Hz, +2.5 dB, Q=1.0）：提升朗读人声明亮度与吐字清晰度；
 * - 温和软噪声门：在人声停顿间隙平滑衰减环境底噪（最多衰减约 12 dB，不生硬截断字尾）。
 */
class VoiceDspProcessor(
    sampleRate: Int,
    private val channels: Int,
) {
    private val ch = channels.coerceIn(1, 2)
    private val hpf = Array(ch) { Biquad.highPass(sampleRate, cutoffHz = 100.0) }
    private val presenceEq = if (sampleRate >= 12_000) {
        Array(ch) { Biquad.peakingEq(sampleRate, centerHz = 3000.0, q = 1.0, gainDb = 2.5) }
    } else null

    // 温和噪声门参数：阈值约 -44 dBFS，静音底噪压低至 0.25（约 -12 dB）
    private val gateThreshold = 0.0065f
    private val gateFloor = 0.25f
    private val attackCoeff = exp(-1.0 / (sampleRate * 0.010)).toFloat()
    private val releaseCoeff = exp(-1.0 / (sampleRate * 0.180)).toFloat()
    private var env = 0f
    private var gateGain = 1f

    fun processInPlace(samples: ShortArray, count: Int) {
        val n = count.coerceAtMost(samples.size)
        if (n <= 0) return

        // 先计算当前块的滤波后电平，平滑更新软噪声门增益
        var sumSq = 0.0
        var i = 0
        while (i < n) {
            val c = i % ch
            var x = samples[i].toDouble() / 32768.0
            x = hpf[c].process(x)
            presenceEq?.let { x = it[c].process(x) }
            sumSq += x * x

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
                0.995f * gateGain + 0.005f * targetGate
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
