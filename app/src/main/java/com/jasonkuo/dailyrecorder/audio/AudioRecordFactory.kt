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
 * 蓝牙麦克风关键点：
 * - 同一时刻只持有一个 AudioRecord。失败的探测实例必须先释放再试下一种，
 *   否则它会一直钉住底层输入通路（HAL 输入流），后续实例全部被带回本机麦克风；
 * - 路由在 startRecording 之后需要一小段时间才稳定，因此轮询 routedDevice 而不是只看一次；
 * - 一轮策略都未命中时，重建 SCO 链路后再试一轮；
 * - 仍未命中则退回本机麦克风，由调用方如实提示用户。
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
        reroute: (() -> Unit)? = null,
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
            add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to null)
            if (btInputDevice != null) {
                add(MediaRecorder.AudioSource.VOICE_COMMUNICATION to btInputDevice)
            }
            add(MediaRecorder.AudioSource.MIC to null)
            if (btInputDevice != null) {
                add(MediaRecorder.AudioSource.MIC to btInputDevice)
            }
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION to null)
        }

        for (pass in 0..1) {
            for ((index, strategy) in strategies.withIndex()) {
                val (source, prefDev) = strategy
                val opened = openSingleStrategy(
                    candidateRates = candidateRates,
                    preferStereo = false,
                    audioSource = source,
                    preferredDevice = prefDev,
                ) ?: continue

                val pollRounds = if (index == 0) 14 else 6
                if (waitUntilRoutedToBluetooth(opened.record, pollRounds)) {
                    return opened
                }
                // 未命中：立刻释放，避免钉住输入通路
                releaseQuietly(opened.record)
            }
            if (pass == 0 && reroute != null) {
                runCatching { reroute() }
            } else {
                break
            }
        }

        // 全部策略都未能走上蓝牙：退回默认策略，让用户至少能录到声音（调用方会提示实际设备）
        return openSingleStrategy(
            candidateRates = candidateRates,
            preferStereo = false,
            audioSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            preferredDevice = null,
        )
    }

    private fun waitUntilRoutedToBluetooth(r: AudioRecord, rounds: Int): Boolean {
        val probeBuf = ShortArray(320)
        repeat(rounds) {
            runCatching { r.read(probeBuf, 0, probeBuf.size) }
            val routed = runCatching { r.routedDevice }.getOrNull()
            if (isBluetoothDevice(routed)) return true
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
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
