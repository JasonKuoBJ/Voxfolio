package com.jasonkuo.dailyrecorder.audio

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.tanh

/**
 * 音频软件增益与防破音软限幅（Soft-Knee Limiter）：
 * - 电平在 85% 以内完全线性放大、零失真；
 * - 超过 85% 后通过双曲正切（tanh）平滑压缩至 99% 以内，避免数字削顶爆音。
 */
object AudioGain {
    private const val KNEE = 0.85f
    private const val HEADROOM = 0.14f

    fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)

    fun applySample(sample: Short, linearGain: Float): Short {
        if (linearGain == 1.0f) return sample
        val scaled = (sample.toFloat() / 32768f) * linearGain
        val absVal = abs(scaled)
        val limited = if (absVal <= KNEE) {
            scaled
        } else {
            val excess = absVal - KNEE
            val compressed = KNEE + HEADROOM * tanh((excess / HEADROOM).toDouble()).toFloat()
            if (scaled >= 0f) compressed else -compressed
        }
        return (limited * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    /** 原地对 16-bit PCM ShortArray 施加增益与软限幅。 */
    fun applyToPcm16Samples(samples: ShortArray, count: Int, linearGain: Float) {
        if (linearGain == 1.0f) return
        val n = count.coerceAtMost(samples.size)
        for (i in 0 until n) {
            samples[i] = applySample(samples[i], linearGain)
        }
    }

    /** 原地对小端序 16-bit PCM ByteArray 施加增益与软限幅。 */
    fun applyToPcm16Bytes(bytes: ByteArray, length: Int, linearGain: Float) {
        if (linearGain == 1.0f) return
        val end = (length.coerceAtMost(bytes.size) / 2) * 2
        var i = 0
        while (i < end) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            val out = applySample(sample, linearGain).toInt()
            bytes[i] = (out and 0xFF).toByte()
            bytes[i + 1] = ((out shr 8) and 0xFF).toByte()
            i += 2
        }
    }
}
