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
 * 统一创建并启动 AudioRecord。
 *
 * - 本机麦克风：直接使用 AudioSource.MIC；
 * - 蓝牙麦克风：由 [BluetoothMicManager.openBluetoothAudioRecord] 结合多种蓝牙链路激活方式逐个打开并实测校验，
 *   绝不在蓝牙链路失败时静默回退到本机麦克风。
 */
internal object AudioRecordFactory {

    fun isBluetoothDevice(dev: AudioDeviceInfo?): Boolean {
        val t = dev?.type ?: return false
        return t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t == AudioDeviceInfo.TYPE_BLE_HEADSET)
    }

    @SuppressLint("MissingPermission")
    fun openBuiltIn(
        candidateRates: IntArray,
        preferStereo: Boolean,
    ): OpenedAudioRecord? = openSingleStrategy(
        candidateRates = candidateRates,
        preferStereo = preferStereo,
        audioSource = MediaRecorder.AudioSource.MIC,
        preferredDevice = null,
    )

    @SuppressLint("MissingPermission")
    fun openSingleStrategy(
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

    fun releaseQuietly(r: AudioRecord) {
        runCatching { r.stop() }
        runCatching { r.release() }
    }
}
