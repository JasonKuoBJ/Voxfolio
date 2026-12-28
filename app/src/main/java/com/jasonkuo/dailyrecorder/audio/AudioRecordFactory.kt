package com.jasonkuo.dailyrecorder.audio

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build

internal data class OpenedAudioRecord(
    val record: AudioRecord,
    val sampleRate: Int,
    val channels: Int,
)

/**
 * 统一创建并启动 AudioRecord：
 * - 本机麦克风：直接按候选采样率/声道初始化并启动；
 * - 蓝牙麦克风：不同厂商/系统（如 Android 11 联想平板、小米澎湃 OS）对 SCO 路由所需的 AudioSource 与
 *   setPreferredDevice 组合各不相同。依次尝试多种策略，在 startRecording() + 首帧预热后实测
 *   AudioRecord.routedDevice，命中真正的蓝牙麦克风（TYPE_BLUETOOTH_SCO / TYPE_BLE_HEADSET）立即锁定！
 */
internal object AudioRecordFactory {

    fun isBluetoothDevice(dev: AudioDeviceInfo?): Boolean {
        val t = dev?.type ?: return false
        return t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t == AudioDeviceInfo.TYPE_BLE_HEADSET)
    }

    @SuppressLint("MissingPermission")
    fun openAndStart(
        candidateRates: IntArray,
        preferStereo: Boolean,
        useBluetooth: Boolean,
        btInputDevice: AudioDeviceInfo?,
    ): OpenedAudioRecord? {
        if (!useBluetooth) {
            return openSingleStrategy(
                candidateRates = candidateRates,
                preferStereo = preferStereo,
                audioSource = MediaRecorder.AudioSource.MIC,
                preferredDevice = null,
            )
        }

        val strategies = buildList<Pair<Int, AudioDeviceInfo?>> {
            if (btInputDevice != null) {
                add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to btInputDevice)
                add(MediaRecorder.AudioSource.VOICE_RECOGNITION to btInputDevice)
                add(MediaRecorder.AudioSource.MIC to btInputDevice)
            }
            add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to null)
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION to null)
        }

        var fallback: OpenedAudioRecord? = null
        val probeBuf = ShortArray(160)

        for ((source, prefDev) in strategies) {
            val opened = openSingleStrategy(
                candidateRates = candidateRates,
                preferStereo = false,
                audioSource = source,
                preferredDevice = prefDev,
            ) ?: continue

            // 预读约 10ms 促使 AudioFlinger 完成底层 HAL 路由，再检查 routedDevice
            runCatching { opened.record.read(probeBuf, 0, probeBuf.size) }
            val routed = runCatching { opened.record.routedDevice }.getOrNull()
            if (isBluetoothDevice(routed)) {
                // 命中真正的蓝牙麦克风，释放之前保留的回退实例并立即返回
                fallback?.let { releaseQuietly(it.record) }
                return opened
            }
            if (fallback == null) {
                fallback = opened
            } else {
                releaseQuietly(opened.record)
            }
        }
        return fallback
    }

    @SuppressLint("MissingPermission")
    private fun openSingleStrategy(
        candidateRates: IntArray,
        preferStereo: Boolean,
        audioSource: Int,
        preferredDevice: AudioDeviceInfo?,
    ): OpenedAudioRecord? {
        val channelConfigs = if (preferStereo) {
            listOf(AudioFormat.CHANNEL_IN_STEREO to 2, AudioFormat.CHANNEL_IN_MONO to 1)
        } else {
            listOf(AudioFormat.CHANNEL_IN_MONO to 1)
        }
        for ((chConfig, chCount) in channelConfigs) {
            for (rate in candidateRates) {
                val minBuf = AudioRecord.getMinBufferSize(
                    rate, chConfig, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) continue
                val bufSize = maxOf(minBuf * 2, rate / 5 * 2 * chCount)
                val r = try {
                    AudioRecord(audioSource, rate, chConfig, AudioFormat.ENCODING_PCM_16BIT, bufSize)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (r.state != AudioRecord.STATE_INITIALIZED) {
                    r.release()
                    continue
                }
                if (preferredDevice != null) {
                    runCatching { r.setPreferredDevice(preferredDevice) }
                }
                val started = try {
                    r.startRecording()
                    r.recordingState == AudioRecord.RECORDSTATE_RECORDING
                } catch (_: Exception) {
                    false
                }
                if (!started) {
                    releaseQuietly(r)
                    continue
                }
                return OpenedAudioRecord(r, rate, chCount)
            }
        }
        return null
    }

    private fun releaseQuietly(r: AudioRecord) {
        runCatching { r.stop() }
        runCatching { r.release() }
    }
}
