package com.jasonkuo.dailyrecorder.service

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/**
 * 录音被来电/微信语音中断后的多通道强提醒：
 * 1. 桌面扬声器短提示音（USAGE_ALARM 绕过静音，锁定本机内置扬声器）
 * 2. 桌面三连长震（VibrationAttributes.USAGE_ALARM，静音模式下依然震动）
 * 3. 后置闪光灯快闪 3 下（余光提醒，无需相机权限）
 *
 * 在独立后台线程执行，不受 RecordingService.stopSelf() 销毁影响。
 */
object InterruptionAlertHelper {
    private val active = AtomicBoolean(false)

    fun trigger(
        context: Context,
        playSound: Boolean,
        vibrate: Boolean,
        flash: Boolean,
    ) {
        if (!playSound && !vibrate && !flash) return
        if (!active.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        Thread({
            try {
                if (vibrate) {
                    triggerTripleVibration(appContext)
                }
                val flashThread = if (flash) {
                    Thread({ flashTorchThreeTimes(appContext) }, "InterruptFlash").apply {
                        isDaemon = true
                        start()
                    }
                } else null
                if (playSound) {
                    playSpeakerTripleBeep(appContext)
                }
                flashThread?.join(3_000)
            } finally {
                active.set(false)
            }
        }, "InterruptAlert").apply {
            isDaemon = true
            start()
        }
    }

    @Suppress("DEPRECATION")
    private fun triggerTripleVibration(context: Context) {
        runCatching {
            val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(VibratorManager::class.java)
                vm?.defaultVibrator ?: return
            } else {
                context.getSystemService(Vibrator::class.java) ?: return
            }
            if (!vibrator.hasVibrator()) return
            // 三连长震：震 420ms - 停 200ms - 震 420ms - 停 200ms - 震 420ms
            val timings = longArrayOf(0L, 420L, 200L, 420L, 200L, 420L)
            val amplitudes = intArrayOf(0, 255, 0, 255, 0, 255)
            val effect = if (vibrator.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(timings, amplitudes, -1)
            } else {
                VibrationEffect.createWaveform(timings, -1)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ALARM)
                    .build()
                vibrator.vibrate(effect, attrs)
            } else {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                vibrator.vibrate(effect, attrs)
            }
        }
    }

    private fun flashTorchThreeTimes(context: Context) {
        val cm = runCatching { context.getSystemService(CameraManager::class.java) }.getOrNull() ?: return
        val camId = runCatching {
            val ids = cm.cameraIdList
            ids.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: ids.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull() ?: return

        try {
            repeat(3) { idx ->
                cm.setTorchMode(camId, true)
                Thread.sleep(220)
                cm.setTorchMode(camId, false)
                if (idx < 2) Thread.sleep(220)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { cm.setTorchMode(camId, false) }
        }
    }

    private fun playSpeakerTripleBeep(context: Context) {
        val sampleRate = 48_000
        val pcm = generateTripleBeepPcm(sampleRate)
        val byteLen = pcm.size * 2
        val totalMs = (pcm.size * 1000L) / sampleRate

        var track: AudioTrack? = null
        try {
            val audioManager = context.getSystemService(AudioManager::class.java)
            val speaker = audioManager
                ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(byteLen)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            if (speaker != null) {
                track.preferredDevice = speaker
            }
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep(totalMs + 150L)
        } catch (_: Exception) {
        } finally {
            track?.let {
                runCatching { it.stop() }
                runCatching { it.release() }
            }
        }
    }

    /** 合成三声清脆的 1050 Hz 短提示音（每声 180ms，间隔 120ms，带淡入淡出避免爆音）。 */
    internal fun generateTripleBeepPcm(sampleRate: Int = 48_000): ShortArray {
        val beepSamples = (sampleRate * 180L / 1000L).toInt()
        val gapSamples = (sampleRate * 120L / 1000L).toInt()
        val fadeSamples = (sampleRate * 10L / 1000L).toInt().coerceAtLeast(1)
        val total = beepSamples * 3 + gapSamples * 2
        val pcm = ShortArray(total)
        val freq = 1050.0
        val amp = 0.85 * Short.MAX_VALUE

        for (b in 0 until 3) {
            val base = b * (beepSamples + gapSamples)
            for (i in 0 until beepSamples) {
                val env = when {
                    i < fadeSamples -> i.toDouble() / fadeSamples
                    i >= beepSamples - fadeSamples -> (beepSamples - 1 - i).toDouble() / fadeSamples
                    else -> 1.0
                }
                val sample = sin(2.0 * PI * freq * i / sampleRate) * amp * env
                pcm[base + i] = sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return pcm
    }
}
